package com.abyss.tools.shizukukit.core

/** 授权门的事件（全部来自探测或用户操作，库内部不凭空生成）。 */
enum class GateEvent(val id: String) {
    DETECT_NOT_INSTALLED("detect.not_installed"),
    DETECT_RUNNING("detect.running"),
    DETECT_STOPPED("detect.stopped"),
    GRANT("grant"),
    REVOKE("revoke"),
    SERVICE_RESTARTED("service.restarted"),
    RECHECK("recheck"),
}

/**
 * 授权状态机：事件驱动、fail-closed —— 非法转移不会打开门，只会保持原状态或回到更严格的状态。
 * 纯逻辑、无 Android 依赖，可在 JVM 上完整测试。
 */
object Gate {

    private val transitions: Map<Pair<GateState, GateEvent>, GateState> = buildMap {
        put(GateState.NOT_INSTALLED to GateEvent.DETECT_RUNNING, GateState.NOT_GRANTED)
        put(GateState.NOT_INSTALLED to GateEvent.RECHECK, GateState.NOT_INSTALLED)
        put(GateState.NOT_RUNNING to GateEvent.DETECT_RUNNING, GateState.NOT_GRANTED)
        put(GateState.NOT_RUNNING to GateEvent.DETECT_NOT_INSTALLED, GateState.NOT_INSTALLED)
        put(GateState.NOT_RUNNING to GateEvent.RECHECK, GateState.NOT_RUNNING)
        put(GateState.NOT_GRANTED to GateEvent.GRANT, GateState.GRANTED)
        put(GateState.NOT_GRANTED to GateEvent.DETECT_STOPPED, GateState.NOT_RUNNING)
        put(GateState.NOT_GRANTED to GateEvent.DETECT_NOT_INSTALLED, GateState.NOT_INSTALLED)
        put(GateState.NOT_GRANTED to GateEvent.REVOKE, GateState.REVOKED)
        put(GateState.GRANTED to GateEvent.REVOKE, GateState.REVOKED)
        put(GateState.GRANTED to GateEvent.SERVICE_RESTARTED, GateState.STALE)
        put(GateState.GRANTED to GateEvent.DETECT_STOPPED, GateState.STALE)
        put(GateState.REVOKED to GateEvent.GRANT, GateState.GRANTED)
        put(GateState.REVOKED to GateEvent.DETECT_STOPPED, GateState.NOT_RUNNING)
        put(GateState.STALE to GateEvent.RECHECK, GateState.NOT_GRANTED)
        put(GateState.STALE to GateEvent.GRANT, GateState.GRANTED)
        put(GateState.STALE to GateEvent.DETECT_STOPPED, GateState.NOT_RUNNING)
    }

    /** 某状态下全部合法事件。 */
    fun allowedEvents(state: GateState): Set<GateEvent> =
        transitions.keys.filter { it.first == state }.map { it.second }.toSet()

    /** 合法转移返回目标状态；非法转移返回 null。 */
    fun next(state: GateState, event: GateEvent): GateState? = transitions[state to event]

    /**
     * 应用事件。非法转移 fail-closed：保持原状态（绝不会有非法事件把门打开）。
     * 唯一例外是「任何状态下发现服务已停止」都应收敛到 NOT_RUNNING / STALE，这里统一由
     * [collapse] 处理，调用方在探测到服务停止时直接调用它即可。
     */
    fun apply(state: GateState, event: GateEvent): GateState = next(state, event) ?: state

    /** 服务停止时的收敛：已授权 → STALE（授权可能仍在但 binder 已死），其余 → NOT_RUNNING。 */
    fun collapseOnServiceStopped(state: GateState): GateState = when (state) {
        GateState.GRANTED -> GateState.STALE
        GateState.REVOKED -> GateState.NOT_RUNNING
        else -> GateState.NOT_RUNNING
    }

    /** 从一次探测结果直接得出状态（探测是幂等的，可反复调用）。 */
    fun fromProbe(installed: Boolean, running: Boolean, granted: Boolean): GateState = when {
        !installed -> GateState.NOT_INSTALLED
        !running -> GateState.NOT_RUNNING
        !granted -> GateState.NOT_GRANTED
        else -> GateState.GRANTED
    }

    /** 该状态下是否允许使用 uid 2000 能力。 */
    fun isOpen(state: GateState): Boolean = state == GateState.GRANTED
}
