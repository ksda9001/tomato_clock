package cn.com.omnimind.bot.attention

import kotlinx.serialization.Serializable

@Serializable
internal data class AttentionPomodoro(
    val workMinutes: Int = 25,
    val shortMinutes: Int = 5,
    val longMinutes: Int = 20,
    val auto: Boolean = false,
    val alert: String = "both",
    val completed: Int = 0,
    val nextKind: String = "work",
) {
    fun minutes(kind: String): Int = when (kind) {
        "break" -> shortMinutes
        "long_break" -> longMinutes
        else -> workMinutes
    }

    companion object {
        const val ROUNDS = 4
        val kinds = setOf("work", "break", "long_break")
        val alertModes = setOf("both", "sound", "vibrate", "silent")

        fun label(kind: String): String = when (kind) {
            "break" -> "短休息"
            "long_break" -> "长休息"
            else -> "专注"
        }
    }
}

@Serializable
internal data class AttentionTimerEnd(
    val kind: String,
    val title: String = "",
    val minutes: Int = 0,
    val nextKind: String? = null,
    val nextMinutes: Int = 0,
    val startedNext: Boolean = false,
) {
    fun text(): String {
        val ended = when (kind) {
            "break" -> "短休息结束。"
            "long_break" -> "长休息结束。"
            else -> "本次专注结束。"
        }
        val next = nextKind?.let { AttentionPomodoro.label(it) } ?: return ended
        return ended + if (startedNext) "已开始${next} ${nextMinutes} 分钟。"
            else "下一段是${next} ${nextMinutes} 分钟。"
    }
}

internal data class AttentionTick(
    val timers: List<AttentionTimerEnd>,
    val reminders: String?,
)
