package com.muedsa.js.runtime

import com.muedsa.js.runtime.exception.JSException
import com.muedsa.js.runtime.exception.StackFrame
import com.muedsa.js.runtime.value.JSError
import com.muedsa.js.runtime.value.JSNativeFunction
import com.muedsa.js.runtime.value.JSObject
import com.muedsa.js.runtime.value.JSPromise
import com.muedsa.js.runtime.value.JSUndefined
import com.muedsa.js.runtime.value.JSValue
import com.muedsa.js.runtime.value.PropertyKey

/** Promise capability：构造得到的结果 Promise 及其 resolve/reject 函数。 */
class PromiseCapability(
    var promise: JSValue = JSUndefined,
    var resolve: JSValue = JSUndefined,
    var reject: JSValue = JSUndefined,
)

/** 指定拒绝函数的一次调用携带的诊断；其他回调即使传入相同的 reason 也不会误用。 */
internal class PendingPromiseRejection(val target: JSValue, val error: JSException)

/**
 * Promise 的解析/拒绝与 then 链调度。
 *
 * 放在 runtime 包中，供解释器（async/await）与 Promise 内建共用。
 */
object PromiseSupport {

    /**
     * NewPromiseCapability(C)：用构造器 C 创建能力记录。
     *
     * executor 把 resolve/reject 记录到 capability；第二次携带非 undefined
     * 参数调用会抛 TypeError（对应 GetCapabilitiesExecutor 函数）。
     */
    suspend fun newPromiseCapability(
        interpreter: Interpreter,
        constructor: JSValue,
    ): PromiseCapability {
        if (!interpreter.isConstructor(constructor)) {
            interpreter.typeError("Promise constructor is not a constructor")
        }
        val capability = PromiseCapability()
        val executor = JSNativeFunction(
            name = "",
            length = 2,
            prototype = interpreter.intrinsics.functionPrototype,
        ) { inner, _, args ->
            val resolve = args.getOrElse(0) { JSUndefined }
            val reject = args.getOrElse(1) { JSUndefined }
            if (capability.resolve !is JSUndefined) {
                inner.typeError("Promise capability executor has already been invoked with non-undefined arguments")
            }
            if (capability.reject !is JSUndefined) {
                inner.typeError("Promise capability executor has already been invoked with non-undefined arguments")
            }
            capability.resolve = resolve
            capability.reject = reject
            JSUndefined
        }
        capability.promise = interpreter.construct(constructor, listOf(executor))
        if (!interpreter.isCallable(capability.resolve)) {
            interpreter.typeError("Promise capability resolve is not a function")
        }
        if (!interpreter.isCallable(capability.reject)) {
            interpreter.typeError("Promise capability reject is not a function")
        }
        return capability
    }

    /**
     * Promise 解析过程（简化版，覆盖 Promise 与 thenable）。
     */
    suspend fun resolve(interpreter: Interpreter, promise: JSPromise, value: JSValue) {
        if (promise.state != JSPromise.State.PENDING) return

        if (value === promise) {
            reject(
                interpreter,
                promise,
                JSError(
                    "TypeError",
                    "Chaining cycle detected for promise",
                    interpreter.intrinsics.typeErrorPrototype,
                ),
            )
            return
        }

        // 规范：对象（含原生 Promise）一律通过 NewPromiseResolveThenableJob 采纳，
        // 保证 then 的访问/调用次序与可观察的构造器调用一致
        if (value is JSObject) {
            val thenValue = try {
                interpreter.getV(value, PropertyKey.Str("then"))
            } catch (error: JSException) {
                reject(interpreter, promise, error.value, error.stack)
                return
            }
            if (interpreter.isCallable(thenValue)) {
                resolveThenable(interpreter, promise, value, thenValue)
                return
            }
        }

        fulfill(interpreter, promise, value)
    }

    /**
     * 已完成 then 读取的 thenable 采纳（NewPromiseResolveThenableJob）。
     *
     * Await 判定 thenable 时已经读取过 then（该读取可能触发 getter），
     * 调用方把同一个值传进来，保证 then 只被读取一次、调用延后到微任务；
     * [thenValue] 必须是 value 上可调用的 then。
     */
    suspend fun resolveThenable(
        interpreter: Interpreter,
        promise: JSPromise,
        value: JSValue,
        thenValue: JSValue,
    ) {
        if (promise.state != JSPromise.State.PENDING) return
        val (resolveFunction, rejectFunction) = createResolvingFunctions(interpreter, promise)
        // 规范 NewPromiseResolveThenableJob：then 的调用在微任务中进行，
        // 保证 await thenable 与 Promise 链的交错顺序
        interpreter.context.eventLoop.enqueueMicrotask {
            // 反应回调可能在原解释器挂起时执行，独立调用帧避免相互覆盖。
            val jobInterpreter = interpreter.forkForCallback()
            try {
                jobInterpreter.callFunction(thenValue, value, listOf(resolveFunction, rejectFunction))
            } catch (error: JSException) {
                // 使用本次 job 的带守卫拒绝函数：then 已解析后的异常被忽略
                callReject(jobInterpreter, rejectFunction, error)
            }
        }
    }

