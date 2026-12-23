package cn.com.omnimind.bot.attention

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import cn.com.omnimind.baselib.database.DatabaseHelper
import cn.com.omnimind.baselib.llm.ModelProviderConfigStore
import cn.com.omnimind.baselib.llm.SceneModelBindingStore
import cn.com.omnimind.bot.R
import cn.com.omnimind.bot.activity.MainActivity
import cn.com.omnimind.bot.agent.WorkspaceMemoryService
import cn.com.omnimind.bot.agent.runtime.AcpAgentProfileStore
import cn.com.omnimind.bot.agent.runtime.AgentRuntimeManager
import cn.com.omnimind.bot.webchat.ConversationDomainService
import cn.com.omnimind.bot.webchat.FlutterChatSyncBridge
import cn.com.omnimind.bot.webchat.WebAgentRunBridge
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONObject

/**
 * Coordinates the single continuous companion conversation ("Dot" experience)
 * on top of the existing canonical ACP runtime (`WebAgentRunBridge` -> `session/prompt`).
 */
internal object AttentionCompanion {
    private const val COMPANION_CHANNEL = "attention_companion"
    private const val COMPANION_NOTIFY_ID = 58044
    private const val KEY_CONV_ID = "companion_conversation_id"
    private const val KEY_CONFIG = "companion_config_json"
    private const val KEY_STATE = "companion_state_json"
    private const val KEY_LAST_AT = "companion_last_at"
    private const val KEY_LAST_TRIGGER = "companion_last_trigger"
    private const val KEY_LAST_TEXT = "companion_last_text"
    private const val KEY_LAST_ERROR = "companion_last_error"
    private const val KEY_PENDING_ROUTE = "companion_pending_route"

    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    private val configLock = Any()

    @Volatile
    private var runBridge: WebAgentRunBridge? = null

    private fun bridge(context: Context): WebAgentRunBridge {
        val existing = runBridge
        if (existing != null) return existing
        return synchronized(this) {
            runBridge ?: WebAgentRunBridge(
                context = context.applicationContext,
                manager = AgentRuntimeManager.getInstance(context.applicationContext),
                eventListenerKey = "attention_companion",
            ).also { runBridge = it }
        }
    }

    fun companionConversationId(context: Context): Long? {
        val id = AttentionContext.prefs(context).getLong(KEY_CONV_ID, 0L)
        return id.takeIf { it > 0L }
    }

    fun companionRoute(conversationId: Long): String =
        "/home/chat?conversationId=$conversationId&mode=agent&agentId=${AcpAgentProfileStore.XIAOWAN_AGENT_ID}"

    fun recordPendingRoute(context: Context, route: String?) {
        val prefs = AttentionContext.prefs(context).edit()
        if (route.isNullOrBlank()) prefs.remove(KEY_PENDING_ROUTE)
        else prefs.putString(KEY_PENDING_ROUTE, route.trim())
        prefs.apply()
    }

    fun consumePendingRoute(context: Context): String? {
        val prefs = AttentionContext.prefs(context)
        val value = prefs.getString(KEY_PENDING_ROUTE, null)?.trim()?.takeIf { it.isNotEmpty() }
        if (value != null) prefs.edit().remove(KEY_PENDING_ROUTE).apply()
        return value
    }

    fun readConfig(context: Context): CompanionConfig = synchronized(configLock) {
        val raw = AttentionContext.prefs(context).getString(KEY_CONFIG, null) ?: return CompanionConfig()
        return runCatching { json.decodeFromString<CompanionConfig>(raw).normalized() }.getOrDefault(CompanionConfig())
    }

    fun defaultReasoningEffort(context: Context): String =
        readConfig(context.applicationContext).reasoningEffort

    private fun writeConfig(context: Context, config: CompanionConfig) = synchronized(configLock) {
        AttentionContext.prefs(context).edit()
            .putString(KEY_CONFIG, json.encodeToString(config.normalized()))
            .apply()
    }

    private fun readState(context: Context): CompanionState = synchronized(configLock) {
        val raw = AttentionContext.prefs(context).getString(KEY_STATE, null) ?: return CompanionState()
        return runCatching { json.decodeFromString<CompanionState>(raw) }.getOrDefault(CompanionState())
    }

    private fun writeState(context: Context, state: CompanionState) = synchronized(configLock) {
        AttentionContext.prefs(context).edit()
            .putString(KEY_STATE, json.encodeToString(state))
            .apply()
    }

