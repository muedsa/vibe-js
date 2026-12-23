package com.muedsa.js.runtime

import com.muedsa.js.ast.Identifier
import com.muedsa.js.runtime.value.JSObject
import com.muedsa.js.runtime.value.PropertyDescriptor
import com.muedsa.js.runtime.value.PropertyKey

/**
 * 全局对象。
 *
 * 作为全局变量（var/function/隐式全局）的属性容器，
 * 同时也是 globalThis / window / self 指向的对象（别名由宿主模块注册）。
 */
class GlobalObject : JSObject(prototype = null) {
    // 只缓存当前全局对象实际持有的描述符。按名字直接定位，碰撞时重新查表，不持有 AST。
    private class Entry(var name: String, var descriptor: PropertyDescriptor)

    private var entries: Array<Entry?>? = null

    internal fun identifierProperty(identifier: Identifier): PropertyDescriptor? {
        var index = identifier.globalSlot
        if (index < 0) {
            index = slotFor(identifier.name)
            identifier.globalSlot = index
        }
        val entry = entries?.get(index)
        if (entry != null && entry.name == identifier.name) return entry.descriptor
        return lookupIdentifier(identifier.name, index, entry)
    }

    private fun lookupIdentifier(name: String, index: Int, entry: Entry?): PropertyDescriptor? {
        val descriptor = getOwnProperty(PropertyKey.Str(name)) ?: return null
        if (entry == null) {
            val slots = entries ?: arrayOfNulls<Entry>(CACHE_SIZE).also { entries = it }
            slots[index] = Entry(name, descriptor)
        } else {
            entry.name = name
            entry.descriptor = descriptor
        }
        return descriptor
    }

    internal override fun onOwnPropertyRemoved(key: PropertyKey) {
        val cache = entries ?: return
        if (key is PropertyKey.Str) {
            val index = slotFor(key.value)
            if (cache[index]?.name == key.value) cache[index] = null
        }
    }

    private companion object {
        const val CACHE_SIZE = 64

        fun slotFor(name: String): Int = name.hashCode() and (CACHE_SIZE - 1)
    }
}
