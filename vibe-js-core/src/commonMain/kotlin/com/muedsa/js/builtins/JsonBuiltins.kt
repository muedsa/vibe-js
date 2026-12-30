package com.muedsa.js.builtins

import com.muedsa.js.runtime.BuiltinRegistry
import com.muedsa.js.runtime.Interpreter
import com.muedsa.js.runtime.value.JSBigInt
import com.muedsa.js.runtime.value.JSBoolean
import com.muedsa.js.runtime.value.JSBoxedPrimitive
import com.muedsa.js.runtime.value.JSNull
import com.muedsa.js.runtime.value.JSNumber
import com.muedsa.js.runtime.value.JSObject
import com.muedsa.js.runtime.value.JSString
import com.muedsa.js.runtime.value.JSSymbol
import com.muedsa.js.runtime.value.JSUndefined
import com.muedsa.js.runtime.value.JSValue
import com.muedsa.js.runtime.value.NumberFormatting
import com.muedsa.js.runtime.value.PropertyDescriptor
import com.muedsa.js.runtime.value.PropertyKey
import kotlin.math.min

/**
 * JSON 对象。
 *
 * - parse：使用严格 JSON 语法，支持 reviver 与 context.source；
 * - stringify：自行序列化，支持 replacer（函数/数组）与 space，并处理
 *   undefined/function、NaN/Infinity、循环引用、数字格式与 toJSON。
 */
object JsonBuiltins {

    fun install(registry: BuiltinRegistry) {
        val intrinsics = registry.intrinsics
        val json = intrinsics.jsonObject

        json.defineDataProperty(
            key = PropertyKey.Sym(intrinsics.symbolToStringTag),
            value = JSString("JSON"),
            writable = false,
            enumerable = false,
            configurable = true,
        )

        json.defineDataProperty(
            key = PropertyKey.Str("parse"),
            value = BuiltinHelpers.method(intrinsics, "parse", 2) { interpreter, _, args ->
                val text = interpreter.toStringValue(args.getOrElse(0) { JSUndefined })
                val reviver = args.getOrNull(1)?.takeIf { interpreter.isCallable(it) }
                val parser = JsonParser(
                    text,
                    intrinsics.objectPrototype,
                    intrinsics.arrayPrototype,
                    maxDepth = interpreter.context.limits.maxJsonDepth,
                    interpreter = interpreter,
                    captureSource = reviver != null,
                )
                val value = try {
                    // 使用严格 JSON 语法，而不是宽松的 JS 表达式解析器
                    parser.parse()
                } catch (error: JsonDepthLimitException) {
                    // 与 V8 一致：深度超限按 RangeError 暴露，而不是文本语法错误。
                    interpreter.rangeError(error.message ?: "Maximum JSON nesting depth exceeded")
                } catch (error: JsonParseException) {
                    interpreter.syntaxError(error.message ?: "Invalid JSON")
                }

                if (reviver != null) {
                    val holder = JSObject(prototype = intrinsics.objectPrototype)
                    holder.defineDataProperty(
                        PropertyKey.Str(""),
                        value,
                        writable = true,
                        enumerable = true,
                        configurable = true,
                    )
                    internalize(interpreter, holder, "", reviver, parser, holder)
                } else {
                    value
                }
            },
        )

        json.defineDataProperty(
            key = PropertyKey.Str("rawJSON"),
            value = BuiltinHelpers.method(intrinsics, "rawJSON", 1) { interpreter, _, args ->
                val textValue = interpreter.toStringValue(args.getOrElse(0) { JSUndefined })
                if (textValue.isEmpty() ||
                    textValue.first() in setOf('\t', '\n', '\r', ' ') ||
                    textValue.last() in setOf('\t', '\n', '\r', ' ')
                ) {
                    interpreter.syntaxError("Invalid raw JSON text")
                }
                val parsed = try {
                    JsonParser(
                        textValue,
                        intrinsics.objectPrototype,
                        intrinsics.arrayPrototype,
                        maxDepth = interpreter.context.limits.maxJsonDepth,
                        interpreter = interpreter,
                    ).parse()
                } catch (error: JsonDepthLimitException) {
                    interpreter.rangeError(error.message ?: "Maximum JSON nesting depth exceeded")
                } catch (error: JsonParseException) {
                    interpreter.syntaxError(error.message ?: "Invalid raw JSON text")
                }
                if (parsed is JSObject) {
                    interpreter.syntaxError("Raw JSON must be a primitive value")
                }
                val raw = JSObject(prototype = null)
                    .attachAllocationBudget(interpreter.context.objectAllocations)
                raw.isRawJson = true
                raw.defineDataProperty(
                    key = PropertyKey.Str("rawJSON"),
                    value = JSString(textValue),
                    writable = false,
                    enumerable = true,
                    configurable = false,
                )
                raw.preventExtensions()
                raw
            },
        )

        json.defineDataProperty(
            key = PropertyKey.Str("isRawJSON"),
            value = BuiltinHelpers.method(intrinsics, "isRawJSON", 1) { _, _, args ->
                val value = args.getOrElse(0) { JSUndefined }
                JSBoolean.getJsBoolean(value is JSObject && value.isRawJson)
            },
        )

        json.defineDataProperty(
            key = PropertyKey.Str("stringify"),
            value = BuiltinHelpers.method(intrinsics, "stringify", 3) { interpreter, _, args ->
                val value = args.getOrNull(0) ?: JSUndefined
                val replacer = args.getOrNull(1)
                val spaceValue = args.getOrNull(2)

                val propertyList = buildPropertyList(interpreter, replacer)
                val gap = buildGap(interpreter, spaceValue)

                val holder = JSObject(prototype = intrinsics.objectPrototype)
                holder.defineDataProperty(
                    PropertyKey.Str(""),
                    value,
                    writable = true,
                    enumerable = true,
                    configurable = true,
                )
                val root = resolvePropertyValue(interpreter, holder, "", replacer)
                val text = when {
                    root is JSString -> buildString(root.value.length + 2) { appendQuoted(interpreter, root.value) }
                    root is JSObject && !root.isRawJson -> serializeContainer(interpreter, root, replacer, propertyList, gap)
                    else -> literalText(interpreter, root)
                }
                if (text == null) JSUndefined else JSString(text)
            },
        )
    }

