package com.abyss.tools.shizukukit.core

/** 执行后端：uid 2000（Shizuku）/ 应用自身 uid / 未能执行。 */
enum class ShellBackend { SHIZUKU, APP_UID, NONE }

/** 结构化错误：调用方据此决定引导用户 / 降级 / 放弃，而不是捕获异常。 */
enum class ShellError(val hint: String) {
    NOT_INSTALLED("未安装 Shizuku：引导用户安装（ShizukuKit.openInstallGuide）"),
    NOT_RUNNING("Shizuku 未运行：引导用户在 Shizuku 应用内启动"),
    NOT_GRANTED("未授权：在主线程调用 ShizukuKit.requestPermission()"),
    POLICY_DENIED("命令被策略拒绝：检查白名单 / allowWrite / 路径根目录"),
    BIND_FAILED("用户服务绑定失败：稍后重试；持续失败请检查 Shizuku 版本"),
    TIMEOUT("命令超时：已终止进程，可缩小范围或增大超时"),
    EXEC_FAILED("进程启动失败：检查二进制是否存在"),
    BUSY("服务正忙：稍后重试"),
    INTERNAL("内部错误：查看 Logcat tag=ShizukuKit"),
}

/** 命令执行结果。永不抛异常：不能执行时 [error] 非空且输出为空。 */
data class ShellResult(
    val exitCode: Int?,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean,
    val backend: ShellBackend,
    val error: ShellError?,
    val durationMs: Long,
    val truncated: Boolean = false,
) {
    val ok: Boolean get() = error == null && exitCode == 0 && !timedOut

    companion object {
        fun unavailable(error: ShellError, durationMs: Long = 0L) = ShellResult(
            exitCode = null, stdout = "", stderr = "", timedOut = false,
            backend = ShellBackend.NONE, error = error, durationMs = durationMs,
        )
    }
}

/** 能力探测快照。 */
data class ProbeSnapshot(
    val installed: Boolean,
    val running: Boolean,
    val granted: Boolean,
    val version: Int?,
) {
    val state: GateState get() = Gate.fromProbe(installed, running, granted)
}
