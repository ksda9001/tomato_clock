package cn.com.omnimind.bot.attention

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.Serializable

internal const val ATTENTION_MINUTE_MS = 60_000L

internal data class AttentionTime(val wall: Long, val elapsed: Long, val boot: Int, val zone: ZoneId) {
    val today: LocalDate get() = dateAt(wall)

    fun dateAt(epoch: Long): LocalDate = Instant.ofEpochMilli(epoch).atZone(zone).toLocalDate()

    fun reviewAt(date: LocalDate, hour: Int): Long = date.atTime(hour, 0).atZone(zone)
        .toInstant().toEpochMilli()
}

@Serializable
internal data class AttentionData(
    val mode: String = "normal",
    val returnMode: String = "normal",
    val until: Long = 0,
    val autoResume: Boolean = false,
    val monitor: Boolean = false,
    val snoozeUntil: Long = 0,
    val suppressedThrough: Long = 0,
    val focus: AttentionFocus = AttentionFocus(),
    val pendingCompletions: List<String> = emptyList(), // Until pre-cycle timers have been delivered.
    val pendingTimerEvents: List<AttentionTimerEnd> = emptyList(),
    val pomodoro: AttentionPomodoro = AttentionPomodoro(),
    val todos: List<AttentionTodo> = emptyList(),
    val rules: AttentionRules = AttentionRules(),
    val reviewDate: String = "",
    val days: Map<String, AttentionDay> = emptyMap(),
    val nudges: List<AttentionNudge> = emptyList(),
    val requests: List<String> = emptyList(),
)

@Serializable
internal data class AttentionFocus(
    val status: String = "idle",
    val taskId: String = "",
    val title: String = "",
    val minutes: Int = 25,
    val kind: String = "work",
    val remaining: Long = 0,
    val endWall: Long = 0,
    val endElapsed: Long = 0,
    val boot: Int = -1,
)

@Serializable
internal data class AttentionTodo(
    val id: String,
    val title: String,
    val priority: Int = 2,
    val dueAt: Long = 0,
    val done: Boolean = false,
    val minutes: Int = 25,
    val reminded: Boolean = false,
)

@Serializable
internal data class AttentionRules(
    val level: Int = 1,
    val cooldown: Int = 10,
    val limit: Int = 15,
    val switches: Int = 6,
    val allow: List<String> = emptyList(),
    val distract: List<String> = emptyList(),
    val purposes: Map<String, String> = emptyMap(),
    val reviewHour: Int = 21,
)

@Serializable
internal data class AttentionDay(val workMs: Long = 0, val count: Int = 0, val nudges: Int = 0)

@Serializable
internal data class AttentionNudge(val at: Long, val text: String, val elapsed: Long, val boot: Int)