    fun isModelReady(): Boolean {
        val binding = SceneModelBindingStore.getBinding("scene.dispatch.model") ?: return false
        if (binding.providerProfileId.isBlank() || binding.modelId.isBlank()) return false
        val profile = ModelProviderConfigStore.getProfile(binding.providerProfileId) ?: return false
        return profile.baseUrl.isNotBlank()
    }

    fun nextWakeAt(context: Context): Long {
        val config = readConfig(context)
        val state = readState(context)
        val snapshot = AttentionStore.snapshot(context)
        val mode = snapshot.optString("mode", "normal")
        val snoozeUntil = snapshot.optLong("snoozeUntil", 0L)
        return CompanionPolicy.nextCheckInAt(
            config = config,
            state = state,
            mode = mode,
            snoozeUntil = snoozeUntil,
            nowWall = System.currentTimeMillis(),
            zone = ZoneId.systemDefault(),
        )
    }

    fun wantsBackgroundWake(context: Context): Boolean {
        val config = readConfig(context)
        return config.enabled && AttentionStore.mode(context) in setOf("normal", "manual")
    }

    fun onModeChanged(context: Context) {
        val mode = AttentionStore.mode(context)
        if (mode !in setOf("normal", "manual")) {
            context.getSystemService(NotificationManager::class.java)?.cancel(COMPANION_NOTIFY_ID)
        }
    }

    fun updateConfig(context: Context, args: JSONObject) {
        val c = context.applicationContext
        val current = readConfig(c)
        val updated = current.copy(
            enabled = if (args.has("enabled")) args.optBoolean("enabled", current.enabled) else current.enabled,
            dailyCap = if (args.has("dailyCap")) args.optInt("dailyCap", current.dailyCap) else current.dailyCap,
            cooldownMinutes = if (args.has("cooldownMinutes")) args.optInt("cooldownMinutes", current.cooldownMinutes) else current.cooldownMinutes,
            morningHour = if (args.has("morningHour")) args.optInt("morningHour", current.morningHour) else current.morningHour,
            middayHour = if (args.has("middayHour")) args.optInt("middayHour", current.middayHour) else current.middayHour,
            eveningHour = if (args.has("eveningHour")) args.optInt("eveningHour", current.eveningHour) else current.eveningHour,
            onDistraction = if (args.has("onDistraction")) args.optBoolean("onDistraction", current.onDistraction) else current.onDistraction,
            onFocusComplete = if (args.has("onFocusComplete")) args.optBoolean("onFocusComplete", current.onFocusComplete) else current.onFocusComplete,
            onUrgentNotice = if (args.has("onUrgentNotice")) args.optBoolean("onUrgentNotice", current.onUrgentNotice) else current.onUrgentNotice,
            reasoningEffort = if (args.has("reasoningEffort")) {
                CompanionPolicy.normalizeReasoningEffort(args.optString("reasoningEffort", current.reasoningEffort))
            } else {
                current.reasoningEffort
            },
        ).normalized()
        writeConfig(c, updated)
        if (updated.reasoningEffort != current.reasoningEffort) {
            scope.launch { syncCompanionReasoningEffort(c, updated.reasoningEffort) }
        }
        AttentionReceiver.schedule(c)
        AttentionRecoveryWorker.update(c)
    }

    private suspend fun syncCompanionReasoningEffort(context: Context, effort: String) {
        val convId = companionConversationId(context) ?: return
        val binding = runCatching { DatabaseHelper.getAgentSessionBindingByConversationId(convId) }.getOrNull() ?: return
        val sessionId = binding.threadId.takeIf { it.isNotBlank() } ?: return
        runCatching {
            val store = AcpAgentProfileStore(context)
            val saved = store.sessionConfiguration(sessionId).toMutableMap()
            saved["reasoning_effort"] = effort
            saved["acp.config:reasoning_effort"] = JsonPrimitive(effort).toString()
            store.saveSessionConfiguration(sessionId, saved)
        }
        if (runCatching { isModelReady() }.getOrDefault(false)) {
            runCatching {
                AgentRuntimeManager.getInstance(context).handleMethod(
                    "session/set_config_option",
                    mapOf(
                        "sessionId" to sessionId,
                        "conversationId" to convId,
                        "agentId" to AcpAgentProfileStore.XIAOWAN_AGENT_ID,
                        "configId" to "reasoning_effort",
                        "value" to effort,
                    ),
                )
            }
        }
    }

