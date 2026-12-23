package cn.com.omnimind.bot.attention

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.Serializable

@Serializable
internal data class CompanionConfig(
    val enabled: Boolean = true,
    val dailyCap: Int = 12,
    val cooldownMinutes: Int = 30,
    val morningHour: Int = 9,
    val middayHour: Int = 14,
    val eveningHour: Int = 21,
    val onDistraction: Boolean = true,
    val onFocusComplete: Boolean = true,
    val onUrgentNotice: Boolean = true,
    val reasoningEffort: String = "default",
) {
    fun normalized(): CompanionConfig = copy(
        dailyCap = dailyCap.coerceIn(1, 50),
        cooldownMinutes = cooldownMinutes.coerceIn(5, 240),
        morningHour = if (morningHour in 0..23) morningHour else -1,
        middayHour = if (middayHour in 0..23) middayHour else -1,
        eveningHour = if (eveningHour in 0..23) eveningHour else -1,
        reasoningEffort = CompanionPolicy.normalizeReasoningEffort(reasoningEffort),
    )
}

internal data class CompanionTodoSummary(
    val title: String,
    val done: Boolean = false,
    val priority: Int = 2,
    val minutes: Int = 25,
)

internal data class CompanionContextSnapshot(
    val mode: String = "normal",
    val focusStatus: String = "idle",
    val focusTitle: String = "",
    val focusMinutes: Int = 25,
    val todayMinutes: Int = 0,
    val todayCount: Int = 0,
    val todayNudges: Int = 0,
    val todos: List<CompanionTodoSummary> = emptyList(),
)

@Serializable
internal data class CompanionState(
    val usedDay: String = "",
    val usedCount: Int = 0,
    val lastEventAt: Long = 0L,
    val lastMorningDate: String = "",
    val lastMiddayDate: String = "",
    val lastEveningDate: String = "",
)

internal enum class CompanionSlot(val key: String, val label: String) {
    MORNING("morning", "晨间签到"),
    MIDDAY("midday", "午间轻检"),
    EVENING("evening", "晚间复盘"),
}

internal enum class CompanionEvent(val key: String, val label: String) {
    DISTRACTION("distraction", "分心提醒"),
    FOCUS_COMPLETE("focus_complete", "专注完成"),
    URGENT_NOTICE("urgent_notice", "重要通知"),
    MANUAL("manual", "随手聊聊"),
}

internal enum class SlotDecision {
    RUN_AI,
    NOTIFY_ONLY,
    CONSUME_SILENT,
}

internal data class ScheduledSlotAction(
    val slot: CompanionSlot,
    val decision: SlotDecision,
    val date: String,
)

internal object CompanionPolicy {
    const val SLOT_WINDOW_MS = 90 * ATTENTION_MINUTE_MS
    const val MAX_LONG_TERM_CHARS = 1200
    const val MAX_TODAY_MEMORY_CHARS = 800
    const val MAX_TODOS_IN_CONTEXT = 5
    val VALID_REASONING_EFFORTS = setOf("default", "none", "low", "medium", "high", "max")

    fun normalizeReasoningEffort(raw: String?): String =
        raw?.trim()?.lowercase()?.takeIf { it in VALID_REASONING_EFFORTS } ?: "default"

    fun effectiveUsedCount(state: CompanionState, today: String): Int =
        if (state.usedDay == today) state.usedCount.coerceAtLeast(0) else 0

    fun recordRun(state: CompanionState, today: String, nowWall: Long, slot: CompanionSlot? = null): CompanionState {
        val nextCount = effectiveUsedCount(state, today) + 1
        val consumed = if (slot != null) markSlotConsumed(state, slot, today) else state
        return consumed.copy(
            usedDay = today,
            usedCount = nextCount,
            lastEventAt = nowWall,
        )
    }

    fun markSlotConsumed(state: CompanionState, slot: CompanionSlot, date: String): CompanionState = when (slot) {
        CompanionSlot.MORNING -> state.copy(lastMorningDate = maxOf(state.lastMorningDate, date))
        CompanionSlot.MIDDAY -> state.copy(lastMiddayDate = maxOf(state.lastMiddayDate, date))
        CompanionSlot.EVENING -> state.copy(lastEveningDate = maxOf(state.lastEveningDate, date))
    }

    private fun slotHour(config: CompanionConfig, slot: CompanionSlot): Int = when (slot) {
        CompanionSlot.MORNING -> config.morningHour
        CompanionSlot.MIDDAY -> config.middayHour
        CompanionSlot.EVENING -> config.eveningHour
    }

    private fun slotLastDate(state: CompanionState, slot: CompanionSlot): String = when (slot) {
        CompanionSlot.MORNING -> state.lastMorningDate
        CompanionSlot.MIDDAY -> state.lastMiddayDate
        CompanionSlot.EVENING -> state.lastEveningDate
    }