internal object AttentionEngine {
    private const val REMINDER_WINDOW = 5 * ATTENTION_MINUTE_MS
    private val modes = setOf("normal", "manual", "free", "vacation", "paused")
    private val protectedModes = setOf("paused", "vacation")
    private val reads = setOf(
        "snapshot", "plan_status", "plan_reschedule", "focus_status", "todo_list",
        "attention_summary", "daily_review",
    )
    private val ownerOnly = setOf(
        "focus_cycle_settings", "focus_next",
        "plan_set_mode", "plan_resume", "vacation_end", "attention_set_rule", "monitor_set",
    )
    private val packagePattern = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)*")

    fun suppressesReminders(data: AttentionData) = data.mode != "normal" && data.mode != "manual"

    fun suppressedThrough(data: AttentionData, now: AttentionTime): Long =
        if (suppressesReminders(data)) maxOf(data.suppressedThrough, now.wall) else data.suppressedThrough

    fun mayNudge(data: AttentionData, now: AttentionTime): Boolean =
        !suppressesReminders(data) && now.wall >= data.snoozeUntil && data.rules.level > 0

    fun remaining(focus: AttentionFocus, now: AttentionTime): Long = when (focus.status) {
        "running" -> (if (sameBoot(focus, now)) focus.endElapsed - now.elapsed else focus.endWall - now.wall)
            .coerceIn(0L, focus.remaining)
        "paused" -> focus.remaining
        else -> 0L
    }

    fun settle(data: AttentionData, now: AttentionTime): AttentionData {
        var state = data
        val focus = state.focus
        if (focus.status == "running") {
            val left = remaining(focus, now)
            if (left == 0L) {
                val endedAt = if (sameBoot(focus, now)) {
                    now.wall + focus.endElapsed - now.elapsed
                } else {
                    focus.endWall
                }
                state = finish(state, now, endedAt, automatic = true)
            } else {
                val deadline = now.wall + left
                // Anchor to elapsedRealtime after a reboot. Keep the wall deadline current in case
                // another reboot follows a manual time change while the timer is running.
                if (!sameBoot(focus, now) && now.boot >= 0) {
                    state = state.copy(focus = focus.copy(
                        boot = now.boot, endElapsed = now.elapsed + left, endWall = deadline,
                    ))
                } else if (sameBoot(focus, now) && kotlin.math.abs(deadline - focus.endWall) > 2_000L) {
                    state = state.copy(focus = focus.copy(endWall = deadline))
                }
            }
        }
        if (state.mode in protectedModes && state.autoResume && now.wall >= state.until) {
            state = discardReminders(state, state.until, now)
            state = state.copy(
                mode = state.returnMode, until = 0, autoResume = false,
                suppressedThrough = maxOf(state.suppressedThrough, state.until),
            )
        }
        if (state.snoozeUntil != 0L && now.wall >= state.snoozeUntil) {
            state = discardReminders(state, state.snoozeUntil, now).copy(snoozeUntil = 0)
        }
        val through = if (mayNudge(state, now)) now.wall - REMINDER_WINDOW else now.wall
        state = discardReminders(state, through, now)
        if (suppressesReminders(state) && (state.pendingCompletions.isNotEmpty() || state.pendingTimerEvents.isNotEmpty())) {
            state = state.copy(pendingCompletions = emptyList(), pendingTimerEvents = emptyList())
        }
        return state
    }

    fun apply(
        data: AttentionData,
        action: String,
        values: Map<String, Any?>,
        fromAgent: Boolean,
        now: AttentionTime,
    ): AttentionData {
        if (action in reads) return data
        if (fromAgent) {
            require(action !in ownerOnly) { "请在注意力页面调整此设置。" }
            require(data.mode !in protectedModes) { "计划已暂停，请在注意力页面恢复。" }
            if (action in setOf("focus_start", "focus_resume")) {
                require(data.mode == "normal") { "请在注意力页面确认开始专注。" }
            }
        }
        val args = AttentionArgs(values)
        val request = args.text("requestId", 128)?.let { "$fromAgent:$action:$it" }
        if (request != null && request in data.requests) return data
        val updated = when (action) {
            "plan_set_mode" -> setMode(data, args.text("mode", 16, required = true)!!, 0, false, now)
            "plan_pause", "vacation_start" -> {
                val until = args.long("until", 0L..MAX_EPOCH) ?: 0L
                val autoResume = args.flag("autoResume") ?: false
                require(until == 0L || until > now.wall) { "结束时间必须在未来。" }
                require(!autoResume || until != 0L) { "自动恢复需要设置结束时间。" }
                val mode = if (action == "plan_pause") "paused" else "vacation"
                setMode(data, mode, until, autoResume, now)
            }
            "plan_resume", "vacation_end" -> {
                if (data.mode in protectedModes) setMode(data, data.returnMode, 0, false, now) else data
            }
            "focus_start" -> startFocus(data, args, now)
            "focus_next" -> startNext(data, now)
            "focus_cycle_settings" -> configureCycle(data, args, now)
            "focus_pause" -> pauseFocus(data, now)
            "focus_resume" -> {
                require(data.mode !in protectedModes) { "请先恢复计划，再继续专注。" }
                if (data.focus.status == "paused") {
                    data.copy(focus = startSegment(data.focus, now))
                } else data
            }
            "focus_stop" -> if (data.focus.status != "idle") {
                finish(data, now, now.wall, automatic = false)
            } else data
            "todo_create" -> {
                require(data.todos.size < 1_000) { "待办已达上限，请整理后再添加。" }
                val todo = updateTodo(AttentionTodo(UUID.randomUUID().toString(), ""), args, now)
                require(todo.title.isNotEmpty()) { "请填写待办标题。" }
                data.copy(todos = data.todos + todo)
            }
            "todo_update", "todo_complete", "todo_delete" -> {
                val id = args.text("id", 128, required = true)
                if (action == "todo_delete") {
                    data.copy(todos = data.todos.filterNot { it.id == id })
                } else {
                    require(data.todos.any { it.id == id }) { "找不到该待办。" }
                    data.copy(todos = data.todos.map { todo ->
                        when {
                            todo.id != id -> todo
                            action == "todo_complete" -> todo.copy(done = true)
                            else -> updateTodo(todo, args, now)
                        }
                    })
                }
            }
            "attention_set_rule" -> setRules(data, args, now)
            "attention_snooze" -> {
                val minutes = args.long("minutes", 0L..MAX_SNOOZE_MINUTES) ?: DEFAULT_SNOOZE_MINUTES
                if (fromAgent) require(minutes > 0) { "请在注意力页面结束免打扰。" }
                val until = if (minutes == 0L) 0 else now.wall + minutes * ATTENTION_MINUTE_MS
                data.copy(snoozeUntil = if (fromAgent) maxOf(until, data.snoozeUntil) else until)
            }
            "monitor_set" -> data.copy(monitor = args.flag("enabled", required = true)!!)
            else -> throw IllegalArgumentException("不支持此注意力操作。")
        }
        val settled = settle(updated, now)
        return if (request == null) settled else settled.copy(requests = (settled.requests + request).takeLast(256))
    }

    fun tick(data: AttentionData, now: AttentionTime): Pair<AttentionData, AttentionTick?> {
        var state = data
        val messages = mutableListOf<String>()
        val endings = state.pendingCompletions.map { AttentionTimerEnd(it) } + state.pendingTimerEvents
        state = state.copy(pendingCompletions = emptyList(), pendingTimerEvents = emptyList())
        if (mayNudge(state, now)) {
            val due = state.todos.filter { !it.done && !it.reminded && it.dueAt in 1..now.wall }
                .sortedWith(compareByDescending<AttentionTodo> { it.priority }.thenBy { it.dueAt })
            if (due.isNotEmpty()) {
                val dueIds = due.mapTo(HashSet()) { it.id }
                state = state.copy(todos = state.todos.map { if (it.id in dueIds) it.copy(reminded = true) else it })
                messages += if (due.size == 1) "待办提醒：${due.first().title}" else "${due.size} 项待办到时间了：${due.first().title}等。"
            }
            val today = now.today.toString()
            if (today > state.reviewDate && now.wall >= now.reviewAt(now.today, state.rules.reviewHour)) {
                val day = state.days[today] ?: AttentionDay()
                state = state.copy(reviewDate = today)
                messages += "今日回顾：专注 ${day.workMs / ATTENTION_MINUTE_MS} 分钟，完成 ${day.count} 次专注。"
            }
        }
        val reminders = messages.takeIf { it.isNotEmpty() }?.joinToString("\n")
        return state to if (endings.isEmpty() && reminders == null) null else AttentionTick(endings, reminders)
    }

    fun nextWakeAt(data: AttentionData, now: AttentionTime): Long {
        val wake = mutableListOf<Long>()
        if (data.autoResume && data.until > now.wall) wake += data.until
        if (data.focus.status == "running") wake += now.wall + remaining(data.focus, now)
        if (data.pendingCompletions.isNotEmpty() || data.pendingTimerEvents.isNotEmpty()) wake += now.wall
        if (!suppressesReminders(data) && data.rules.level > 0) {
            if (data.snoozeUntil > now.wall) {
                wake += data.snoozeUntil
            } else {
                val reviewDay = if (data.reviewDate < now.today.toString()) now.today else now.today.plusDays(1)
                wake += maxOf(now.wall, now.reviewAt(reviewDay, data.rules.reviewHour))
                data.todos.filter { !it.done && !it.reminded && it.dueAt > 0 }
                    .minOfOrNull { it.dueAt }?.let { wake += maxOf(now.wall, it) }
            }
        }
        return wake.minOrNull() ?: 0L
    }

    fun record(data: AttentionData, text: String, now: AttentionTime): AttentionData {
        if (!mayNudge(data, now) || text.isBlank()) return data
        val last = data.nudges.lastOrNull()
        if (last != null) {
            val since = if (last.boot >= 0 && last.boot == now.boot) now.elapsed - last.elapsed else now.wall - last.at
            if (since < data.rules.cooldown * ATTENTION_MINUTE_MS) return data
        }
        val today = now.today.toString()
        val previous = data.days[today] ?: AttentionDay()
        return data.copy(
            days = keepRecentDays(data.days + (today to previous.copy(nudges = previous.nudges + 1)), now),
            nudges = (data.nudges + AttentionNudge(now.wall, text.trim().take(240), now.elapsed, now.boot)).takeLast(40),
        )
    }

    fun suggestion(data: AttentionData, now: AttentionTime): String {
        if (suppressesReminders(data)) return ""
        val midnight = now.today.plusDays(1).atStartOfDay(now.zone).toInstant().toEpochMilli()
        fun available(todo: AttentionTodo): Long =
            (minOf(midnight, todo.dueAt.takeIf { it > 0 } ?: midnight) - now.wall) / ATTENTION_MINUTE_MS
        val next = data.todos.asSequence()
            .filter { !it.done && (it.dueAt == 0L || it.dueAt >= now.wall) }
            .sortedWith(compareByDescending<AttentionTodo> { available(it) >= it.minutes }
                .thenByDescending { it.priority }.thenBy { if (it.dueAt == 0L) Long.MAX_VALUE else it.dueAt })
            .firstOrNull() ?: return ""
        if (available(next) < next.minutes) return "「${next.title}」剩余时间不足，可以先拆成小步骤，或调整截止时间。"
        return "可以从「${next.title}」开始，预留 ${next.minutes} 分钟。"
    }

    private fun setMode(data: AttentionData, mode: String, until: Long, autoResume: Boolean, now: AttentionTime): AttentionData {
        require(mode in modes) { "请选择有效的计划模式。" }
        val protected = mode in protectedModes
        val returnMode = if (protected && data.mode in protectedModes) data.returnMode else if (protected) data.mode else mode
        val state = if (protected) pauseFocus(data, now) else data
        val endOfSuppression = if (suppressesReminders(data)) maxOf(data.suppressedThrough, now.wall) else data.suppressedThrough
        return state.copy(mode = mode, until = until, autoResume = autoResume,
            returnMode = returnMode, suppressedThrough = endOfSuppression)
    }

    private fun startFocus(data: AttentionData, args: AttentionArgs, now: AttentionTime): AttentionData {
        require(data.mode !in protectedModes) { "请先恢复计划，再开始专注。" }
        val taskId = args.text("taskId", 128, allowEmpty = true).orEmpty()
        val task = data.todos.firstOrNull { it.id == taskId }
        require(taskId.isEmpty() || task != null) { "找不到该待办。" }
        val kind = args.text("kind", 16) ?: "work"
        require(kind in AttentionPomodoro.kinds) { "请选择有效的计时类型。" }
        val title = args.text("title", 200, allowEmpty = true)?.takeIf { it.isNotEmpty() }
            ?: task?.title ?: AttentionPomodoro.label(kind)
        val range = if (kind == "long_break") 15L..30L else 1L..MAX_FOCUS_MINUTES
        val minutes = args.long("minutes", range)?.toInt() ?: if (kind == "work") {
            task?.minutes ?: data.pomodoro.workMinutes
        } else data.pomodoro.minutes(kind)
        val current = data.focus
        if (current.status != "idle") {
            val same = current.taskId == taskId && current.title == title && current.minutes == minutes && current.kind == kind
            require(same) { "请先结束当前计时。" }
            return data
        }
        val focus = AttentionFocus(taskId = taskId, title = title, minutes = minutes, kind = kind,
            remaining = minutes * ATTENTION_MINUTE_MS)
        return data.copy(focus = startSegment(focus, now))
    }

    private fun startNext(data: AttentionData, now: AttentionTime): AttentionData {
        require(data.mode !in protectedModes) { "请先恢复计划，再开始计时。" }
        require(data.focus.status == "idle") { "请先结束当前计时。" }
        val kind = data.pomodoro.nextKind
        val minutes = data.pomodoro.minutes(kind)
        val focus = AttentionFocus(title = AttentionPomodoro.label(kind), minutes = minutes,
            kind = kind, remaining = minutes * ATTENTION_MINUTE_MS)
        return data.copy(focus = startSegment(focus, now))
    }

    private fun configureCycle(data: AttentionData, args: AttentionArgs, now: AttentionTime): AttentionData {
        val before = data.pomodoro
        val auto = args.flag("auto") ?: before.auto
        require(!auto || before.auto || !suppressesReminders(data)) { "请先切回自动计划或手动计划。" }
        val alert = args.text("alert", 12) ?: before.alert
        require(alert in AttentionPomodoro.alertModes) { "请选择计时提醒方式。" }
        val cycle = before.copy(
            workMinutes = args.long("workMinutes", 1L..240L)?.toInt() ?: before.workMinutes,
            shortMinutes = args.long("shortMinutes", 1L..15L)?.toInt() ?: before.shortMinutes,
            longMinutes = args.long("longMinutes", 15L..30L)?.toInt() ?: before.longMinutes,
            auto = auto,
            alert = alert,
        )
        val state = data.copy(pomodoro = cycle)
        // Enabling automatic timing is an explicit user action and begins the queued phase when idle.
        return if (auto && !before.auto && data.focus.status == "idle" && !suppressesReminders(data)) {
            startNext(state, now)
        } else state
    }

    private fun startSegment(focus: AttentionFocus, now: AttentionTime) = focus.copy(
        status = "running", endWall = now.wall + focus.remaining,
        endElapsed = now.elapsed + focus.remaining, boot = now.boot,
    )

    private fun pauseFocus(data: AttentionData, now: AttentionTime): AttentionData {
        val focus = data.focus
        if (focus.status != "running") return data
        val left = remaining(focus, now)
        val state = creditWork(data, now, now.wall, focus.remaining - left)
        return state.copy(focus = focus.copy(status = "paused", remaining = left, endWall = 0, endElapsed = 0))
    }

    private fun finish(data: AttentionData, now: AttentionTime, endedAt: Long, automatic: Boolean): AttentionData {
        val focus = data.focus
        val left = remaining(focus, now)
        var state = creditWork(data, now, endedAt, focus.remaining - left)
        var cycle = data.pomodoro
        if (automatic && focus.kind == "work") {
            val date = now.dateAt(endedAt).toString()
            val day = state.days[date] ?: AttentionDay()
            state = state.copy(days = keepRecentDays(state.days + (date to day.copy(count = day.count + 1)), now))
            val count = (cycle.completed + 1).coerceAtMost(AttentionPomodoro.ROUNDS)
            cycle = cycle.copy(completed = count,
                nextKind = if (count == AttentionPomodoro.ROUNDS) "long_break" else "break")
        } else if (automatic && focus.kind == "long_break") {
            cycle = cycle.copy(completed = 0, nextKind = "work")
        } else {
            cycle = cycle.copy(nextKind = if (cycle.completed == AttentionPomodoro.ROUNDS) "long_break" else "work")
        }
        state = state.copy(focus = AttentionFocus(), pomodoro = cycle)
        if (!automatic || suppressesReminders(data)) return state
        // A delayed wake reconciles one elapsed timer. It never backfills a chain of phantom sessions.
        val onTime = now.wall - endedAt in 0L..REMINDER_WINDOW
        val autoStart = cycle.auto && onTime
        if (autoStart) state = startNext(state, now)
        val event = AttentionTimerEnd(focus.kind, focus.title, focus.minutes,
            cycle.nextKind, cycle.minutes(cycle.nextKind), autoStart)
        return state.copy(pendingTimerEvents = (state.pendingTimerEvents + event).takeLast(8))
    }

    private fun creditWork(data: AttentionData, now: AttentionTime, end: Long, worked: Long): AttentionData {
        if (data.focus.kind != "work" || worked <= 0) return data
        val days = data.days.toMutableMap()
        var start = end - worked
        while (start < end) {
            val date = now.dateAt(start)
            val boundary = date.plusDays(1).atStartOfDay(now.zone).toInstant().toEpochMilli()
            val stop = minOf(end, boundary)
            val day = days[date.toString()] ?: AttentionDay()
            days[date.toString()] = day.copy(workMs = day.workMs + stop - start)
            start = stop
        }
        return data.copy(days = keepRecentDays(days, now))
    }

    private fun keepRecentDays(days: Map<String, AttentionDay>, now: AttentionTime): Map<String, AttentionDay> {
        val oldest = now.today.minusDays(90).toString()
        return days.filterKeys { it >= oldest }
    }

    private fun discardReminders(data: AttentionData, through: Long, now: AttentionTime): AttentionData {
        val latestDay = now.dateAt(through)
        val reviewDay = if (now.reviewAt(latestDay, data.rules.reviewHour) <= through) latestDay else latestDay.minusDays(1)
        val missed = data.todos.any { !it.reminded && it.dueAt in 1..through }
        val reviewDate = maxOf(data.reviewDate, reviewDay.toString())
        if (!missed && reviewDate == data.reviewDate) return data
        return data.copy(
            todos = if (missed) data.todos.map { if (it.dueAt in 1..through) it.copy(reminded = true) else it } else data.todos,
            reviewDate = reviewDate,
        )
    }

    private fun updateTodo(todo: AttentionTodo, args: AttentionArgs, now: AttentionTime): AttentionTodo {
        val dueAt = args.long("dueAt", 0L..MAX_EPOCH) ?: todo.dueAt
        return todo.copy(
            title = args.text("title", 200) ?: todo.title,
            priority = args.long("priority", 1L..3L)?.toInt() ?: todo.priority,
            dueAt = dueAt,
            done = args.flag("done") ?: todo.done,
            minutes = args.long("minutes", 1L..MAX_FOCUS_MINUTES)?.toInt() ?: todo.minutes,
            reminded = if (dueAt == todo.dueAt) todo.reminded else dueAt != 0L && dueAt < now.wall,
        )
    }

    private fun setRules(data: AttentionData, args: AttentionArgs, now: AttentionTime): AttentionData {
        val before = data.rules
        val allow = args.packages("allow") ?: before.allow
        val distract = (args.packages("distract") ?: before.distract).filterNot { it in allow }
        val rules = before.copy(
            level = args.long("level", 0L..4L)?.toInt() ?: before.level,
            cooldown = args.long("cooldown", 1L..1_440L)?.toInt() ?: before.cooldown,
            limit = args.long("limit", 1L..1_440L)?.toInt() ?: before.limit,
            switches = args.long("switches", 1L..100L)?.toInt() ?: before.switches,
            allow = allow,
            distract = distract,
            purposes = args.purposes() ?: before.purposes,
            reviewHour = args.long("reviewHour", 0L..23L)?.toInt() ?: before.reviewHour,
        )
        val state = data.copy(rules = rules)
        return if (rules.reviewHour != before.reviewHour && now.wall >= now.reviewAt(now.today, rules.reviewHour)) {
            state.copy(reviewDate = maxOf(data.reviewDate, now.today.toString()))
        } else state
    }

    private fun sameBoot(focus: AttentionFocus, now: AttentionTime) = focus.boot >= 0 && focus.boot == now.boot

    private const val MAX_FOCUS_MINUTES = 720L
    private const val MAX_SNOOZE_MINUTES = 10_080L
    private const val DEFAULT_SNOOZE_MINUTES = 15L
    private const val MAX_EPOCH = 253_402_300_799_999L

    private class AttentionArgs(private val values: Map<String, Any?>) {
        fun text(key: String, max: Int, required: Boolean = false, allowEmpty: Boolean = false): String? {
            if (key !in values && !required) return null
            val value = values[key] as? String
            require(value != null && value.length <= max && (allowEmpty || value.isNotBlank())) { "请检查输入内容。" }
            return value.trim()
        }

        fun long(key: String, range: LongRange): Long? {
            if (key !in values) return null
            val value = values[key]
            val integer = when (value) {
                is Int -> value.toLong()
                is Long -> value
                is Double -> value.toLong().takeIf { it.toDouble() == value }
                else -> null
            }
            require(integer != null && integer in range) { "数值超出可用范围。" }
            return integer
        }

        fun flag(key: String, required: Boolean = false): Boolean? {
            if (key !in values && !required) return null
            val value = values[key] as? Boolean
            require(value != null) { "请检查开关选项。" }
            return value
        }

        fun packages(key: String): List<String>? {
            if (key !in values) return null
            val list = values[key] as? List<*>
            require(list != null && list.size <= 300) { "应用列表超出可用范围。" }
            return list.map(::packageName).distinct()
        }

        fun purposes(): Map<String, String>? {
            if ("purposes" !in values) return null
            val map = values["purposes"] as? Map<*, *>
            require(map != null && map.size <= 300) { "应用用途列表超出可用范围。" }
            return map.map { (key, value) ->
                val text = value as? String
                require(text != null && text.length <= 120) { "请检查应用用途。" }
                packageName(key) to text.trim()
            }.filter { it.second.isNotEmpty() }.toMap()
        }

        private fun packageName(value: Any?): String {
            require(value is String && value.length <= 255 && packagePattern.matches(value)) { "请选择有效的应用。" }
            return value
        }
    }
}
