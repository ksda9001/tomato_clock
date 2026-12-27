# DeepThink

[English](README.en.md) · [上游中文资料（OmniBot）](README.zh-CN.md)

**DeepThink = 专注计时 + 待办 + 可手动暂停的注意力计划。** 基础计时与本地任务无需联网，AI、转写及朗读按需使用自己配置的模型服务。

DeepThink 是面向 Android 的番茄钟与注意力助手，适合用来安排学习、工作和休息。你可以从待办直接开始专注，在四轮后长休息，并在需要时暂停计划和提醒。

[使用指南](docs/留心使用指南.md) · [从源码构建](#从源码构建) · [问题反馈](https://github.com/ksda9001/tomato_clock/issues)

<p>
  <img src="docs/pic/deepthink-focus.png" width="260" alt="DeepThink 今日页，显示 25 分钟倒计时、四轮进度和休假入口">
  <img src="docs/pic/deepthink-settings.png" width="260" alt="番茄钟设置，包含自动衔接、三段时长和四种提醒方式">
</p>

## 从一次专注开始

1. 在「任务」添加待办，填上预计用时，点待办旁的播放键开始专注。也可以在「今日」直接开始番茄钟。
2. 默认每轮专注 **25 分钟**，前三轮各短休 **5 分钟**，第四轮后长休 **20 分钟**。点计时卡片右上角，可以调整时长，把长休设为 **15–30 分钟**，或开启专注与休息自动衔接。
3. 允许系统通知后，可在番茄钟设置里选择声音与振动、仅声音、仅振动或静音通知。后台提醒受系统通知、勿扰和省电设置影响。

## 按你的节奏安排一天

- **待办与统计**。为任务设置优先级和截止时间，在「洞察」查看专注分钟、完成轮数和应用使用时长。
- **计划与休假**。手动计划会在执行前逐次询问。休假可设到指定时间或无限期，并选择到期自动恢复计划或等待手动恢复。完全暂停会冻结计时，停止后台守护和主动计划。
- **注意力守护**。授予使用情况访问权限后，可标记容易分心的应用，选择仅记录、通知、语音或浮窗提醒。
- **可选 AI 助手**。使用自己的 DeepSeek、GLM 等模型接口，与助手对话、创建待办或复盘专注记录。语音输入和朗读可在配置转写及合成服务后开启。

## 权限与数据

计时、待办和本地统计可离线使用。应用使用统计与通知读取分别授权。开启通知读取和注意力守护后，可以在本机查看 Android 提供的微信等应用通知。通知内容默认只在本机保存，想让助手使用时可按应用选择仅共享类别或脱敏摘要。联网对话和语音服务使用你配置的提供方。 [查看权限和数据说明](docs/留心使用指南.md#微信和其他通知)

## 从源码构建

应用支持 **Android 10 及以上的 ARM64 设备**，基础功能无需 Root。Windows 构建需要 PowerShell 7、JDK 17 或兼容版本、Flutter、pnpm，以及 Android SDK Platform 37 和 Build Tools 37.0.0。

```powershell
git clone https://github.com/ksda9001/tomato_clock.git
Set-Location tomato_clock
pwsh -File scripts/build-attention.ps1 -Mode Release -FlutterRoot 'C:\src\flutter'
```

将示例中的 Flutter 路径换成本机 SDK 路径。构建完成后，用手机安装 **outputs/LiuXin-arm64-Release.apk**。覆盖更新需要沿用旧版 APK 的签名。

## 许可与来源

项目基于 OmniBot 的 Kotlin 和 Flutter 架构，保留原许可与第三方声明。 [许可](LICENSE) · [上游版本与构建差异](docs/third-party/attention-base.md)
