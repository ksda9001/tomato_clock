package cn.com.omnimind.bot.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.runBlocking
import cn.com.omnimind.bot.attention.AttentionCapabilityModule
import android.content.Context
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class AndroidDeviceMcpServerTest {
    @Test
    fun `attention tools are defined and handled on both Agent surfaces`() {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        val attention = AttentionCapabilityModule(context)
        val names = setOf("plan_set_mode", "plan_pause", "plan_resume", "plan_status", "plan_reschedule",
            "vacation_start", "vacation_end", "focus_start", "focus_pause", "focus_resume", "focus_stop",
            "focus_status", "todo_create", "todo_update", "todo_complete", "todo_delete", "todo_list",
            "attention_set_rule", "attention_snooze", "attention_summary", "notification_digest", "daily_review")
        assertEquals(names, attention.toolDefinitions.map { it.name }.toSet())
        assertEquals(names, attention.handlers.flatMap { it.toolNames }.toSet())
        assertTrue(AndroidDeviceMcpServer.publicToolNames.containsAll(names))
        assertFalse("monitor_set" in AndroidDeviceMcpServer.publicToolNames)
        assertFalse("notification_share" in AndroidDeviceMcpServer.publicToolNames)
    }

    @Test
    fun `public MCP surface exposes Android device tools only`() {
        assertTrue(
            AndroidDeviceMcpServer.publicToolNames.containsAll(
                setOf(
                    "run_gui",
                    "run_function",
                    "list_functions",
                    "register_function",
                    "context_apps_query",
                    "file_transfer",
                    "schedule_task_create",
                    "schedule_task_list",
                    "schedule_task_update",
                    "schedule_task_delete",
                    "alarm_reminder_create",
                    "alarm_reminder_list",
                    "alarm_reminder_delete",
                    "calendar_list",
                    "calendar_event_create",
                    "calendar_event_list",
                    "calendar_event_update",
                    "calendar_event_delete",
                    "context_capabilities",
                    "contacts_query",
                    "contacts_create",
                    "contacts_update",
                    "contacts_delete",
                    "context_notifications_query",
                    "context_app_usage_query",
                    "context_location_get",
                    "context_media_query",
                    "context_documents_query",
                    "context_file_import",
                    "context_sms_query",
                    "context_call_log_query",
                    "context_environment_get",
                ),
            ),
        )
        assertFalse(AndroidDeviceMcpServer.publicToolNames.any { it in setOf(
            "context_time_now",
            "browser_use",
            "file_read",
            "file_write",
            "file_edit",
            "file_list",
            "file_search",
            "file_stat",
            "file_move",
            "skills_list",
            "skills_read",
            "music_playback_control",
            "memory_search",
            "memory_write_daily",
            "memory_upsert_longterm",
            "memory_rollup_day",
            "memory_load",
            "subagent_dispatch",
        ) })
        assertFalse(AndroidDeviceMcpServer.publicToolNames.any { it.startsWith("device_") })
        assertTrue(AndroidDeviceMcpServer.MCP_INSTRUCTIONS.contains("Android device"))
        assertFalse(AndroidDeviceMcpServer.MCP_INSTRUCTIONS.contains("browser/internet"))
    }

    @Test
    fun `missing default plugin explains how to enable phone control`() = runBlocking {
        var message = ""
        try {
            AndroidDeviceMcpServer.requireDefaultPluginEnabled(
                isEnabled = { false },
                inspect = { null },
            )
        } catch (error: IllegalStateException) {
            message = error.message.orEmpty()
        }

        assertTrue(message.contains("插件市场"))
        assertTrue(message.contains("安装并启用"))
    }

    @Test
    fun `disabled installed default plugin explains how to enable it`() = runBlocking {
        var message = ""
        try {
            AndroidDeviceMcpServer.requireDefaultPluginEnabled(
                isEnabled = { false },
                inspect = {
                    AndroidDeviceMcpServer.DefaultPluginStatus(
                        installed = true,
                        enabled = false,
                    )
                },
            )
        } catch (error: IllegalStateException) {
            message = error.message.orEmpty()
        }

        assertTrue(message.contains("启用插件"))
        assertTrue(message.contains("无障碍服务"))
    }

    @Test
    fun `ready runtime skips plugin inspection`() = runBlocking {
        var inspectionCount = 0

        AndroidDeviceMcpServer.requireDefaultPluginEnabled(
            isEnabled = { true },
            inspect = {
                inspectionCount += 1
                null
            },
        )

        assertEquals(0, inspectionCount)
    }
}
