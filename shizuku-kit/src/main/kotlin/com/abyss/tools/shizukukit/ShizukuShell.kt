package com.abyss.tools.shizukukit

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import com.abyss.tools.shizukukit.core.CommandPolicy
import com.abyss.tools.shizukukit.core.PolicyDecision
import com.abyss.tools.shizukukit.core.ShellBackend
import com.abyss.tools.shizukukit.core.ShellError
import com.abyss.tools.shizukukit.core.ShellResult
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * uid 2000 shell 执行器：策略检查 → 绑定 Shizuku 用户服务 → 执行 → 结构化结果。
 * Shizuku 不可用时不抛异常，返回带 [ShellError] 的结果；可选降级到应用自身 uid 执行
 * （能力子集：`dumpsys` 可读，`appops set` 等写操作会失败）。
 */
class ShizukuShell(
    private val context: Context,
    private val policy: CommandPolicy = CommandPolicy(),
    /** Shizuku 不可用时是否退回应用 uid 执行。 */
    private val fallbackToAppUid: Boolean = false,
    private val connectTimeoutMs: Long = 8_000L,
) {
    private val holder = AtomicReference<IShizukuShellService?>(null)

    /** 先做策略检查，再决定后端。永不抛异常；必须在工作线程调用（会阻塞等待服务）。 */
    fun exec(argv: List<String>, env: Map<String, String> = emptyMap(), cwd: String? = null, timeoutMs: Long = 10_000L): ShellResult {
        val startedAt = System.currentTimeMillis()
        when (policy.check(argv)) {
            is PolicyDecision.Denied -> return ShellResult.unavailable(ShellError.POLICY_DENIED, 0L)
            PolicyDecision.Allowed -> Unit
        }
        val clampedTimeout = policy.clampTimeout(timeoutMs)
        val maxOutput = policy.clampOutput(Int.MAX_VALUE)

        if (ShizukuProbe.granted() && ShizukuProbe.running()) {
            val service = ensureService()
            if (service != null) {
                return execViaService(service, argv, env, cwd, clampedTimeout, maxOutput, startedAt)
            }
        }

        // 降级：说明是哪一步不具备能力，再按配置决定是否用应用 uid 试一次
        val gateError = when {
            !ShizukuProbe.installed(context) -> ShellError.NOT_INSTALLED
            !ShizukuProbe.running() -> ShellError.NOT_RUNNING
            !ShizukuProbe.granted() -> ShellError.NOT_GRANTED
            else -> ShellError.BIND_FAILED
        }
        if (fallbackToAppUid) {
            val fallback = execWithAppUid(argv, env, cwd, clampedTimeout, maxOutput, startedAt)
            return fallback.copy(error = gateError)
        }
        return ShellResult.unavailable(gateError, System.currentTimeMillis() - startedAt)
    }

    /** 绑定用户服务（工作线程调用，会阻塞等待服务就绪）。 */
    @Synchronized
    fun ensureService(): IShizukuShellService? {
        holder.get()?.let { live ->
            if (live.asBinder().isBinderAlive) return live
            holder.set(null)
        }
        if (!ShizukuProbe.granted()) return null
        val appContext = context.applicationContext
        val latch = CountDownLatch(1)
        val args = Shizuku.UserServiceArgs(ComponentName(appContext, ShizukuShellService::class.java))
            .daemon(false)
            .processNameSuffix("shizuku_kit")
            .tag("ShizukuKit")
            .version(1)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                holder.set(service?.let { IShizukuShellService.Stub.asInterface(it) })
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                holder.set(null)
            }
        }
        runCatching { Shizuku.bindUserService(args, connection) }.onFailure { return null }
        if (!latch.await(connectTimeoutMs, TimeUnit.MILLISECONDS)) {
            runCatching { Shizuku.unbindUserService(args, connection, true) }
            return null
        }
        return holder.get()
    }

    fun unbind() {
        holder.set(null)
    }

    private fun execViaService(
        service: IShizukuShellService,
        argv: List<String>, env: Map<String, String>, cwd: String?,
        timeoutMs: Long, maxOutput: Int, startedAt: Long,
    ): ShellResult {
        val bundle: Bundle? = try {
            service.exec(argv.toTypedArray(), env.map { "${it.key}=${it.value}" }.toTypedArray(), cwd, timeoutMs, maxOutput)
        } catch (e: Exception) {
            null
        }
        return fromBundle(bundle, ShellBackend.SHIZUKU, startedAt)
    }

    private fun execWithAppUid(
        argv: List<String>, env: Map<String, String>, cwd: String?,
        timeoutMs: Long, maxOutput: Int, startedAt: Long,
    ): ShellResult {
        return try {
            val pb = ProcessBuilder(*argv.toTypedArray())
            if (!cwd.isNullOrBlank()) pb.directory(File(cwd))
            pb.environment().putAll(env)
            pb.redirectErrorStream(false)
            val process = pb.start()
            val out = BoundedReader(maxOutput)
            val err = BoundedReader(maxOutput)
            val t1 = Thread({ out.read(process.inputStream) }).apply { isDaemon = true }
            val t2 = Thread({ err.read(process.errorStream) }).apply { isDaemon = true }
            t1.start(); t2.start()
            val timedOut = !ProcessCompat.waitFor(process, timeoutMs)
            if (timedOut) ProcessCompat.destroyForcibly(process)
            t1.join(2_000); t2.join(2_000)
            ShellResult(
                exitCode = if (timedOut) null else exitCode(process),
                stdout = out.text(), stderr = err.text(), timedOut = timedOut,
                backend = ShellBackend.APP_UID, error = null,
                durationMs = System.currentTimeMillis() - startedAt, truncated = out.truncated || err.truncated,
            )
        } catch (e: IOException) {
            ShellResult.unavailable(ShellError.EXEC_FAILED, System.currentTimeMillis() - startedAt)
        }
    }

    private fun exitCode(process: Process): Int = try { process.exitValue() } catch (_: IllegalThreadStateException) { -1 }

    private class BoundedReader(private val cap: Int) {
        private val buffer = ByteArrayOutputStream()
        var truncated = false
            private set
        fun read(stream: InputStream) {
            try {
                val chunk = ByteArray(8 * 1024)
                while (true) {
                    val n = stream.read(chunk)
                    if (n < 0) break
                    if (buffer.size() >= cap) { truncated = true; continue }
                    val room = cap - buffer.size()
                    if (n > room) { buffer.write(chunk, 0, room); truncated = true } else buffer.write(chunk, 0, n)
                }
            } catch (_: Exception) {
            } finally {
                runCatching { stream.close() }
            }
        }
        fun text(): String = buffer.toString("UTF-8")
    }

    companion object {
        /** 把用户服务返回的 Bundle 解析成结果。 */
        fun fromBundle(bundle: Bundle?, backend: ShellBackend, startedAt: Long): ShellResult {
            if (bundle == null) return ShellResult.unavailable(ShellError.BIND_FAILED, System.currentTimeMillis() - startedAt)
            return fromMap(
                mapOf(
                    ShizukuShellService.KEY_STARTED to bundle.getBoolean(ShizukuShellService.KEY_STARTED, false),
                    ShizukuShellService.KEY_EXIT to bundle.getInt(ShizukuShellService.KEY_EXIT, -1),
                    ShizukuShellService.KEY_STDOUT to bundle.getString(ShizukuShellService.KEY_STDOUT),
                    ShizukuShellService.KEY_STDERR to bundle.getString(ShizukuShellService.KEY_STDERR),
                    ShizukuShellService.KEY_TIMED_OUT to bundle.getBoolean(ShizukuShellService.KEY_TIMED_OUT, false),
                    ShizukuShellService.KEY_TRUNCATED to bundle.getBoolean(ShizukuShellService.KEY_TRUNCATED, false),
                ),
                backend, startedAt,
            )
        }

        /** 纯函数形式的结果解析（不依赖 android.os，可在 JVM 上单测）。 */
        fun fromMap(raw: Map<String, Any?>, backend: ShellBackend, startedAt: Long, now: Long = System.currentTimeMillis()): ShellResult {
            val elapsed = now - startedAt
            fun bool(key: String) = raw[key] as? Boolean ?: false
            fun str(key: String) = raw[key] as? String
            if (!bool(ShizukuShellService.KEY_STARTED)) {
                return ShellResult.unavailable(ShellError.EXEC_FAILED, elapsed)
                    .copy(stderr = str(ShizukuShellService.KEY_STDERR).orEmpty())
            }
            val timedOut = bool(ShizukuShellService.KEY_TIMED_OUT)
            return ShellResult(
                exitCode = if (timedOut) null else (raw[ShizukuShellService.KEY_EXIT] as? Int) ?: -1,
                stdout = str(ShizukuShellService.KEY_STDOUT).orEmpty(),
                stderr = str(ShizukuShellService.KEY_STDERR).orEmpty(),
                timedOut = timedOut,
                backend = backend,
                error = if (timedOut) ShellError.TIMEOUT else null,
                durationMs = elapsed,
                truncated = bool(ShizukuShellService.KEY_TRUNCATED),
            )
        }
    }
}
