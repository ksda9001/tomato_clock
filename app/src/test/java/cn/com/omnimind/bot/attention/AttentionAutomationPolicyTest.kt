package cn.com.omnimind.bot.attention

import org.junit.Assert.assertEquals
import org.junit.Test

class AttentionAutomationPolicyTest {
    @Test
    fun `scheduled occurrence requires an approval only in manual mode`() {
        assertEquals(ScheduledDisposition.RUN, dispatch("normal"))
        assertEquals(ScheduledDisposition.REQUEST_CONFIRMATION, dispatch("manual"))
        for (mode in listOf("free", "vacation", "paused")) {
            assertEquals(ScheduledDisposition.DISCARD, dispatch(mode))
        }
    }

    @Test
    fun `alarm delivered after resume cannot replay an occurrence due during protection`() {
        for (mode in listOf("normal", "manual")) {
            assertEquals(ScheduledDisposition.DISCARD, dispatch(mode, cutoff = 1000L, dueAt = 999L))
            assertEquals(ScheduledDisposition.DISCARD, dispatch(mode, cutoff = 1000L, dueAt = 1000L))
        }
        assertEquals(ScheduledDisposition.RUN, dispatch("normal", cutoff = 1000L, dueAt = 1001L))
        assertEquals(ScheduledDisposition.REQUEST_CONFIRMATION, dispatch("manual", cutoff = 1000L, dueAt = 1001L))
    }

    private fun dispatch(mode: String, cutoff: Long = 0L, dueAt: Long = 1000L) =
        AttentionAutomationPolicy.disposition(mode, dueAt, cutoff)
}
