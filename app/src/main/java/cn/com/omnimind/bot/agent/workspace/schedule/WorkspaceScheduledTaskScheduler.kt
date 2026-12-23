package cn.com.omnimind.bot.agent

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import cn.com.omnimind.bot.R
import cn.com.omnimind.bot.attention.AttentionAutomationPolicy
import cn.com.omnimind.bot.attention.AttentionStore
import cn.com.omnimind.bot.attention.ScheduledDisposition
import cn.com.omnimind.bot.attention.ScheduledPromptAdmission
import cn.com.omnimind.baselib.util.OmniLog
import cn.com.omnimind.bot.agent.runtime.AgentRuntimeManager
import cn.com.omnimind.bot.agent.runtime.AcpAgentProfileStore
import cn.com.omnimind.bot.webchat.ConversationDomainService
import cn.com.omnimind.bot.webchat.WebAgentRunBridge
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ObjectInputStream
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

class WorkspaceScheduledTaskScheduler(context: Context) {
    companion object {
        const val ACTION_SCHEDULED_TASK_TRIGGER =
            "cn.com.omnimind.bot.agent.ACTION_WORKSPACE_SCHEDULED_TASK_TRIGGER"
        const val EXTRA_TASK_ID = "taskId"
        const val EXTRA_DUE_AT = "dueAt"
        const val EXTRA_APPROVAL_TOKEN = "approvalToken"
        const val ACTION_CONFIRM_SCHEDULED_TASK =
            "cn.com.omnimind.bot.agent.ACTION_CONFIRM_WORKSPACE_SCHEDULED_TASK"
        const val ACTION_DISMISS_SCHEDULED_TASK =
            "cn.com.omnimind.bot.agent.ACTION_DISMISS_WORKSPACE_SCHEDULED_TASK"

        private const val TAG = "WorkspaceTaskScheduler"
        private const val PREFS_NAME = "workspace_scheduled_tasks_native"
        private const val KEY_TASKS_JSON = "workspace_scheduled_tasks_json_v1"
        private const val FLUTTER_PREFS_NAME = "FlutterSharedPreferences"
        private const val FLUTTER_PREF_PREFIX = "flutter."
        private const val FLUTTER_SCHEDULED_TASKS_KEY = "${FLUTTER_PREF_PREFIX}scheduled_tasks"
        private const val LIST_PREFIX = "VGhpcyBpcyB0aGUgcHJlZml4IGZvciBhIGxpc3Qu"
        private const val JSON_LIST_PREFIX = "$LIST_PREFIX!"
        private const val SUBAGENT_MODE = "subagent"
        private const val APPROVAL_PREFIX = "pending_approval_"
        private const val APPROVAL_CHANNEL = "scheduled_task_approval"
        private const val APPROVAL_NOTIFICATION_ID = 1
        private val taskLock = Any()
        private val runScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val activeRuns = mutableMapOf<String, ActiveRun>()
        private var runBridge: WebAgentRunBridge? = null
    }

    private data class StoredTask(
        val taskId: String,
        val title: String,
        val targetKind: String = SUBAGENT_MODE,
        val scheduleType: String = "fixed_time",
        val fixedTime: String? = null,
        val countdownMinutes: Int? = null,
        val repeatDaily: Boolean = false,
        val enabled: Boolean = true,
        val nextExecutionTime: Long? = null,
        val subagentConversationId: String? = null,
        val parentConversationId: String? = null,
        val parentConversationMode: String? = null,
        val subagentPrompt: String? = null,
        val notificationEnabled: Boolean = true,
        val createdAt: Long = 0
    )

    private val appContext = context.applicationContext
    private val gson = Gson()
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private data class PendingApproval(val token: String, val task: StoredTask)

    private class ActiveRun(val mode: String, val dueAt: Long) {
        @Volatile var revoked = false
    }

    private fun agentRunBridge(): WebAgentRunBridge = synchronized(taskLock) {
        runBridge ?: WebAgentRunBridge(
            context = appContext,
            manager = AgentRuntimeManager.getInstance(appContext),
            eventListenerKey = "workspace-scheduled-tasks",
        ).also { runBridge = it }
    }

    /** Model-facing creation owns the new identity; sync/import retains upsert. */
    fun createTask(rawTask: Map<String, Any?>): Map<String, Any?> {
        return upsertTask(rawTask + mapOf(
            "taskId" to UUID.randomUUID().toString(),
            "createdAt" to System.currentTimeMillis()
        ))
    }

