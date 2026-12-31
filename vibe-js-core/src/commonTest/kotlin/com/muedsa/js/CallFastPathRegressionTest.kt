package com.muedsa.js

import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSNumber
import com.muedsa.js.runtime.value.JSString
import com.muedsa.js.runtime.value.JSValue
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals

class CallFastPathRegressionTest {

    private suspend fun script(@Language("JavaScript") source: String): JSValue {
        val engine = Engine()
        return try {
            engine.run(source)
        } finally {
            engine.close()
        }
    }

    private fun text(value: JSValue): String = when (value) {
        is JSString -> value.value
        else -> value.toPrimitiveString()
    }

    @Test
    fun `with 中的标识符调用保留 with 对象作为 this`() = runTest {
        val result = script(
            """
            var scope = {
              value: "scoped",
              read: function () {
                return this.value;
              }
            };
            var output;
            with (scope) {
              output = read();
            }
            output;
            """.trimIndent(),
        )
        assertEquals("scoped", text(result))
    }

    @Test
    fun `方法调用通过访问器取得函数时保留接收者`() = runTest {
        val result = script(
            """
            var object = {
              value: "ok"
            };
            Object.defineProperty(object, "method", {
              get: function () {
                return function () {
                  return this.value;
                };
              }
            });
            object.method();
            """.trimIndent(),
        )
        assertEquals("ok", text(result))
    }

    @Test
    fun `方法函数替换后读取缓存失效`() = runTest {
        val result = script(
            """
            var object = {
              method: function () {
                return 1;
              }
            };
            var first = object.method();
            object.method = function () {
              return 2;
            };
            first + ":" + object.method();
            """.trimIndent(),
        )
        assertEquals("1:2", text(result))
    }

    @Test
    fun `展开参数仍按迭代顺序展开`() = runTest {
        val result = script(
            """
            function sum(left, middle, right) {
              return left + middle + right;
            }
            sum(...[1, 2, 3]);
            """.trimIndent(),
        )
        assertEquals(6.0, (result as JSNumber).value)
    }

    @Test
    fun `多个展开项逐个消费后才求值下一项且只取一次 next 方法`() = runTest {
        val result = script(
            """
            const log = [];
            function mark(value) {
              log.push(value);
              return value;
            }
            function source(name) {
              return {
                get [Symbol.iterator]() {
                  mark("get" + name);
                  return function () {
                    let index = 0;
                    return {
                      get next() {
                        mark("next" + name);
                        return function () {
                          const current = index++;
                          return {
                            get done() {
                              mark(name + current);
                              return current === 2;
                            },
                            get value() {
                              return mark(current);
                            }
                          };
                        };
                      },
                      return() {
                        mark("return");
                        return {};
                      }
                    };
                  };
                }
              };
            }
            const receiver = {
              tag: "ok",
              collect(...items) {
                return this.tag + ":" + items.join("");
              }
            };
            const value = receiver.collect(mark("a"), ...source("x"), mark("b"), ...source("y"), mark("c"));
            value + "|" + log.join(",");
            """.trimIndent(),
        )
        assertEquals("ok:a01b01c|a,getx,nextx,x0,0,x1,1,x2,b,gety,nexty,y0,0,y1,1,y2,c", text(result))
    }

    @Test
    fun `数组展开逐次读取变化的长度并区分省略项和迭代所得的 undefined`() = runTest {
        val result = script(
            """
            const values = [1, , 3];
            Object.defineProperty(values, "0", {
              get() {
                values.push(4);
                return 1;
              }
            });
            const a = [, ...values, ...[], , ..."😀x"];
            [a.length, 0 in a, 2 in a, 5 in a, a[2] === undefined, a.join(":")].join("|");
            """.trimIndent(),
        )
        assertEquals("8|false|true|false|true|:1::3:4::😀:x", text(result))
    }

    @Test
    fun `数组自定义迭代器在单独展开和混合展开时都能重入且不共享结果`() = runTest {
        val result = script(
            """
            const input = [99];
            function collect(...items) {
              return items.join("");
            }
            input[Symbol.iterator] = function* () {
              yield "a";
              yield collect(...[1, 2]);
              yield [...[3, 4]].join("");
            };
            const first = collect(...input);
            const second = [0, ...input, 5, ...input];
            first + "|" + second.join(",");
            """.trimIndent(),
        )
        assertEquals("a1234|0,a,12,34,5,a,12,34", text(result))
    }

    @Test
    fun `展开中途取值失败保留原异常且不执行后续表达式和调用`() = runTest {
        val result = script(
            """
            const failure = {};
            let calls = 0;
            function count() {
              calls++;
            }
            const input = {
              [Symbol.iterator]() {
                let first = true;
                return {
                  next() {
                    if (first) {
                      first = false;
                      return { value: 1 };
                    }
                    return {
                      get value() {
                        throw failure;
                      }
                    };
                  },
                  return() {
                    throw new Error("close");
                  }
                };
              }
            };
            let caught = 0;
            try {
              count(0, ...input, count());
            } catch (e) {
              if (e === failure) caught++;
            }
            try {
              [0, ...input, count()];
            } catch (e) {
              if (e === failure) caught++;
            }
            [caught, calls, [...[2], 3].join("")].join("|");
            """.trimIndent(),
        )
        assertEquals("2|0|23", text(result))
    }

    @Test
    fun `普通函数调用仍按非严格 this 规则执行`() = runTest {
        val result = script(
            """
            function isGlobalThis() {
              return this === globalThis;
            }
            isGlobalThis();
            """.trimIndent(),
        )
        assertEquals(true, (result as com.muedsa.js.runtime.value.JSBoolean).value)
    }
}
