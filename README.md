# shizuku-kit

Android 库模块：把 **Shizuku 非 Root（ADB shell，uid 2000）能力**封装成一行依赖即可接入的库，
并把「Shizuku 装没装、跑没跑、授没授权」做成 fail-closed 的状态机。Shizuku 不可用时不抛异常，
返回结构化错误，调用方据此引导用户或降级到应用自身 uid。

```
App ──▶ ShizukuKit ──▶ Gate(GRANTED?) ──▶ CommandPolicy ──▶ UserService(uid 2000) ──▶ ShellResult
             │                                                     │
             └── NOT_INSTALLED / NOT_RUNNING / NOT_GRANTED ◀───────┴── POLICY_DENIED / TIMEOUT / BIND_FAILED
```

## 仓库来源

本模块对应元宝对话 https://yb.tencent.com/s/JEecdgfugF4u 中「Roubao 依赖 Shizuku 在非 Root 情况下获得 ADB 级能力」的方案讨论。
该对话交付的是无障碍路线（`abyss-tool/a11y-agent-bridge`）；Shizuku 路线此前只存在于
`abyss-plugin-linux` 的 `:shizuku` 模块（与 Linux 插件强耦合，不能被其它项目复用）。本仓库把其中
授权检测 / 用户服务绑定 / shell 上下文的模式抽成独立库，状态机语义与插件的 `ShizukuAuthMachine` 一致。

## 模块

| 模块 | 内容 |
|---|---|
| `shizuku-kit-core`（纯 JVM） | `GateState` 六态 + `Gate` fail-closed 状态机；`CommandPolicy` 白名单 / 写操作开关 / 路径沙箱 / 注入防护；`ShellResult` / `ShellError` 结构化结果 |
| `shizuku-kit`（Android） | `ShizukuProbe`（安装 / 运行 / 授权探测，全部不抛异常）；`ShizukuShell`（绑定用户服务、uid 2000 执行、可选降级到应用 uid）；`ShizukuShellService`（用户服务端，输出截断 + 超时强杀）；`ShizukuKit` 门面（`StateFlow<GateState>`，跟踪 Shizuku 服务死亡 / 恢复） |

## 接入

```kotlin
val kit = ShizukuKit(
    context,
    policy = CommandPolicy(allowWrite = true, allowedRoots = setOf("/data/local/tmp/abyss")),
    fallbackToAppUid = true,          // Shizuku 不可用时退回应用 uid（能力子集）
)
kit.init()                            // 任何线程；开始跟踪 Shizuku 生命周期

when (kit.state.value) {
    GateState.NOT_INSTALLED -> showInstallGuide()      // ShizukuProbe.openShizukuApp(context)
    GateState.NOT_RUNNING    -> showStartHint()
    GateState.NOT_GRANTED    -> kit.requestPermission() // 主线程
    GateState.GRANTED, GateState.STALE -> Unit
}

// 工作线程：
val r = kit.exec(listOf("appops", "get", packageName, "SYSTEM_ALERT_WINDOW"))
if (r.ok) println(r.stdout) else showHint(r.error)
```

宿主需在 `settings.gradle.kts` 声明 `mavenCentral()`（Shizuku API 由本库传递依赖）。

## 降级与异常处理

| 情况 | 行为 |
|---|---|
| 未安装 / 未运行 / 未授权 | `ShellResult.unavailable(NOT_*)`，`backend = NONE` |
| 命令不在白名单、写操作未开启、路径越界 | `POLICY_DENIED`（执行前拦截，不进 Binder） |
| 用户服务绑定失败 / Binder 异常 | `BIND_FAILED`；配置了降级则用应用 uid 再试一次，并把原因写回 `error` |
| 超时 | 用户服务 `destroyForcibly`，`TIMEOUT`，`exitCode = null` |
| 输出过大 | stdout / stderr 各自按上限截断，`truncated = true` |
| Shizuku 服务死亡 | `GRANTED → STALE`，其余 → `NOT_RUNNING`；服务恢复后自动重新探测 |
| 非法状态转移 | 保持原状态（绝不会有事件把门「误开」） |

## 安全边界

- 只接受 argv 数组，不提供「传一整行 shell 字符串」的接口。
- `su` / `sh` / `bash` / `magisk` 等一律拒绝，无法通过白名单放行。
- 默认白名单只有查询类工具；`input` / `settings put` / `pm grant` / `appops set` 等写操作需显式 `allowWrite = true`。
- 不做任何绕过 Shizuku 授权或系统限制的操作。

## 构建

```bash
./gradlew :shizuku-kit-core:test :shizuku-kit:assembleDebug :shizuku-kit:testDebugUnitTest :shizuku-kit:lintDebug
```

CI：`.github/workflows/android-ci.yml`。

## 未覆盖（待真机验证）

真机上的授权弹窗、用户服务绑定与 uid 2000 执行；Android 11+ 包可见性；Shizuku 13.x 与旧版本的差异。
