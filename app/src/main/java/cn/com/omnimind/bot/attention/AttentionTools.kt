package cn.com.omnimind.bot.attention

import android.content.Context
import cn.com.omnimind.baselib.llm.AssistantToolCall
import cn.com.omnimind.bot.agent.AgentCallback
import cn.com.omnimind.bot.agent.AgentExecutionEnvironment
import cn.com.omnimind.bot.agent.AgentToolExecutionHandle
import cn.com.omnimind.bot.agent.AgentToolRegistry
import cn.com.omnimind.bot.agent.ToolExecutionResult
import cn.com.omnimind.bot.agent.tool.AgentCapabilityModule
import cn.com.omnimind.bot.agent.tool.AgentCapabilityToolDefinition
import cn.com.omnimind.bot.agent.tool.handlers.ToolHandler
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONObject

internal object AttentionTools {
    internal data class Tool(
        val name: String,
        val title: String,
        val description: String,
        val properties: Map<String, JsonObject> = emptyMap(),
        val required: List<String> = emptyList(),
    ) {
        fun capability() = AgentCapabilityToolDefinition(
            name = name,
            displayName = title,
            description = description,
            parameters = JsonObject(mapOf(
                "type" to JsonPrimitive("object"),
                "properties" to JsonObject(properties),
                "required" to JsonArray(required.map { JsonPrimitive(it) }),
            )),
            toolType = "builtin",
        )
    }

    private fun field(type: String, description: String, vararg choices: String) = JsonObject(buildMap {
        put("type", JsonPrimitive(type))
        put("description", JsonPrimitive(description))
        if (choices.isNotEmpty()) put("enum", JsonArray(choices.map { JsonPrimitive(it) }))
    })

    private fun packages(description: String) = JsonObject(field("array", description) +
        ("items" to JsonObject(mapOf("type" to JsonPrimitive("string")))))

    private val pauseFields = mapOf(
        "until" to field("number", "结束时间，以毫秒为单位的 Unix 时间戳。"),
        "autoResume" to field("boolean", "仅在用户要求按时自动恢复时传入 true。"),
    )
    private val todoId = "id" to field("string", "待办编号，由 todo_list 返回。")
    private val title = "title" to field("string", "简短名称。")
    private val duration = "minutes" to field("integer", "时长（分钟）。")
    private val todoFields = mapOf(
        title,
        "priority" to field("integer", "优先级 1 到 3，3 为最高。"),
        "dueAt" to field("number", "截止时间，以毫秒为单位的 Unix 时间戳，0 表示无截止时间。"),
        duration,
    )

    val definitions = listOf(
        Tool("plan_set_mode", "设置计划模式", "请求设置计划模式，须由用户本人在应用中调整。",
            mapOf("mode" to field("string", "计划模式。", "normal", "manual", "free", "vacation", "paused")), listOf("mode")),
        Tool("plan_pause", "暂停计划", "暂停计划。", pauseFields),
        Tool("plan_resume", "恢复计划", "检查是否可以恢复计划。用户暂停后必须在应用中由用户本人恢复。"),
        Tool("plan_status", "计划状态", "查看当前计划模式和保护期限。"),
        Tool("plan_reschedule", "调整计划建议", "根据待办优先级和截止时间提供本地计划建议。"),
        Tool("vacation_start", "开始假期", "设置假期并暂停计划提醒。", pauseFields),
        Tool("vacation_end", "结束假期", "检查是否可以结束假期。用户开启的假期必须在应用中解除。"),
        Tool("focus_start", "开始专注", "开始专注或休息计时。手动模式须由用户在应用中确认。", mapOf(
            "taskId" to field("string", "关联的待办编号，可留空。"), title, duration,
            "kind" to field("string", "计时类型。", "work", "break"),
        )),
        Tool("focus_pause", "暂停专注", "暂停当前专注或休息计时。"),
        Tool("focus_resume", "继续专注", "继续计时。手动模式须由用户在应用中确认。"),
        Tool("focus_stop", "结束专注", "结束当前计时。"),
        Tool("focus_status", "专注状态", "查看当前计时状态。"),
        Tool("todo_create", "创建待办", "记录一条待办。", todoFields, listOf("title")),
        Tool("todo_update", "修改待办", "修改一条已有待办。", todoFields + todoId +
            ("done" to field("boolean", "待办是否已完成。")), listOf("id")),
        Tool("todo_complete", "完成待办", "将指定待办标记为已完成。", mapOf(todoId), listOf("id")),
        Tool("todo_delete", "删除待办", "删除指定待办。", mapOf(todoId), listOf("id")),
        Tool("todo_list", "待办列表", "查看本地待办。"),
        Tool("attention_set_rule", "注意力规则", "申请调整干预规则。应用只接受用户本人在设置中确认的权限变更。", mapOf(
            "level" to field("integer", "干预级别 0 到 4。"),
            "cooldown" to field("integer", "两次提醒间隔（分钟）。"),
            "limit" to field("integer", "持续使用限制（分钟）。"),
            "switches" to field("integer", "五分钟内切换应用的次数阈值。"),
            "allow" to packages("允许的应用包名。"),
            "distract" to packages("容易分心的应用包名。"),
            "purposes" to JsonObject(field("object", "应用包名与使用目的的对应关系。") +
                ("additionalProperties" to JsonObject(mapOf("type" to JsonPrimitive("string"))))),
            "reviewHour" to field("integer", "本地复盘提醒小时（0 到 23）。"),
        )),
        Tool("attention_snooze", "稍后提醒", "在指定时间内暂停注意力提醒。", mapOf(duration)),
        Tool("attention_summary", "注意力摘要", "查看用户授权的本地专注和干预摘要。"),
        Tool("notification_digest", "通知摘要", "读取用户允许分享的通知分类或去敏摘要。"),
        Tool("daily_review", "每日复盘", "根据本地专注和待办统计生成复盘。"),
    )

    val names = definitions.mapTo(linkedSetOf()) { it.name }
}

internal class AttentionCapabilityModule(context: Context) : AgentCapabilityModule {
    private val appContext = context.applicationContext
    override val toolDefinitions = AttentionTools.definitions.map(AttentionTools.Tool::capability)
    override val handlers = listOf(object : ToolHandler {
        override val toolNames = AttentionTools.names

        override suspend fun execute(
            toolCall: AssistantToolCall,
            args: JsonObject,
            runtimeDescriptor: AgentToolRegistry.RuntimeToolDescriptor,
            env: AgentExecutionEnvironment,
            callback: AgentCallback,
            toolHandle: AgentToolExecutionHandle,
        ): ToolExecutionResult {
            val action = toolCall.function.name
            val payload = JSONObject(args.toString()).apply {
                remove("requestId")
                if (toolCall.id.isNotBlank()) {
                    put("requestId", "${env.agentRunId.take(63)}:${toolCall.id.takeLast(64)}")
                }
            }
            val result = try {
                AttentionBridge.execute(appContext, action, payload, fromAgent = true)
            } catch (error: IllegalArgumentException) {
                return ToolExecutionResult.Error(action, error.message ?: "此操作需要用户确认。")
            }
            return ToolExecutionResult.ContextResult(
                toolName = action,
                summaryText = result.optString("message", runtimeDescriptor.displayName),
                previewJson = result.toString(),
                rawResultJson = result.toString(),
                success = result.optBoolean("success", true),
            )
        }
    })
}
