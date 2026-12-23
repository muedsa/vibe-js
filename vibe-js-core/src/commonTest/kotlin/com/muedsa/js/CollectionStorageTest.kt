package com.muedsa.js

import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.EngineLimits
import com.muedsa.js.runtime.exception.ExecutionLimitException
import com.muedsa.js.runtime.value.JSMap
import com.muedsa.js.runtime.value.JSNumber
import com.muedsa.js.runtime.value.JSSet
import com.muedsa.js.runtime.value.JSString
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Map/Set 存储结构与键语义的回归测试（M1）。
 *
 * 覆盖：
 * - SameValueZero 键语义（NaN、-0/+0、对象身份、字符串按值）；
 * - `size` 由有效计数维护，不再依赖遍历计数；
 * - 有无活跃迭代器都能回收空槽，压缩时保持实时游标的访问顺序。
 */
class CollectionStorageTest {

    @Test
    fun `Map 的键按 SameValueZero 比较`() = runTest {
        val runtime = TestRuntime()
        assertEquals(
            true,
            runtime.evalBoolean(
                """
                    var m = new Map();
                    m.set(NaN, 1);
                    m.set(-0, 'zero');
                    var a = {}, b = {};
                    m.set(a, 'a'); m.set(b, 'b');
                    m.set('s', 'str');
                    m.get(NaN) === 1 &&
                        m.get(NaN) === m.get(NaN) &&
                        m.get(0) === 'zero' &&
                        m.get(+0) === 'zero' &&
                        m.has(NaN) && m.has(-0) && m.has('s') &&
                        m.get(a) === 'a' && m.get(b) === 'b' &&
                        m.size === 5
                """.trimIndent()
            )
        )
        // -0 键在存储中被归一化为 +0
        assertEquals(
            true,
            runtime.evalBoolean(
                """
                    var m = new Map(); m.set(-0, 1);
                    Object.is([].concat(Array.from(m.keys()))[0], 0) && m.has(-0) && m.has(0)
                """.trimIndent()
            )
        )
    }

    @Test
    fun `Set 的值按 SameValueZero 比较`() = runTest {
        val runtime = TestRuntime()
        assertEquals(
            true,
            runtime.evalBoolean(
                """
                    var s = new Set();
                    s.add(NaN); s.add(NaN);
                    s.add(-0); s.add(0);
                    var o1 = {}, o2 = {};
                    s.add(o1); s.add(o2); s.add(o1);
                    s.size === 4 && s.has(NaN) && s.has(0) && s.has(o1) && s.has(o2)
                """.trimIndent()
            )
        )
        assertEquals(
            true,
            runtime.evalBoolean(
                "var s = new Set(); s.add(-0); Object.is(Array.from(s)[0], 0)"
            )
        )
    }

    @Test
    fun `删除后重新插入的键出现在末尾`() = runTest {
        val runtime = TestRuntime()
        assertEquals(
            "b,a",
            runtime.evalString(
                """
                    var m = new Map([['a', 1], ['b', 2]]);
                    m.delete('a'); m.set('a', 3);
                    Array.from(m.keys()).join(',')
                """.trimIndent()
            )
        )
        assertEquals(
            "2,1",
            runtime.evalString(
                "var s = new Set([1, 2]); s.delete(1); s.add(1); Array.from(s).join(',')"
            )
        )
    }

    @Test
    fun `大量增删后有效计数保持正确`() = runTest {
        val runtime = TestRuntime()
        assertEquals(
            true,
            runtime.evalBoolean(
                """
                    var m = new Map();
                    for (var i = 0; i < 1000; i++) m.set('k' + i, i);
                    for (var j = 0; j < 500; j++) m.delete('k' + j);
                    m.size === 500 && m.get('k999') === 999 && m.get('k0') === undefined
                """.trimIndent()
            )
        )
        assertEquals(
            true,
            runtime.evalBoolean(
                """
                    var s = new Set();
                    for (var i = 0; i < 1000; i++) s.add(i);
                    for (var j = 0; j < 1000; j++) s.delete(j);
                    s.size === 0
                """.trimIndent()
            )
        )
    }

    @Test
    fun `没有活跃迭代器时墓碑会被压缩`() {
        val map = JSMap(prototype = null)
        repeat(1_000) { map.setEntry(JSNumber(it.toDouble()), JSNumber(it.toDouble())) }
        repeat(1_000) { map.deleteEntry(JSNumber(it.toDouble())) }

        assertEquals(0, map.liveSize)
        // 墓碑占多数且无迭代器，删除过程中应已压缩；全部删除后存储应清空
        assertEquals(0, map.storageSize(), "墓碑应在无活跃迭代器时被回收")

        val set = JSSet(prototype = null)
        repeat(1_000) { set.addValue(JSNumber(it.toDouble())) }
        repeat(1_000) { set.deleteValue(JSNumber(it.toDouble())) }
        assertEquals(0, set.liveSize)
        assertEquals(0, set.storageSize(), "Set 墓碑同样应被回收")
    }

