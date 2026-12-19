package com.muedsa.js

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 阶段 C：Promise 与 async/await。
 */
class PhaseCPromiseTest {

    @Test
    fun `Promise resolve 与 then`() = runTest {
        val runtime = TestRuntime()
        runtime.eval("var r = 0; Promise.resolve(1).then(function (v) { r = v; });")
        assertEquals(1.0, runtime.evalNumber("r"))
    }

    @Test
    fun `Promise resolve 对同构造器的子类实例只读一次 constructor 且不再构造`() = runTest {
        val runtime = TestRuntime()
        assertEquals(
            "true,1,1",
            runtime.evalString(
                """
                var calls = 0;
                var reads = 0;
                class Sub extends Promise {
                  constructor(executor) {
                    super(executor);
                    calls++;
                  }
                }
                var p = Sub.resolve(1);
                Object.defineProperty(p, "constructor", {
                  get() {
                    reads++;
                    return Sub;
                  }
                });
                [Sub.resolve(p) === p, calls, reads].join(",");
                """.trimIndent()
            )
        )
    }

    @Test
    fun `Promise resolve 先拒绝原始接收者再检查 Promise 身份且仅需要包装时验证构造器`() = runTest {
        val runtime = TestRuntime()
        assertEquals(
            "true,0,true,1",
            runtime.evalString(
                """
                var receiver = {};
                var reads = 0;
                var p = Promise.resolve();
                Object.defineProperty(p, "constructor", {
                  get() {
                    reads++;
                    return receiver;
                  }
                });
                var failed = false;
                try {
                  Promise.resolve.call(null, p);
                } catch (e) {
                  failed = e instanceof TypeError;
                }
                [failed, reads, Promise.resolve.call(receiver, p) === p, reads].join(",");
                """.trimIndent()
            )
        )
    }

    @Test
    fun `Promise resolve 在 Proxy 构造之前读取 constructor 且 getter 抛错时立即退出`() = runTest {
        val runtime = TestRuntime()
        assertEquals(
            "get,throw,get,construct,promise,construct,42",
            runtime.evalString(
                """
                var log = [];
                var p = Promise.resolve(1);
                var fail = true;
                Object.defineProperty(p, "constructor", {
                  get() {
                    log.push("get");
                    if (fail) {
                      throw "throw";
                    }
                    return Promise;
                  }
                });
                var C = new Proxy(Promise, {
                  construct(target, args) {
                    log.push("construct");
                    args[0](function (x) {
                      log.push(x === p ? "promise" : x);
                    }, function () {});
                    return {};
                  }
                });
                try {
                  Promise.resolve.call(C, p);
                } catch (error) {
                  log.push(error);
                }
                fail = false;
                Promise.resolve.call(C, p);
                Promise.resolve.call(C, 42);
                log.join(",");
                """.trimIndent()
            )
        )
    }

    @Test
    fun `Promise resolve 保留原始值身份且 thenable 只读取一次并异步采纳`() = runTest {
        val runtime = TestRuntime()
        runtime.eval(
            """
            var log = [];
            var token = Symbol();
            var p = Promise.resolve(token);
            log.push(p !== Promise.resolve(token));
            p.then(function (value) {
              log.push(value === token);
            });
            Promise.resolve({
              get then() {
                log.push("get");
                return function (resolve, reject) {
                  log.push("call");
                  resolve(42);
                  reject(0);
                };
              }
            }).then(function (value) {
              log.push(value);
            });
            log.push("sync");
            """.trimIndent()
        )
        assertEquals("true,get,sync,true,call,42", runtime.evalString("log.join(',')"))
    }

    @Test
    fun `Promise then 逐次读取构造器和 species 并为挂起的父 Promise 分别创建子对象`() = runTest {
        val runtime = TestRuntime()
        runtime.eval(
            """
            var log = [];
            var finish;
            var p = new Promise(resolve => {
              finish = resolve;
            });
            var count = 0;
            var ctor = {
              get [Symbol.species]() {
                log.push("species");
                if (++count === 1) {
                  throw "stop";
                }
                return count === 2 ? Promise : null;
              }
            };
            Object.defineProperty(p, "constructor", {
              get() {
                log.push("ctor");
                return ctor;
              }
            });
            try {
              p.then(() => log.push("unexpected"));
            } catch (error) {
              log.push(error);
            }
            var a = p.then(x => log.push(x));
            var b = p.then(x => log.push(x + 1));
            log.push(a !== b && a !== p && b !== p);
            log.push(a.constructor === Promise && b.constructor === Promise);
            finish(41);
            log.push("sync");
            """.trimIndent()
        )
        assertEquals(
            "ctor,species,stop,ctor,species,ctor,species,true,true,sync,41,42",
            runtime.evalString("log.join(',')")
        )
    }

    @Test
    fun `Promise then 保留子类构造以及 Proxy species 自定义的结果对象与落定函数`() = runTest {
        val runtime = TestRuntime()
        runtime.eval(
            """
            var log = [];
            class Sub extends Promise {
              constructor(executor) {
                super(executor);
                log.push("sub");
              }
            }
            var p = Sub.resolve(7);
            log.push(p.then() instanceof Sub);
            var result = {};
            var C = new Proxy(Promise, {
              construct(target, args) {
                log.push("construct");
                args[0](x => log.push("ok" + x), x => log.push("err" + x));
                return result;
              }
            });
            p.constructor = { [Symbol.species]: C };
            log.push(p.then(x => x + 1) === result);
            log.push(p.then(x => {
              throw x;
            }) === result);
            log.push("sync");
            """.trimIndent()
        )
        assertEquals("sub,sub,true,construct,true,construct,true,sync,ok8,err7", runtime.evalString("log.join(',')"))
    }

