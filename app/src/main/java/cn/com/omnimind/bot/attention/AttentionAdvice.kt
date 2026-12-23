package cn.com.omnimind.bot.attention

import android.content.Context
import cn.com.omnimind.assists.controller.http.HttpController
import cn.com.omnimind.baselib.llm.ChatCompletionMessage
import cn.com.omnimind.baselib.llm.ChatCompletionRequest
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONObject
import java.time.LocalDate

internal object AttentionAdvice {
    private const val DEFAULT_CAP = 3
    private val lock = Any()
    private var requesting = false

    fun setBudget(c: Context, limit: Int) {
        require(limit in 0..20) { "请选择 0 到 20 次，设为 0 只做本地复盘。" }
        AttentionContext.prefs(c).edit().putInt("cap", limit).apply()
    }

    fun enrich(c: Context, state: JSONObject) {
        val prefs = AttentionContext.prefs(c)
        val today = LocalDate.now().toString()
        state.put("budget", prefs.getInt("cap", DEFAULT_CAP))
            .put("spent", if (today == prefs.getString("day", null)) prefs.getInt("spent", 0) else 0)
            .put("advice", if (today == prefs.getString("adviceDay", null)) prefs.getString("advice", "") else "")
    }

    fun request(c: Context, state: JSONObject, period: String) {
        require(period == "today" || period == "week") { "请选择今日或近七天。" }
        val week = state.getJSONArray("week")
        val rows = (if (period == "week") 0 else week.length() - 1).until(week.length()).map {
            val day = week.getJSONObject(it)
            ReviewDay(day.getInt("minutes"), day.getInt("count"), day.getInt("nudges"))
        }
        val prefs = AttentionContext.prefs(c)
        val label = if (period == "week") "近七天" else "今天"
        val today = LocalDate.now().toString()
        val now = System.currentTimeMillis()
        val key = today + period + rows.toString()
        fun save(value: String) {
            prefs.edit().putString("adviceDay", today).putString("advice", value).apply()
        }
        synchronized(lock) {
            require(!requesting) { "正在生成复盘，请稍候。" }
            val used = if (today == prefs.getString("day", null)) prefs.getInt("spent", 0) else 0
            val limit = prefs.getInt("cap", DEFAULT_CAP)
            val previous = prefs.getLong("last", 0)
            if (prefs.getString("fingerprint", "") == key && now - previous in 0L..599_999L) {
                save(prefs.getString("cached", null) ?: local(label, rows))
                return
            }
            val reason = when {
                AttentionStore.mode(c) == "paused" -> "已暂停"
                limit == 0 -> "联网已关闭"
                used >= limit -> "今日复盘额度已用完"
                now - previous in 0L..59_999L -> "两次 AI 复盘需间隔一分钟"
                else -> null
            }
            if (reason != null) {
                save("本地复盘（" + reason + "）\n" + local(label, rows))
                return
            }
            check(prefs.edit().putString("day", today).putInt("spent", used + 1).putLong("last", now)
                .remove("fingerprint").commit())
            requesting = true
        }
        try {
            val remote = runCatching {
                val request = ChatCompletionRequest(
                    model = "scene.dispatch.model",
                    maxTokens = 500,
                    messages = listOf(
                        ChatCompletionMessage("system", JsonPrimitive("用简体中文写简短的专注复盘。描述一个可核实的观察，给出一条下一步建议。没有数据时不要推断原因，不要给分或评判。")),
                        ChatCompletionMessage("user", JsonPrimitive(prompt(label, rows)))
                    )
                )
                if (AttentionStore.mode(c) == "paused") null else runBlocking {
                    withTimeout(35_000L) { HttpController.postSceneChatCompletion(request) }
                }.takeIf { it.success }?.content?.trim()?.takeIf { it.isNotEmpty() }?.take(1200)
            }.getOrNull()
            if (remote != null && AttentionStore.mode(c) != "paused") {
                val result = label + " · AI 复盘\n" + remote
                prefs.edit().putString("fingerprint", key).putString("cached", result).apply()
                save(result)
            } else {
                save("本地复盘（模型暂不可用）\n" + local(label, rows))
            }
        } finally {
            synchronized(lock) { requesting = false }
        }
    }

    data class ReviewDay(val minutes: Int, val sessions: Int, val reminders: Int)

    fun prompt(label: String, rows: List<ReviewDay>) = label +
        "，由早到晚，每日依次为专注分钟、完成轮数、提醒次数。\n" +
        rows.joinToString("\n") { listOf(it.minutes, it.sessions, it.reminders).joinToString(",") }

    fun local(label: String, rows: List<ReviewDay>): String {
        val minutes = rows.sumOf { it.minutes }
        val count = rows.sumOf { it.sessions }
        val nudges = rows.sumOf { it.reminders }
        val tip = when {
            minutes == 0 -> "可以挑一件最小的待办，先试着做 5 分钟。"
            nudges >= 3 -> "下一轮试试把消息留到休息时集中处理。"
            minutes >= 50 -> "下一轮开始前，可以先离开屏幕休息 5 分钟。"
            else -> "记下刚才做到哪一步，下一轮就能直接接着做。"
        }
        return label + "专注 " + minutes + " 分钟，完成 " + count + " 轮，收到 " + nudges + " 次提醒。" + tip
    }
}