    fun upsertTask(rawTask: Map<String, Any?>): Map<String, Any?> = synchronized(taskLock) {
        val taskId = rawTask["taskId"]?.toString()?.trim()
            ?.ifEmpty { null }
            ?: rawTask["id"]?.toString()?.trim().orEmpty()
        require(taskId.isNotEmpty()) { "taskId is empty" }
        val existingMap = loadTaskMapMutable()
        val existing = existingMap[taskId]
        var task = parseTask(rawTask, existing)
        clearApproval(taskId)
        if (task.enabled) {
            task = task.copy(
                nextExecutionTime = resolveNextExecutionAt(
                    task = task,
                    nowMillis = System.currentTimeMillis(),
                    preferExistingFuture = true
                )
            )
            scheduleAlarm(task)
        } else {
            cancelAlarm(task.taskId)
            task = task.copy(nextExecutionTime = null)
        }
        existingMap[task.taskId] = task
        persistTaskMap(existingMap)
        upsertTaskInFlutterStorage(task)
        mapOf(
            "taskId" to task.taskId,
            "enabled" to task.enabled,
            "targetKind" to task.targetKind,
            "nextExecutionTime" to task.nextExecutionTime
        )
    }

    fun deleteTask(taskId: String): Boolean = synchronized(taskLock) {
        val normalizedId = taskId.trim()
        if (normalizedId.isEmpty()) return@synchronized false
        val existingMap = loadTaskMapMutable()
        val removed = existingMap.remove(normalizedId) != null
        val removedApproval = clearApproval(normalizedId)
        cancelAlarm(normalizedId)
        persistTaskMap(existingMap)
        removeTaskFromFlutterStorage(normalizedId)
        removed || removedApproval
    }

    fun listTasks(): List<Map<String, Any?>> {
        return loadTaskMapMutable().values.map(::taskPayload)
    }

    fun updateTask(rawTask: Map<String, Any?>): Map<String, Any?> = synchronized(taskLock) {
        val taskId = rawTask["taskId"]?.toString()?.trim()?.ifEmpty { null }
            ?: rawTask["id"]?.toString()?.trim().orEmpty()
        require(taskId.isNotEmpty()) { "taskId is empty" }
        require(loadTaskMapMutable().containsKey(taskId)) { "Scheduled task not found: $taskId" }
        upsertTask(rawTask)
    }

    fun syncTasks(rawTasks: List<Map<String, Any?>>): Map<String, Any?> = synchronized(taskLock) {
        val existingMap = loadTaskMapMutable()
        val nextMap = mutableMapOf<String, StoredTask>()
        val suppressedThrough = if (rawTasks.isEmpty()) 0L else AttentionStore.suppressedThrough(appContext)
        rawTasks.forEach { raw ->
            val taskId = raw["taskId"]?.toString()?.trim()
                ?.ifEmpty { null }
                ?: raw["id"]?.toString()?.trim().orEmpty()
            if (taskId.isEmpty()) return@forEach
            var task = parseTask(raw, existingMap[taskId])
            if (task.enabled) {
                if (task.nextExecutionTime?.let { it <= suppressedThrough } == true && !task.repeatDaily) {
                    cancelAlarm(taskId)
                    removeTaskFromFlutterStorage(taskId)
                    return@forEach
                }
                task = task.copy(
                    nextExecutionTime = resolveNextExecutionAt(
                        task = task,
                        nowMillis = System.currentTimeMillis(),
                        preferExistingFuture = true
                    )
                )
                scheduleAlarm(task)
            } else {
                task = task.copy(nextExecutionTime = null)
                cancelAlarm(taskId)
            }
            nextMap[taskId] = task
        }

        existingMap.keys
            .filter { !nextMap.containsKey(it) }
            .forEach { removedId ->
                cancelAlarm(removedId)
                clearApproval(removedId)
            }

        persistTaskMap(nextMap)
        mapOf(
            "count" to nextMap.size,
            "enabledCount" to nextMap.values.count { it.enabled }
        )
    }

