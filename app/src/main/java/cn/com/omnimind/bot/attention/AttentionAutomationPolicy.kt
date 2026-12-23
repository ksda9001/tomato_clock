package cn.com.omnimind.bot.attention

import android.content.Context
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal enum class ScheduledDisposition { RUN, REQUEST_CONFIRMATION, DISCARD }

internal object AttentionAutomationPolicy {
    fun disposition(context: Context, dueAt: Long): ScheduledDisposition {
        val (mode, cutoff) = AttentionStore.automationPolicyState(context)
        return disposition(mode, dueAt, cutoff)
    }

    fun disposition(mode: String, dueAt: Long, suppressedThrough: Long): ScheduledDisposition = when {
        dueAt <= suppressedThrough -> ScheduledDisposition.DISCARD
        mode == "normal" -> ScheduledDisposition.RUN
        mode == "manual" -> ScheduledDisposition.REQUEST_CONFIRMATION
        else -> ScheduledDisposition.DISCARD
    }

    fun allowsReminder(context: Context, dueAt: Long): Boolean =
        disposition(context, dueAt) != ScheduledDisposition.DISCARD
}

/** Host-only admission decision. The ACP session still owns prompt execution and cancellation. */
internal class ScheduledPromptAdmission(val mayStart: () -> Boolean) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ScheduledPromptAdmission>
}