    @Test
    fun `活跃迭代器期间删除全部条目立即回收槽位并保持游标`() = runTest {
        val runtime = TestRuntime()
        try {
            val map = assertIs<JSMap>(runtime.eval("var m = new Map(); m"))
            repeat(100) { map.setEntry(JSNumber(it.toDouble()), JSNumber(it.toDouble())) }
            assertEquals(0.0, runtime.evalNumber("var it = m.keys(); it.next().value"))
            repeat(100) { map.deleteEntry(JSNumber(it.toDouble())) }
            assertEquals(0, map.storageSize(), "最后一个条目删除后无需等待迭代器耗尽")
            assertEquals(0, map.liveSize)
            map.setEntry(JSNumber(42.0), JSNumber.ZERO)
            assertEquals(42.0, runtime.evalNumber("it.next().value"))
            map.deleteEntry(JSNumber(42.0))
            assertTrue(runtime.evalBoolean("it.next().done"))
            assertEquals(0, map.storageSize(), "迭代结束后应回收墓碑")
        } finally {
            runtime.engine.close()
        }
    }

    @Test
    fun `首次 next 后丢弃或提前退出循环不阻止 Map 和 Set 回收空槽`() = runTest {
        val runtime = TestRuntime()
        try {
            for (mode in listOf("next", "break", "full", "none")) {
                runtime.engine.registry.defineGlobal("mode", JSString(mode))
                runtime.eval(
                    """
                    var m = new Map([[0, 42]]);
                    var s = new Set([0]);
                    for (const collection of [m, s]) {
                      if (mode === "next") {
                        collection.keys().next();
                      } else if (mode !== "none") {
                        for (const value of collection) {
                          if (mode === "break") break;
                        }
                      }
                    }
                    """.trimIndent()
                )
                val map = assertIs<JSMap>(runtime.global("m"))
                val set = assertIs<JSSet>(runtime.global("s"))
                repeat(10_000) {
                    val key = JSNumber(it + 1.0)
                    map.setEntry(key, key)
                    set.addValue(key)
                    assertTrue(map.deleteEntry(key))
                    assertTrue(set.deleteValue(key))
                    assertTrue(map.storageSize() in 1..65, "Map $mode 第 $it 轮")
                    assertTrue(set.storageSize() in 1..65, "Set $mode 第 $it 轮")
                }
                assertEquals(1, map.liveSize)
                assertEquals(1, set.liveSize)
                assertTrue(runtime.evalBoolean("m.get(0) === 42 && s.has(0)"))
            }
        } finally {
            runtime.engine.close()
        }
    }

    @Test
    fun `不同位置的游标跨多轮压缩可看到更新与重加且耗尽后不会复活`() = runTest {
        val runtime = TestRuntime()
        try {
            runtime.eval(
                """
                var m = new Map();
                var s = new Set();
                for (let i = 0; i < 256; i++) {
                  m.set(i, i);
                  s.add(i);
                }
                var first = m.keys();
                var later = m.entries();
                var early = s.values();
                var late = s.entries();
                var untouched = m.values();
                first.next();
                early.next();
                for (let i = 0; i < 152; i++) {
                  later.next();
                  late.next();
                }
                for (let i = 0; i < 256; i++) {
                  if (i === 1 || i === 150 || i === 152 || i === 255) continue;
                  m.delete(i);
                  s.delete(i);
                }
                m.set(152, 42);
                m.set(0, 99);
                s.add(0);
                """.trimIndent()
            )
            val map = assertIs<JSMap>(runtime.global("m"))
            val set = assertIs<JSSet>(runtime.global("s"))
            assertTrue(map.storageSize() <= 69)
            assertTrue(set.storageSize() <= 69)
            assertTrue(
                runtime.evalBoolean(
                    """
                    Array.from(first).join() === "1,150,152,255,0" &&
                      Array.from(early).join() === "1,150,152,255,0" &&
                      Array.from(later).join() === "152,42,255,255,0,99" &&
                      Array.from(late).join() === "152,152,255,255,0,0" &&
                      Array.from(untouched).join() === "1,150,42,255,99"
                    """.trimIndent()
                )
            )
            assertTrue(
                runtime.evalBoolean(
                    """
                    m.clear();
                    s.clear();
                    m.set(3, 4);
                    s.add(3);
                    first.next().done && later.next().done && early.next().done && late.next().done
                    """.trimIndent()
                )
            )
        } finally {
            runtime.engine.close()
        }
    }

    @Test
    fun `嵌套 forEach 中压缩和清空后各游标独立访问后续追加的条目`() = runTest {
        val runtime = TestRuntime()
        try {
            assertTrue(
                runtime.evalBoolean(
                    """
                    function visit(c) {
                      const append = k => c instanceof Map ? c.set(k, k) : c.add(k);
                      const outer = [];
                      const inner = [];
                      for (let i = 0; i < 200; i++) append(i);
                      const it = c.keys();
                      it.next();
                      c.forEach(v => {
                        outer.push(v);
                        if (v !== 0) return;
                        c.forEach(k => {
                          inner.push(k);
                          if (k === 0) {
                            for (let i = 1; i < 199; i++) c.delete(i);
                            c.delete(0);
                            append(0);
                          }
                          if (k === 199) {
                            c.clear();
                            append(9);
                            append(8);
                          }
                        });
                      });
                      return outer.join() === "0,9,8" && inner.join() === "0,199,9,8" &&
                        Array.from(it).join() === "9,8";
                    }
                    visit(new Map()) && visit(new Set())
                    """.trimIndent()
                )
            )
        } finally {
            runtime.engine.close()
        }
    }

