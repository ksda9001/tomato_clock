package cn.com.omnimind.bot.attention

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionPolicyTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val day = LocalDate.of(2026, 12, 21)
    private fun at(hour: Int, minute: Int = 0): Long =
        day.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun dueSlotRunsOnceInWindowAndDeduplicatesSameDay() {
        val config = CompanionConfig(enabled = true, morningHour = 9, middayHour = 14, eveningHour = 21)
        val first = CompanionPolicy.dueScheduledSlot(
            config = config,
            state = CompanionState(),
            mode = "normal",
            suppressedThrough = 0L,
            snoozeUntil = 0L,
            nowWall = at(9, 10),
            zone = zone,
        )
        assertNotNull(first)
        assertEquals(CompanionSlot.MORNING, first!!.slot)
        assertEquals(SlotDecision.RUN_AI, first.decision)

        val afterRun = CompanionPolicy.recordRun(CompanionState(), day.toString(), at(9, 10), first.slot)
        val repeat = CompanionPolicy.dueScheduledSlot(
            config = config,
            state = afterRun,
            mode = "normal",
            suppressedThrough = 0L,
            snoozeUntil = 0L,
            nowWall = at(9, 30),
            zone = zone,
        )
        assertNull(repeat)
    }

    @Test
    fun vacationOrPausedRecoveryDoesNotBackfillMissedSlot() {
        val config = CompanionConfig(morningHour = 9, middayHour = 14, eveningHour = 21)
        val afterVacation = CompanionPolicy.dueScheduledSlot(
            config = config,
            state = CompanionState(),
            mode = "normal",
            suppressedThrough = at(9, 45),
            snoozeUntil = 0L,
            nowWall = at(9, 50),
            zone = zone,
        )
        assertEquals(CompanionSlot.MORNING, afterVacation?.slot)
        assertEquals(SlotDecision.CONSUME_SILENT, afterVacation?.decision)

        val expiredWindow = CompanionPolicy.dueScheduledSlot(
            config = config,
            state = CompanionState(),
            mode = "normal",
            suppressedThrough = 0L,
            snoozeUntil = 0L,
            nowWall = at(11, 0),
            zone = zone,
        )
        assertEquals(CompanionSlot.MORNING, expiredWindow?.slot)
        assertEquals(SlotDecision.CONSUME_SILENT, expiredWindow?.decision)
    }

    @Test
    fun manualModeOnlyNotifiesWithoutAutoCallingModel() {
        val action = CompanionPolicy.dueScheduledSlot(
            config = CompanionConfig(morningHour = 9, middayHour = -1, eveningHour = -1),
            state = CompanionState(),
            mode = "manual",
            suppressedThrough = 0L,
            snoozeUntil = 0L,
            nowWall = at(9, 5),
            zone = zone,
        )
        assertEquals(CompanionSlot.MORNING, action?.slot)
        assertEquals(SlotDecision.NOTIFY_ONLY, action?.decision)
    }

    @Test
    fun eventCooldownDailyCapAndNewDayReset() {
        val config = CompanionConfig(enabled = true, dailyCap = 2, cooldownMinutes = 30)
        val s0 = CompanionState()
        assertTrue(CompanionPolicy.canRunEvent(config, s0, CompanionEvent.DISTRACTION, "normal", 0L, at(10, 0), zone))

        val s1 = CompanionPolicy.recordRun(s0, day.toString(), at(10, 0))
        // Inside 30-min cooldown
        assertFalse(CompanionPolicy.canRunEvent(config, s1, CompanionEvent.DISTRACTION, "normal", 0L, at(10, 20), zone))
        // Outside cooldown, still under daily cap
        assertTrue(CompanionPolicy.canRunEvent(config, s1, CompanionEvent.FOCUS_COMPLETE, "normal", 0L, at(10, 35), zone))

        val s2 = CompanionPolicy.recordRun(s1, day.toString(), at(10, 35))
        // Daily cap reached
        assertFalse(CompanionPolicy.canRunEvent(config, s2, CompanionEvent.URGENT_NOTICE, "normal", 0L, at(12, 0), zone))
        // Next day resets count
        val tomorrow = day.plusDays(1).atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
        assertTrue(CompanionPolicy.canRunEvent(config, s2, CompanionEvent.URGENT_NOTICE, "normal", 0L, tomorrow, zone))
    }

    @Test
    fun manualCheckInBypassesCooldownButRespectsPaused() {
        val config = CompanionConfig(enabled = false, dailyCap = 1, cooldownMinutes = 120)
        val state = CompanionPolicy.recordRun(CompanionState(), day.toString(), at(10, 0))
        assertTrue(CompanionPolicy.canRunEvent(config, state, CompanionEvent.MANUAL, "normal", 0L, at(10, 1), zone))
        assertTrue(CompanionPolicy.canRunEvent(config, state, CompanionEvent.MANUAL, "manual", 0L, at(10, 1), zone))
        assertTrue(CompanionPolicy.canRunEvent(config, state, CompanionEvent.MANUAL, "vacation", 0L, at(10, 1), zone))
        assertFalse(CompanionPolicy.canRunEvent(config, state, CompanionEvent.MANUAL, "paused", 0L, at(10, 1), zone))
    }

    @Test
    fun nextCheckInAtComputesEarliestEnabledSlotAndRespectsDisabledOrPaused() {
        val config = CompanionConfig(morningHour = 9, middayHour = 14, eveningHour = 21)
        val state = CompanionPolicy.markSlotConsumed(CompanionState(), CompanionSlot.MORNING, day.toString())
        assertEquals(at(14, 0), CompanionPolicy.nextCheckInAt(config, state, "normal", 0L, at(10, 0), zone))
        assertEquals(0L, CompanionPolicy.nextCheckInAt(config.copy(enabled = false), state, "normal", 0L, at(10, 0), zone))
        assertEquals(0L, CompanionPolicy.nextCheckInAt(config, state, "paused", 0L, at(10, 0), zone))
    }

    @Test
    fun reasoningEffortNormalizationDefaultsAndAcceptsValidLevels() {
        assertEquals("default", CompanionConfig().normalized().reasoningEffort)
        for (level in listOf("default", "none", "low", "medium", "high", "max")) {
            assertEquals(level, CompanionPolicy.normalizeReasoningEffort(level))
            assertEquals(level, CompanionConfig(reasoningEffort = level).normalized().reasoningEffort)
        }
        assertEquals("high", CompanionPolicy.normalizeReasoningEffort(" HIGH "))
        assertEquals("default", CompanionPolicy.normalizeReasoningEffort(""))
        assertEquals("default", CompanionPolicy.normalizeReasoningEffort("ultra"))
        assertEquals("default", CompanionPolicy.normalizeReasoningEffort("extreme"))
        assertEquals("default", CompanionPolicy.normalizeReasoningEffort(null))
    }

    @Test
    fun urgentNoticeTriggerOmitsRawBodyAndContextTruncatesMemory() {
        val msg = CompanionPolicy.buildTriggerMessage(CompanionEvent.URGENT_NOTICE.key, "重要通知", "验证码123456")
        assertFalse(msg.contains("123456"))
        assertTrue(msg.contains("隐私"))

        val snapshot = CompanionContextSnapshot(
            mode = "normal",
            focusStatus = "running",
            focusTitle = "写报告",
            focusMinutes = 25,
            todayMinutes = 45,
            todayCount = 2,
            todayNudges = 1,
            todos = (1..8).map { i ->
                CompanionTodoSummary(title = "任务$i", done = i == 1, priority = 2, minutes = 15)
            },
        )
        val ctx = CompanionPolicy.buildCompanionContextBlock(
            longTermMemory = "长".repeat(2000),
            todayMemory = "# 2026-12-21 Daily Memory\n\n" + "今".repeat(1200),
            snapshot = snapshot,
        )
        assertTrue(ctx.contains("[companion_memory]"))
        assertTrue(ctx.contains("写报告"))
        assertFalse(ctx.contains("任务1"))
        assertTrue(ctx.contains("任务2"))
        assertTrue(ctx.contains("任务6"))
        assertFalse(ctx.contains("任务7"))
        assertTrue(ctx.length < 2600)
    }
}