    /** reviver 递归处理（ES5 JSON.parse 的 InternalizeJSONProperty）。 */
    private suspend fun internalize(
        interpreter: Interpreter,
        holder: JSObject,
        key: String,
        reviver: JSValue,
        parser: JsonParser,
        rootHolder: JSObject,
    ): JSValue {
        val value = interpreter.getV(holder, PropertyKey.Str(key))

        if (value is JSObject) {
            // 规范：IsArray 会穿透 Proxy（撤销的 Proxy 抛 TypeError）
            if (interpreter.isArray(value)) {
                val length = interpreter.lengthOfArrayLike(value)
                for (index in 0 until length) {
                    interpreter.checkExecution()
                    val elementKey = index.toString()
                    val elementKeyRef = PropertyKey.Str(elementKey)
                    val newElement = internalize(
                        interpreter, value, elementKey, reviver, parser, rootHolder,
                    )
                    if (newElement is JSUndefined) {
                        // 规范此处直接调用 [[Delete]]，删除失败不抛异常
                        interpreter.internalDeleteProperty(value, elementKeyRef)
                    } else {
                        createDataPropertyOrIgnore(interpreter, value, elementKeyRef, newElement)
                    }
                }
            } else {
                // 规范：先取 EnumerableOwnPropertyNames 快照，再逐个 Internalize；
                // reviver 删除属性后仍按快照继续（Get 可能读到原型链值）
                val keys = interpreter.internalOwnPropertyKeys(value)
                    .filterIsInstance<PropertyKey.Str>()
                    .filter { interpreter.internalGetOwnProperty(value, it)?.enumerable == true }
                for (propertyKey in keys) {
                    interpreter.checkExecution()
                    val newValue = internalize(
                        interpreter, value, propertyKey.value, reviver, parser, rootHolder,
                    )
                    if (newValue is JSUndefined) {
                        interpreter.internalDeleteProperty(value, propertyKey)
                    } else {
                        createDataPropertyOrIgnore(interpreter, value, propertyKey, newValue)
                    }
                }
            }
        }

        val context = JSObject(prototype = interpreter.intrinsics.objectPrototype)
        val literal = if (holder === rootHolder && key.isEmpty()) {
            parser.rootLiteral
        } else {
            parser.sourceOf(holder, key)
        }
        // 属性在 reviver 期间被改写后不再提供原始 source
        val source = literal?.takeIf { interpreter.strictEquals(value, it.value) }?.text
        if (source != null) {
            context.defineDataProperty(
                PropertyKey.Str("source"),
                JSString(source),
                writable = true,
                enumerable = true,
                configurable = true,
            )
        }
        return interpreter.callFunction(
            reviver,
            holder,
            listOf(JSString(key), value, context),
        )
    }

    /**
     * InternalizeJSONProperty 的 CreateDataProperty：
     * 完整数据描述符，定义失败（既有不可配置属性或对象不可扩展）时由调用方忽略。
     * 必须走 [[DefineOwnProperty]] 而不是直接改存储，Proxy 的 defineProperty trap 才可观察。
     */
    private suspend fun createDataPropertyOrIgnore(
        interpreter: Interpreter,
        objectValue: JSObject,
        key: PropertyKey,
        value: JSValue,
    ) {
        interpreter.internalDefineOwnProperty(
            objectValue,
            key,
            PropertyDescriptor.data(value, writable = true, enumerable = true, configurable = true),
        )
    }

