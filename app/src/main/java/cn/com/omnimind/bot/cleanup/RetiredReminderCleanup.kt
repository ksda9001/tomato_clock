package cn.com.omnimind.bot.cleanup

import android.app.NotificationManager
import android.content.Context
import androidx.work.WorkManager

/** Only remove delivery state from the retired assistant. Preserve accounts and conversations. */
internal object RetiredReminderCleanup {
    fun run(context: Context) {
        val state = context.getSharedPreferences("na_notification_delivery", Context.MODE_PRIVATE)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channels = listOf("na_message_connection", "na_personal_messages")
        if (!state.contains("state") && channels.none { manager.getNotificationChannel(it) != null }) return
        WorkManager.getInstance(context).cancelUniqueWork("na_notification_recovery")
        channels.forEach { manager.deleteNotificationChannel(it) }
        state.edit().remove("state").apply()
    }
}
