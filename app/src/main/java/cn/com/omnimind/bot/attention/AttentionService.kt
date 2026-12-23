package cn.com.omnimind.bot.attention

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import cn.com.omnimind.bot.R
import cn.com.omnimind.bot.activity.MainActivity
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class AttentionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var speech: TextToSpeech? = null
    private var panel: View? = null
    private var countdown: Job? = null
    private var polling: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val state = AttentionStore.snapshot(this)
        channels(this)
        val focus = state.getJSONObject("focus")
        val runningTimer = focus.optString("status") == "running"
        val status = when {
            runningTimer && focus.optString("kind") == "long_break" -> "长休息中"
            runningTimer && focus.optString("kind") == "break" -> "短休息中"
            runningTimer -> "专注中"
            state.optString("mode") in setOf("vacation", "free") -> "仅保留使用统计"
            !AttentionContext.access(this, "app_usage") -> "尚未授权使用情况访问"
            else -> "正在本机分析应用使用情况"
        }
        val notification = base(this, ONGOING, "DeepThink", status).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(action(this, "完全暂停", AttentionReceiver.PAUSE))
        if (runningTimer) {
            notification.setWhen(focus.getLong("endAt")).setUsesChronometer(true)
                .setChronometerCountDown(true).setShowWhen(true)
                .addAction(action(this, "暂停计时", AttentionReceiver.PAUSE_TIMER))
        }
        if (Build.VERSION.SDK_INT >= 31) notification.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        try {
            startForeground(SERVICE_ID, notification.build())
        } catch (_: RuntimeException) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!wanted(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        instance = this
        if (!AttentionStore.mayNudge(this) || !AttentionStore.mayMonitor(this)) silence()
        if (polling?.isActive != true) polling = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val c = this@AttentionService
                runCatching {
                    val mode = AttentionStore.mode(c)
                    if (mode != AttentionContext.prefs(c).getString("appliedMode", "normal")) AttentionBridge.onChanged(c)
                    val due = AttentionStore.nextWakeAt(c)
                    if (due > 0 && due <= System.currentTimeMillis() + 50) {
                        deliverTick(c)
                        AttentionBridge.onChanged(c)
                    }
                    AttentionCompanion.onTick(c)
                    if (AttentionStore.mayMonitor(c) && AttentionContext.interactive(c)) inspect()
                }
                // A read can settle the last timer. Consume its pending alert before stopping.
                if (!wanted(c)) {
                    deliverTick(c)
                    break
                }
                val interval = if (AttentionContext.interactive(c)) 5000L else 30_000L
                val next = AttentionStore.nextWakeAt(c)
                delay(if (next > 0) (next - System.currentTimeMillis()).coerceIn(100L, interval) else interval)
            }
            if (isActive) stopSelf()
        }
        return START_STICKY
    }

    private fun inspect() {
        val usage = AttentionContext.read(this, false)
        if (!AttentionStore.mayNudge(this) || usage.pkg == packageName || usage.pkg.isEmpty()) return
        val state = AttentionStore.snapshot(this)
        val rules = state.getJSONObject("rules")
        val focus = state.getJSONObject("focus")
        fun contains(list: JSONArray) = (0 until list.length()).any { list.optString(it) == usage.pkg }
        val sample = AttentionPolicy.Sample(
            usage.pkg, usage.seconds / 60, usage.switches,
            focus.optString("status") == "running" && focus.optString("kind") == "work",
            focus.optLong("minutes") - focus.optLong("remainingMs") / 60_000,
            focus.optString("title"), rules.getJSONObject("purposes").optString(usage.pkg),
            contains(rules.getJSONArray("allow")), contains(rules.getJSONArray("distract")),
            rules.getInt("limit"), rules.getInt("switches"), usage.seconds,
            rules.getInt("level") == 4, AttentionContext.interruptions(this)
        )
        AttentionPolicy.suggest(sample)?.let { nudge(this, it, AttentionContext.name(this, usage.pkg)) }
    }

    private fun present(text: String, level: Int) {
        if (!AttentionStore.mayMonitor(this) || !AttentionStore.mayNudge(this)) return
        if (level == 2) {
            val speaker = speech
            if (speaker != null) speaker.speak(text, TextToSpeech.QUEUE_FLUSH, null, "attention")
            else speech = TextToSpeech(applicationContext) { result ->
                scope.launch {
                    if (result == TextToSpeech.SUCCESS && AttentionStore.mayNudge(this@AttentionService) &&
                        AttentionStore.mayMonitor(this@AttentionService)) {
                        speech?.language = Locale.SIMPLIFIED_CHINESE
                        speech?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "attention")
                    }
                }
            }
        }
        if (level >= 3 && Settings.canDrawOverlays(this) && AttentionContext.interactive(this)) {
            runCatching { overlay(text, level == 4) }
        }
    }

    private fun overlay(message: String, strict: Boolean) {
        dismiss()
        val windows = getSystemService(WindowManager::class.java) ?: return
        fun dp(v: Int) = (resources.displayMetrics.density * v).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(14))
            background = GradientDrawable().apply { setColor(Color.rgb(241, 248, 244)); cornerRadius = dp(24).toFloat() }
            elevation = dp(8).toFloat()
        }
        fun label(s: String) = TextView(this).apply {
            text = s
            textSize = 17f
            setTextColor(Color.rgb(24, 54, 45))
            box.addView(this)
        }
        label(message)
        val timer = label("")
        fun button(title: String, click: () -> Unit) = Button(this).apply {
            text = title
            setOnClickListener { dismiss(); click() }
            box.addView(this)
        }
        button("回到 DeepThink") { runCatching { open(this).send() } }
        val ignore = button("这次忽略") { }
        button("误判，15 分钟内不再提醒") { AttentionReceiver.action(this, AttentionReceiver.LATER).send() }
        button("完全暂停") { AttentionReceiver.action(this, AttentionReceiver.PAUSE).send() }
        val params = WindowManager.LayoutParams(
            minOf(dp(360), resources.displayMetrics.widthPixels - dp(32)), WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = if (strict) Gravity.CENTER else Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = if (strict) 0 else dp(22) }
        windows.addView(box, params)
        panel = box
        countdown = scope.launch {
            ignore.isEnabled = !strict
            for (seconds in (if (strict) 10 else 5) downTo 1) {
                if (!AttentionStore.mayNudge(this@AttentionService) || !AttentionContext.interactive(this@AttentionService)) {
                    dismiss()
                    return@launch
                }
                timer.text = seconds.toString() + if (strict) " 秒后可忽略" else " 秒后自动关闭"
                delay(1000)
            }
            if (strict) {
                timer.text = "接下来做什么，由你决定。"
                ignore.isEnabled = true
                delay(15_000)
            }
            dismiss()
        }
    }

    private fun dismiss() {
        countdown?.cancel()
        panel?.let { runCatching { getSystemService(WindowManager::class.java)?.removeView(it) } }
        panel = null
    }

    private fun silence() {
        speech?.stop()
        dismiss()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        scope.cancel()
        silence()
        speech?.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val SERVICE_ID = 58041
        private const val ALERT_ID = 58042
        private const val TIMER_ID = 58043
        private const val REMINDER_ID = 58044
        private const val ONGOING = "attention_status"
        private const val ALERTS = "attention_prompts"
        @Volatile private var instance: AttentionService? = null
        val running get() = instance != null

        private fun wanted(c: Context) = AttentionStore.mayMonitor(c) ||
            AttentionStore.snapshot(c).getJSONObject("focus").optString("status") == "running"

        fun refresh(c: Context) {
            val intent = Intent(c, AttentionService::class.java)
            if (!AttentionStore.mayNudge(c) || !AttentionStore.mayMonitor(c)) {
                c.getSystemService(NotificationManager::class.java)?.cancel(ALERT_ID)
                instance?.let { it.scope.launch { it.silence() } }
            }
            if (AttentionStore.mode(c) !in setOf("normal", "manual")) {
                c.getSystemService(NotificationManager::class.java)?.apply {
                    cancel(TIMER_ID)
                    cancel(REMINDER_ID)
                }
            }
            if (wanted(c)) {
                // A background start denied by Android leaves serviceRunning false.
                runCatching { c.startForegroundService(intent) }
            } else {
                c.stopService(intent)
            }
        }

        private fun channels(c: Context) {
            c.getSystemService(NotificationManager::class.java)?.createNotificationChannels(listOf(
                NotificationChannel(ONGOING, "专注与守护状态", NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(ALERTS, "守护与日程提醒", NotificationManager.IMPORTANCE_DEFAULT)
            ))
        }

        private fun open(c: Context) = PendingIntent.getActivity(c, SERVICE_ID,
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        private fun base(c: Context, channel: String, title: String, text: String) =
            Notification.Builder(c, channel).setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
                .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open(c)).setAutoCancel(true)

        private fun action(c: Context, label: String, op: String) =
            Notification.Action.Builder(null, label, AttentionReceiver.action(c, op)).build()

        fun nudge(c: Context, text: String, sourceApp: String = "") {
            if (!AttentionStore.mayMonitor(c) || !AttentionStore.record(c, text) || !AttentionStore.mayNudge(c)) return
            val level = AttentionStore.snapshot(c).getJSONObject("rules").getInt("level")
            if (AttentionBridge.canPost(c)) {
                channels(c)
                val notification = base(c, ALERTS, "DeepThink 提醒", text)
                    .addAction(action(c, "稍后提醒", AttentionReceiver.LATER))
                    .addAction(action(c, "完全暂停", AttentionReceiver.PAUSE))
                if (AttentionStore.mayNudge(c)) runCatching {
                    c.getSystemService(NotificationManager::class.java)?.notify(ALERT_ID, notification.build())
                }
            }
            instance?.let { it.scope.launch { it.present(text, level) } }
            if (sourceApp.isNotEmpty()) {
                AttentionCompanion.onDistractionEvent(c, sourceApp, text)
            }
        }

        internal fun timerChannel(c: Context, mode: String): String {
            val selected = mode.takeIf { it in AttentionPomodoro.alertModes } ?: "both"
            val id = "attention_timer_" + selected
            val title = when (selected) {
                "sound" -> "计时到点 · 提示音"
                "vibrate" -> "计时到点 · 振动"
                "silent" -> "计时到点 · 静音"
                else -> "计时到点 · 提示音与振动"
            }
            val channel = NotificationChannel(id, title,
                if (selected == "silent") NotificationManager.IMPORTANCE_LOW else NotificationManager.IMPORTANCE_HIGH)
            val sound = if (selected == "both" || selected == "sound") {
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            } else null
            channel.setSound(sound, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT).build())
            val vibrates = selected == "both" || selected == "vibrate"
            if (vibrates) channel.vibrationPattern = longArrayOf(0, 180, 100, 220)
            channel.enableVibration(vibrates)
            c.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
            return id
        }

        fun deliverTick(c: Context) {
            val tick = AttentionStore.tick(c)
            val focusEnd = tick?.timers?.lastOrNull { it.kind == "work" }
            if (tick != null && AttentionBridge.canPost(c) && AttentionStore.mode(c) in setOf("normal", "manual")) {
                channels(c)
                val manager = c.getSystemService(NotificationManager::class.java)
                if (tick.timers.isNotEmpty()) {
                    var text = tick.timers.joinToString("\n") { it.text() }
                    if (focusEnd != null && AttentionContext.enabled(c, "notifications")) {
                        val local = JSONObject()
                        AttentionContext.local(c, local)
                        text += "\n" + local.optString("digest")
                    }
                    val snapshot = AttentionStore.snapshot(c)
                    val channel = timerChannel(c, snapshot.getJSONObject("pomodoro").getString("alert"))
                    val alert = base(c, channel, "番茄钟到点", text)
                    if (snapshot.getJSONObject("focus").optString("status") == "running") {
                        alert.addAction(action(c, "暂停计时", AttentionReceiver.PAUSE_TIMER))
                    }
                    if (AttentionStore.mode(c) in setOf("normal", "manual")) runCatching {
                        manager?.notify(TIMER_ID, alert.build())
                    }
                }
                tick.reminders?.let { reminders ->
                    if (AttentionStore.mode(c) in setOf("normal", "manual")) runCatching {
                        manager?.notify(REMINDER_ID, base(c, ALERTS, "DeepThink 提醒", reminders).build())
                    }
                }
            }
            if (focusEnd != null) {
                AttentionCompanion.onFocusCompleteEvent(c, focusEnd.title, focusEnd.minutes.takeIf { it > 0 } ?: 25)
            }
            AttentionCompanion.onTick(c)
        }
    }
}
