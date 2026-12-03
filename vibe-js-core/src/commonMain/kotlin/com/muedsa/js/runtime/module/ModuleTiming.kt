package com.muedsa.js.runtime.module

import com.muedsa.js.runtime.MonotonicClock

/**
 * 模块运行阶段。
 *
 * [ModuleTimingPhase.LOAD_GRAPH] 是入口加载总耗时，包含各模块的
 * [ModuleTimingPhase.LEX] 与 [ModuleTimingPhase.PARSE]；汇总时不要把 lex/parse
 * 再与 loadGraph 重复相加。
 */
@ExperimentalModuleApi
public enum class ModuleTimingPhase {
    LOAD_GRAPH,
    LEX,
    PARSE,
    LINK,
    EVALUATE,
    DRAIN_MICROTASKS,
}

/**
 * 单个模块阶段的一次计时结果。
 *
 * lex/parse 等按模块记录时携带 [moduleId]、[sourceName] 与 [sourceLength]；
 * 聚合阶段（LOAD_GRAPH、LINK、EVALUATE、DRAIN_MICROTASKS）通常只带阶段与耗时。
 */
@ExperimentalModuleApi
public data class ModulePhaseTiming(
    public val phase: ModuleTimingPhase,
    public val elapsedMs: Double,
    public val moduleId: String? = null,
    public val sourceName: String? = null,
    public val sourceLength: Int? = null,
)

/**
 * 一次 `Engine.runModule` 的可选阶段计时采集器。
 *
 * 由调用方为本次运行创建，运行结束后调用 [snapshot]；每个采集器只应服务一次
 * 串行运行，不跨线程共享。未传入采集器时，引擎不会读取单调时钟。
 */
@ExperimentalModuleApi
public class ModuleTimingCollector {

    private val entries = ArrayList<ModulePhaseTiming>()

    /** 当前已记录阶段的快照；按阶段完成顺序返回。 */
    public fun snapshot(): List<ModulePhaseTiming> = entries.toList()

    internal fun record(
        phase: ModuleTimingPhase,
        elapsedMs: Double,
        moduleId: String? = null,
        sourceName: String? = null,
        sourceLength: Int? = null,
    ) {
        entries.add(
            ModulePhaseTiming(
                phase = phase,
                elapsedMs = elapsedMs.coerceAtLeast(0.0),
                moduleId = moduleId,
                sourceName = sourceName,
                sourceLength = sourceLength,
            )
        )
    }
}

/**
 * 内部计时会话：只在调用方提供采集器时创建，并复用宿主注入的单调时钟。
 *
 * 每个 `start` 和 `record` 都独立读钟；调用方应在 `finally` 中调用 [record]，
 * 确保语法错误、执行超限和取消也能留下已完成阶段的记录。
 */
@OptIn(ExperimentalModuleApi::class)
internal class ModuleTimingSession(
    private val collector: ModuleTimingCollector,
    private val clock: MonotonicClock,
) {
    fun start(): Double = clock.nowMillis()

    fun record(
        phase: ModuleTimingPhase,
        start: Double?,
        moduleId: String? = null,
        sourceName: String? = null,
        sourceLength: Int? = null,
    ) {
        if (start == null) return
        collector.record(
            phase = phase,
            elapsedMs = clock.nowMillis() - start,
            moduleId = moduleId,
            sourceName = sourceName,
            sourceLength = sourceLength,
        )
    }
}
