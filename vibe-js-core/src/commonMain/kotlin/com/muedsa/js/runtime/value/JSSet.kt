package com.muedsa.js.runtime.value

/** Set 对象。相同值的重复插入不影响已有条目的顺序。 */
open class JSSet(
    prototype: JSObject?,
) : JSObject(prototype) {

    private val values = OrderedCollectionStorage<JSValue> { it }

    val liveSize: Int get() = values.liveSize

    fun containsValue(value: JSValue): Boolean = values.contains(value)

    /** 返回是否真的新增了值。 */
    fun addValue(value: JSValue): Boolean {
        val normalized = normalizeCollectionKey(value)
        return values.put(normalized) { existing -> existing ?: normalized }
    }

    fun deleteValue(value: JSValue): Boolean = deleteValue(value) {}

    internal inline fun deleteValue(value: JSValue, checkpoint: () -> Unit): Boolean =
        values.delete(value, checkpoint)

    /** 宿主谓词可能修改集合，先对快照筛选再执行删除。 */
    fun removeValuesMatching(predicate: (JSValue) -> Boolean) {
        val matched = liveValues().filter(predicate)
        for (value in matched) deleteValue(value)
    }

    fun clearValues() = values.clear()

    internal inline fun nextValue(cursor: CollectionCursor, checkpoint: () -> Unit): JSValue? =
        values.next(cursor, checkpoint)

    /** 当前有效值的快照（保持插入顺序）。 */
    fun liveValues(): List<JSValue> = values.snapshot()

    /** 存储槽数量（含墓碑），供诊断与测试观察压缩效果。 */
    fun storageSize(): Int = values.storageSize
}
