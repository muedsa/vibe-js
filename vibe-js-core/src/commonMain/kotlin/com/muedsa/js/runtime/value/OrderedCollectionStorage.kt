package com.muedsa.js.runtime.value

// 空槽超过阈值且多于有效项才重建，保证增删均摊 O(1)。
private const val MIN_HOLES = 64

/** 游标只记数字，不登记到集合中，也不保留旧存储或已删除的键值。 */
internal class CollectionCursor {
    var nextSlot = 0
    var lastOrder = -1L
}

/** Map 和 Set 共用的插入顺序表。索引按 SameValueZero 定位有效条目，空槽不保留键值。 */
internal class OrderedCollectionStorage<T : Any>(private val keyOf: (T) -> JSValue) {
    private var slots = ArrayList<T?>()
    private var index = HashMap<CollectionKey, Int>()

    // 每回收一个物理槽就将后续插入的序号偏移一位。只有压缩留下的前缀需要显式保存旧序号，
    // 未压缩的集合和随后追加的条目都不需要逐项分配序号。
    private var removedSlots = 0L
    private var prefixOrders: LongArray? = null

    val liveSize: Int get() = index.size
    val storageSize: Int get() = slots.size

    fun get(key: JSValue): T? = index[CollectionKey(key)]?.let { slots[it] }

    fun contains(key: JSValue): Boolean = index.containsKey(CollectionKey(key))

    /** 返回是否为新键。更新已有键时不改变其插入顺序。 */
    inline fun put(key: JSValue, entry: (T?) -> T): Boolean {
        val wrapped = CollectionKey(key)
        val position = index[wrapped]
        if (position != null) {
            slots[position] = entry(slots[position])
            return false
        }
        index[wrapped] = slots.size
        slots.add(entry(null))
        return true
    }

    inline fun delete(key: JSValue, checkpoint: () -> Unit): Boolean {
        val wrapped = CollectionKey(key)
        val remaining = liveSize - 1
        val holes = slots.size - remaining
        if (remaining > 0 && holes > MIN_HOLES && holes > remaining) {
            val position = index[wrapped] ?: return false
            compactWithout(position, remaining, checkpoint)
        } else {
            val position = index.remove(wrapped) ?: return false
            slots[position] = null
            if (remaining == 0) clear()
        }
        return true
    }

    fun clear() {
        removedSlots += slots.size
        prefixOrders = null
        if (slots.size > MIN_HOLES) {
            // 释放大表的后备容量，也避免 clear 同步遍历整张表。
            slots = ArrayList()
            index = HashMap()
        } else {
            slots.clear()
            index.clear()
        }
    }

    private fun orderAt(position: Int): Long {
        val orders = prefixOrders
        return if (orders != null && position < orders.size) orders[position] else removedSlots + position
    }

    /**
     * 普通遍历直接从上次的物理位置继续。若上次返回的序号已移位或消失，二分查找首个更大的
     * 序号。压缩只会使旧条目左移，clear 后所有新条目的序号都更大，故只需查找旧位置之前。
     */
    inline fun next(cursor: CollectionCursor, checkpoint: () -> Unit): T? {
        var position = cursor.nextSlot
        if (position > slots.size || position > 0 && orderAt(position - 1) != cursor.lastOrder) {
            var low = 0
            var high = minOf(position, slots.size)
            while (low < high) {
                checkpoint()
                val mid = low + (high - low) / 2
                if (orderAt(mid) <= cursor.lastOrder) low = mid + 1 else high = mid
            }
            position = low
        }
        while (position < slots.size) {
            checkpoint()
            val value = slots[position]
            if (value != null) {
                cursor.nextSlot = position + 1
                cursor.lastOrder = orderAt(position)
                return value
            }
            position++
        }
        return null
    }

    fun snapshot(): List<T> = slots.filterNotNull()

    /** 先构建完整替代表。预算耗尽或协程取消时，原条目、索引与所有游标都仍然有效。 */
    private inline fun compactWithout(skip: Int, remaining: Int, checkpoint: () -> Unit) {
        checkpoint()
        val compacted = ArrayList<T?>(remaining)
        val orders = LongArray(remaining)
        val rebuilt = HashMap<CollectionKey, Int>(remaining + remaining / 3 + 1)
        for (position in slots.indices) {
            if (position % 64 == 63) checkpoint()
            if (position == skip) continue
            val value = slots[position] ?: continue
            orders[compacted.size] = orderAt(position)
            rebuilt[CollectionKey(keyOf(value))] = compacted.size
            compacted.add(value)
        }
        removedSlots += slots.size - remaining
        prefixOrders = orders
        slots = compacted
        index = rebuilt
    }
}