    /** replacer 为数组时构造属性白名单（Proxy 数组同样按 IsArray 处理）。 */
    private suspend fun buildPropertyList(
        interpreter: Interpreter,
        replacer: JSValue?,
    ): List<String>? {
        if (replacer !is JSObject || !interpreter.isArray(replacer)) return null
        val keys = mutableListOf<String>()
        val length = interpreter.lengthOfArrayLike(replacer)
        for (index in 0 until length) {
            // 规范：通过 [[Get]] 读取（代理 replacer 可以观察到索引访问）
            val element = interpreter.getV(replacer, PropertyKey.Str(index.toString()))
            val text = when (element) {
                is JSString -> element.value
                is JSNumber -> NumberFormatting.toString(element.value)
                // 包装对象按内部槽通过 ToString 转成属性名
                is JSBoxedPrimitive -> when (element.primitive) {
                    is JSString, is JSNumber -> interpreter.toStringValue(element)
                    else -> continue
                }

                else -> continue
            }
            if (text !in keys) keys.add(text)
        }
        return keys
    }

    /** 构造缩进字符串。 */
    private suspend fun buildGap(interpreter: Interpreter, spaceValue: JSValue?): String {
        return when (spaceValue) {
            null, is JSUndefined -> ""
            is JSNumber -> {
                val count = min(10, spaceValue.value.toInt().coerceAtLeast(0))
                " ".repeat(count)
            }

            is JSString -> spaceValue.value.take(10)
            // 包装对象按内部槽转换：Number → ToNumber 后截断，String → ToString
            is JSBoxedPrimitive -> when (spaceValue.primitive) {
                is JSNumber -> {
                    val number = interpreter.toNumber(spaceValue)
                    val count = if (number.isFinite()) {
                        min(10, kotlin.math.truncate(number).toInt().coerceAtLeast(0))
                    } else {
                        0
                    }
                    " ".repeat(count)
                }

                is JSString -> interpreter.toStringValue(spaceValue).take(10)
                else -> ""
            }

            else -> ""
        }
    }

    /** 先执行 Get、toJSON 和 replacer，再展开包装对象。null 表示根值或对象属性应省略。 */
    private suspend fun resolvePropertyValue(
        interpreter: Interpreter,
        holder: JSObject,
        key: String,
        replacer: JSValue?,
    ): JSValue? {
        var value = interpreter.getV(holder, PropertyKey.Str(key))

        // 规范 SerializeJSONProperty 步骤 2：Object 或 BigInt 都要读取 toJSON；
        // BigInt 通过 GetV 从其原型读取，调用时 this 仍是 BigInt 原始值
        if (value is JSObject || value is JSBigInt) {
            val toJson = interpreter.getV(value, PropertyKey.Str("toJSON"))
            if (interpreter.isCallable(toJson)) {
                value = interpreter.callFunction(toJson, value, listOf(JSString(key)))
            }
        }

        // replacer 函数
        if (replacer != null && interpreter.isCallable(replacer)) {
            value = interpreter.callFunction(
                replacer,
                holder,
                listOf(JSString(key), value),
            )
        }
        if (value is JSBoxedPrimitive) {
            value = when (val primitive = value.primitive) {
                is JSNumber -> JSNumber(interpreter.toNumber(value))
                is JSString -> JSString(interpreter.toStringValue(value))
                is JSBoolean, is JSBigInt -> primitive
                else -> value
            }
        }
        if (value is JSBigInt) interpreter.typeError("Do not know how to serialize a BigInt")
        if (value is JSUndefined || value is JSSymbol || interpreter.isCallable(value)) return null
        return value
    }

    /** 仅处理无需加引号的字面量。rawJSON 的文本已经过语法校验。 */
    private suspend fun literalText(interpreter: Interpreter, value: JSValue?): String? = when (value) {
        null -> null
        is JSNull -> "null"
        is JSBoolean -> value.value.toString()
        is JSNumber -> if (value.value.isFinite()) NumberFormatting.toString(value.value) else "null"
        is JSObject -> (interpreter.getV(value, PropertyKey.Str("rawJSON")) as? JSString)?.value ?: "null"
        else -> error("Unexpected JSON literal")
    }

