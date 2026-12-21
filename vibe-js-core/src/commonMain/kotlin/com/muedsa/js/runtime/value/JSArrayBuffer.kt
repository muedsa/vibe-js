package com.muedsa.js.runtime.value

/**
 * ArrayBuffer 对象。
 *
 * [[ArrayBufferData]] 使用 Kotlin 通用标准库的 [ByteArray] 保存，因此长度上限
 * 受 [Int.MAX_VALUE] 约束；更长的请求由构造器按规范抛 RangeError。
 *
 * 分离语义按规范：
 * - `detach()` 置位后 `IsDetachedBuffer` 为 true，`byteLength`（即
 *   [[ArrayBufferByteLength]]）按规范归 0；
 * - 底层字节不再可访问：所有字节入口都以 `byteLength` 做边界检查，分离后
 *   任何访问都会因长度为 0 被拒绝；JS 可见方法（slice、视图读写等）在调用前
 *   由内建按规范抛 TypeError。
 *
 * 字节访问只对引擎内部（DataView、TypedArray）开放：规范要求的
 * RangeError/TypeError 由内建方法在调用前完成，本类只做防御性越界检查。
 */
class JSArrayBuffer private constructor(
    prototype: JSObject?,
    /** 分配时的字节长度（[[ArrayBufferByteLength]] 的初始值）。 */
    byteLength: Int,
    /** 可调整大小时的上限；固定长度缓冲区等于 [byteLength]。 */
    val maxByteLength: Int,
    /** 是否为 resizable ArrayBuffer。 */
    val isResizable: Boolean,
    transferredBytes: ByteArray?,
) : JSObject(prototype) {

    constructor(
        prototype: JSObject?,
        byteLength: Int,
        maxByteLength: Int = byteLength,
        isResizable: Boolean = false,
    ) : this(prototype, byteLength, maxByteLength, isResizable, transferredBytes = null)

    init {
        require(byteLength >= 0) { "byteLength must not be negative" }
        require(maxByteLength >= byteLength) {
            "maxByteLength must not be less than byteLength"
        }
        require(isResizable || maxByteLength == byteLength) {
            "fixed-length ArrayBuffer must have maxByteLength equal to byteLength"
        }
    }

    /** 上限只约束可调整范围。视图始终经缓冲区访问，不保存字节数组的引用。 */
    private var bytes: ByteArray = transferredBytes ?: ByteArray(byteLength)

    /** 实际占用的字节槽位数，独立于脚本可见的长度与上限。 */
    internal val storageCapacity: Int get() = bytes.size

    /** 当前 [[ArrayBufferByteLength]]。 */
    private var currentByteLength: Int = byteLength

    /** 原地缩容时被舍弃的最远位置。此位置以外未暴露过的空间已由 ByteArray 清零。 */
    private var discardedEnd: Int = 0

    /**
     * 分离状态。
     *
     * 对应规范中 [[ArrayBufferData]] 为 null 的状态；分离后 [byteLength] 归 0，
     * 旧视图即使仍引用本对象，也不会继续持有分离前的字节存储。
     */
    var isDetached: Boolean = false
        private set

    /** [[ArrayBufferIsImmutable]]：不可变缓冲区拒绝所有写入，且不能再次 transfer/detach。 */
    var isImmutable: Boolean = false
        private set

    /** 把新建缓冲区标记为不可变；只允许在完成初始复制后调用。 */
    internal fun markImmutable() {
        isImmutable = true
    }

    /**
     * [[ArrayBufferByteLength]]：分离后按规范为 0；resizable 缓冲区按当前长度。
     */
    val byteLength: Int get() = if (isDetached) 0 else currentByteLength

    /**
     * [[ArrayBuffer.prototype.resize]] 的底层实现。
     *
     * 调用方负责完成品牌/可调整性/detached 与 ToIndex 检查。
     */
    fun resize(newLength: Int) = resize(newLength) {}

    /** 宿主直接调整时没有脚本预算，JS 入口在分配及每次分块操作前检查执行预算。 */
    internal inline fun resize(newLength: Int, checkpoint: () -> Unit) {
        check(isResizable) { "Cannot resize a fixed-length ArrayBuffer" }
        check(!isDetached) { "Cannot resize a detached ArrayBuffer" }
        require(newLength in 0..maxByteLength) {
            "newLength must be between 0 and maxByteLength"
        }
        val oldLength = currentByteLength
        if (newLength == oldLength) return
        val capacity = storageCapacity
        val nextCapacity = when {
            // 已增长到上限的四分之一且余量较小时，直接补齐，避免连续分配和复制。
            newLength > capacity && maxByteLength - newLength <= 512 * 1024 &&
                maxByteLength <= newLength * 4L -> maxByteLength
            // 大上限仍按倍数扩容，先限制增量避免 Int 溢出。
            newLength > capacity -> maxOf(newLength, capacity + minOf(capacity, maxByteLength - capacity))
            // 与补齐上限的阈值错开，避免在同一长度附近往返时反复分配。
            newLength < oldLength && newLength <= capacity / 8 -> newLength
            else -> capacity
        }
        if (nextCapacity != capacity) {
            checkpoint()
            val next = ByteArray(nextCapacity)
            // 只复制可见前缀，不能恢复过去缩容时舍弃的字节。
            forByteBlocks(0, minOf(oldLength, newLength)) { start, end ->
                checkpoint()
                bytes.copyInto(next, start, start, end)
            }
            bytes = next
            discardedEnd = 0
        } else if (newLength < oldLength) {
            discardedEnd = maxOf(discardedEnd, oldLength)
        } else {
            forByteBlocks(oldLength, minOf(newLength, discardedEnd)) { start, end ->
                checkpoint()
                bytes.fill(0, start, end)
            }
        }
        // 预算中断时新存储尚未发布，原地清零也只触及旧长度以外的字节。
        currentByteLength = newLength
    }

    /** 与 TypedArray.set 使用相同的 16 KiB 粒度；末块按剩余长度计算以免越过 Int 上限。 */
    internal inline fun forByteBlocks(start: Int, end: Int, block: (Int, Int) -> Unit) {
        var offset = start
        while (offset < end) {
            val next = offset + minOf(end - offset, 16 * 1024)
            block(offset, next)
            offset = next
        }
    }

    /**
     * 分离本缓冲区（对应规范 DetachArrayBuffer）。
     *
     * 只应在宿主/测试 harness 中调用：规范没有把 detach 暴露为 JS 方法
     * （transfer 系列方法另有实现）。重复调用是幂等的，方便 `$262.detachArrayBuffer`
     * 之类的宿主钩子重复调用而不改变结果。
     */
    fun detach() {
        if (isDetached) return
        bytes = ByteArray(0)
        isDetached = true
    }

    /** 等长转移可直接移交存储。转为固定长度时不保留原缓冲区的闲置容量。 */
    internal fun moveStorage(prototype: JSObject, resizable: Boolean): JSArrayBuffer? {
        check(!isDetached && !isImmutable)
        check(!resizable || isResizable)
        if (!resizable && bytes.size != byteLength) return null
        // 目标对象仍要通过正常的对象配额检查。构造失败时源和它的视图必须保持可用。
        val target = JSArrayBuffer(
            prototype, byteLength, if (resizable) maxByteLength else byteLength, resizable, bytes,
        )
        // 接收方扩容时也必须抹掉源缓冲区缩容前写入的字节。
        target.discardedEnd = discardedEnd
        detach()
        return target
    }

    /** 宿主按字节复制缓冲区中的一段数据。返回独立副本，允许在离开引擎执行线程后使用。 */
    fun copyBytes(offset: Int, count: Int): ByteArray {
        check(!isDetached) { "Cannot read a detached ArrayBuffer" }
        checkBounds(offset, count)
        return bytes.copyOfRange(offset, offset + count)
    }

    /** 在引擎执行线程将宿主字节批量写入可变缓冲区，保留缓冲区的长度和分离状态。 */
    fun writeBytes(offset: Int, source: ByteArray) {
        check(!isDetached && !isImmutable) { "Cannot write to a detached or immutable ArrayBuffer" }
        checkBounds(offset, source.size)
        source.copyInto(bytes, offset)
    }

    /** 读取指定绝对下标的字节。 */
    internal fun getByte(index: Int): Byte {
        checkBounds(index, 1)
        return bytes[index]
    }

    /** 写入指定绝对下标的字节。 */
    internal fun setByte(index: Int, value: Byte) {
        checkBounds(index, 1)
        bytes[index] = value
    }

    /**
     * 把本缓冲区 [start, start + count) 的字节拷贝到 [target] 的 [targetStart]。
     *
     * 供 `ArrayBuffer.prototype.slice` 与 TypedArray 的同类型拷贝使用；
     * 两个区间都必须落在各自长度内。分离后 [byteLength] 为 0，任何非空拷贝
     * 都会被边界检查拒绝（JS 可见路径已在调用前抛过 TypeError）。
     */
    internal fun copyInto(target: JSArrayBuffer, start: Int, targetStart: Int, count: Int) {
        checkBounds(start, count)
        target.checkBounds(targetStart, count)
        bytes.copyInto(target.bytes, targetStart, start, start + count)
    }

    /**
     * 防御性边界检查。
     *
     * 规范级检查（ToIndex + RangeError / IsDetachedBuffer + TypeError）由 DataView
     * 等方法负责，这里的异常只表示内部调用越界，属于实现缺陷而非可被脚本捕获的
     * JS 错误。
     */
    private fun checkBounds(index: Int, count: Int) {
        if (index < 0 || count < 0 || count > byteLength || index > byteLength - count) {
            throw IndexOutOfBoundsException(
                "ArrayBuffer access out of bounds: index=$index, count=$count, byteLength=$byteLength"
            )
        }
    }
}
