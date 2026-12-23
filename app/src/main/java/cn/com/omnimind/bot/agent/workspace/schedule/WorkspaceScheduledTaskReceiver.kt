package cn.com.omnimind.bot.agent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import cn.com.omnimind.baselib.util.OmniLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class WorkspaceScheduledTaskReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != WorkspaceScheduledTaskScheduler.ACTION_SCHEDULED_TASK_TRIGGER &&
            action != WorkspaceScheduledTaskScheduler.ACTION_CONFIRM_SCHEDULED_TASK &&
            action != WorkspaceScheduledTaskScheduler.ACTION_DISMISS_SCHEDULED_TASK
        ) return
        val taskId = intent.getStringExtra(WorkspaceScheduledTaskScheduler.EXTRA_TASK_ID)
            ?.trim()
            .orEmpty()
        if (taskId.isEmpty()) {
            return
        }
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val scheduler = WorkspaceScheduledTaskScheduler(context)
                if (action == WorkspaceScheduledTaskScheduler.ACTION_SCHEDULED_TASK_TRIGGER) {
                    val dueAt = intent.getLongExtra(WorkspaceScheduledTaskScheduler.EXTRA_DUE_AT, 0)
                    scheduler.onAlarmTriggered(taskId, dueAt.takeIf { it > 0 })
                } else {
                    val token = intent.getStringExtra(WorkspaceScheduledTaskScheduler.EXTRA_APPROVAL_TOKEN) ?: return@launch
                    scheduler.onApprovalResponse(taskId, token,
                        approved = action == WorkspaceScheduledTaskScheduler.ACTION_CONFIRM_SCHEDULED_TASK,
                    )
                }
            } catch (t: Throwable) {
                OmniLog.e(
                    "WorkspaceTaskReceiver",
                    "trigger failed taskId=$taskId message=${t.message}"
                )
            } finally {
                pendingResult.finish()
            }
        }
    }
}
