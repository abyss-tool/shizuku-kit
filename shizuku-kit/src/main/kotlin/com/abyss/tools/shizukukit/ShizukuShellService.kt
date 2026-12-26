package com.abyss.tools.shizukukit

import android.os.Bundle
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shizuku 用户服务端实现（uid 2000）。每条命令一个子进程，输出按字节上限截断，
 * 超时后 destroyForcibly。任何异常都转成 started=false / 错误文本，不让 Binder 调用方崩溃。
 */
class ShizukuShellService : IShizukuShellService.Stub() {

    private val active = AtomicInteger()

    override fun exec(argv: Array<String>, env: Array<String>, cwd: String?, timeoutMs: Long, maxOutputBytes: Int): Bundle {
        val startedAt = System.currentTimeMillis()
        val result = Bundle()
        if (argv.isEmpty()) {
            result.putBoolean(KEY_STARTED, false)
            result.putString(KEY_STDERR, "EMPTY_ARGV")
            return result
        }
        val process = try {
            val pb = ProcessBuilder(*argv)
            if (!cwd.isNullOrBlank()) pb.directory(File(cwd))
            val envMap = env.mapNotNull { line ->
                val idx = line.indexOf('=')
                if (idx <= 0) null else line.substring(0, idx) to line.substring(idx + 1)
            }.toMap()
            pb.environment().putAll(envMap)
            pb.redirectErrorStream(false)
            active.incrementAndGet()
            pb.start()
        } catch (e: Exception) {
            active.decrementAndGet()
            result.putBoolean(KEY_STARTED, false)
            result.putString(KEY_STDERR, e.message ?: e.javaClass.simpleName)
            return result
        }

        val cap = maxOutputBytes.coerceAtLeast(1024)
        val out = BoundedBuffer(cap)
        val err = BoundedBuffer(cap)
        val pumpOut = Thread({ pump(process.inputStream, out) }).apply { isDaemon = true }
        val pumpErr = Thread({ pump(process.errorStream, err) }).apply { isDaemon = true }
        pumpOut.start()
        pumpErr.start()

        var timedOut = false
        try {
            if (!ProcessCompat.waitFor(process, timeoutMs.coerceAtLeast(1L))) {
                timedOut = true
                ProcessCompat.destroyForcibly(process)
                ProcessCompat.waitFor(process, 2_000L)
            }
        } finally {
            active.decrementAndGet()
        }
        pumpOut.join(1_000)
        pumpErr.join(1_000)

        result.putBoolean(KEY_STARTED, true)
        result.putInt(KEY_EXIT, if (timedOut) -1 else exitCode(process))
        result.putString(KEY_STDOUT, out.text())
        result.putString(KEY_STDERR, err.text())
        result.putBoolean(KEY_TIMED_OUT, timedOut)
        result.putBoolean(KEY_TRUNCATED, out.truncated || err.truncated)
        result.putLong(KEY_DURATION, System.currentTimeMillis() - startedAt)
        return result
    }

    override fun activeCount(): Int = active.get()

    override fun destroy() = Unit

    private fun exitCode(process: Process): Int = try {
        process.exitValue()
    } catch (_: IllegalThreadStateException) {
        -1
    }

    private fun pump(stream: InputStream, buffer: BoundedBuffer) {
        try {
            val chunk = ByteArray(8 * 1024)
            while (true) {
                val n = stream.read(chunk)
                if (n < 0) break
                buffer.write(chunk, n)
            }
        } catch (_: Exception) {
            // 进程被终止时流会关闭：正常路径
        } finally {
            runCatching { stream.close() }
        }
    }

    private class BoundedBuffer(private val cap: Int) {
        private val buffer = ByteArrayOutputStream()
        var truncated = false
            private set

        @Synchronized
        fun write(chunk: ByteArray, n: Int) {
            if (buffer.size() >= cap) {
                truncated = true
                return
            }
            val room = cap - buffer.size()
            if (n > room) {
                buffer.write(chunk, 0, room)
                truncated = true
            } else {
                buffer.write(chunk, 0, n)
            }
        }

        @Synchronized
        fun text(): String = buffer.toString("UTF-8")
    }

    companion object {
        const val KEY_STARTED = "started"
        const val KEY_EXIT = "exit"
        const val KEY_STDOUT = "stdout"
        const val KEY_STDERR = "stderr"
        const val KEY_TIMED_OUT = "timedOut"
        const val KEY_TRUNCATED = "truncated"
        const val KEY_DURATION = "duration"
    }
}
