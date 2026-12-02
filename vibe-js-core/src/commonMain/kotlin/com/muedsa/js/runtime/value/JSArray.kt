package com.muedsa.js.runtime.value

/**
 * JavaScript 数组（数组异质对象）。
 *
 * 存储模型：
 * - 密集数组使用连续列表 packedElements 保存；访问器、非默认属性标志或超大空洞
 *   会退回稀疏描述符表，长度始终可达 2^32-1 而不分配连续内存；
 * - 其余属性（包括 "4294967295" 这类非索引数字键）沿用 [JSObject] 的属性表；
 * - length 是内部状态，按 ES5 15.4.5.1 的规则维护可写性与收缩行为。
 *
 * 具体方法实现位于内建模块（builtins/ArrayBuiltins）。
 */
open class JSArray(
    initialElements: List<JSValue?> = emptyList(),
    prototype: JSObject? = null,
) : JSObject(prototype) {

    companion object {
        /** 数组长度的最大值：2^32 - 1。 */
        const val MAX_LENGTH: Long = 4294967295L

        /** 数组索引的最大值：2^32 - 2。 */
        const val MAX_INDEX: Long = 4294967294L

        /** 连续存储的上限；超过后退回稀疏描述符表。 */
        private const val MAX_PACKED_SIZE = 1_000_000

        /** 允许一次补齐的空洞上限，避免 `arr[999999]=x` 之类悄悄分配巨大数组。 */
        private const val MAX_PACKED_GAP = 1_000_000
    }

    /** 数组索引语义由 packed/稀疏表维护，不能使用普通对象的自有属性读取缓存。 */
    internal override val cachesOwnDataProperties: Boolean = false

    /** 数组索引属性（稀疏，按插入顺序保存）。packed 模式下保持为空。 */
    private val indexedProperties = LinkedHashMap<Long, PropertyDescriptor>()

    /**
     * 密集元素存储；null 表示空洞，非 null 表示默认可写/可枚举/可配置的数据属性。
     *
     * 索引大于等于 [packedElements] 长度时表示数组尾部空洞。数组长度与列表长度
     * 解耦，因此 `new Array(1_000_000)` 不会立即分配一百万条描述符。
     */
    private var packedElements: MutableList<JSValue?>? = null

    /** 逻辑长度。 */
    private var arrayLength: Long = initialElements.size.toLong()

    /** length 的包装值缓存；数组循环每轮读取 length 时避免重复分配。 */
    private var cachedLengthValue: JSNumber? = null
    private var cachedLengthNumber: Long = -1

    /** 当前 length 的 JSNumber；长度变化时重建。 */
    internal fun lengthValue(): JSNumber {
        if (cachedLengthNumber != arrayLength || cachedLengthValue == null) {
            cachedLengthNumber = arrayLength
            cachedLengthValue = JSNumber.of(arrayLength.toDouble())
        }
        return cachedLengthValue!!
    }

    /** length 的 [[Writable]]。 */
    private var lengthWritable: Boolean = true

    /** 是否已冻结。 */
    var frozen: Boolean = false
        private set

    /** 是否已密封。 */
    var sealed: Boolean = false
        private set

    /** length 是否可写（冻结后恒为 false）。 */
    val isLengthWritable: Boolean get() = lengthWritable

    init {
        if (initialElements.size <= MAX_PACKED_SIZE) {
            packedElements = ArrayList<JSValue?>(initialElements.size).apply {
                addAll(initialElements)
            }
        } else {
            initialElements.forEachIndexed { index, value ->
                if (value != null) {
                    indexedProperties[index.toLong()] = PropertyDescriptor.data(value)
                }
            }
        }
    }

    /** 当前逻辑长度（完整 0..2^32-1 范围）。 */
    val lengthLong: Long get() = arrayLength

    /** 当前逻辑长度的 Int 视图；超出 Int 范围时饱和，供常规循环使用。 */
    val length: Int get() = if (arrayLength > Int.MAX_VALUE) Int.MAX_VALUE else arrayLength.toInt()

    /** 读取索引位置的数据值；不存在、空洞或访问器属性返回 null。 */
    fun getElement(index: Long): JSValue? {
        val packed = packedElements
        if (packed != null) {
            if (index < 0 || index >= packed.size.toLong()) return null
            return packed[index.toInt()]
        }
        val descriptor = indexedProperties[index] ?: return null
        return if (descriptor.isData) descriptor.value else null
    }

    /** [getElement] 的 Int 重载，便于常规循环使用。 */
    fun getElement(index: Int): JSValue? = getElement(index.toLong())

    /** 判断索引位置是否存在属性（包括访问器属性）。 */
    fun hasElement(index: Long): Boolean {
        val packed = packedElements
        if (packed != null) {
            return index >= 0 && index < packed.size.toLong() && packed[index.toInt()] != null
        }
        return indexedProperties.containsKey(index)
    }

    /** [hasElement] 的 Int 重载。 */
    fun hasElement(index: Int): Boolean = hasElement(index.toLong())

    /**
     * 内部快速写入（跳过挂起的访问器调用）。
     *
     * @return 写入成功返回 true；只读、访问器或不可扩展时返回 false
     */
    fun setElement(index: Long, value: JSValue): Boolean {
        if (index < 0 || index > MAX_INDEX) return false
        val packed = packedElements
        if (packed != null && canUsePacked(index)) {
            val cursor = index.toInt()
            val existing = if (cursor < packed.size) packed[cursor] else null
            if (existing != null) {
                if (frozen) return false
                packed[cursor] = value
                return true
            }
            if (!isExtensible()) return false
            if (index >= arrayLength) {
                if (!lengthWritable) return false
                arrayLength = index + 1
            }
            ensurePackedCapacity(packed, cursor)
            packed[cursor] = value
            return true
        }
        if (packed != null) ensureSparse()
        return setElementSparse(index, value)
    }

    /** [setElement] 的 Int 重载。 */
    fun setElement(index: Int, value: JSValue): Boolean = setElement(index.toLong(), value)

    /**
     * 供解释器使用的同步数据读写快路径。
     *
     * 返回 null 表示索引不存在、是空洞或访问器，调用方必须走通用属性路径。
     */
    internal fun tryGetOwnDataElement(index: Long): JSValue? {
        val packed = packedElements
        if (packed != null) {
            if (index < 0 || index >= packed.size.toLong()) return null
            return packed[index.toInt()]
        }
        val descriptor = indexedProperties[index] ?: return null
        return if (descriptor.isData) descriptor.value else null
    }

    /**
     * 尝试直接更新已有数据元素。
     *
     * 返回 null 表示没有可更新的自有数据属性（空洞、访问器或不存在），调用方
     * 需要走通用 [[Set]]；false 表示自有属性存在但不可写。
     */
    internal fun trySetOwnDataElement(index: Long, value: JSValue): Boolean? {
        val packed = packedElements
        if (packed != null) {
            if (index < 0 || index >= packed.size.toLong()) return null
            if (packed[index.toInt()] == null) return null
            if (frozen) return false
            packed[index.toInt()] = value
            return true
        }
        val descriptor = indexedProperties[index] ?: return null
        if (!descriptor.isData) return null
        if (!descriptor.writable) return false
        descriptor.value = value
        return true
    }

    /** 供解释器把字符串属性键快速分类为数组索引。 */
    internal fun indexForKey(key: PropertyKey): Long? = arrayIndex(key)

    /** 把计算属性的 Number 直接分类为数组索引，避免先转字符串再解析。 */
    internal fun indexForNumber(number: Double): Long? {
        if (number < 0.0 || number > MAX_INDEX.toDouble()) return null
        if (number != kotlin.math.floor(number)) return null
        return number.toLong()
    }

    private fun canUsePacked(index: Long): Boolean {
        val packed = packedElements ?: return false
        if (index > MAX_PACKED_SIZE.toLong()) return false
        if (index < packed.size.toLong()) return true
        return index - packed.size.toLong() <= MAX_PACKED_GAP.toLong()
    }

    private fun ensurePackedCapacity(packed: MutableList<JSValue?>, index: Int) {
        while (packed.size <= index) packed.add(null)
    }

    /**
     * 把密集元素展开为描述符表。
     *
     * 只在出现访问器、非默认可写性/可配置性或超大空洞时调用；之后保持稀疏。
     */
    private fun ensureSparse() {
        val packed = packedElements ?: return
        for (index in packed.indices) {
            val value = packed[index] ?: continue
            indexedProperties[index.toLong()] = PropertyDescriptor.data(
                value = value,
                writable = !frozen,
                enumerable = true,
                configurable = !sealed,
            )
        }
        packedElements = null
    }

    private fun setElementSparse(index: Long, value: JSValue): Boolean {
        val existing = indexedProperties[index]
        if (existing != null) {
            if (existing.isAccessor || !existing.writable) return false
            existing.value = value
            return true
        }
        if (!isExtensible()) return false
        if (index >= arrayLength) {
            if (!lengthWritable) return false
            arrayLength = index + 1
        }
        indexedProperties[index] = PropertyDescriptor.data(value)
        return true
    }

    /** 删除索引属性（不考虑可配置性），用于方法内部搬移元素。 */
    fun removeElement(index: Long) {
        val packed = packedElements
        if (packed != null) {
            if (index >= 0 && index < packed.size.toLong()) packed[index.toInt()] = null
            return
        }
        indexedProperties.remove(index)
    }

    /** [removeElement] 的 Int 重载。 */
    fun removeElement(index: Int) = removeElement(index.toLong())

    /** 清空全部索引属性（长度保持不变）。 */
    fun clearElements() {
        packedElements?.clear()
        indexedProperties.clear()
    }

    /** 已存在索引的快照（升序），用于遍历/排序。 */
    fun elementIndices(): List<Long> {
        val packed = packedElements
        if (packed != null) {
            val result = ArrayList<Long>()
            for (index in packed.indices) {
                if (packed[index] != null) result.add(index.toLong())
            }
            return result
        }
        return indexedProperties.keys.sorted()
    }

    /** 已存在索引的数据值快照（升序，访问器忽略），用于需要密集值的场景。 */
    fun presentValues(): List<JSValue> {
        val packed = packedElements
        if (packed != null) {
            val result = ArrayList<JSValue>(packed.size)
            for (value in packed) if (value != null) result.add(value)
            return result
        }
        val result = ArrayList<JSValue>(indexedProperties.size)
        for (index in elementIndices()) {
            val descriptor = indexedProperties[index] ?: continue
            if (descriptor.isData) descriptor.value?.let { result.add(it) }
        }
        return result
    }

    /** 内部直接设置长度：收缩时删除越界索引（不检查 length 可写性）。 */
    fun setLength(newLength: Long) {
        if (newLength < 0 || newLength > MAX_LENGTH) return
        if (newLength < arrayLength) {
            val packed = packedElements
            if (packed != null) {
                if (newLength < packed.size.toLong()) {
                    packed.subList(newLength.toInt(), packed.size).clear()
                }
            } else {
                val removedKeys = indexedProperties.keys.filter { it >= newLength }
                removedKeys.forEach { indexedProperties.remove(it) }
            }
        }
        arrayLength = newLength
    }

    /**
     * 按 ES5 15.4.5.1 的 ArraySetLength 语义更新 length。
     *
     * @param newLength 已通过 ToUint32 校验的新长度
     * @param writable 描述符中的 [[Writable]]（调用方已完成缺省合并）
     * @return 是否成功；失败时已按规范回退 length
     */
    fun defineLength(newLength: Long, writable: Boolean): Boolean {
        // ES5 15.4.5.1：length 不可写时，任何长度变化都必须失败（不只是收缩）
        if (!lengthWritable && newLength != arrayLength) return false
        if (newLength == arrayLength) {
            if (!writable) lengthWritable = false
            return true
        }
        if (newLength > arrayLength) {
            arrayLength = newLength
            if (!writable) lengthWritable = false
            return true
        }
        // 收缩长度要求 length 当前可写
        if (!lengthWritable) return false
        val packed = packedElements
        if (packed != null) {
            if (sealed) {
                var failedIndex = -1L
                for (index in packed.indices.reversed()) {
                    if (index >= newLength && packed[index] != null) {
                        failedIndex = index.toLong()
                        break
                    }
                }
                if (failedIndex >= 0) {
                    arrayLength = failedIndex + 1
                    if (!writable) lengthWritable = false
                    return false
                }
            }
            if (newLength < packed.size.toLong()) {
                packed.subList(newLength.toInt(), packed.size).clear()
            }
            arrayLength = newLength
            if (!writable) lengthWritable = false
            return true
        }
        var failedIndex = -1L
        for (index in indexedProperties.keys.sortedDescending()) {
            if (index < newLength) break
            val descriptor = indexedProperties[index] ?: continue
            if (!descriptor.configurable) {
                failedIndex = index
                break
            }
            indexedProperties.remove(index)
        }
        if (failedIndex >= 0) {
            // 规范：删除失败时 length 停在失败索引 + 1
            arrayLength = failedIndex + 1
            if (!writable) lengthWritable = false
            return false
        }
        arrayLength = newLength
        if (!writable) lengthWritable = false
        return true
    }

    override fun getOwnProperty(key: PropertyKey): PropertyDescriptor? {
        if (key == PropertyKey.LENGTH) {
            return PropertyDescriptor.data(
                lengthValue(),
                writable = lengthWritable,
                enumerable = false,
                configurable = false,
            )
        }
        val index = arrayIndex(key) ?: return super.getOwnProperty(key)
        val packed = packedElements
        if (packed != null) {
            if (index < 0 || index >= packed.size.toLong()) return null
            val value = packed[index.toInt()] ?: return null
            return PropertyDescriptor.data(
                value = value,
                writable = !frozen,
                enumerable = true,
                configurable = !sealed,
            )
        }
        return indexedProperties[index]?.copy()
    }

    override fun hasOwnProperty(key: PropertyKey): Boolean {
        if (key == PropertyKey.LENGTH) return true
        val index = arrayIndex(key) ?: return super.hasOwnProperty(key)
        val packed = packedElements
        if (packed != null) {
            return index >= 0 && index < packed.size.toLong() && packed[index.toInt()] != null
        }
        return indexedProperties.containsKey(index)
    }

    override fun defineOwnProperty(key: PropertyKey, descriptor: PropertyDescriptor): Boolean {
        if (key == PropertyKey.LENGTH) {
            // 完整的 ToNumber/ToUint32 转换由 Interpreter.defineOwnProperty 完成；
            // 这里只处理已是合法长度的内部调用与索引路径
            val value = descriptor.value
            val newLength = when {
                value == null -> arrayLength
                value is JSNumber -> value.value.toArrayLengthOrNull() ?: return false
                else -> return false
            }
            if (descriptor.isAccessor) return false
            if (descriptor.enumerable || descriptor.configurable) return false
            return defineLength(newLength, descriptor.writable)
        }
        val index = arrayIndex(key) ?: return super.defineOwnProperty(key, descriptor)
        val oldLength = arrayLength
        if (!lengthWritable && index >= oldLength) return false
        val packed = packedElements
        if (packed != null) {
            val cursor = index.toInt()
            val existing = if (index < packed.size.toLong()) packed[cursor] else null
            if (existing != null) {
                if (!frozen && isPackedCompatibleUpdate(descriptor)) {
                    packed[cursor] = descriptor.value
                    return true
                }
                // 标志变化、冻结元素或访问器都要回到描述符层完成校验。
                ensureSparse()
            } else if (isPackedDefaultCreate(descriptor) && canUsePacked(index)) {
                if (!isExtensible()) return false
                if (index >= oldLength) {
                    if (!lengthWritable) return false
                    arrayLength = index + 1
                }
                ensurePackedCapacity(packed, cursor)
                packed[cursor] = descriptor.value
                return true
            } else {
                ensureSparse()
            }
        }
        if (!defineIndexPropertySparse(index, descriptor)) return false
        if (index >= oldLength) {
            arrayLength = index + 1
        }
        return true
    }

    /** 与 packed 默认标志兼容的完整写入；普通 `arr[i] = v` 的 merged 描述符走这里。 */
    private fun isPackedCompatibleUpdate(descriptor: PropertyDescriptor): Boolean =
        descriptor.isData &&
            descriptor.hasValue &&
            (!descriptor.hasWritable || descriptor.writable == !frozen) &&
            (!descriptor.hasEnumerable || descriptor.enumerable) &&
            (!descriptor.hasConfigurable || descriptor.configurable == !sealed)

    /** 新建默认数据元素：可写、可枚举、可配置。 */
    private fun isPackedDefaultCreate(descriptor: PropertyDescriptor): Boolean =
        descriptor.isData &&
            descriptor.hasValue &&
            descriptor.hasWritable && descriptor.writable &&
            descriptor.hasEnumerable && descriptor.enumerable &&
            descriptor.hasConfigurable && descriptor.configurable

    private fun defineIndexPropertySparse(index: Long, descriptor: PropertyDescriptor): Boolean {
        if (packedElements != null) ensureSparse()
        val existing = indexedProperties[index]
        if (existing == null) {
            if (!isExtensible()) return false
            indexedProperties[index] = if (descriptor.isAccessor) {
                PropertyDescriptor.accessor(
                    get = descriptor.get,
                    set = descriptor.set,
                    enumerable = descriptor.enumerable,
                    configurable = descriptor.configurable,
                )
            } else {
                PropertyDescriptor.data(
                    value = descriptor.value ?: JSUndefined,
                    writable = descriptor.writable,
                    enumerable = descriptor.enumerable,
                    configurable = descriptor.configurable,
                )
            }
            return true
        }
        return applyDescriptor(index, existing, descriptor)
    }

    /** 把描述符合并进已有属性；不允许时返回 false（ES5 8.12.9）。 */
    private fun applyDescriptor(
        index: Long,
        existing: PropertyDescriptor,
        descriptor: PropertyDescriptor,
    ): Boolean {
        val requestsAccessor = descriptor.isAccessor
        val requestsData = !descriptor.isAccessor && descriptor.value != null
        if (!existing.configurable) {
            if (descriptor.configurable) return false
            if (descriptor.enumerable != existing.enumerable) return false
            if (requestsAccessor || requestsData) {
                if (requestsAccessor != existing.isAccessor) return false
                if (requestsAccessor) {
                    if (!sameValue(descriptor.get, existing.get)) return false
                    if (!sameValue(descriptor.set, existing.set)) return false
                } else if (!existing.writable) {
                    if (descriptor.writable) return false
                    if (!sameValue(descriptor.value, existing.value)) return false
                }
            }
        }

        val typeChanges = requestsAccessor != existing.isAccessor &&
            (requestsAccessor || requestsData)
        if (typeChanges) {
            indexedProperties[index] = if (requestsAccessor) {
                PropertyDescriptor.accessor(
                    get = descriptor.get,
                    set = descriptor.set,
                    enumerable = descriptor.enumerable,
                    configurable = descriptor.configurable,
                )
            } else {
                PropertyDescriptor.data(
                    value = descriptor.value ?: JSUndefined,
                    writable = descriptor.writable,
                    enumerable = descriptor.enumerable,
                    configurable = descriptor.configurable,
                )
            }
            return true
        }

        if (requestsAccessor) {
            existing.get = descriptor.get
            existing.set = descriptor.set
            existing.accessor = true
        } else if (requestsData) {
            existing.value = descriptor.value
            existing.writable = descriptor.writable
        }
        existing.enumerable = descriptor.enumerable
        existing.configurable = descriptor.configurable
        return true
    }

    override fun deleteOwnProperty(key: PropertyKey): Boolean {
        if (key == PropertyKey.LENGTH) return false
        val index = arrayIndex(key) ?: return super.deleteOwnProperty(key)
        val packed = packedElements
        if (packed != null) {
            if (index < 0 || index >= packed.size.toLong()) return true
            val cursor = index.toInt()
            if (packed[cursor] == null) return true
            // 密封/冻结数组的索引不可配置。
            if (sealed) return false
            packed[cursor] = null
            return true
        }
        val descriptor = indexedProperties[index] ?: return true
        if (!descriptor.configurable) return false
        indexedProperties.remove(index)
        return true
    }

    override fun ownPropertyKeys(): List<PropertyKey> {
        val packed = packedElements
        val keys = ArrayList<PropertyKey>((packed?.size ?: indexedProperties.size) + 1)
        if (packed != null) {
            for (index in packed.indices) {
                if (packed[index] != null) keys.add(PropertyKey.Str(index.toString()))
            }
        } else {
            for (index in indexedProperties.keys.sorted()) {
                keys.add(PropertyKey.Str(index.toString()))
            }
        }
        keys.add(PropertyKey.LENGTH)
        for (key in super.ownPropertyKeys()) {
            if (key != PropertyKey.LENGTH) keys.add(key)
        }
        return keys
    }

    override fun toPrimitiveString(): String {
        val builder = StringBuilder()
        // 此同步入口只供宿主诊断，JS 类型转换走 Conversions 与 Array.prototype。
        // 超大稀疏数组可能产生数十亿分隔符，保留诊断上限但必须显式标注省略。
        val limit = if (arrayLength > 1_000_000L) 1_000_000L else arrayLength
        for (index in 0 until limit) {
            if (index > 0) builder.append(',')
            val element = getElement(index)
            if (element != null && element !is JSNull && element !is JSUndefined) {
                builder.append(element.toPrimitiveString())
            }
        }
        if (limit < arrayLength) builder.append(",… (${arrayLength - limit} more items)")
        return builder.toString()
    }

    /** 冻结数组：长度与索引全部不可写、不可配置且不可扩展。 */
    fun freezeArray() {
        frozen = true
        sealed = true
        lengthWritable = false
        preventExtensions()
        if (packedElements == null) {
            for (descriptor in indexedProperties.values) {
                descriptor.writable = false
                descriptor.configurable = false
            }
        }
    }

    /** 密封数组：索引不可配置、不可扩展，但可修改已有数据值。 */
    fun sealArray() {
        sealed = true
        preventExtensions()
        if (packedElements == null) {
            for (descriptor in indexedProperties.values) {
                descriptor.configurable = false
            }
        }
    }

    /** 将属性键解析为数组索引；越界或形如 "01" 的字符串返回 null。 */
    private fun arrayIndex(key: PropertyKey): Long? {
        val text = (key as? PropertyKey.Str)?.value ?: return null
        if (text.isEmpty() || text.length > 10) return null
        if (text != "0" && text[0] == '0') return null
        var value = 0L
        for (c in text) {
            if (c !in '0'..'9') return null
            value = value * 10 + (c - '0')
        }
        return if (value <= MAX_INDEX) value else null
    }

    private fun sameValue(left: JSValue?, right: JSValue?): Boolean {
        if (left == null || right == null) return left == right
        return when {
            left is JSUndefined -> right is JSUndefined
            left is JSNull -> right is JSNull
            left is JSNumber && right is JSNumber -> {
                if (left.value.isNaN() && right.value.isNaN()) true
                else if (left.value == 0.0 && right.value == 0.0) {
                    1.0 / left.value == 1.0 / right.value
                } else {
                    left.value == right.value
                }
            }
            left is JSString && right is JSString -> left.value == right.value
            left is JSBoolean && right is JSBoolean -> left.value == right.value
            left is JSBigInt && right is JSBigInt -> left == right
            left is JSSymbol && right is JSSymbol -> left === right
            else -> left === right
        }
    }

    private fun Double.toArrayLengthOrNull(): Long? {
        if (isNaN() || this < 0.0 || this > MAX_LENGTH.toDouble()) return null
        if (this != kotlin.math.floor(this)) return null
        return toLong()
    }
}
