package com.muedsa.js

import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSNumber
import com.muedsa.js.runtime.value.JSPromise
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class PromiseTailCallTest {
    @Test
    fun `独立微任务首次进入严格尾递归时保留接收者和实参并隔离拒绝`() = runTest {
        @Language("JavaScript")
        val source = """
            "use strict";
            function walk(n, value) {
              if (n === 0) {
                if (this.fail) {
                  throw value;
                }
                return value;
              }
              return this.walk(n - 1, value + this.step);
            }
            var left = { step: 1, walk: walk };
            var right = { step: 2, walk: walk, fail: true };
            var first = Promise.resolve(1).then(function (x) {
              return left.walk(1500, x);
            });
            var second = Promise.resolve(2).then(function (x) {
              return right.walk(1500, x);
            }).catch(function (error) {
              return left.walk(2, error);
            });
            Promise.all([first, second]).then(function (values) {
              return values[0] * 10000 + values[1];
            });
        """.trimIndent()
        val engine = Engine()
        try {
            val promise = assertIs<JSPromise>(engine.run(source))
            assertEquals(JSPromise.State.FULFILLED, promise.state)
            assertEquals(15013004.0, assertIs<JSNumber>(promise.result).value)
        } finally {
            engine.close()
        }
    }
}
