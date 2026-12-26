package com.abyss.tools.shizukukit.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GateTest {

    @Test
    fun `probe results map to the obvious state`() {
        assertEquals(GateState.NOT_INSTALLED, Gate.fromProbe(installed = false, running = false, granted = false))
        assertEquals(GateState.NOT_RUNNING, Gate.fromProbe(installed = true, running = false, granted = false))
        assertEquals(GateState.NOT_GRANTED, Gate.fromProbe(installed = true, running = true, granted = false))
        assertEquals(GateState.GRANTED, Gate.fromProbe(installed = true, running = true, granted = true))
        assertEquals(GateState.NOT_RUNNING, ProbeSnapshot(true, false, false, 13).state)
    }

    @Test
    fun `happy path walks from not installed to granted`() {
        var s = GateState.NOT_INSTALLED
        s = Gate.apply(s, GateEvent.DETECT_RUNNING); assertEquals(GateState.NOT_GRANTED, s)
        s = Gate.apply(s, GateEvent.GRANT); assertEquals(GateState.GRANTED, s)
        assertTrue(Gate.isOpen(s))
    }

    @Test
    fun `illegal transitions never open the gate`() {
        // 未运行 / 未安装 时直接 GRANT 是非法的：必须保持原状态
        assertEquals(GateState.NOT_RUNNING, Gate.apply(GateState.NOT_RUNNING, GateEvent.GRANT))
        assertEquals(GateState.NOT_INSTALLED, Gate.apply(GateState.NOT_INSTALLED, GateEvent.GRANT))
        assertNull(Gate.next(GateState.NOT_RUNNING, GateEvent.GRANT))
        // NOT_GRANTED 状态下 REVOKE 不会跳到 GRANTED
        assertEquals(GateState.REVOKED, Gate.apply(GateState.NOT_GRANTED, GateEvent.REVOKE))
        assertFalse(Gate.isOpen(GateState.REVOKED))
    }

    @Test
    fun `service restart while granted becomes stale and needs a recheck`() {
        val stale = Gate.apply(GateState.GRANTED, GateEvent.SERVICE_RESTARTED)
        assertEquals(GateState.STALE, stale)
        assertFalse(Gate.isOpen(stale))
        assertEquals(GateState.NOT_GRANTED, Gate.apply(stale, GateEvent.RECHECK))
        assertEquals(GateState.GRANTED, Gate.apply(stale, GateEvent.GRANT))
        assertEquals(GateState.STALE, Gate.collapseOnServiceStopped(GateState.GRANTED))
        assertEquals(GateState.NOT_RUNNING, Gate.collapseOnServiceStopped(GateState.REVOKED))
    }

    @Test
    fun `revoked can be re-granted and ids round trip`() {
        val revoked = Gate.apply(GateState.GRANTED, GateEvent.REVOKE)
        assertEquals(GateState.REVOKED, revoked)
        assertEquals(GateState.GRANTED, Gate.apply(revoked, GateEvent.GRANT))
        GateState.entries.forEach { assertEquals(it, GateState.fromId(it.id)) }
        assertNull(GateState.fromId("nope"))
        assertNotNull(Gate.allowedEvents(GateState.GRANTED))
    }
}

class CommandPolicyTest {

    private val policy = CommandPolicy()

    @Test
    fun `read-only whitelisted commands are allowed`() {
        assertEquals(PolicyDecision.Allowed, policy.check(listOf("getprop", "ro.build.version.sdk")))
        assertEquals(PolicyDecision.Allowed, policy.check(listOf("dumpsys", "battery")))
        assertEquals(PolicyDecision.Allowed, policy.check(listOf("settings", "get", "global", "wifi_on")))
        assertEquals(PolicyDecision.Allowed, policy.check(listOf("pm", "list", "packages")))
        assertEquals(PolicyDecision.Allowed, policy.check(listOf("appops", "get", "com.example", "SYSTEM_ALERT_WINDOW")))
    }

