package com.abyss.tools.shizukukit

import android.os.Build
import java.util.concurrent.TimeUnit

/** 进程控制的 API 兼容层：带超时的 waitFor / destroyForcibly 需要 API 26，minSdk 23 时降级实现。 */
internal object ProcessCompat {

    /** 在 [timeoutMs] 内退出返回 true；超时返回 false。 */
    fun waitFor(process: Process, timeoutMs: Long): Boolean {
        if (Build.VERSION.SDK_INT >= 26) {
            return process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        }
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(0L)
        while (System.currentTimeMillis() < deadline) {
            try {
                process.exitValue()
                return true
            } catch (_: IllegalThreadStateException) {
                // 仍在运行
            }
            try {
                Thread.sleep(20)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return false
    }

    /** 尽力强杀：API 26+ 用 destroyForcibly，旧系统退化为 destroy。 */
    fun destroyForcibly(process: Process) {
        if (Build.VERSION.SDK_INT >= 26) process.destroyForcibly() else process.destroy()
    }
}