    fun enrich(context: Context, target: JSONObject) {
        val prefs = AttentionContext.prefs(context)
        val config = readConfig(context)
        val state = readState(context)
        val today = Instant.ofEpochMilli(System.currentTimeMillis()).atZone(ZoneId.systemDefault()).toLocalDate().toString()
        val obj = JSONObject()
            .put("enabled", config.enabled)
            .put("modelReady", runCatching { isModelReady() }.getOrDefault(false))
            .put("conversationId", companionConversationId(context) ?: 0L)
            .put("dailyCap", config.dailyCap)
            .put("dailyUsed", CompanionPolicy.effectiveUsedCount(state, today))
            .put("cooldownMinutes", config.cooldownMinutes)
            .put("morningHour", config.morningHour)
            .put("middayHour", config.middayHour)
            .put("eveningHour", config.eveningHour)
            .put("onDistraction", config.onDistraction)
            .put("onFocusComplete", config.onFocusComplete)
            .put("onUrgentNotice", config.onUrgentNotice)
            .put("reasoningEffort", config.reasoningEffort)
            .put("lastAt", prefs.getLong(KEY_LAST_AT, 0L))
            .put("lastTrigger", prefs.getString(KEY_LAST_TRIGGER, "").orEmpty())
            .put("lastText", prefs.getString(KEY_LAST_TEXT, "").orEmpty())
            .put("lastError", prefs.getString(KEY_LAST_ERROR, "").orEmpty())
            .put("running", running.get())
            .put("pendingRoute", prefs.getString(KEY_PENDING_ROUTE, "").orEmpty())
        target.put("companion", obj)
    }

    fun openOrCreate(context: Context): JSONObject {
        val c = context.applicationContext
        val convId = runBlocking { ensureCompanionConversation(c) }
        return JSONObject()
            .put("conversationId", convId)
            .put("route", companionRoute(convId))
    }

    suspend fun ensureCompanionConversation(context: Context): Long {
        val c = context.applicationContext
        val prefs = AttentionContext.prefs(c)
        val existingId = prefs.getLong(KEY_CONV_ID, 0L)
        if (existingId > 0L) {
            val existing = runCatching { DatabaseHelper.getConversationById(existingId) }.getOrNull()
            if (existing != null && !existing.isArchived) {
                return existing.id
            }
        }
        val created = ConversationDomainService(c).createConversation(
            title = "DeepThink · 陪伴对话",
            mode = "agent",
            agentId = AcpAgentProfileStore.XIAOWAN_AGENT_ID,
        )
        val newId = requireNotNull(created["id"] as? Number).toLong()
        prefs.edit().putLong(KEY_CONV_ID, newId).apply()
        return newId
    }

    fun buildRuntimeContextMessage(context: Context, memoryService: WorkspaceMemoryService): String {
        val raw = AttentionStore.snapshot(context)
        val focus = raw.optJSONObject("focus")
        val todosArray = raw.optJSONArray("todos")
        val todos = buildList {
            if (todosArray != null) {
                for (i in 0 until todosArray.length()) {
                    val item = todosArray.optJSONObject(i) ?: continue
                    add(
                        CompanionTodoSummary(
                            title = item.optString("title", ""),
                            done = item.optBoolean("done", false),
                            priority = item.optInt("priority", 2),
                            minutes = item.optInt("minutes", 25),
                        ),
                    )
                }
            }
        }
        val snapshot = CompanionContextSnapshot(
            mode = raw.optString("mode", "normal"),
            focusStatus = focus?.optString("status", "idle") ?: "idle",
            focusTitle = focus?.optString("title", "").orEmpty(),
            focusMinutes = focus?.optInt("minutes", 25) ?: 25,
            todayMinutes = raw.optInt("todayMinutes", 0),
            todayCount = raw.optInt("todayCount", 0),
            todayNudges = raw.optInt("todayNudges", 0),
            todos = todos,
        )
        val longTerm = runCatching { memoryService.readLongTermMemory() }.getOrDefault("")
        val todayMem = runCatching { memoryService.readDailyMemory() }.getOrDefault("")
        return CompanionPolicy.buildCompanionContextBlock(
            longTermMemory = longTerm,
            todayMemory = todayMem,
            snapshot = snapshot,
        )
    }

    fun triggerManualCheckIn(context: Context) {
        val c = context.applicationContext
        require(AttentionStore.mode(c) != "paused") { "当前已完全暂停，请先恢复计划再发起对话。" }
        require(isModelReady()) { "请先在「模型与服务商」配置 DeepSeek 或 GLM 等模型，再开启 AI 陪伴。" }
        require(!running.get()) { "伙伴正在回复上一条消息，请稍候。" }
        launchTrigger(
            context = c,
            triggerKey = CompanionEvent.MANUAL.key,
            label = CompanionEvent.MANUAL.label,
            detail = "",
            slot = null,
            countsAgainstQuota = false,
            persistMemory = false,
        )
    }

