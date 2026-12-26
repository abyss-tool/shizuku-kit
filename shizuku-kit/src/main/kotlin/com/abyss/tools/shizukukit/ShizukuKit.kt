package com.abyss.tools.shizukukit

import android.content.Context
import com.abyss.tools.shizukukit.core.CommandPolicy
import com.abyss.tools.shizukukit.core.Gate
import com.abyss.tools.shizukukit.core.GateEvent
import com.abyss.tools.shizukukit.core.GateState
import com.abyss.tools.shizukukit.core.ProbeSnapshot
import com.abyss.tools.shizukukit.core.ShellResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 门面：一行接入 Shizuku 非 Root 能力。
 *
 * ```kotlin
 * val kit = ShizukuKit(context, CommandPolicy(allowWrite = true))
 * kit.init()                              // 探测一次并跟踪 Shizuku 服务生命周期
 * kit.state.value                         // NOT_INSTALLED / NOT_RUNNING / NOT_GRANTED / GRANTED / REVOKED / STALE
 * kit.exec(listOf("getprop", "ro.build.version.sdk"))   // 工作线程
 * ```
 *
 * 状态与 Shizuku 服务生命周期联动：binder 死亡 → STALE（已授权时）或 NOT_RUNNING，恢复后重新探测。
 */
class ShizukuKit(
    context: Context,
    policy: CommandPolicy = CommandPolicy(),
    fallbackToAppUid: Boolean = false,
) {
    private val appContext = context.applicationContext
    private val _state = MutableStateFlow(GateState.NOT_INSTALLED)
    val state: StateFlow<GateState> = _state.asStateFlow()

    private val shell = ShizukuShell(appContext, policy, fallbackToAppUid)
    private var unsubscribe: (() -> Unit)? = null

    /** 最近一次探测的完整快照。 */
    @Volatile
    var snapshot: ProbeSnapshot? = null
        private set

    fun init() {
        if (unsubscribe != null) return
        unsubscribe = ShizukuProbe.listenServiceLifecycle(
            onDead = { _state.value = Gate.collapseOnServiceStopped(_state.value) },
            onAlive = { refresh() },
        )
        refresh()
    }

    /** 重新探测（幂等）。返回最新状态。 */
    fun refresh(): GateState {
        val snap = ShizukuProbe.snapshot(appContext)
        snapshot = snap
        val next = snap.state
        _state.value = next
        return next
    }

    /** 用户授权结果回来时调用：授权成功 → GRANTED，否则以重新探测为准。 */
    fun onPermissionResult(granted: Boolean) {
        _state.value = if (granted) Gate.apply(_state.value, GateEvent.GRANT).takeIf { it == GateState.GRANTED } ?: refresh() else refresh()
    }

    /** 主线程调用：弹出 Shizuku 授权请求。 */
    fun requestPermission(onResult: (Boolean) -> Unit = {}) {
        ShizukuProbe.requestPermission { granted ->
            onPermissionResult(granted)
            onResult(granted)
        }
    }

    /** 执行命令（工作线程调用）。永不抛异常。 */
    fun exec(argv: List<String>, env: Map<String, String> = emptyMap(), cwd: String? = null, timeoutMs: Long = 10_000L): ShellResult =
        shell.exec(argv, env, cwd, timeoutMs)

    /** 是否具备 uid 2000 能力。 */
    fun isGranted(): Boolean = Gate.isOpen(_state.value)

    fun release() {
        unsubscribe?.invoke()
        unsubscribe = null
        shell.unbind()
    }
}
