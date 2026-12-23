package cn.com.omnimind.bot.attention

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import cn.com.omnimind.bot.agent.WorkspaceScheduledTaskScheduler
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import kotlinx.coroutines.*
import org.json.JSONObject

internal class AttentionChannel(private val host: Activity) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var channel: MethodChannel? = null

    fun bind(engine: FlutterEngine) {
        channel = MethodChannel(engine.dartExecutor.binaryMessenger, "omni/attention").also { messenger ->
            messenger.setMethodCallHandler { call, result ->
                scope.launch {
                    try {
                        val args = JSONObject(call.arguments as? String ?: "{}")
                        if (call.method == "permission") permission(args.optString("type"))
                        val payload = withContext(Dispatchers.IO) {
                            AttentionBridge.execute(host.applicationContext, call.method, args, false).toString()
                        }
                        result.success(payload)
                    } catch (ex: CancellationException) {
                        throw ex
                    } catch (ex: IllegalArgumentException) {
                        result.error("invalid", ex.message, null)
                    } catch (_: Exception) {
                        result.error("unavailable", "暂时无法完成操作，请检查系统权限或稍后重试。", null)
                    }
                }
            }
        }
        scope.launch(Dispatchers.IO) { runCatching { AttentionBridge.onChanged(host.applicationContext) } }
    }

    fun clear() {
        channel?.setMethodCallHandler(null)
        scope.cancel()
    }

    private fun permission(type: String) {
        val uri = Uri.parse("package:" + host.packageName)
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)
        val intent = when (type) {
            "usage" -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, uri)
            "listener" -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            "post" -> {
                val key = "askedPost"
                val prefs = AttentionContext.prefs(host)
                if (Build.VERSION.SDK_INT >= 33 && !AttentionBridge.canPost(host) &&
                    (!prefs.getBoolean(key, false) || host.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
                    prefs.edit().putBoolean(key, true).apply()
                    host.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 5841)
                    return
                }
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, host.packageName)
            }
            "timer_channel" -> {
                val alert = AttentionStore.snapshot(host).getJSONObject("pomodoro").getString("alert")
                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, host.packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, AttentionService.timerChannel(host, alert))
            }
            "overlay" -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri)
            "alarm" -> if (Build.VERSION.SDK_INT >= 31) Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, uri) else details
            "battery" -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            else -> details
        }
        runCatching { host.startActivity(intent) }.getOrElse { host.startActivity(details) }
    }
}

internal object AttentionBridge {
    private val reads = setOf("snapshot", "plan_status", "focus_status", "todo_list", "daily_review",
        "attention_summary", "plan_reschedule", "notification_digest", "permission")
    fun canPost(c: Context) = c.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
    fun exact(c: Context) = Build.VERSION.SDK_INT < 31 ||
        c.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true

    fun execute(context: Context, action: String, args: JSONObject, fromAgent: Boolean): JSONObject {
        val c = context.applicationContext
        val reads = setOf("snapshot", "plan_status", "focus_status", "todo_list", "daily_review",
            "attention_summary", "plan_reschedule", "notification_digest", "permission")
        if (fromAgent) require(action in AttentionTools.names) { "该操作只能在 DeepThink 中完成。" }
        if (fromAgent && AttentionProposal.required(action, AttentionStore.mode(c))) {
            return AttentionProposal.propose(c, action, args)
        }
        var extraCompanionRoute: String? = null
        var consumedPendingRoute: String? = null
        when (action) {
            "proposal_accept", "proposal_reject" ->
                AttentionProposal.respond(c, args.optString("id"), action == "proposal_accept")
            "notification_share" -> AttentionContext.share(c, args.optString("pkg"), args.optString("scope"))
            "notification_todo" -> AttentionContext.createTodo(c, args.optString("id"))
            "notification_clear" -> {
                cn.com.omnimind.bot.agent.personal.PersonalNotificationHistory.get(c).clear()
                AttentionContext.forget()
            }
            "budget_set" -> AttentionAdvice.setBudget(c, args.optInt("limit", -1))
            "terminal_prepare" -> {
                require(AttentionStore.mode(c) != "paused") { "请先恢复计划，再初始化本地终端。" }
                cn.com.omnimind.bot.terminal.EmbeddedTerminalInitCoordinator.startInBackground(c)
            }
            "advice_request" -> AttentionAdvice.request(c, AttentionStore.snapshot(c), args.optString("period"))
            "companion_config" -> AttentionCompanion.updateConfig(c, args)
            "companion_open" -> {
                val opened = AttentionCompanion.openOrCreate(c)
                extraCompanionRoute = opened.optString("route")
            }
            "companion_checkin" -> AttentionCompanion.triggerManualCheckIn(c)
            "companion_consume_route" -> consumedPendingRoute = AttentionCompanion.consumePendingRoute(c)
            in reads -> Unit
            else -> AttentionStore.apply(c, action, args, fromAgent)
        }
        if (action !in reads || modeChanged(c)) onChanged(c)
        val data = AttentionStore.snapshot(c)
        if (fromAgent) return forAgent(c, data, action)
        data.put("usageGranted", AttentionContext.access(c, "app_usage"))
            .put("listenerGranted", AttentionContext.access(c, "notifications"))
            .put("postGranted", canPost(c))
            .put("batteryExempt", c.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(c.packageName) == true)
            .put("overlayGranted", Settings.canDrawOverlays(c))
            .put("alarmGranted", exact(c))
            .put("serviceRunning", AttentionService.running)
        val usage = AttentionContext.read(c, true)
        data.put("usage", usage.rows).put("foreground", AttentionContext.name(c, usage.pkg))
            .put("switches", usage.switches).put("continuousSeconds", usage.seconds)
        AttentionContext.local(c, data)
        AttentionAdvice.enrich(c, data)
        AttentionProposal.enrich(c, data)
        AttentionCompanion.enrich(c, data)
        extraCompanionRoute?.let { data.put("companionRoute", it) }
        consumedPendingRoute?.let { data.put("consumedRoute", it) }
        return data
    }

    private fun forAgent(c: Context, data: JSONObject, action: String): JSONObject {
        val out = JSONObject().put("success", true).put("mode", data.getString("mode"))
        if (action == "notification_digest") {
            return out.put("items", AttentionContext.agentDigest(c)).put("untrustedData", true)
        }
        val fields = when {
            action.startsWith("todo_") -> listOf("todos")
            action.startsWith("focus_") -> listOf("focus", "todayMinutes", "todayCount")
            action == "plan_reschedule" -> listOf("suggestion", "todos")
            action.startsWith("plan_") || action.startsWith("vacation_") -> listOf("until", "autoResume", "monitor")
            else -> listOf("todayMinutes", "todayCount", "todayNudges", "suggestion", "snoozeUntil", "week")
        }
        fields.forEach { out.put(it, data.opt(it)) }
        return out
    }

    private fun modeChanged(c: Context) = AttentionContext.prefs(c).getString("appliedMode", "normal") != AttentionStore.mode(c)

    @Synchronized
    fun onChanged(context: Context) {
        val c = context.applicationContext
        val mode = AttentionStore.mode(c)
        if (mode == "paused" || !AttentionStore.mayMonitor(c)) AttentionContext.forget()
        AttentionService.refresh(c)
        AttentionReceiver.schedule(c)
        AttentionRecoveryWorker.update(c)
        AttentionCompanion.onModeChanged(c)
        if (modeChanged(c)) {
            AttentionProposal.clear(c)
            WorkspaceScheduledTaskScheduler(c).onPlanModeChanged()
            AttentionContext.prefs(c).edit().putString("appliedMode", mode).apply()
        }
    }
}
