package com.abyss.tools.shizukukit

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.abyss.tools.shizukukit.core.ProbeSnapshot
import rikka.shizuku.Shizuku

/**
 * Shizuku 环境 / 授权探测。全部方法都不抛异常：任何失败都按「不具备能力」处理。
 */
object ShizukuProbe {

    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    const val PERMISSION_REQUEST_CODE = 7301

    fun installed(context: Context): Boolean =
        runCatching { context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0); true }.getOrDefault(false)

    fun running(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun granted(): Boolean =
        runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

    fun version(): Int? = runCatching { Shizuku.getVersion() }.getOrNull()

    /** 一次探测得到完整快照（幂等，可在任何线程调用）。 */
    fun snapshot(context: Context): ProbeSnapshot =
        ProbeSnapshot(installed(context), running(), granted(), version())

    /** 弹出授权请求；必须在主线程调用，[onResult] 回到主线程。 */
    fun requestPermission(onResult: (Boolean) -> Unit) {
        lateinit var listener: Shizuku.OnRequestPermissionResultListener
        listener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            Shizuku.removeRequestPermissionResultListener(listener)
            onResult(grantResult == PackageManager.PERMISSION_GRANTED)
        }
        Shizuku.addRequestPermissionResultListener(listener)
        runCatching { Shizuku.requestPermission(PERMISSION_REQUEST_CODE) }.onFailure {
            Shizuku.removeRequestPermissionResultListener(listener)
            onResult(false)
        }
    }

    /** Shizuku 服务死亡 / 恢复的回调注册；返回取消注册的函数。 */
    fun listenServiceLifecycle(onDead: () -> Unit, onAlive: () -> Unit): () -> Unit {
        val dead = Shizuku.OnBinderDeadListener { onDead() }
        val alive = Shizuku.OnBinderReceivedListener { onAlive() }
        Shizuku.addBinderDeadListener(dead)
        Shizuku.addBinderReceivedListener(alive)
        return {
            runCatching { Shizuku.removeBinderDeadListener(dead) }
            runCatching { Shizuku.removeBinderReceivedListener(alive) }
        }
    }

    /** 打开 Shizuku 应用（已安装时）；未安装时返回 false，调用方可引导去商店 / 官网。 */
    fun openShizukuApp(context: Context): Boolean = runCatching {
        val intent = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}