    @Test
    fun `跳过大量空槽和压缩均检查预算且中止后存储和游标仍然可用`() = runTest {
        val engine = Engine(limits = EngineLimits(maxSteps = 32))
        try {
            val map = assertIs<JSMap>(engine.run("var m = new Map(); m"))
            val set = assertIs<JSSet>(engine.run("var s = new Set(); s"))
            engine.run("var mi = m.keys(), si = s.keys();")
            repeat(8192) {
                val key = JSNumber(it.toDouble())
                map.setEntry(key, key)
                set.addValue(key)
            }
            repeat(4096) {
                val key = JSNumber(it.toDouble())
                map.deleteEntry(key)
                set.deleteValue(key)
            }
            assertFailsWith<ExecutionLimitException> { engine.run("mi.next()") }
            assertFailsWith<ExecutionLimitException> { engine.run("si.next()") }
            assertFailsWith<ExecutionLimitException> { engine.run("m.delete(4096)") }
            assertFailsWith<ExecutionLimitException> { engine.run("s.delete(4096)") }
            assertEquals(4096, map.liveSize)
            assertEquals(4096, set.liveSize)
            assertTrue(map.deleteEntry(JSNumber(4096.0)))
            assertTrue(set.deleteValue(JSNumber(4096.0)))
            assertEquals(4097.0, assertIs<JSNumber>(engine.run("mi.next().value")).value)
            assertEquals(4097.0, assertIs<JSNumber>(engine.run("si.next().value")).value)
        } finally {
            engine.close()
        }
    }

    @Test
    fun `压缩后仍保持插入顺序`() {
        val map = JSMap(prototype = null)
        repeat(200) { map.setEntry(JSString("k$it"), JSNumber(it.toDouble())) }
        // 删除前 150 个并触发压缩，再补入新键
        repeat(150) { map.deleteEntry(JSString("k$it")) }
        map.setEntry(JSString("new"), JSNumber(-1.0))

        assertEquals(51, map.liveSize)
        val keys = map.liveEntries().map { (it.first as JSString).value }
        assertEquals((150 until 200).map { "k$it" } + "new", keys)
    }

    @Test
    fun `WeakMap 与 WeakSet 复用同一索引语义`() = runTest {
        val runtime = TestRuntime()
        assertEquals(
            true,
            runtime.evalBoolean(
                """
                    var wm = new WeakMap();
                    var k1 = {}, k2 = {};
                    wm.set(k1, 1); wm.set(k2, 2);
                    var ok = wm.get(k1) === 1 && wm.has(k2) && wm.size === undefined;
                    wm.delete(k1);
                    ok && wm.has(k1) === false && wm.get(k2) === 2
                """.trimIndent()
            )
        )
        assertEquals(
            true,
            runtime.evalBoolean(
                """
                    var ws = new WeakSet();
                    var a = {}, b = {};
                    ws.add(a); ws.add(b); ws.add(a);
                    var ok = ws.has(a) && ws.has(b);
                    ws.delete(a);
                    ok && ws.has(a) === false && ws.has(b)
                """.trimIndent()
            )
        )
    }

    @Test
    fun `集合关系方法在索引存储上保持结果正确`() = runTest {
        val runtime = TestRuntime()
        assertEquals(
            true,
            runtime.evalBoolean(
                """
                    var a = new Set([1, 2, 3]), b = new Set([3, 4]);
                    Array.from(a.union(b)).join(',') === '1,2,3,4' &&
                        Array.from(a.intersection(b)).join(',') === '3' &&
                        Array.from(a.difference(b)).join(',') === '1,2' &&
                        Array.from(a.symmetricDifference(b)).join(',') === '1,2,4' &&
                        a.isSupersetOf(b) === false &&
                        new Set([3]).isSubsetOf(a) === true &&
                        a.isDisjointFrom(new Set([9])) === true
                """.trimIndent()
            )
        )
    }

    @Test
    fun `迭代期间的增删仍然实时可见`() = runTest {
        val runtime = TestRuntime()
        assertEquals(
            "1,3",
            runtime.evalString(
                """
                    var s = new Set([1, 2]), seen = [];
                    s.forEach(function (v) {
                        seen.push(v);
                        if (v === 1) { s.delete(2); s.add(3); }
                    });
                    seen.join(',')
                """.trimIndent()
            )
        )
        assertTrue(
            runtime.evalBoolean(
                """
                    var m = new Map([[1, 1]]);
                    var it = m.keys(); it.next();
                    m.set(2, 2);
                    JSON.stringify(it.next()) === '{"value":2,"done":false}'
                """.trimIndent()
            )
        )
    }
}
