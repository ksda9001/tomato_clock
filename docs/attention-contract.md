# DeepThink 开发与维护

[手机使用指南](留心使用指南.md) · [来源与依赖变更](third-party/attention-base.md) · [许可文件](../LICENSE)

## 本机复现

在 Windows 的 PowerShell 7 中，从工程根目录运行。当前环境使用 JDK 21、Android SDK 37、Build Tools 37.0.0、Flutter 3.50.3、Node.js、npm 和 pnpm 10.28.0。Gradle 使用仓库 wrapper。脚本优先搜索用户目录下的 `flutter_sdk_cache\attention\flutter` 与 `flutter_sdk_cache\attention\pnpm\node_modules\.bin`，也可以明确传入 `-FlutterRoot`、`-Sdk`，或将工具加入 PATH。首次编译需要联网获取依赖，目录尽量短。

```powershell
pwsh -NoProfile -File scripts/build-attention.ps1 -Mode Test
pwsh -NoProfile -File scripts/build-attention.ps1 -Mode Release
```

测试命令覆盖专注页面、路由及过渡、规则引擎、计时和任务、事件统计与分类、调度准入、MCP 注册。Release 产物和安装脚本在 `outputs` 下。Debug 用 `-Mode Debug`，与 Release 同包名不同签名，请使用独立模拟器，避免卸载手机上的正式版。开发用 x86_64 模拟器编译需同时指定 `-PattentionEmulator=true` 和 `-Ptarget-platform=android-x64`。终端内部分发的 ARM64 可执行文件不适合用 x86 模拟器验收。

正式签名首次构建时在 `%USERPROFILE%\.android\attention-signing` 生成，密码通过 Windows DPAPI 保护。保留原 Windows 用户环境和签名材料，换机前需另做受保护的可迁移备份。只复制 DPAPI 文件不保证能在别的机器解密。不得将密钥或密码文件放入仓库、日志、APK 或源码包。后续覆盖更新需沿用同一签名并递增 `versionCode`。签名脚本不写入模型密钥。请在应用中单独配置服务商。

## 所有权和接入点

Android 代码位于 `app/src/main/java/cn/com/omnimind/bot/attention/`。Flutter 入口位于 `ui/lib/features/home/pages/attention_page.dart`。保留原命名空间，应用标识为 `cc.norns.attention`。

- `AttentionEngine` 只处理状态和规则。时间采用毫秒时间戳，同次启动优先使用 elapsedRealtime，重启后按墙钟还原。跨天专注按本地日期切分，结束事件入队一次。暂停不扣分，不回放错过的提醒。恢复时按可用时间、优先级、到期时间生成建议，不擅自改写待办。
- `AttentionStore` 串行化读写并用 AtomicFile 提交到应用私有的 `no_backup/attention.json`。读取也会结算过期。通知原文单独使用本地历史库，按条数和时间清理。系统备份和设备迁移已在应用清单中限制。
- `AttentionBridge` 处理原生界面操作和工具请求。`omni/attention` 只传递本机功能的 JSON 请求与快照。会话继续使用原有 Conversation → ACP Session → Turn → Item，由现有 reducer、会话协调器及会话所有者处理完成、出错和取消。没有添加第二个 Agent 生命周期。
- `AttentionService` 只在用户开启守护或计时运行时需要前台服务。交互中约 5 秒采样一次，非交互时降低频率。AlarmManager 负责最近一次到期，系统不允许精确唤醒时使用非精确唤醒。WorkManager 定期补偿，开机、时间变化、更新和打开应用时重新结算。前台服务被拒绝时 UI 仍显示实际运行状态。
- `AttentionAutomationPolicy` 通过当前模式和已抑制时间边界决定运行、确认或丢弃。定时 ACP 任务在调度与提示提交两处校验，切换模式后清空过期确认并请求取消正在执行的自动任务。提醒闹钟、记忆整理、终端自启动和本机通知也检查策略。已经交给第三方的远程操作无法回滚。
- `AttentionContext` 与 `PersonalNotificationListener` 负责使用事件和通知。通知转待办要本人确认，不拷贝原文。模型工具经过应用级分享过滤，仅输出分类和固定词表摘要。模型复盘通过 `scene.dispatch.model` 绑定的现有 Provider 发起，预算独立于聊天。
- `AttentionCompanion` 与 `CompanionPolicy` 在原有 ACP 生命周期（`WebAgentRunBridge` → `AgentRuntimeManager.handleMethod("session/prompt")`）之上维护单一持续主对话（「DeepThink · 陪伴对话」），由内置 Agent `DeepThink`（内部标识为 `deepthink-acp`（兼容自动迁移旧 `xiaowan-acp` 绑定））执行，不引入第二套 reducer 或流协议。定时签到（早/中/晚）与事件触发（分心超时、专注完成、重要通知隐私提示）受开关、冷却、每日上限、免打扰及 `AttentionAutomationPolicy` 约束；休假与完全暂停不追发，手动计划模式仅发轻提示不擅自调用模型。通知原文不进入主动提示词。仅在该主对话运行时由 `OmniAgentExecutor` 追加 `[companion_memory]` 上下文块（长期记忆与今日记忆截断摘录 + 当前专注/待办摘要），不改变其他会话与 `soul` 设置。默认思考强度为 `default`（模型默认，不额外覆盖所选模型自身行为），可通过 `companion_config.reasoningEffort` 持久化调整为 `default` / `none` / `low` / `medium` / `high` / `max`（新会话、主动陪伴及已有陪伴会话均同步应用，聊天页内仍支持单会话覆盖）。