    /**
     * PromiseResolve(%Promise%, value)。
     *
     * value 已经是 %Promise% 的 Promise 时原样返回；这一分支需要读取
     * value.constructor（与规范一致，可被 getter 观察），getter 抛错时
     * 原样向上抛出，对应 Await 的 abrupt 分支（拒绝而非兑现）。
     */
    suspend fun promiseResolve(interpreter: Interpreter, value: JSValue): JSPromise {
        if (value is JSPromise) {
            val constructor = interpreter.getV(value, PropertyKey.CONSTRUCTOR)
            if (constructor === interpreter.intrinsics.promiseConstructor) return value
        }
        val promise = JSPromise(interpreter.intrinsics.promisePrototype)
        resolve(interpreter, promise, value)
        return promise
    }

    /** 兑现 Promise。 */
    fun fulfill(interpreter: Interpreter, promise: JSPromise, value: JSValue) {
        if (promise.state != JSPromise.State.PENDING) return
        promise.state = JSPromise.State.FULFILLED
        promise.result = value
        promise.deferred.complete(value)
        flushReactions(interpreter, promise)
    }

    /** 拒绝 Promise。 */
    fun reject(
        interpreter: Interpreter,
        promise: JSPromise,
        reason: JSValue,
        stack: List<StackFrame>? = null,
    ) {
        if (promise.state != JSPromise.State.PENDING) return
        // async 退出函数后已退栈，必须先保存异常原有位置，再补齐原型。
        val error = JSException.fromSnapshot(reason, (reason as? JSObject)?.errorStack ?: stack ?: interpreter.captureStack())
        // 环境等内部路径构造的 JSError 可能没有内建原型，拒绝前补齐
        val normalized = interpreter.normalizeErrorValue(reason)
        promise.state = JSPromise.State.REJECTED
        promise.result = normalized
        promise.rejection = error
        promise.deferred.completeExceptionally(error)
        flushReactions(interpreter, promise)
        if (!promise.handled) {
            interpreter.context.eventLoop.trackUnhandledRejection(promise)
        }
    }

    /**
     * 注册 then 回调，返回新的 Promise。
     */
    fun then(
        interpreter: Interpreter,
        promise: JSPromise,
        onFulfilled: JSValue?,
        onRejected: JSValue?,
    ): JSPromise {
        val child = JSPromise(interpreter.intrinsics.promisePrototype)
        registerReaction(interpreter, promise, JSPromise.Reaction(onFulfilled, onRejected, child))
        return child
    }

    /**
     * PerformPromiseThen：把回调落到 capability 上（Promise.prototype.then）。
     */
    fun performThen(
        interpreter: Interpreter,
        promise: JSPromise,
        onFulfilled: JSValue?,
        onRejected: JSValue?,
        capability: PromiseCapability,
    ) {
        registerReaction(
            interpreter,
            promise,
            JSPromise.Reaction(onFulfilled, onRejected, child = null, capability = capability),
        )
    }

    /**
     * Await 内部订阅一个 Promise 时不创建可见 reaction，但仍必须标记为 handled；
     * 若该拒绝已经上报过，再补发一次 rejectionhandled。
     */
    fun markHandled(interpreter: Interpreter, promise: JSPromise) {
        val wasReported = promise.unhandledReported
        promise.handled = true
        if (wasReported) {
            interpreter.context.eventLoop.reportRejectionHandled(promise)
        }
    }

    private fun registerReaction(
        interpreter: Interpreter,
        promise: JSPromise,
        reaction: JSPromise.Reaction,
    ) {
        val wasReported = promise.unhandledReported
        promise.handled = true
        if (wasReported) {
            interpreter.context.eventLoop.reportRejectionHandled(promise)
        }
        if (promise.state == JSPromise.State.PENDING) {
            promise.reactions.add(reaction)
        } else {
            enqueueReaction(interpreter, promise, reaction)
        }
    }