    fun onTick(context: Context) {
        val c = context.applicationContext
        val config = readConfig(c)
        if (!config.enabled) return
        val state = readState(c)
        val snapshot = AttentionStore.snapshot(c)
        val mode = snapshot.optString("mode", "normal")
        val suppressedThrough = AttentionStore.suppressedThrough(c)
        val snoozeUntil = snapshot.optLong("snoozeUntil", 0L)
        val nowWall = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val due = CompanionPolicy.dueScheduledSlot(
            config = config,
            state = state,
            mode = mode,
            suppressedThrough = suppressedThrough,
            snoozeUntil = snoozeUntil,
            nowWall = nowWall,
            zone = zone,
        ) ?: return

        when (due.decision) {
            SlotDecision.CONSUME_SILENT -> {
                writeState(c, CompanionPolicy.markSlotConsumed(state, due.slot, due.date))
                AttentionReceiver.schedule(c)
            }
            SlotDecision.NOTIFY_ONLY -> {
                writeState(c, CompanionPolicy.markSlotConsumed(state, due.slot, due.date))
                AttentionReceiver.schedule(c)
                if (AttentionBridge.canPost(c)) {
                    scope.launch {
                        val convId = runCatching { ensureCompanionConversation(c) }.getOrNull() ?: return@launch
                        postNotification(
                            c = c,
                            convId = convId,
                            title = "DeepThink · ${due.slot.label}",
                            text = "现在是手动计划模式，未自动调用模型。点此打开陪伴对话聊聊吧。",
                        )
                    }
                }
            }
            SlotDecision.RUN_AI -> {
                if (!runCatching { isModelReady() }.getOrDefault(false)) {
                    writeState(c, CompanionPolicy.markSlotConsumed(state, due.slot, due.date))
                    AttentionReceiver.schedule(c)
                    return
                }
                if (running.get()) return
                launchTrigger(
                    context = c,
                    triggerKey = due.slot.key,
                    label = due.slot.label,
                    detail = "",
                    slot = due.slot,
                    countsAgainstQuota = true,
                    persistMemory = due.slot != CompanionSlot.MIDDAY,
                )
            }
        }
    }

    fun onDistractionEvent(context: Context, appName: String, ruleText: String) {
        val detail = listOf(appName.trim(), ruleText.trim()).filter { it.isNotEmpty() }.joinToString(" - ")
        maybeLaunchEvent(context, CompanionEvent.DISTRACTION, detail, persistMemory = false)
    }

    fun onFocusCompleteEvent(context: Context, focusTitle: String, minutes: Int) {
        val detail = if (focusTitle.isNotBlank()) "「$focusTitle」$minutes 分钟" else "$minutes 分钟专注"
        maybeLaunchEvent(context, CompanionEvent.FOCUS_COMPLETE, detail, persistMemory = true)
    }

    fun onUrgentNoticeEvent(context: Context) {
        // Never forward raw notification titles or bodies into the companion prompt.
        maybeLaunchEvent(context, CompanionEvent.URGENT_NOTICE, "", persistMemory = false)
    }

    private fun maybeLaunchEvent(
        context: Context,
        event: CompanionEvent,
        detail: String,
        persistMemory: Boolean,
    ) {
        val c = context.applicationContext
        val config = readConfig(c)
        val state = readState(c)
        val snapshot = AttentionStore.snapshot(c)
        val mode = snapshot.optString("mode", "normal")
        val snoozeUntil = snapshot.optLong("snoozeUntil", 0L)
        val nowWall = System.currentTimeMillis()
        if (!CompanionPolicy.canRunEvent(config, state, event, mode, snoozeUntil, nowWall, ZoneId.systemDefault())) {
            return
        }
        if (!runCatching { isModelReady() }.getOrDefault(false)) return
        if (running.get()) return
        launchTrigger(
            context = c,
            triggerKey = event.key,
            label = event.label,
            detail = detail,
            slot = null,
            countsAgainstQuota = true,
            persistMemory = persistMemory,
        )
    }

