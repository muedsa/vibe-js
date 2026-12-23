package com.muedsa.js.runtime.value

/** Map 对象。值的更新保留原键，删除后重加则获得新的插入序号。 */
open class JSMap(
    prototype: JSObject?,
) : JSObject(prototype) {

    private val entries = OrderedCollectionStorage<Pair<JSValue, JSValue>> { it.first }

    val liveSize: Int get() = entries.liveSize

    fun getEntry(key: JSValue): Pair<JSValue, JSValue>? = entries.get(key)

    fun containsKey(key: JSValue): Boolean = entries.contains(key)

    fun setEntry(key: JSValue, value: JSValue) {
        val normalized = normalizeCollectionKey(key)
        entries.put(normalized) { existing -> (existing?.first ?: normalized) to value }
    }

    fun deleteEntry(key: JSValue): Boolean = deleteEntry(key) {}

    internal inline fun deleteEntry(key: JSValue, checkpoint: () -> Unit): Boolean =
        entries.delete(key, checkpoint)

    fun clearEntries() = entries.clear()

    internal inline fun nextEntry(cursor: CollectionCursor, checkpoint: () -> Unit): Pair<JSValue, JSValue>? =
        entries.next(cursor, checkpoint)

    /** 当前有效条目的快照（保持插入顺序）。 */
    fun liveEntries(): List<Pair<JSValue, JSValue>> = entries.snapshot()

    /** 存储槽数量（含墓碑），供诊断与测试观察压缩效果。 */
    fun storageSize(): Int = entries.storageSize
}