    /** 数组只快照长度，对象只快照属性名，值仍在遍历时按顺序读取。 */
    private class JsonFrame(
        val value: JSObject,
        val keys: List<String>?,
        val length: Long,
    ) {
        val isArray: Boolean get() = keys == null
        private var index = 0L
        var hasOutput = false

        fun nextKey(): String? {
            if (index >= length) return null
            val current = index++
            return if (keys == null) current.toString() else keys[current.toInt()]
        }
    }

    private suspend fun newFrame(
        interpreter: Interpreter,
        value: JSObject,
        propertyList: List<String>?,
        depth: Int,
        seen: MutableSet<JSObject>,
    ): JsonFrame {
        if (!seen.add(value)) interpreter.typeError("Converting circular structure to JSON")
        checkJsonStringifyDepth(interpreter, depth)
        if (interpreter.isArray(value)) {
            return JsonFrame(value, null, interpreter.lengthOfArrayLike(value))
        }
        val keys = propertyList ?: interpreter.internalOwnPropertyKeys(value)
            .filterIsInstance<PropertyKey.Str>()
            .filter { interpreter.internalGetOwnProperty(value, it)?.enumerable == true }
            .map { it.value }
        return JsonFrame(value, keys, keys.size.toLong())
    }

    /**
     * 显式栈避免占用宿主调用栈。每次 stringify 独立持有一个输出缓冲区，
     * 子容器直接写入最终位置，退栈时只补结束符，回调重入不会共享半成品。
     */
    private suspend fun serializeContainer(
        interpreter: Interpreter,
        root: JSObject,
        replacer: JSValue?,
        propertyList: List<String>?,
        gap: String,
    ): String {
        val seen = mutableSetOf<JSObject>()
        val stack = ArrayDeque<JsonFrame>()
        val output = StringBuilder()
        val indent = if (gap.isEmpty()) null else StringBuilder(gap)
        val first = newFrame(interpreter, root, propertyList, 1, seen)
        stack.addLast(first)
        output.append(if (first.isArray) '[' else '{')
        while (stack.isNotEmpty()) {
            val frame = stack.last()
            val key = frame.nextKey()
            if (key == null) {
                if (indent != null) {
                    indent.setLength(indent.length - gap.length)
                    if (frame.hasOutput) output.append('\n').append(indent)
                }
                output.append(if (frame.isArray) ']' else '}')
                seen.remove(frame.value)
                stack.removeLast()
                continue
            }

            interpreter.checkExecutionInline()
            val child = resolvePropertyValue(interpreter, frame.value, key, replacer)
            // 对象省略不可序列化的属性，数组需保留位置。确认输出后才能写分隔符。
            if (child == null && !frame.isArray) continue
            if (frame.hasOutput) output.append(',')
            frame.hasOutput = true
            if (indent != null) output.append('\n').append(indent)
            if (!frame.isArray) {
                output.appendQuoted(interpreter, key)
                output.append(if (indent == null) ":" else ": ")
            }
            when {
                child is JSString -> output.appendQuoted(interpreter, child.value)
                child is JSObject && !child.isRawJson -> {
                    val next = newFrame(interpreter, child, propertyList, stack.size + 1, seen)
                    stack.addLast(next)
                    output.append(if (next.isArray) '[' else '{')
                    indent?.append(gap)
                }
                else -> output.append(literalText(interpreter, child) ?: "null")
            }
        }
        return output.toString()
    }

    /** JSON.stringify 与 JSON.parse 共用 maxJsonDepth，越界时按现有错误模型抛 RangeError。 */
    private fun checkJsonStringifyDepth(interpreter: Interpreter, depth: Int) {
        val maxDepth = interpreter.context.limits.maxJsonDepth ?: return
        if (depth > maxDepth) {
            interpreter.rangeError(
                "Maximum JSON nesting depth exceeded (maxJsonDepth=$maxDepth, actual=$depth)",
            )
        }
    }

    /** JSON 字符串转义（孤立代理项按 well-formed JSON.stringify 转义）。 */
    private suspend fun StringBuilder.appendQuoted(interpreter: Interpreter, text: String) {
        append('"')
        var index = 0
        while (index < text.length) {
            // 超长字符串按字符规模消费检查点，避免单次 stringify 长时间占用。
            if (index % 4096 == 0) interpreter.checkExecutionInline()
            val c = text[index]
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> {
                    if (c.code < 0x20) {
                        append("\\u")
                        append(c.code.toString(16).padStart(4, '0'))
                    } else if (c.isHighSurrogate() && index + 1 < text.length &&
                        text[index + 1].isLowSurrogate()
                    ) {
                        append(c).append(text[index + 1])
                        index++
                    } else if (c.isSurrogate()) {
                        append("\\u")
                        append(c.code.toString(16).padStart(4, '0'))
                    } else {
                        append(c)
                    }
                }
            }
            index++
        }
        append('"')
    }
}
