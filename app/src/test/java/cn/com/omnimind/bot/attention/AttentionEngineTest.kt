package cn.com.omnimind.bot.attention

import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AttentionEngineTest {
    private val base = time("2026-12-21T12:00:00Z")

    @Test
    fun automaticCycleRunsFourWorkIntervalsThenOneLongBreakAndRepeats() {
        var now = base
        var state = apply(AttentionData(), "focus_cycle_settings", "auto" to true,
            "workMinutes" to 25, "shortMinutes" to 5, "longMinutes" to 20)
        assertEquals("running", state.focus.status)
        repeat(4) { round ->
            assertEquals("work", state.focus.kind)
            now = now.advance(25)
            state = settle(state, now)
            val last = round == 3
            assertEquals(round + 1, state.pomodoro.completed)
            assertEquals(if (last) "long_break" else "break", state.focus.kind)
            assertEquals(if (last) 20 else 5, state.focus.minutes)
            val (consumed, tick) = AttentionEngine.tick(state, now)
            assertEquals(true, tick?.timers?.single()?.startedNext)
            assertEquals("work", tick?.timers?.single()?.kind)
            assertNull(AttentionEngine.tick(consumed, now).second)
            state = consumed
            now = now.advance(if (last) 20 else 5)
            val afterBreak = settle(state, now)
            assertEquals("work", afterBreak.focus.kind)
            assertEquals(if (last) 0 else round + 1, afterBreak.pomodoro.completed)
            state = AttentionEngine.tick(afterBreak, now).first
        }
        assertEquals(4, state.days[now.today.toString()]?.count)
        assertEquals(100 * ATTENTION_MINUTE_MS, state.days[now.today.toString()]?.workMs)
    }

    @Test
    fun manualFourthRoundQueuesLongBreakUntilStartedAndCompleted() {
        val ready = AttentionData(pomodoro = AttentionPomodoro(completed = 3, longMinutes = 30))
        val active = apply(ready, "focus_start", "minutes" to 1)
        val finished = settle(active, base.advance(1))
        assertEquals("idle", finished.focus.status)
        assertEquals("long_break", finished.pomodoro.nextKind)
        val rest = apply(finished, "focus_next", now = base.advance(1))
        assertEquals(30, rest.focus.minutes)
        val cancelledRest = apply(rest, "focus_stop", now = base.advance(2))
        assertEquals(4, cancelledRest.pomodoro.completed)
        assertEquals("long_break", cancelledRest.pomodoro.nextKind)
        val resumed = apply(cancelledRest, "focus_next", now = base.advance(2))
        val afterRest = settle(resumed, base.advance(32))
        assertEquals("idle", afterRest.focus.status)
        assertEquals(0, afterRest.pomodoro.completed)
    }

    @Test
    fun protectionAndDelayedWakeDoNotStartUnattendedTimers() {
        val work = apply(AttentionData(), "focus_cycle_settings", "auto" to true)
        val stop = apply(work, "plan_pause", now = base.advance(4))
        val later = base.advance(45)
        assertEquals("paused", settle(stop, later).focus.status)
        assertNull(AttentionEngine.tick(settle(stop, later), later).second)
        val caughtUp = settle(work, later)
        assertEquals("idle", caughtUp.focus.status)
        assertEquals(1, caughtUp.pomodoro.completed)
        assertEquals("break", caughtUp.pomodoro.nextKind)
        assertEquals(false, AttentionEngine.tick(caughtUp, later).second?.timers?.single()?.startedNext)
        assertThrows(IllegalArgumentException::class.java) {
            apply(AttentionData(), "focus_cycle_settings", "longMinutes" to 14)
        }
        assertThrows(IllegalArgumentException::class.java) {
            apply(AttentionData(), "focus_cycle_settings", "auto" to true, agent = true)
        }
    }

    @Test
    fun readsOldStateAndPreservesSettingsAndQueuedPhaseAcrossReboot() {
        val old = Json.decodeFromString<AttentionData>("""{"focus":{"status":"idle"},"pendingCompletions":["work"]}""")
        assertEquals(AttentionPomodoro(), old.pomodoro)
        assertEquals("work", AttentionEngine.tick(old, base).second?.timers?.single()?.kind)
        val state = apply(AttentionData(), "focus_cycle_settings", "auto" to true, "alert" to "vibrate")
        val saved = Json.decodeFromString<AttentionData>(Json.encodeToString(state))
        val reboot = base.advance(25).copy(boot = base.boot + 1, elapsed = 5000)
        val recovered = settle(saved, reboot)
        assertEquals("break", recovered.focus.kind)
        assertEquals(1, recovered.pomodoro.completed)
        assertEquals("vibrate", recovered.pomodoro.alert)
        assertEquals(5 * ATTENTION_MINUTE_MS, AttentionEngine.remaining(recovered.focus, reboot))
    }

    @Test
    fun resumingSuggestsWorkThatFitsWithoutReschedulingMissedTasks() {
        val tasks = listOf(
            AttentionTodo("1", "已错过", 3, base.wall - 1),
            AttentionTodo("2", "写报告", 3, base.wall + 5 * ATTENTION_MINUTE_MS),
            AttentionTodo("3", "校对", 2),
        )
        val vacation = AttentionData(mode = "vacation", todos = tasks)
        assertEquals("", AttentionEngine.suggestion(vacation, base))
        val active = apply(vacation, "vacation_end")
        assertTrue(AttentionEngine.suggestion(active, base).contains("校对"))
        val late = time("2026-12-21T23:58:00Z")
        assertTrue(AttentionEngine.suggestion(active, late).contains("拆成小步骤"))
        assertEquals(tasks.map { it.dueAt }, active.todos.map { it.dueAt })
    }

    @Test
    fun automaticExpiryRestoresThePreviousModeWithoutReplayingReminders() {
        val end = base.wall + 30 * ATTENTION_MINUTE_MS
        val manual = apply(AttentionData(), "plan_set_mode", "mode" to "manual")
        val scheduled = apply(manual, "todo_create", "title" to "会议", "dueAt" to end - ATTENTION_MINUTE_MS)
        val paused = apply(scheduled, "plan_pause", "until" to end, "autoResume" to true)

        assertEquals(end, AttentionEngine.nextWakeAt(paused, base))
        assertEquals("paused", settle(paused, base.advance(29)).mode)
        assertThrows(IllegalArgumentException::class.java) { apply(paused, "plan_resume", agent = true) }
        assertThrows(IllegalArgumentException::class.java) {
            apply(paused, "plan_pause", "until" to end - ATTENTION_MINUTE_MS, agent = true)
        }

        val now = base.advance(31)
        val resumed = settle(paused, now)
        assertEquals("manual", resumed.mode)
        assertEquals(end, resumed.suppressedThrough)
        assertTrue(resumed.todos.single().reminded)
        assertFalse(resumed.todos.single().done)
        assertNull(AttentionEngine.tick(resumed, now).second)
    }

    @Test
    fun manualVacationPausesTheTimerUntilTheUserResumesIt() {
        val focus = apply(AttentionData(), "focus_start", "minutes" to 10)
        val vacation = apply(focus, "vacation_start", "until" to base.advance(10).wall,
            "autoResume" to false, now = base.advance(2))
        assertEquals("paused", vacation.focus.status)
        assertEquals(8 * ATTENTION_MINUTE_MS, vacation.focus.remaining)
        val later = base.advance(15)
        assertEquals("vacation", settle(vacation, later).mode)
        assertThrows(IllegalArgumentException::class.java) { apply(vacation, "focus_resume", now = later) }
        assertThrows(IllegalArgumentException::class.java) {
            apply(vacation, "plan_set_mode", "mode" to "normal", now = later, agent = true)
        }
        val normal = apply(vacation, "vacation_end", now = later)
        assertEquals("paused", normal.focus.status)
        val resumed = apply(normal, "focus_resume", now = later)
        val finished = settle(resumed, later.advance(8))
        assertEquals(AttentionDay(10 * ATTENTION_MINUTE_MS, count = 1), finished.days[later.today.toString()])
    }

    @Test
    fun timerUsesElapsedRealtimeOnTheSameBootAndWallDeadlineAcrossReboot() {
        val active = apply(AttentionData(), "focus_start", "minutes" to 10)
        val jumpedWall = base.advance(4).copy(wall = base.advance(64).wall)
        val corrected = settle(active, jumpedWall)
        assertEquals(6 * ATTENTION_MINUTE_MS, AttentionEngine.remaining(corrected.focus, jumpedWall))
        assertEquals(jumpedWall.advance(6).wall, corrected.focus.endWall)

        val restarted = jumpedWall.advance(4).copy(boot = 9, elapsed = 45_000)
        val persisted = Json.decodeFromString<AttentionData>(Json.encodeToString(corrected))
        val recovered = settle(persisted, restarted)
        assertEquals(2 * ATTENTION_MINUTE_MS, AttentionEngine.remaining(recovered.focus, restarted))
        assertEquals(restarted.elapsed + 2 * ATTENTION_MINUTE_MS, recovered.focus.endElapsed)

        val later = restarted.advance(4)
        val completed = settle(recovered, later)
        assertEquals("idle", completed.focus.status)
        assertEquals(10 * ATTENTION_MINUTE_MS, completed.days[later.today.toString()]?.workMs)
        assertEquals(later.wall, AttentionEngine.nextWakeAt(completed, later))
        val (consumed, message) = AttentionEngine.tick(completed, later)
        assertNotNull(message)
        assertNull(AttentionEngine.tick(consumed, later).second)
        assertEquals(1, consumed.days[later.today.toString()]?.count)
    }

    @Test
    fun stopCreditsOnlyActualActiveMinutesAndBreakDoesNotCount() {
        val active = apply(AttentionData(), "focus_start", "minutes" to 15)
        val paused = apply(active, "focus_pause", now = base.advance(4))
        val resumed = apply(paused, "focus_resume", now = base.advance(16))
        val stopped = apply(resumed, "focus_stop", now = base.advance(20))
        val day = AttentionDay(8 * ATTENTION_MINUTE_MS)
        assertEquals(day, stopped.days[base.today.toString()])
        assertNull(AttentionEngine.tick(stopped, base.advance(20)).second)

        val later = base.advance(20)
        val resting = apply(stopped, "focus_start", "minutes" to 2, "kind" to "break", now = later)
        val finished = settle(resting, later.advance(2))
        assertEquals(day, finished.days[base.today.toString()])
        assertEquals("break", AttentionEngine.tick(finished, later.advance(2)).second?.timers?.single()?.kind)
    }

    @Test
    fun focusSpanningMidnightAllocatesMinutesToTheCorrectDates() {
        val beforeMidnight = time("2026-12-21T23:58:00Z")
        val started = apply(AttentionData(), "focus_start", "minutes" to 5, now = beforeMidnight)
        val afterMidnight = beforeMidnight.advance(7)
        val finished = settle(started, afterMidnight)
        assertEquals(AttentionDay(2 * ATTENTION_MINUTE_MS), finished.days["2026-12-21"])
        assertEquals(AttentionDay(3 * ATTENTION_MINUTE_MS, count = 1), finished.days["2026-12-22"])
    }

    @Test
    fun completedWorkAndBreakSurviveSeparateReadsUntilTickConsumesBoth() {
        val work = apply(AttentionData(), "focus_start", "minutes" to 1)
        val afterWork = settle(work, base.advance(1))
        assertEquals("idle", afterWork.focus.status)
        val rest = apply(afterWork, "focus_start", "minutes" to 1, "kind" to "break", now = base.advance(1))
        val now = base.advance(2)
        val afterRest = settle(rest, now)
        val (consumed, message) = AttentionEngine.tick(afterRest, now)
        assertEquals(listOf("work", "break"), message?.timers?.map { it.kind })
        assertNull(AttentionEngine.tick(consumed, now).second)
        assertEquals(AttentionDay(ATTENTION_MINUTE_MS, count = 1), consumed.days[now.today.toString()])
    }

    @Test
    fun overdueSleepDoesNotAccumulateTodoOrReviewReminders() {
        val evening = time("2026-12-21T20:57:00Z")
        val todo = apply(AttentionData(), "todo_create", "title" to "明天检查", "dueAt" to evening.advance(3).wall,
            now = evening)
        val late = evening.advance(20)
        val settled = settle(todo, late)
        assertTrue(settled.todos.single().reminded)
        assertEquals("2026-12-21", settled.reviewDate)
        assertNull(AttentionEngine.tick(settled, late).second)
    }

    @Test
    fun snoozeSuppressesCrossedRemindersButAllowsLaterOnes() {
        val missed = apply(AttentionData(), "todo_create", "title" to "较早待办", "dueAt" to base.advance(2).wall)
        val future = apply(missed, "todo_create", "title" to "较晚待办", "dueAt" to base.advance(6).wall)
        val snoozed = apply(future, "attention_snooze", "minutes" to 5)
        assertEquals(base.advance(5).wall, AttentionEngine.nextWakeAt(snoozed, base))

        val wake = base.advance(6)
        val (consumed, message) = AttentionEngine.tick(settle(snoozed, wake), wake)
        assertEquals("待办提醒：较晚待办", message?.reminders)
        assertNull(AttentionEngine.tick(consumed, wake).second)
        assertTrue(consumed.todos.all { it.reminded })
    }

    @Test
    fun rulesAndManualConfirmationAreEnforcedAtTheMutationBoundary() {
        val manual = apply(AttentionData(), "plan_set_mode", "mode" to "manual")
        assertThrows(IllegalArgumentException::class.java) { apply(manual, "focus_start", agent = true) }
        assertThrows(IllegalArgumentException::class.java) { apply(manual, "monitor_set", "enabled" to true, agent = true) }
        assertThrows(IllegalArgumentException::class.java) { apply(manual, "attention_set_rule", "level" to 0, agent = true) }
        assertThrows(IllegalArgumentException::class.java) { apply(manual, "focus_start", "minutes" to -25) }
        assertThrows(IllegalArgumentException::class.java) { apply(manual, "plan_pause", "autoResume" to true) }
        assertThrows(IllegalArgumentException::class.java) { apply(manual, "todo_create", "title" to "", "minutes" to 25) }
        assertThrows(IllegalArgumentException::class.java) { apply(manual, "todo_create", "title" to "任务", "dueAt" to 1.5) }

        val approved = apply(manual, "focus_start")
        assertEquals("running", approved.focus.status)
        assertEquals(approved, apply(approved, "focus_start", now = base.advance(3)))
        val paused = apply(approved, "focus_pause", now = base.advance(4))
        assertThrows(IllegalArgumentException::class.java) {
            apply(paused, "focus_resume", now = base.advance(9), agent = true)
        }
        assertEquals("running", apply(paused, "focus_resume", now = base.advance(9)).focus.status)
    }

    @Test
    fun suppressionCutoffTracksQuietModesAndStopsAtTheActualResumeTime() {
        val manual = apply(AttentionData(), "plan_set_mode", "mode" to "manual")
        assertEquals(0L, AttentionEngine.suppressedThrough(manual, base.advance(3)))
        val free = apply(manual, "plan_set_mode", "mode" to "free", now = base.advance(3))
        assertEquals(base.advance(5).wall, AttentionEngine.suppressedThrough(free, base.advance(5)))
        val vacation = apply(free, "vacation_start", "until" to base.advance(12).wall,
            "autoResume" to true, now = base.advance(5))
        val afterVacation = settle(vacation, base.advance(15))
        assertEquals("free", afterVacation.mode)
        assertEquals(base.advance(15).wall, AttentionEngine.suppressedThrough(afterVacation, base.advance(15)))
        val resumed = apply(afterVacation, "plan_set_mode", "mode" to "manual", now = base.advance(17))
        assertEquals(base.advance(17).wall, AttentionEngine.suppressedThrough(resumed, base.advance(19)))
    }

    @Test
    fun currentTodoAndReviewNotifyOnceOnTheirDueDate() {
        val evening = time("2026-12-21T20:59:00Z")
        val due = evening.advance(1)
        val todo = apply(AttentionData(), "todo_create", "title" to "今天复查", "dueAt" to due.wall, now = evening)
        assertEquals(due.wall, AttentionEngine.nextWakeAt(todo, evening))
        val (consumed, message) = AttentionEngine.tick(settle(todo, due), due)
        assertTrue(message?.reminders.orEmpty().contains("待办提醒：今天复查"))
        assertTrue(message?.reminders.orEmpty().contains("今日回顾"))
        assertNull(AttentionEngine.tick(consumed, due).second)
        assertEquals(due.advance(24 * 60).wall, AttentionEngine.nextWakeAt(consumed, due))
    }

    @Test
    fun replayedTodoCreationAndConcurrentInterventionRequestsAreIdempotent() {
        val created = apply(AttentionData(), "todo_create", "title" to "任务", "requestId" to "turn-1-call-1")
        val replay = apply(created, "todo_create", "title" to "任务", "requestId" to "turn-1-call-1")
        assertEquals(created, replay)
        assertEquals(1, replay.todos.size)

        val record = AttentionEngine.record(replay, "切换应用过多", base)
        val wallJump = base.advance(1).copy(wall = base.advance(150).wall)
        assertEquals(record, AttentionEngine.record(record, "停留过久", wallJump))
        val later = AttentionEngine.record(record, "停留过久", base.advance(10))
        assertEquals(2, later.days[base.today.toString()]?.nudges)
        val paused = apply(later, "plan_pause", now = base.advance(10))
        assertEquals(paused, AttentionEngine.record(paused, "停留过久", base.advance(50)))
    }

    private fun apply(
        data: AttentionData,
        action: String,
        vararg args: Pair<String, Any?>,
        now: AttentionTime = base,
        agent: Boolean = false,
    ) = AttentionEngine.apply(settle(data, now), action, args.toMap(), agent, now)

    private fun settle(data: AttentionData, now: AttentionTime) = AttentionEngine.settle(data, now)

    private fun AttentionTime.advance(minutes: Long) = copy(
        wall = wall + minutes * ATTENTION_MINUTE_MS, elapsed = elapsed + minutes * ATTENTION_MINUTE_MS,
    )

    private fun time(iso: String) = AttentionTime(Instant.parse(iso).toEpochMilli(), 300_000, 8, ZoneId.of("UTC"))
}
