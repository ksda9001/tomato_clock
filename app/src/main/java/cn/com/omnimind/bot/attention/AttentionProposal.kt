package cn.com.omnimind.bot.attention

import android.content.Context
import org.json.JSONObject
import java.util.UUID

/** The Agent can only propose a change here. No alarm or background receiver can accept it. */
internal object AttentionProposal {
    private const val KEY = "pendingProposal"
    private const val TTL = 10 * 60_000L
    private val modes = mapOf("normal" to "自动计划", "manual" to "手动计划", "free" to "自由模式")
    private val fields = mapOf(
        "level" to "提醒强度", "limit" to "单次使用分钟", "cooldown" to "提醒间隔分钟",
        "switches" to "5 分钟内切换次数", "reviewHour" to "复盘小时", "allow" to "替换白名单",
        "distract" to "替换分心应用", "purposes" to "替换应用用途"
    )

    fun required(action: String, mode: String): Boolean =
        action == "attention_set_rule" || action == "plan_set_mode" ||
            mode == "manual" && (action == "focus_start" || action == "focus_resume")

    @Synchronized
    fun propose(c: Context, action: String, args: JSONObject): JSONObject {
        val mode = AttentionStore.mode(c)
        require(mode in modes && required(action, mode)) { "当前模式不接受此请求。请在手机上操作。" }
        require(args.toString().length <= 2500) { "变更内容过多，请分次调整。" }
        val summary = when (action) {
            "plan_set_mode" -> "切换为" + (modes[args.optString("mode")] ?: throw IllegalArgumentException("请改用休假或暂停工具。"))
            "focus_resume" -> "继续当前暂停的计时"
            "focus_start" -> {
                val tasks = AttentionStore.snapshot(c).getJSONArray("todos")
                val task = (0 until tasks.length()).map { tasks.getJSONObject(it) }.find { it.optString("id") == args.optString("taskId") }
                val title = args.optString("title").ifBlank { task?.optString("title").orEmpty() }
                val minutes = args.optInt("minutes", task?.optInt("minutes") ?: 25)
                val kind = if (args.optString("kind") == "break") "休息" else "专注"
                "开始" + kind + " " + minutes + " 分钟 " + title.take(200)
            }
            "attention_set_rule" -> {
                val changes = fields.filterKeys { args.has(it) }
                require(changes.isNotEmpty()) { "请指定要修改的规则。" }
                changes.entries.joinToString("\n") { (key, label) ->
                    if (key == "level") {
                        val options = listOf("仅记录", "通知", "语音", "倒计时浮窗", "严格专注（10 秒冷静时间）")
                        label + " → " + (options.getOrNull(args.optInt(key, -1)) ?: throw IllegalArgumentException("提醒强度无效。"))
                    } else label + " → " + args.opt(key)
                }
            }
            else -> throw IllegalArgumentException("不支持这项变更。")
        }
        val proposal = JSONObject().put("id", UUID.randomUUID().toString()).put("message", summary)
            .put("mode", mode).put("action", action).put("args", args).put("at", System.currentTimeMillis())
        AttentionContext.prefs(c).edit().putString(KEY, proposal.toString()).apply()
        return JSONObject().put("success", true).put("pendingConfirmation", true)
            .put("message", "尚未执行。请用户在 DeepThink 的今日页确认，10 分钟内有效。")
    }

    @Synchronized
    fun clear(c: Context) {
        AttentionContext.prefs(c).edit().remove(KEY).apply()
    }

    private fun pending(c: Context): JSONObject? {
        val stored = AttentionContext.prefs(c).getString(KEY, null) ?: return null
        val p = JSONObject(stored)
        val age = System.currentTimeMillis() - p.optLong("at")
        if (p.optString("mode") != AttentionStore.mode(c) || age !in 0L..TTL ||
            p.optLong("at") <= AttentionStore.suppressedThrough(c)) {
            clear(c)
            return null
        }
        return p
    }

    @Synchronized
    fun enrich(c: Context, state: JSONObject) {
        val p = pending(c) ?: return
        state.put("proposal", JSONObject().put("id", p.getString("id")).put("message", p.getString("message")))
    }

    @Synchronized
    fun respond(c: Context, id: String, accepted: Boolean) = synchronized(AttentionStore) {
        val p = pending(c)
        require(p != null && p.getString("id") == id) { "建议已失效或更新，请重新查看。" }
        clear(c)
        if (accepted) AttentionStore.apply(c, p.getString("action"), p.getJSONObject("args"), false)
    }
}