    private fun slotStartMillis(date: LocalDate, hour: Int, zone: ZoneId): Long =
        date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    fun dueScheduledSlot(
        config: CompanionConfig,
        state: CompanionState,
        mode: String,
        suppressedThrough: Long,
        snoozeUntil: Long,
        nowWall: Long,
        zone: ZoneId,
    ): ScheduledSlotAction? {
        if (!config.enabled) return null
        val normalized = config.normalized()
        val today = Instant.ofEpochMilli(nowWall).atZone(zone).toLocalDate()
        val todayStr = today.toString()

        val orderedSlots = CompanionSlot.entries
            .mapNotNull { slot ->
                val hour = slotHour(normalized, slot)
                if (hour !in 0..23) null
                else if (slotLastDate(state, slot) >= todayStr) null
                else slot to slotStartMillis(today, hour, zone)
            }
            .sortedBy { it.second }

        for ((slot, slotStart) in orderedSlots) {
            if (nowWall < slotStart) continue
            val slotEnd = slotStart + SLOT_WINDOW_MS
            val disposition = AttentionAutomationPolicy.disposition(mode, slotStart, suppressedThrough)
            if (disposition == ScheduledDisposition.DISCARD || nowWall > slotEnd) {
                return ScheduledSlotAction(slot, SlotDecision.CONSUME_SILENT, todayStr)
            }
            if (nowWall < snoozeUntil) {
                return null
            }
            return when (disposition) {
                ScheduledDisposition.REQUEST_CONFIRMATION ->
                    ScheduledSlotAction(slot, SlotDecision.NOTIFY_ONLY, todayStr)
                ScheduledDisposition.RUN -> {
                    val decision = if (effectiveUsedCount(state, todayStr) < normalized.dailyCap) {
                        SlotDecision.RUN_AI
                    } else {
                        SlotDecision.CONSUME_SILENT
                    }
                    ScheduledSlotAction(slot, decision, todayStr)
                }
                ScheduledDisposition.DISCARD ->
                    ScheduledSlotAction(slot, SlotDecision.CONSUME_SILENT, todayStr)
            }
        }
        return null
    }

    fun canRunEvent(
        config: CompanionConfig,
        state: CompanionState,
        event: CompanionEvent,
        mode: String,
        snoozeUntil: Long,
        nowWall: Long,
        zone: ZoneId,
    ): Boolean {
        if (event == CompanionEvent.MANUAL) {
            return mode != "paused"
        }
        val normalized = config.normalized()
        if (!normalized.enabled || mode != "normal") return false
        val eventEnabled = when (event) {
            CompanionEvent.DISTRACTION -> normalized.onDistraction
            CompanionEvent.FOCUS_COMPLETE -> normalized.onFocusComplete
            CompanionEvent.URGENT_NOTICE -> normalized.onUrgentNotice
            CompanionEvent.MANUAL -> true
        }
        if (!eventEnabled) return false
        if (nowWall < snoozeUntil) return false
        val todayStr = Instant.ofEpochMilli(nowWall).atZone(zone).toLocalDate().toString()
        if (effectiveUsedCount(state, todayStr) >= normalized.dailyCap) return false
        val cooldownMs = normalized.cooldownMinutes * ATTENTION_MINUTE_MS
        if (state.lastEventAt > 0L && nowWall >= state.lastEventAt && nowWall - state.lastEventAt < cooldownMs) {
            return false
        }
        return true
    }

    fun nextCheckInAt(
        config: CompanionConfig,
        state: CompanionState,
        mode: String,
        snoozeUntil: Long,
        nowWall: Long,
        zone: ZoneId,
    ): Long {
        if (!config.enabled || mode !in setOf("normal", "manual")) return 0L
        val normalized = config.normalized()
        val today = Instant.ofEpochMilli(nowWall).atZone(zone).toLocalDate()
        val todayStr = today.toString()
        val candidates = mutableListOf<Long>()
        for (slot in CompanionSlot.entries) {
            val hour = slotHour(normalized, slot)
            if (hour !in 0..23) continue
            val consumedToday = slotLastDate(state, slot) >= todayStr
            val todayAt = slotStartMillis(today, hour, zone)
            val candidate = if (!consumedToday && todayAt + SLOT_WINDOW_MS >= nowWall) {
                maxOf(nowWall, todayAt, if (snoozeUntil > nowWall) snoozeUntil else 0L)
            } else {
                slotStartMillis(today.plusDays(1), hour, zone)
            }
            candidates += candidate
        }
        return candidates.minOrNull() ?: 0L
    }

