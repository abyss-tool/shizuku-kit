// 顶层只声明插件版本；核心是纯 JVM（状态机 / 策略 / 结果模型），Android 模块做 Shizuku 接线。
plugins {
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
}