    @Test
    fun `privilege escalation binaries are always denied`() {
        for (bin in listOf("su", "sh", "bash", "/system/bin/sh")) {
            val d = policy.check(listOf(bin, "-c", "id")) as PolicyDecision.Denied
            assertEquals("BINARY_DENIED", d.reason)
        }
    }

    @Test
    fun `unknown binaries are denied until explicitly whitelisted`() {
        val d = policy.check(listOf("rm", "-rf", "/")) as PolicyDecision.Denied
        assertEquals("BINARY_NOT_ALLOWED", d.reason)
        val custom = CommandPolicy(
            allowedBinaries = CommandPolicy.DEFAULT_ALLOWED + "rm",
            allowedRoots = setOf("/data/local/tmp"),
        )
        assertEquals(PolicyDecision.Allowed, custom.check(listOf("rm", "-f", "/data/local/tmp/x")))
    }

    @Test
    fun `write operations are off by default and need allowWrite`() {
        val d = policy.check(listOf("appops", "set", "com.example", "SYSTEM_ALERT_WINDOW", "allow")) as PolicyDecision.Denied
        assertEquals("WRITE_NOT_ALLOWED", d.reason)
        assertEquals(PolicyDecision.Allowed, CommandPolicy(allowWrite = true).check(listOf("appops", "set", "com.example", "SYSTEM_ALERT_WINDOW", "allow")))
        assertEquals(PolicyDecision.Allowed, policy.check(listOf("settings", "get", "global", "x")))
    }

    @Test
    fun `path arguments must stay inside allowed roots`() {
        val sandboxed = CommandPolicy(allowedRoots = setOf("/data/local/tmp/abyss"))
        assertEquals(PolicyDecision.Allowed, sandboxed.check(listOf("ls", "/data/local/tmp/abyss/x")))
        val d = sandboxed.check(listOf("cat", "/data/adb/magisk.db")) as PolicyDecision.Denied
        assertEquals("PATH_OUTSIDE_ROOTS", d.reason)
        // 没有配置任何根目录时，所有绝对路径参数都被拒绝
        assertEquals("PATH_OUTSIDE_ROOTS", (policy.check(listOf("cat", "/system/build.prop")) as PolicyDecision.Denied).reason)
    }

    @Test
    fun `malformed argv is rejected`() {
        assertEquals("EMPTY_ARGV", (policy.check(emptyList()) as PolicyDecision.Denied).reason)
        assertEquals("BAD_ARGUMENT", (policy.check(listOf("id", "a\u0000b")) as PolicyDecision.Denied).reason)
        assertEquals("TOO_MANY_ARGS", (policy.check(List(65) { "x" }) as PolicyDecision.Denied).reason)
    }

    @Test
    fun `timeouts and output are clamped`() {
        assertEquals(30_000L, policy.clampTimeout(999_999))
        assertEquals(1L, policy.clampTimeout(0))
        assertEquals(256 * 1024, policy.clampOutput(Int.MAX_VALUE))
        assertEquals(1024, policy.clampOutput(10))
    }
}

class ShellResultTest {

    @Test
    fun `unavailable results carry a structured error and never look successful`() {
        val r = ShellResult.unavailable(ShellError.NOT_GRANTED, 5)
        assertNull(r.exitCode)
        assertEquals(ShellBackend.NONE, r.backend)
        assertEquals(ShellError.NOT_GRANTED, r.error)
        assertFalse(r.ok)
        assertTrue(r.stdout.isEmpty())
    }

    @Test
    fun `ok requires zero exit and no timeout or error`() {
        assertTrue(ShellResult(0, "", "", false, ShellBackend.SHIZUKU, null, 1).ok)
        assertFalse(ShellResult(1, "", "", false, ShellBackend.SHIZUKU, null, 1).ok)
        assertFalse(ShellResult(null, "", "", true, ShellBackend.SHIZUKU, ShellError.TIMEOUT, 1).ok)
        assertFalse(ShellResult(0, "", "", false, ShellBackend.APP_UID, ShellError.NOT_GRANTED, 1).ok)
    }
}