    private fun flushReactions(interpreter: Interpreter, promise: JSPromise) {
        val reactions = promise.reactions.toList()
        promise.reactions.clear()
        for (reaction in reactions) {
            enqueueReaction(interpreter, promise, reaction)
        }
    }

    private fun enqueueReaction(
        interpreter: Interpreter,
        promise: JSPromise,
        reaction: JSPromise.Reaction,
    ) {
        interpreter.context.eventLoop.enqueueMicrotask {
            // 反应回调可能在原解释器挂起时执行，独立调用帧避免相互覆盖。
            val interpreter = interpreter.forkForCallback()
            val fulfilled = promise.state == JSPromise.State.FULFILLED
            val handler = if (fulfilled) reaction.onFulfilled else reaction.onRejected
            if (handler == null || handler is JSUndefined || !interpreter.isCallable(handler)) {
                settleReaction(interpreter, reaction, fulfilled, promise.result, promise.rejection)
            } else {
                try {
                    val error = promise.rejection
                    val value = if (!fulfilled && error != null) {
                        callReject(interpreter, handler, error)
                    } else {
                        interpreter.callFunction(handler, JSUndefined, listOf(promise.result))
                    }
                    settleReaction(interpreter, reaction, true, value)
                } catch (error: JSException) {
                    settleReaction(interpreter, reaction, false, error.value, error)
                }
            }
        }
    }

    /** 自定义构造器使用其提供的 capability，原生 then 可以直接落定子 Promise。 */
    private suspend fun settleReaction(
        interpreter: Interpreter,
        reaction: JSPromise.Reaction,
        fulfilled: Boolean,
        value: JSValue,
        error: JSException? = null,
    ) {
        val capability = reaction.capability
        if (capability != null) {
            if (!fulfilled && error != null) {
                callReject(interpreter, capability.reject, error)
                return
            }
            interpreter.callFunction(
                if (fulfilled) capability.resolve else capability.reject,
                JSUndefined,
                listOf(value),
            )
            return
        }
        val child = reaction.child ?: return
        // 原生子 Promise 的解析函数不会暴露给脚本。保留匿名调用帧，确保 then getter
        // 的调用深度和拒绝诊断与普通 resolve/reject 一致。thenable 仍由独立任务守卫首次落定。
        interpreter.withPromiseResolutionFrame {
            if (fulfilled) {
                resolve(interpreter, child, value)
            } else {
                reject(interpreter, child, value, error?.stack)
            }
        }
    }

    /**
     * 保留正常 callFunction 的深度、配额和守卫语义，仅为原生拒绝函数补充诊断。
     * 自定义 capability / 用户回调仍收到原来的单个 reason 参数。
     */
    internal suspend fun callReject(interpreter: Interpreter, target: JSValue, error: JSException): JSValue {
        val previous = interpreter.pendingPromiseRejection
        interpreter.pendingPromiseRejection = PendingPromiseRejection(target, error)
        return try {
            interpreter.callFunction(target, JSUndefined, listOf(error.value))
        } finally {
            interpreter.pendingPromiseRejection = previous
        }
    }

    /**
     * CreateResolvingFunctions：共享 [[AlreadyResolved]] 标记。
     *
     * 首次调用后再次调用 resolve/reject 必须被忽略（例如先 resolve(thenable)
     * 再 reject，后者不能抢先落定 Promise）。
     */
    fun createResolvingFunctions(
        interpreter: Interpreter,
        promise: JSPromise,
    ): Pair<JSNativeFunction, JSNativeFunction> {
        val alreadyResolved = booleanArrayOf(false)
        val resolveFunction = JSNativeFunction(
            name = "",
            length = 1,
            prototype = interpreter.intrinsics.functionPrototype,
        ) { inner, _, args ->
            if (!alreadyResolved[0]) {
                alreadyResolved[0] = true
                resolve(inner, promise, args.getOrElse(0) { JSUndefined })
            }
            JSUndefined
        }
        lateinit var rejectFunction: JSNativeFunction
        rejectFunction = JSNativeFunction(
            name = "",
            length = 1,
            prototype = interpreter.intrinsics.functionPrototype,
        ) { inner, _, args ->
            if (!alreadyResolved[0]) {
                alreadyResolved[0] = true
                val reason = args.getOrElse(0) { JSUndefined }
                val pending = inner.pendingPromiseRejection
                val stack = pending?.takeIf { it.target === rejectFunction && it.error.value === reason }?.error?.stack
                reject(inner, promise, reason, stack)
            }
            JSUndefined
        }
        return resolveFunction to rejectFunction
    }
}
