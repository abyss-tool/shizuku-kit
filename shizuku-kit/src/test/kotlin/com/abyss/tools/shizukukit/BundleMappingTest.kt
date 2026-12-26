package com.abyss.tools.shizukukit

import com.abyss.tools.shizukukit.core.ShellBackend
import com.abyss.tools.shizukukit.core.ShellError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BundleMappingTest {

    private fun map(
        started: Boolean = true, exit: Int = 0, stdout: String? = "", stderr: String? = "",
        timedOut: Boolean = false, truncated: Boolean = false,
    ): Map<String, Any?> = mapOf(
        ShizukuShellService.KEY_STARTED to started,
        ShizukuShellService.KEY_EXIT to exit,
        ShizukuShellService.KEY_STDOUT to stdout,
        ShizukuShellService.KEY_STDERR to stderr,
        ShizukuShellService.KEY_TIMED_OUT to timedOut,
        ShizukuShellService.KEY_TRUNCATED to truncated,
    )

    @Test
    fun `successful result maps to a result`() {
        val r = ShizukuShell.fromMap(map(stdout = "34\n"), ShellBackend.SHIZUKU, startedAt = 1_000L, now = 1_007L)
        assertTrue(r.ok)
        assertEquals("34\n", r.stdout)
        assertEquals(ShellBackend.SHIZUKU, r.backend)
        assertNull(r.error)
        assertEquals(7L, r.durationMs)
    }

    @Test
    fun `timeout and start failures map to structured errors`() {
        val t = ShizukuShell.fromMap(map(timedOut = true), ShellBackend.SHIZUKU, 0L, 5L)
        assertEquals(ShellError.TIMEOUT, t.error)
        assertNull(t.exitCode)
        assertFalse(t.ok)

        val n = ShizukuShell.fromMap(map(started = false, stderr = "Permission denied"), ShellBackend.SHIZUKU, 0L, 5L)
        assertEquals(ShellError.EXEC_FAILED, n.error)
        assertEquals("Permission denied", n.stderr)

        // 缺少 started 键（旧版服务）按「未启动」处理，绝不冒充成功
        assertEquals(ShellError.EXEC_FAILED, ShizukuShell.fromMap(emptyMap(), ShellBackend.SHIZUKU, 0L, 5L).error)
    }

    @Test
    fun `truncation and non-zero exit are reported`() {
        assertTrue(ShizukuShell.fromMap(map(truncated = true), ShellBackend.SHIZUKU, 0L, 5L).truncated)
        val nz = ShizukuShell.fromMap(map(exit = 127, stderr = "not found"), ShellBackend.SHIZUKU, 0L, 5L)
        assertEquals(127, nz.exitCode)
        assertFalse(nz.ok)
        assertNull("non-zero exit is a result, not an execution error", nz.error)
    }

    @Test
    fun `null bundle means the service could not be reached`() {
        assertEquals(ShellError.BIND_FAILED, ShizukuShell.fromBundle(null, ShellBackend.SHIZUKU, 0L).error)
    }
}