    fun rescheduleAllEnabled() = synchronized(taskLock) {
        val source = loadTaskMapMutable()
        if (source.isEmpty()) return@synchronized
        val now = System.currentTimeMillis()
        val nextMap = mutableMapOf<String, StoredTask>()
        val suppressedThrough = AttentionStore.suppressedThrough(appContext)
        source.values.forEach { task ->
            if (!task.enabled) {
                cancelAlarm(task.taskId)
                nextMap[task.taskId] = task.copy(nextExecutionTime = null)
                return@forEach
            }
            val skipped = task.nextExecutionTime?.let { it <= suppressedThrough } == true
            if (skipped && !task.repeatDaily) {
                cancelAlarm(task.taskId)
                removeTaskFromFlutterStorage(task.taskId)
                return@forEach
            }
            val nextExecution = resolveNextExecutionAt(
                task = task,
                nowMillis = now,
                preferExistingFuture = !skipped,
            )
            if (nextExecution == null) {
                cancelAlarm(task.taskId)
                return@forEach
            }
            val normalized = task.copy(nextExecutionTime = nextExecution)
            nextMap[task.taskId] = normalized
            upsertTaskInFlutterStorage(normalized)
            scheduleAlarm(normalized)
        }
        persistTaskMap(nextMap)
    }

    fun onAlarmTriggered(taskId: String, dueAt: Long? = null) = synchronized(taskLock) {
        val taskMap = loadTaskMapMutable()
        val current = taskMap[taskId] ?: return@synchronized
        val scheduledAt = current.nextExecutionTime ?: return@synchronized
        val now = System.currentTimeMillis()
        if (!current.enabled || scheduledAt > now || (dueAt != null && dueAt != scheduledAt)) {
            return@synchronized
        }
        val disposition = AttentionAutomationPolicy.disposition(appContext, scheduledAt)

        if (current.repeatDaily) {
            val nextExecution = resolveNextExecutionAt(
                task = current,
                nowMillis = now,
                preferExistingFuture = false
            )
            val updated = current.copy(nextExecutionTime = nextExecution)
            taskMap[taskId] = updated
            persistTaskMap(taskMap)
            upsertTaskInFlutterStorage(updated)
            scheduleAlarm(updated)
        } else {
            taskMap.remove(taskId)
            persistTaskMap(taskMap)
            cancelAlarm(taskId)
            removeTaskFromFlutterStorage(taskId)
        }

        when (disposition) {
            ScheduledDisposition.RUN -> startScheduledRun(current, "normal", scheduledAt)
            ScheduledDisposition.REQUEST_CONFIRMATION -> requestApproval(current)
            ScheduledDisposition.DISCARD -> Unit
        }
    }

    fun onPlanModeChanged() {
        val mode = AttentionStore.mode(appContext)
        val revoked = synchronized(taskLock) {
            prefs.all.keys.filter { it.startsWith(APPROVAL_PREFIX) }.forEach { key ->
                clearApproval(key.removePrefix(APPROVAL_PREFIX))
            }
            activeRuns.filterValues { it.mode != mode }.onEach { (_, run) -> run.revoked = true }.keys.toList()
        }
        revoked.forEach { runId ->
            runScope.launch {
                runCatching { agentRunBridge().cancelRun(runId) }.onFailure {
                    OmniLog.w(TAG, "scheduled ACP cancellation failed: ${it.message}")
                }
            }
        }
        runCatching { rescheduleAllEnabled() }.onFailure {
            OmniLog.w(TAG, "unable to reconcile scheduled tasks: ${it.message}")
        }
        runCatching { AgentAlarmToolService(appContext).onPlanModeChanged() }.onFailure {
            OmniLog.w(TAG, "unable to reconcile reminder alarms: ${it.message}")
        }
        runCatching { WorkspaceMemoryRollupScheduler(appContext).ensureScheduledIfEnabled() }.onFailure {
            OmniLog.w(TAG, "unable to reconcile nightly memory schedule: ${it.message}")
        }
    }

    private fun taskPayload(task: StoredTask): Map<String, Any?> = linkedMapOf(
        "taskId" to task.taskId,
        "title" to task.title,
        "createdAt" to task.createdAt,
        "targetKind" to task.targetKind,
        "scheduleType" to task.scheduleType,
        "fixedTime" to task.fixedTime,
        "countdownMinutes" to task.countdownMinutes,
        "repeatDaily" to task.repeatDaily,
        "enabled" to task.enabled,
        "nextExecutionTime" to task.nextExecutionTime,
        "subagentConversationId" to task.subagentConversationId,
        "parentConversationId" to task.parentConversationId,
        "parentConversationMode" to task.parentConversationMode,
        "subagentPrompt" to task.subagentPrompt,
        "notificationEnabled" to task.notificationEnabled,
    )

