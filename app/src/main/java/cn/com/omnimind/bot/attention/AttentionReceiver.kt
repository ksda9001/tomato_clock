package cn.com.omnimind.bot.attention

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.json.JSONObject

class AttentionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val c = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (intent.action) {
                    PAUSE_TIMER -> AttentionStore.apply(c, "focus_pause", JSONObject(), false)
                    PAUSE -> AttentionStore.apply(c, "plan_pause", JSONObject(), false)
                    LATER -> AttentionStore.apply(c, "attention_snooze", JSONObject().put("minutes", 15), false)
                    else -> AttentionService.deliverTick(c)
                }
                AttentionBridge.onChanged(c)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val PAUSE_TIMER = "cc.norns.attention.PAUSE_TIMER"
        const val PAUSE = "cc.norns.attention.PAUSE"
        const val LATER = "cc.norns.attention.LATER"
        private const val TICK = "cc.norns.attention.TICK"
        fun action(c: Context, id: String): PendingIntent = PendingIntent.getBroadcast(
            c, 5811, Intent(c, AttentionReceiver::class.java).setAction(id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        @Synchronized
        fun schedule(c: Context) {
            val alarms = c.getSystemService(AlarmManager::class.java) ?: return
            val next = listOf(AttentionStore.nextWakeAt(c), AttentionCompanion.nextWakeAt(c))
                .filter { it > 0L }.minOrNull() ?: 0L
            val pending = action(c, TICK)
            if (next == 0L) {
                alarms.cancel(pending)
                return
            }
            if (AttentionBridge.exact(c)) {
                try {
                    alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending)
                    return
                } catch (_: SecurityException) {
                    // Permission may have changed between the check and this call.
                }
            }
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending)
        }
    }
}

/** Reconcile overdue timers after a process loss. Exact delivery is owned by AlarmManager. */
class AttentionRecoveryWorker(c: Context, args: WorkerParameters) : CoroutineWorker(c, args) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val c = applicationContext
        if (AttentionStore.mode(c) != "paused") AttentionService.deliverTick(c)
        AttentionBridge.onChanged(c)
        Result.success()
    }

    companion object {
        private const val NAME = "attention_recovery"
        fun update(c: Context) {
            val work = WorkManager.getInstance(c)
            val timer = AttentionStore.snapshot(c).getJSONObject("focus").optString("status") == "running"
            if (AttentionStore.mayMonitor(c) || timer || AttentionCompanion.wantsBackgroundWake(c)) {
                val request = PeriodicWorkRequestBuilder<AttentionRecoveryWorker>(15, TimeUnit.MINUTES)
                    .setInitialDelay(15, TimeUnit.MINUTES).build()
                work.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
            } else work.cancelUniqueWork(NAME)
        }
    }
}