番茄轮次由 AttentionEngine 本地结算，AttentionPomodoro 保存每组进度、各段时长及通知选择。完成四轮进入长休息，只有完整结束长休息才清零组内轮数。自动接续只允许用户显式开启，在休假、完全暂停和自由模式被抑制。计时到点与普通守护提醒使用不同通知通道，计时事件携带此前阶段的标题和时长，供陪伴功能沿用。系统允许时由 AlarmManager 唤醒，迟到超过五分钟时只结算已结束阶段，避免凭空补记多轮。

## 工具边界

| 用途 | 注册名称 |
| --- | --- |
| 执行与休息 | `plan_status`、`plan_set_mode`、`plan_pause`、`plan_resume`、`plan_reschedule`、`vacation_start`、`vacation_end` |
| 计时 | `focus_status`、`focus_start`、`focus_pause`、`focus_resume`、`focus_stop` |
| 待办 | `todo_list`、`todo_create`、`todo_update`、`todo_complete`、`todo_delete` |
| 洞察 | `attention_summary`、`attention_set_rule`、`attention_snooze`、`notification_digest`、`daily_review` |

工具描述和参数在 `AttentionTools.kt` 统一定义，原有 Agent 与设备 MCP 共用。Agent 只能申请调整模式、规则和手动计划下的专注启动或继续。今日页的确认绑定请求标识、当前模式与十分钟有效期。休假或完全暂停期间拒绝 Agent 的解除操作。用户可直接在手机解除。模型复盘、通知原文、本机权限及通知分享设置不属于助手可直接发起的操作。

## 更新时的回归步骤

1. 在独立分支合入上游，保留独立包名、签名、账号按需登录和终端按需初始化。重新检查所有计划执行、通知、记忆任务和闹钟入口。脚本只生成本地安装包，不会推送或发布。
2. 执行上述测试和打包命令。检查构建产物的包名、版本、ABI、签名和哈希。使用 `apksigner verify --verbose --print-certs` 及 `zipalign -c -P 16 -v 4`。保留适配器目录的 LF 行尾与安装包版本锁。
3. 在空白测试设备检查冷启动、普通及手动模式、计时中切后台、进程退出后重开、无限期休假和定时恢复。模拟期间到期一次性和周期任务，确保没有补跑。撤销通知和用量权限，确认无崩溃、无误报服务状态。
4. 用合成通知检查分类、转待办、完全暂停时停止入库。联网模型和语音用专用测试账号单独验收。真机上还需覆盖锁屏、厂商清理、重启后的恢复以及手动通知确认。模拟器通过不代表厂商后台策略已验证。