    fun buildTriggerMessage(triggerKey: String, label: String, detail: String = ""): String {
        val cleanDetail = detail.replace(Regex("\\s+"), " ").trim().take(160)
        return when (triggerKey) {
            CompanionSlot.MORNING.key ->
                "[$label] 早上好。请结合我今天的待办、近期状态和长期记忆，跟我打个招呼，帮我挑出今天最值得先做的一件事（1-3 句，自然简洁）。"
            CompanionSlot.MIDDAY.key ->
                "[$label] 中午了。请结合今天目前的专注进度、待办和记忆，轻轻问候我一句，看要不要调整下午节奏（1-3 句）。"
            CompanionSlot.EVENING.key ->
                "[$label] 晚上好。请结合今天的专注分钟、完成轮数、提醒次数、未完成待办和近期记忆，做个温和简洁的晚间小结，并给明天一条轻建议（2-4 句）。"
            CompanionEvent.DISTRACTION.key -> {
                val hint = if (cleanDetail.isNotEmpty()) "（情境：$cleanDetail）" else ""
                "[$label] 刚触发了一次分心守护$hint。请像懂我的伙伴一样，用 1-2 句温和、不指责的话提醒我回到当下，必要时问我要不要开一轮专注或休息一下。"
            }
            CompanionEvent.FOCUS_COMPLETE.key -> {
                val hint = if (cleanDetail.isNotEmpty()) "（刚才完成：$cleanDetail）" else ""
                "[$label] 我刚完成了一轮专注$hint。请简洁鼓励我一下，结合剩余待办建议休息还是接着下一件（1-2 句）。"
            }
            CompanionEvent.URGENT_NOTICE.key ->
                "[$label] 刚收到一条可能需要留意的通知（已按隐私规则过滤，不含正文）。请用 1-2 句轻声提示我决定是现在看一眼，还是等这轮专注结束再处理。"
            CompanionEvent.MANUAL.key ->
                "[$label] 我想随手聊聊现在的状态。请结合我此刻的专注进度、待办和记忆，用自然温和的语气跟我开启对话（1-3 句）。"
            else -> "[$label] 请结合我当前的状态和记忆，用 1-2 句自然回应。"
        }
    }

    fun buildCompanionContextBlock(
        longTermMemory: String,
        todayMemory: String,
        snapshot: CompanionContextSnapshot,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("[companion_memory]")
        sb.appendLine("你正在与用户进行「DeepThink · 陪伴对话」（一条持续延续的主对话流，而非一次性问答）。")
        sb.appendLine("像真正熟悉用户的伙伴一样自然交流：简短、温和、不机械播报“我查了数据库/工具”，不指责用户。")
        sb.appendLine("休假或完全暂停时严禁催促执行任务；涉及通知内容时尊重隐私，绝不索要或编造未授权的通知原文。")
        sb.appendLine("必要时可直接调用待办、专注或记忆工具配合用户，但不要替用户擅自解除休假或暂停。")

        val mode = snapshot.mode
        val focusStatus = snapshot.focusStatus
        val focusTitle = snapshot.focusTitle
        val focusMinutes = snapshot.focusMinutes
        val todayMinutes = snapshot.todayMinutes
        val todayCount = snapshot.todayCount
        val todayNudges = snapshot.todayNudges
        sb.appendLine("\n当前状态：mode=$mode | focus=$focusStatus${if (focusTitle.isNotBlank()) "($focusTitle,${focusMinutes}m)" else ""} | 今日专注 ${todayMinutes} 分钟 / ${todayCount} 轮 / 提醒 ${todayNudges} 次")

        val pendingTodos = snapshot.todos.asSequence()
            .filter { !it.done }
            .mapNotNull { item ->
                val title = item.title.trim().take(48)
                if (title.isEmpty()) null else "- [P${item.priority}/${item.minutes}m] $title"
            }
            .take(MAX_TODOS_IN_CONTEXT)
            .toList()
        if (pendingTodos.isNotEmpty()) {
            sb.appendLine("\n未完成待办（前 ${pendingTodos.size} 项）：")
            pendingTodos.forEach { sb.appendLine(it) }
        }

        val cleanedLong = cleanMemoryText(longTermMemory).take(MAX_LONG_TERM_CHARS)
        if (cleanedLong.isNotEmpty()) {
            sb.appendLine("\n长期记忆摘录：")
            sb.appendLine(cleanedLong)
        }

        val cleanedToday = cleanMemoryText(todayMemory).take(MAX_TODAY_MEMORY_CHARS)
        if (cleanedToday.isNotEmpty()) {
            sb.appendLine("\n今日记忆摘录：")
            sb.appendLine(cleanedToday)
        }
        return sb.toString().trim()
    }

    private fun cleanMemoryText(raw: String): String {
        val lines = raw.lines()
            .map { it.trim() }
            .filterNot {
                it.isEmpty() ||
                    it.startsWith("# ") && it.endsWith("Daily Memory") ||
                    it == "(暂无)" ||
                    it == "暂无" ||
                    it.contains("尚无长期记忆") ||
                    it.contains("暂无长期记忆")
            }
        return lines.joinToString("\n").trim()
    }
}
