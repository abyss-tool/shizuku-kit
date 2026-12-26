package com.abyss.tools.shizukukit.core

/**
 * Shizuku 授权门的状态。消费方只读取这个状态决定走哪条能力通道，不自行推断。
 * 与 `abyss-plugin-linux` 的 `ShizukuAuthMachine` 同一套语义（5 态 + STALE），抽成可复用库。
 */
enum class GateState(val id: String) {
    /** 设备上没有安装 Shizuku。 */
    NOT_INSTALLED("NOT_INSTALLED"),
    /** 已安装但服务没在运行（需要用户手动启动 / 重启后未启动）。 */
    NOT_RUNNING("NOT_RUNNING"),
    /** 服务在运行，但本应用尚未获得授权。 */
    NOT_GRANTED("NOT_GRANTED"),
    /** 已授权：可以使用 uid 2000（ADB shell）能力。 */
    GRANTED("GRANTED"),
    /** 授权被用户撤销。 */
    REVOKED("REVOKED"),
    /** 服务重启或停止导致先前的授权失效，需要重新确认。 */
    STALE("STALE");

    companion object {
        fun fromId(raw: String?): GateState? = entries.firstOrNull { it.id == raw }
    }
}
