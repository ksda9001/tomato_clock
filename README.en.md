# DeepThink · Android focus and attention assistant

[简体中文](README.md) · [Upstream Chinese documentation (OmniBot)](README.zh-CN.md)

DeepThink combines Pomodoro sessions, task lists, optional attention monitoring and a configurable AI assistant, designed for study, work and deliberate breaks. Start a session from a task, take a longer break after four sessions, and suspend plans when needed.

[User guide (Chinese)](docs/留心使用指南.md) · [Issues](https://github.com/ksda9001/tomato_clock/issues)

<p>
  <img src="docs/pic/deepthink-focus.png" width="230" alt="Focus timer, four-session progress and vacation control">
  <img src="docs/pic/deepthink-settings.png" width="230" alt="Timer settings, durations and notification choices">
</p>

## Focus and daily workflow

1. Add tasks with estimated duration in Tasks and launch a focus session, or start from Today.
2. Defaults: 25 minutes of focus, 5-minute short breaks and a 20-minute long break after round four. Adjust durations (long break 15–30 minutes) and optionally transition automatically.
3. With notification permission, select sound and vibration, sound only, vibration only or quiet notice. System Do Not Disturb, battery management and notifications affect background reminders.

- **Tasks and insights** — set priorities/deadlines; review focus minutes, completed rounds and application usage.
- **Plans and vacation** — manual plans ask before execution. Vacation can end at a specified time or indefinitely; choose automatic plan resumption or manual resumption. Full pause freezes the timer and stops active plans/background assistance.
- **Attention guard** — grant app-usage access voluntarily; mark distracting applications and select recording, notification, speech or floating reminders.
- **Optional AI** — configure your own DeepSeek, GLM or other supported provider for conversation, task drafting and review. Speech recognition and synthesis require separately configured services.

## Permissions and privacy

Timer, tasks and local statistics work offline. App usage and notification listener access are separate permissions. Notification content is local by default; if enabled for use by the assistant, choose per-app categories or redacted summaries. Third-party inference and voice services use the providers you configure. Review authorization and avoid sharing private message text unnecessarily. [Permissions and data guide](docs/留心使用指南.md#微信和其他通知).

## Build from source

Supports Android 10+ on ARM64 with no root requirement for core functions. Windows build requires PowerShell 7, JDK 17 or compatible, Flutter, pnpm and Android SDK Platform 37 / Build Tools 37.0.0; CI may use newer JDK tooling.

```powershell
git clone https://github.com/ksda9001/tomato_clock.git
Set-Location tomato_clock
pwsh -File scripts/build-attention.ps1 -Mode Release -FlutterRoot 'C:\src\flutter'
```

Replace the Flutter path with your installed SDK. The build guide identifies `outputs/LiuXin-arm64-Release.apk`; preserve the original signing identity for an in-place upgrade. Actual device operation, pause/resume behavior and provider availability should be verified locally. This README change did not run a fresh APK build.

## Source and license

Built on OmniBot's Android Kotlin/Flutter architecture. [LICENSE](LICENSE) defines this project's segmented dual licensing (consult the actual terms; not an unconditional AGPL claim). See [Upstream versions and build differences](docs/third-party/attention-base.md). The separate README.zh-CN.md is the upstream reference, not the current DeepThink feature list.