    private fun launchTrigger(
        context: Context,
        triggerKey: String,
        label: String,
        detail: String,
        slot: CompanionSlot?,
        countsAgainstQuota: Boolean,
        persistMemory: Boolean,
    ) {
        if (!running.compareAndSet(false, true)) return
        val c = context.applicationContext
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toString()
        scope.launch {
            try {
                val convId = ensureCompanionConversation(c)
                val runBridge = bridge(c)
                if (runBridge.hasActiveRun(convId)) return@launch

                // Consume slot/quota before invoking the network so a failed request never loops.
                if (countsAgainstQuota) {
                    val current = readState(c)
                    val updated = CompanionPolicy.recordRun(current, today, now, slot)
                    writeState(c, updated)
                    if (slot != null) AttentionReceiver.schedule(c)
                }

                AttentionContext.prefs(c).edit()
                    .putString(KEY_LAST_TRIGGER, label)
                    .putString(KEY_LAST_ERROR, "")
                    .apply()

                val triggerMessage = CompanionPolicy.buildTriggerMessage(triggerKey, label, detail)
                val taskId = "companion-$triggerKey-$now"
                val effort = readConfig(c).reasoningEffort
                runBridge.startRun(
                    taskId = taskId,
                    conversationId = convId,
                    conversationMode = "agent",
                    userMessage = triggerMessage,
                    attachments = emptyList(),
                    cwd = null,
                    agentId = AcpAgentProfileStore.XIAOWAN_AGENT_ID,
                    effort = effort,
                )

                FlutterChatSyncBridge.dispatchConversationMessagesChanged(
                    conversationId = convId,
                    mode = "agent",
                    reason = "companion_checkin",
                )

                val messages = runCatching {
                    ConversationDomainService(c).listConversationMessages(convId, "agent")
                }.getOrDefault(emptyList())
                val replyText = extractLatestAssistantText(messages)
                if (replyText.isNotBlank()) {
                    val preview = replyText.take(240)
                    AttentionContext.prefs(c).edit()
                        .putLong(KEY_LAST_AT, System.currentTimeMillis())
                        .putString(KEY_LAST_TRIGGER, label)
                        .putString(KEY_LAST_TEXT, preview)
                        .putString(KEY_LAST_ERROR, "")
                        .apply()

                    if (persistMemory && AttentionStore.mode(c) != "paused") {
                        runCatching {
                            val summaryLine = "$label：${preview.replace(Regex("\\s+"), " ").take(120)}"
                            WorkspaceMemoryService(c).appendDailyMemory(summaryLine)
                        }
                    }

                    val modeAfter = AttentionStore.mode(c)
                    val allowsNotify = triggerKey == CompanionEvent.MANUAL.key ||
                        (modeAfter == "normal" && AttentionStore.mayNudge(c))
                    if (allowsNotify && AttentionBridge.canPost(c)) {
                        postNotification(c, convId, "DeepThink · $label", preview)
                    }
                }
            } catch (error: Throwable) {
                AttentionContext.prefs(c).edit()
                    .putString(KEY_LAST_TRIGGER, label)
                    .putString(KEY_LAST_ERROR, (error.message ?: "主动陪伴执行失败").take(140))
                    .apply()
            } finally {
                running.set(false)
            }
        }
    }

    private fun extractLatestAssistantText(messages: List<Map<String, Any?>>): String {
        val candidate = messages.asSequence()
            .filter { msg ->
                val userCode = (msg["user"] as? Number)?.toInt()
                val isError = msg["isError"] == true
                val contentMap = msg["content"] as? Map<*, *>
                val text = contentMap?.get("text")?.toString()?.trim().orEmpty()
                userCode == 2 && !isError && text.isNotEmpty()
            }
            .maxByOrNull { it["createAt"]?.toString().orEmpty() }
            ?: return ""
        val contentMap = candidate["content"] as? Map<*, *>
        return contentMap?.get("text")?.toString()?.trim().orEmpty()
    }

    private fun ensureChannel(c: Context) {
        c.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(
                COMPANION_CHANNEL,
                "DeepThink 主动消息",
                NotificationManager.IMPORTANCE_DEFAULT,
            )
        )
    }

    private fun postNotification(c: Context, convId: Long, title: String, text: String) {
        ensureChannel(c)
        val openIntent = Intent(c, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra("route", companionRoute(convId))
            putExtra("needClear", false)
            putExtra("attention_companion_open", true)
        }
        val pendingOpen = PendingIntent.getActivity(
            c,
            COMPANION_NOTIFY_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(c, COMPANION_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(pendingOpen)
            .setAutoCancel(true)
            .addAction(Notification.Action.Builder(null, "稍后提醒", AttentionReceiver.action(c, AttentionReceiver.LATER)).build())
            .addAction(Notification.Action.Builder(null, "完全暂停", AttentionReceiver.action(c, AttentionReceiver.PAUSE)).build())
            .build()
        runCatching {
            c.getSystemService(NotificationManager::class.java)?.notify(COMPANION_NOTIFY_ID, notification)
        }
    }
}
