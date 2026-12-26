package com.abyss.tools.shizukukit.core

/** 命令策略判定结果。 */
sealed class PolicyDecision {
    data object Allowed : PolicyDecision()
    data class Denied(val reason: String, val hint: String = "") : PolicyDecision()
}

/**
 * 命令白名单 / 注入防护。所有命令都必须以 argv 数组形式传入 —— 本库刻意不提供
 * 「传一整行 shell 字符串」的接口，避免把用户输入拼进 shell。
 */
class CommandPolicy(
    /** 允许执行的程序名（不含路径）。 */
    private val allowedBinaries: Set<String> = DEFAULT_ALLOWED,
    /** 允许读写文件系统路径的根目录；空集表示不允许任何路径参数。 */
    private val allowedRoots: Set<String> = emptySet(),
    /** 是否允许会改变设备状态的动作（input / settings put / pm grant …）。 */
    private val allowWrite: Boolean = false,
    /** 单条命令最长运行时间。 */
    private val maxTimeoutMs: Long = 30_000L,
    /** 单条命令输出上限（stdout / stderr 各自）。 */
    private val maxOutputBytes: Int = 256 * 1024,
) {
    fun check(argv: List<String>): PolicyDecision {
        if (argv.isEmpty()) return PolicyDecision.Denied("EMPTY_ARGV", "argv 不能为空")
        if (argv.size > MAX_ARGS) return PolicyDecision.Denied("TOO_MANY_ARGS", "参数过多（>${MAX_ARGS}）")
        if (argv.any { it.length > MAX_ARG_LENGTH || it.indexOf('\u0000') >= 0 }) {
            return PolicyDecision.Denied("BAD_ARGUMENT", "参数过长或包含 NUL")
        }
        val binary = argv[0].substringAfterLast('/')
        if (binary in DENIED_BINARIES) {
            return PolicyDecision.Denied("BINARY_DENIED", "禁止执行 $binary（提权 / 绕过策略）")
        }
        if (binary !in allowedBinaries) {
            return PolicyDecision.Denied("BINARY_NOT_ALLOWED", "$binary 不在白名单内；通过 CommandPolicy(allowedBinaries=…) 显式加入")
        }
        if (!allowWrite && isWrite(binary, argv)) {
            return PolicyDecision.Denied("WRITE_NOT_ALLOWED", "$binary 的写操作默认关闭；通过 CommandPolicy(allowWrite=true) 显式开启")
        }
        // 以 / 或 /data/ 开头的参数视为路径，必须落在允许的根目录内
        for (arg in argv.drop(1)) {
            if (arg.startsWith("/") && allowedRoots.none { root -> arg.startsWith(root.trimEnd('/') + "/") || arg == root }) {
                return PolicyDecision.Denied("PATH_OUTSIDE_ROOTS", "路径 $arg 不在允许的目录内")
            }
        }
        return PolicyDecision.Allowed
    }

    fun clampTimeout(requested: Long): Long = requested.coerceIn(1L, maxTimeoutMs)
    fun clampOutput(requested: Int): Int = requested.coerceIn(1024, maxOutputBytes)

    private fun isWrite(binary: String, argv: List<String>): Boolean {
        val rest = argv.drop(1)
        return when (binary) {
            "settings" -> rest.getOrNull(0) in setOf("put", "delete", "reset")
            "pm" -> rest.getOrNull(0) in setOf("grant", "revoke", "install", "uninstall", "clear", "enable", "disable")
            "input" -> true
            "cmd" -> rest.getOrNull(1) in setOf("put", "delete", "grant", "revoke", "install", "uninstall")
            "appops" -> rest.getOrNull(0) == "set"
            else -> false
        }
    }

    companion object {
        const val MAX_ARGS = 64
        const val MAX_ARG_LENGTH = 4096

        /** 明确禁止的程序：无论怎么配置白名单都不放行。 */
        val DENIED_BINARIES = setOf("su", "sh", "bash", "mksh", "daemonsu", "magisk")

        /** 默认白名单：只读 / 查询类工具，足以覆盖 appops / settings / dumpsys / pm 查询。 */
        val DEFAULT_ALLOWED = setOf(
            "getprop", "dumpsys", "pm", "settings", "cmd", "wm", "am", "input",
            "appops", "df", "ls", "cat", "stat", "id", "uptime", "screencap", "top", "ps",
        )
    }
}