    @Test
    fun `Promise then 回调返回 thenable 时只读一次 then 并在后续微任务中采纳首次结果`() = runTest {
        val runtime = TestRuntime()
        runtime.eval(
            """
            var log = [];
            var p = Promise.resolve(1);
            p.then(() => ({
              get then() {
                log.push("get");
                return function (resolve, reject) {
                  log.push("call");
                  resolve(42);
                  reject(0);
                  throw "late";
                };
              }
            })).then(x => log.push(x), e => log.push(e));
            p.then(() => log.push("sibling"));
            log.push("sync");
            """.trimIndent()
        )
        assertEquals("sync,get,sibling,call,42", runtime.evalString("log.join(',')"))
    }

    @Test
    fun `Promise then 拒绝自引用并透明转发 then getter 抛出的原始值`() = runTest {
        val runtime = TestRuntime()
        runtime.eval(
            """
            var log = [];
            var p = Promise.resolve();
            var cycle = p.then(() => cycle);
            cycle.catch(e => log.push(e instanceof TypeError));
            var reason = Symbol();
            p.then(() => ({
              get then() {
                throw reason;
              }
            })).then().catch(e => log.push(e === reason));
            """.trimIndent()
        )
        assertEquals("true,true", runtime.evalString("log.join(',')"))
    }

    @Test
    fun `Promise 构造器与链式调用`() = runTest {
        val runtime = TestRuntime()
        runtime.eval(
            """
            var r = 0;
            new Promise(function (resolve) { resolve(3); })
                .then(function (v) { return v + 1; })
                .then(function (v) { r = v; });
            """.trimIndent()
        )
        assertEquals(4.0, runtime.evalNumber("r"))
    }

    @Test
    fun `Promise 拒绝与 catch`() = runTest {
        val runtime = TestRuntime()
        runtime.eval(
            """
            var r = '';
            Promise.reject(new Error('bad')).catch(function (e) { r = e.message; });
            """.trimIndent()
        )
        assertEquals("bad", runtime.evalString("r"))
    }

    @Test
    fun `Promise 构造器抛出异常`() = runTest {
        val runtime = TestRuntime()
        runtime.eval(
            """
            var r = '';
            new Promise(function () { throw new Error('boom'); })
                .catch(function (e) { r = e.message; });
            """.trimIndent()
        )
        assertEquals("boom", runtime.evalString("r"))
    }

    @Test
    fun `Promise all 与 race`() = runTest {
        val runtime = TestRuntime()
        runtime.eval(
            """
            var r = '';
            Promise.all([Promise.resolve(1), 2]).then(function (v) { r = v.join(','); });
            """.trimIndent()
        )
        assertEquals("1,2", runtime.evalString("r"))

        runtime.eval(
            """
            var race = '';
            Promise.race([Promise.resolve('a'), Promise.resolve('b')])
                .then(function (v) { race = v; });
            """.trimIndent()
        )
        assertEquals("a", runtime.evalString("race"))
    }

    @Test
    fun `Promise finally 保留结果`() = runTest {
        val runtime = TestRuntime()
        runtime.eval(
            """
            var r = '';
            var called = false;
            Promise.resolve('x').finally(function () { called = true; })
                .then(function (v) { r = v + ':' + called; });
            """.trimIndent()
        )
        assertEquals("x:true", runtime.evalString("r"))
    }

    @Test
    fun `async 函数返回 Promise`() = runTest {
        val runtime = TestRuntime()
        runtime.eval(
            """
            var r = 0;
            async function f() { return 1; }
            f().then(function (v) { r = v; });
            """.trimIndent()
        )
        assertEquals(1.0, runtime.evalNumber("r"))
        assertEquals(
            true,
            runtime.evalBoolean("async function g() { return 1; } g() instanceof Promise")
        )
    }

    @Test
    fun `await 立即值与 Promise`() = runTest {
        val runtime = TestRuntime()
        runtime.eval(
            """
            var r = 0;
            async function f() { return await 1; }
            f().then(function (v) { r = v; });
            """.trimIndent()
        )
        assertEquals(1.0, runtime.evalNumber("r"))

        runtime.eval(
            """
            var r2 = 0;
            async function g() { return await Promise.resolve(5); }
            g().then(function (v) { r2 = v; });
            """.trimIndent()
        )
        assertEquals(5.0, runtime.evalNumber("r2"))
    }

    @Test
    fun `async 函数抛出异常转为拒绝`() = runTest {
        val runtime = TestRuntime()
        runtime.eval(
            """
            var r = '';
            async function f() { throw new Error('async-bad'); }
            f().catch(function (e) { r = e.message; });
            """.trimIndent()
        )
        assertEquals("async-bad", runtime.evalString("r"))
    }

    @Test
    fun `async 箭头函数`() = runTest {
        val runtime = TestRuntime()
        runtime.eval(
            """
            var r = 0;
            var f = async x => x + 1;
            f(1).then(function (v) { r = v; });
            """.trimIndent()
        )
        assertEquals(2.0, runtime.evalNumber("r"))
    }

    @Test
    fun `Promise 的 toStringTag`() = runTest {
        val runtime = TestRuntime()
        assertEquals(
            "[object Promise]",
            runtime.evalString("Object.prototype.toString.call(Promise.resolve(1))")
        )
        assertTrue(runtime.evalBoolean("Promise.resolve(true) instanceof Promise"))
    }
}
