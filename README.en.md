# DeepThink · Android focus and attention assistant

[简体中文](README.md) · [Upstream Chinese documentation (OmniBot)](README.zh-CN.md)

DeepThink combines Pomodoro sessions, task lists, optional attention monitoring and a configurable AI assistant, designed for study, work and deliberate breaks. Start a session from a task, take a longer break after four sessions, and suspend plans when needed.

[User guide (Chinese)](docs/留心使用指南.md) · [Issues](https://github.com/ksda9001/tomato_clock/issues)

<p>
  <img src="docs/pic/deepthink-focus.png" width="230" alt="Focus timer, four-session progress and vacation control">
  <img src="docs/pic/deepthink-settings.png" width="230" alt="Timer settings, durations and notification choices">
</p>

## Who it is for / first five minutes

Use DeepThink when you want to control your own focus rhythm, not when you want an enforced device lock. Try the sample task “Review notes”:

1. In Tasks → Add, enter “Review notes” with a 25-minute estimate and press its play button.
2. Today displays the remaining time and round. After the alert, choose whether to mark the task complete. Ending early keeps actual minutes, not a completed round.
3. Choose Manual plan in Today → Plans and rhythm; each scheduled task asks whether to run or skip. No confirmation means no execution.
4. For a break from plans, choose Vacation. To halt active background collection as well, use Full pause.

| Mode | Scheduled executions | Background collection/reminders | Timer |
| --- | --- | --- | --- |
| Automatic | Runs when due if enabled | As authorized | Normal |
| Manual | Explicit confirmation each time | As authorized | Normal |
| Free | No proactive plan runs | No proactive prompts | Manual |
| Vacation | Stopped | Authorized guard may collect; proactive alerts stop | Frozen |
| Full pause | Stopped | Guard, app sampling and notification recording stop | Frozen |

Expiry restores the previous plan mode. Resume the frozen timer manually; missed tasks do not replay. External services and already-submitted requests must be checked in their own service.

## Optional models and speech

In Agent → Models and providers, select your own authorized service. Enter the provider's actual Base URL (placeholder: `https://api.example.com/v1`), API key and model ID (placeholder: `your-model-id`). Select the model and try “Create a task for tomorrow.” Never commit credentials. The timer does not require a model. Configure transcription and speech synthesis separately and grant microphone access if needed; their provider may process transmitted text or audio. Reviews and companion events have separate limits/cooldowns; raw notifications are not sent to the companion model by default.

## Troubleshooting

- No timer alert: check Android notification channels, optional exact alarms, Do Not Disturb and battery rules. Some phones require restarting the guard; reopening Today can recalibrate time.
- AI connection failure: check the provider URL, model, permissions, balance and network before changing local task data.
- Upgrade fails: the signing key may differ. Preserve the installed app/data; check the APK signature and SHA-256 using the [user guide](docs/留心使用指南.md). Do not uninstall merely to work around signing.
- Validate model calls, vacation/full pause and ColorOS scheduling on your own test device. These source/guide-based docs do not represent a new APK build or on-device test.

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