    fun onApprovalResponse(taskId: String, token: String, approved: Boolean) = synchronized(taskLock) {
        val raw = prefs.getString(APPROVAL_PREFIX + taskId, null) ?: return@synchronized
        val pending = gson.fromJson(raw, PendingApproval::class.java) ?: return@synchronized
        if (pending.token != token) return@synchronized
        clearApproval(taskId)
        val dueAt = pending.task.nextExecutionTime ?: return@synchronized
        if (approved && AttentionAutomationPolicy.disposition(appContext, dueAt) == ScheduledDisposition.REQUEST_CONFIRMATION) {
            startScheduledRun(pending.task, "manual", dueAt)
        }
    }

    private fun requestApproval(task: StoredTask) {
        clearApproval(task.taskId)
        if (!NotificationManagerCompat.from(appContext).areNotificationsEnabled()) return
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(
            APPROVAL_CHANNEL, "定时任务确认", NotificationManager.IMPORTANCE_DEFAULT,
        ))
        if (manager.getNotificationChannel(APPROVAL_CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return
        val approval = PendingApproval(UUID.randomUUID().toString(), task)
        fun actionIntent(action: String): PendingIntent = PendingIntent.getBroadcast(
            appContext,
            0,
            Intent(appContext, WorkspaceScheduledTaskReceiver::class.java).apply {
                this.action = action
                data = Uri.fromParts("omni-scheduled-approval", approval.token, null)
                putExtra(EXTRA_TASK_ID, task.taskId)
                putExtra(EXTRA_APPROVAL_TOKEN, approval.token)
            },
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
        )
        val dismiss = actionIntent(ACTION_DISMISS_SCHEDULED_TASK)
        val notification = NotificationCompat.Builder(appContext, APPROVAL_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("是否运行定时任务？")
            .setContentText(task.title)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setDeleteIntent(dismiss)
            .addAction(0, "运行一次", actionIntent(ACTION_CONFIRM_SCHEDULED_TASK))
            .addAction(0, "跳过", dismiss)
            .build()
        prefs.edit().putString(APPROVAL_PREFIX + task.taskId, gson.toJson(approval)).apply()
        runCatching { manager.notify(APPROVAL_PREFIX + task.taskId, APPROVAL_NOTIFICATION_ID, notification) }.onFailure {
            clearApproval(task.taskId)
            OmniLog.w(TAG, "could not display scheduled task confirmation: ${it.message}")
        }
    }

    private fun clearApproval(taskId: String): Boolean {
        val key = APPROVAL_PREFIX + taskId
        if (!prefs.contains(key)) return false
        prefs.edit().remove(key).apply()
        appContext.getSystemService(NotificationManager::class.java)?.cancel(key, APPROVAL_NOTIFICATION_ID)
        return true
    }

    private fun startScheduledRun(task: StoredTask, mode: String, dueAt: Long) {
        val runId = "subagent_schedule_${dueAt}_${task.taskId}"
        if (activeRuns.containsKey(runId)) return
        val run = ActiveRun(mode, dueAt)
        activeRuns[runId] = run
        val admission = ScheduledPromptAdmission {
            runCatching {
                val (currentMode, cutoff) = AttentionStore.automationPolicyState(appContext)
                !run.revoked && currentMode == run.mode && run.dueAt > cutoff
            }.getOrDefault(false)
        }
        runScope.launch {
            try {
                if (admission.mayStart()) {
                    withContext(admission) { executeSubagentTask(task, runId, admission) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                OmniLog.e(TAG, "execute scheduled task failed: ${error.message}")
            } finally {
                synchronized(taskLock) { activeRuns.remove(runId) }
            }
        }
    }

    private suspend fun executeSubagentTask(task: StoredTask, runId: String, admission: ScheduledPromptAdmission) {
        val prompt = task.subagentPrompt?.trim().orEmpty()
        require(prompt.isNotEmpty()) { "subagentPrompt is empty" }
        val conversationId = createSubagentRunConversation(task)
        if (!admission.mayStart()) return
        agentRunBridge().startRun(
            taskId = runId,
            conversationId = conversationId,
            conversationMode = SUBAGENT_MODE,
            userMessage = prompt,
            attachments = emptyList(),
            cwd = null,
            agentId = AcpAgentProfileStore.XIAOWAN_AGENT_ID,
        )
    }

    private suspend fun createSubagentRunConversation(task: StoredTask): Long {
        val parentConversationId = task.parentConversationId?.trim()?.toLongOrNull()
            ?: task.subagentConversationId?.trim()?.toLongOrNull()
        val parentConversationMode = task.parentConversationMode
            ?.trim()
            ?.ifEmpty { null }
        val conversation = ConversationDomainService(appContext).createConversation(
            title = task.title.ifBlank { "定时任务" },
            mode = SUBAGENT_MODE,
            parentConversationId = parentConversationId?.takeIf { it > 0L },
            parentConversationMode = parentConversationMode,
            scheduledTaskId = task.taskId,
            agentId = AcpAgentProfileStore.XIAOWAN_AGENT_ID,
        )
        return requireNotNull(conversation["id"] as? Number).toLong()
    }

    private fun parseTask(rawTask: Map<String, Any?>, existing: StoredTask?): StoredTask {
        val taskId = rawTask["taskId"]?.toString()?.trim()
            ?.ifEmpty { null }
            ?: rawTask["id"]?.toString()?.trim().orEmpty()
        require(taskId.isNotEmpty()) { "taskId is empty" }

        val requestedTargetKind = rawTask["targetKind"]?.toString()?.trim().orEmpty()
            .ifEmpty { existing?.targetKind ?: SUBAGENT_MODE }
            .lowercase()
        require(requestedTargetKind == SUBAGENT_MODE) { "targetKind only supports subagent" }
        val scheduleType = normalizeScheduleType(
            rawTask["scheduleType"]?.toString()
                ?: rawTask["type"]?.toString()
                ?: existing?.scheduleType
        )
        val fixedTime = rawTask["fixedTime"]?.toString()?.trim()?.ifEmpty { null }
            ?: existing?.fixedTime
        val countdownMinutes = toInt(rawTask["countdownMinutes"]) ?: existing?.countdownMinutes
        val repeatDaily = (rawTask["repeatDaily"] as? Boolean) ?: existing?.repeatDaily ?: false
        val enabled = when (val value = rawTask["enabled"] ?: rawTask["isEnabled"]) {
            is Boolean -> value
            else -> existing?.enabled ?: true
        }
        val nextExecutionTime = toLong(rawTask["nextExecutionTime"]) ?: existing?.nextExecutionTime

        val title = rawTask["title"]?.toString()?.trim().orEmpty()
            .ifEmpty { existing?.title ?: "定时任务" }
        val subagentConversationId =
            rawTask["subagentConversationId"]?.toString()?.trim()?.ifEmpty { null }
                ?: existing?.subagentConversationId
        val parentConversationId =
            rawTask["parentConversationId"]?.toString()?.trim()?.ifEmpty { null }
                ?: rawTask["subagentParentConversationId"]?.toString()?.trim()?.ifEmpty { null }
                ?: existing?.parentConversationId
        val parentConversationMode =
            rawTask["parentConversationMode"]?.toString()?.trim()?.ifEmpty { null }
                ?: rawTask["subagentParentConversationMode"]?.toString()?.trim()?.ifEmpty { null }
                ?: existing?.parentConversationMode
        val subagentPrompt = rawTask["subagentPrompt"]?.toString()?.trim()?.ifEmpty { null }
            ?: existing?.subagentPrompt
        val notificationEnabled = (rawTask["notificationEnabled"] as? Boolean)
            ?: existing?.notificationEnabled
            ?: true

        return StoredTask(
            taskId = taskId,
            title = title,
            targetKind = SUBAGENT_MODE,
            scheduleType = scheduleType,
            fixedTime = fixedTime,
            countdownMinutes = countdownMinutes,
            repeatDaily = repeatDaily,
            enabled = enabled,
            nextExecutionTime = nextExecutionTime,
            subagentConversationId = subagentConversationId,
            parentConversationId = parentConversationId,
            parentConversationMode = parentConversationMode,
            subagentPrompt = subagentPrompt,
            notificationEnabled = notificationEnabled,
            createdAt = toLong(rawTask["createdAt"]) ?: existing?.createdAt ?: 0
        )
    }

    private fun loadFlutterScheduledTaskMaps(): MutableList<MutableMap<String, Any?>> {
        val flutterPrefs =
            appContext.getSharedPreferences(FLUTTER_PREFS_NAME, Context.MODE_PRIVATE)
        val raw = flutterPrefs.getString(FLUTTER_SCHEDULED_TASKS_KEY, null).orEmpty().trim()
        if (raw.isEmpty()) {
            val legacySet = flutterPrefs.getStringSet(FLUTTER_SCHEDULED_TASKS_KEY, null)
            if (legacySet.isNullOrEmpty()) {
                return mutableListOf()
            }
            return legacySet.mapNotNull { item ->
                runCatching { JSONObject(item) }.getOrNull()?.let { json ->
                    val map = mutableMapOf<String, Any?>()
                    json.keys().forEach { key ->
                        val value = json.opt(key)
                        map[key] = if (value == JSONObject.NULL) null else value
                    }
                    map
                }
            }.toMutableList()
        }

        val encodedList = when {
            raw.startsWith(JSON_LIST_PREFIX) -> {
                val jsonPayload = raw.removePrefix(JSON_LIST_PREFIX)
                val jsonArray = runCatching { JSONArray(jsonPayload) }.getOrElse { JSONArray() }
                buildList {
                    for (index in 0 until jsonArray.length()) {
                        add(jsonArray.optString(index))
                    }
                }
            }

            raw.startsWith(LIST_PREFIX) -> decodeLegacyStringList(raw.removePrefix(LIST_PREFIX))
            else -> emptyList()
        }
        return encodedList.mapNotNull { item ->
            runCatching { JSONObject(item) }.getOrNull()?.let { json ->
                val map = mutableMapOf<String, Any?>()
                json.keys().forEach { key ->
                    val value = json.opt(key)
                    map[key] = if (value == JSONObject.NULL) null else value
                }
                map
            }
        }.toMutableList()
    }

    private fun decodeLegacyStringList(encoded: String): List<String> {
        return runCatching {
            ObjectInputStream(ByteArrayInputStream(Base64.decode(encoded, Base64.DEFAULT))).use {
                @Suppress("UNCHECKED_CAST")
                (it.readObject() as? List<Any?>).orEmpty().mapNotNull { item -> item?.toString() }
            }
        }.getOrElse {
            OmniLog.w(TAG, "decode legacy flutter list failed: ${it.message}")
            emptyList()
        }
    }

    private fun writeFlutterScheduledTaskMaps(tasks: List<Map<String, Any?>>) {
        val flutterPrefs =
            appContext.getSharedPreferences(FLUTTER_PREFS_NAME, Context.MODE_PRIVATE)
        val rawList = tasks.map { task -> JSONObject(task).toString() }
        val payload = JSON_LIST_PREFIX + JSONArray(rawList).toString()
        flutterPrefs.edit().putString(FLUTTER_SCHEDULED_TASKS_KEY, payload).apply()
    }

    private fun upsertTaskInFlutterStorage(task: StoredTask) {
        val list = loadFlutterScheduledTaskMaps()
        val index = list.indexOfFirst { item ->
            val id = item["id"]?.toString()?.trim().orEmpty()
            id == task.taskId
        }
        val payload = if (index >= 0) {
            list[index].toMutableMap()
        } else {
            mutableMapOf()
        }
        payload["id"] = task.taskId
        payload["title"] = task.title
        payload["createdAt"] = task.createdAt
        payload["targetKind"] = task.targetKind
        payload["type"] = if (task.scheduleType == "countdown") "countdown" else "fixedTime"
        payload["fixedTime"] = task.fixedTime
        payload["countdownMinutes"] = task.countdownMinutes
        payload["repeatDaily"] = task.repeatDaily
        payload["isEnabled"] = task.enabled
        payload["nextExecutionTime"] = task.nextExecutionTime
        payload["subagentConversationId"] = task.subagentConversationId
        payload["parentConversationId"] = task.parentConversationId
        payload["parentConversationMode"] = task.parentConversationMode
        payload["subagentPrompt"] = task.subagentPrompt
        payload["notificationEnabled"] = task.notificationEnabled
        if (index >= 0) {
            list[index] = payload
        } else {
            list.add(payload)
        }
        writeFlutterScheduledTaskMaps(list)
    }

    private fun removeTaskFromFlutterStorage(taskId: String) {
        val list = loadFlutterScheduledTaskMaps()
        val next = list.filterNot { item ->
            item["id"]?.toString()?.trim().orEmpty() == taskId
        }
        writeFlutterScheduledTaskMaps(next)
    }

    private fun normalizeScheduleType(raw: String?): String {
        val normalized = raw?.trim().orEmpty()
        return when (normalized.lowercase()) {
            "countdown" -> "countdown"
            "fixed_time", "fixedtime", "fixed" -> "fixed_time"
            "scheduledtasktype.fixedtime" -> "fixed_time"
            "scheduledtasktype.countdown" -> "countdown"
            else -> "fixed_time"
        }
    }

    private fun resolveNextExecutionAt(
        task: StoredTask,
        nowMillis: Long,
        preferExistingFuture: Boolean
    ): Long? {
        if (!task.enabled) return null
        if (task.scheduleType == "countdown") {
            val existing = task.nextExecutionTime
            if (preferExistingFuture && existing != null && existing > nowMillis) {
                return existing
            }
            val minutes = task.countdownMinutes?.coerceAtLeast(1) ?: 1
            return nowMillis + minutes * 60_000L
        }

        val fixedTime = task.fixedTime?.trim().orEmpty()
        val parts = fixedTime.split(":")
        if (parts.size != 2) return nowMillis + 60_000L
        val hour = parts[0].toIntOrNull()?.coerceIn(0, 23) ?: return nowMillis + 60_000L
        val minute = parts[1].toIntOrNull()?.coerceIn(0, 59) ?: return nowMillis + 60_000L
        val zone = ZoneId.systemDefault()
        val now = LocalDateTime.now(zone)
        var target = now.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
        if (!target.isAfter(now)) {
            target = target.plusDays(1)
        }
        return target.atZone(zone).toInstant().toEpochMilli()
    }

    private fun scheduleAlarm(task: StoredTask) {
        val triggerAt = task.nextExecutionTime ?: return
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pendingIntent = buildPendingIntent(task.taskId, triggerAt)
        alarmManager.cancel(pendingIntent)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAt,
                    pendingIntent
                )
            } else {
                alarmManager.setExact(
                    AlarmManager.RTC_WAKEUP,
                    triggerAt,
                    pendingIntent
                )
            }
        }.onFailure {
            OmniLog.w(TAG, "setExact failed, fallback set(): ${it.message}")
            alarmManager.set(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
        }
    }

    private fun cancelAlarm(taskId: String) {
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(buildPendingIntent(taskId))
    }

    private fun buildPendingIntent(taskId: String, dueAt: Long? = null): PendingIntent {
        val intent = Intent(appContext, WorkspaceScheduledTaskReceiver::class.java).apply {
            action = ACTION_SCHEDULED_TASK_TRIGGER
            putExtra(EXTRA_TASK_ID, taskId)
            if (dueAt != null) putExtra(EXTRA_DUE_AT, dueAt)
        }
        return PendingIntent.getBroadcast(
            appContext,
            ("workspace_scheduled_task_" + taskId).hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or immutableFlag()
        )
    }

    private fun immutableFlag(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_IMMUTABLE
        } else {
            0
        }
    }

    private fun loadTaskMapMutable(): MutableMap<String, StoredTask> {
        val raw = prefs.getString(KEY_TASKS_JSON, null).orEmpty().trim()
        if (raw.isEmpty()) return mutableMapOf()
        val list = runCatching {
            val type = object : TypeToken<List<StoredTask>>() {}.type
            gson.fromJson<List<StoredTask>>(raw, type)
        }.getOrElse {
            OmniLog.w(TAG, "parse scheduled tasks failed: ${it.message}")
            emptyList()
        }
        return list
            .filter {
                it.targetKind.equals(SUBAGENT_MODE, ignoreCase = true) &&
                    !it.subagentPrompt.isNullOrBlank()
            }
            .associateBy { it.taskId }
            .toMutableMap()
    }

    private fun persistTaskMap(tasks: Map<String, StoredTask>) {
        val payload = tasks.values.sortedBy { it.taskId }
        prefs.edit().putString(KEY_TASKS_JSON, gson.toJson(payload)).apply()
    }

    private fun toInt(value: Any?): Int? {
        return when (value) {
            is Int -> value
            is Long -> value.toInt()
            is Double -> value.toInt()
            is Float -> value.toInt()
            is String -> value.toIntOrNull()
            else -> null
        }
    }

    private fun toLong(value: Any?): Long? {
        return when (value) {
            is Long -> value
            is Int -> value.toLong()
            is Double -> value.toLong()
            is Float -> value.toLong()
            is String -> value.toLongOrNull()
            else -> null
        }
    }
}
