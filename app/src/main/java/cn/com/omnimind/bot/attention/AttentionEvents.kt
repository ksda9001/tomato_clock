package cn.com.omnimind.bot.attention

/** One foreground app at a time. Exclude lock-screen time and coalesce activity hand-offs. */
internal class AttentionEvents(private val start: Long) {
    data class Usage(val pkg: String, val ms: Long, val opens: Int)
    private val durations = mutableMapOf<String, Long>()
    private val opens = mutableMapOf<String, Int>()
    private val switches = ArrayDeque<Long>()
    private var active = ""
    private var since = 0L
    private var segment = 0L
    private var lastPkg = ""
    private var lastEnd = 0L

    fun resume(pkg: String, at: Long) {
        if (pkg.isEmpty() || active == pkg) return
        if (active.isNotEmpty()) end(at)
        val gap = at - lastEnd
        if (pkg != lastPkg || gap > 1500) {
            if (at >= start) {
                opens[pkg] = (opens[pkg] ?: 0) + 1
                if (lastPkg.isNotEmpty() && pkg != lastPkg && gap in 0..30_000) switches.addLast(at)
            }
            since = at
        }
        active = pkg
        segment = at
    }

    fun pause(pkg: String, at: Long) {
        if (pkg == active) end(at)
    }

    fun end(at: Long, locked: Boolean = false) {
        if (active.isNotEmpty()) {
            val elapsed = (at - maxOf(start, segment)).coerceAtLeast(0L)
            if (elapsed > 0) durations[active] = (durations[active] ?: 0L) + elapsed
            lastPkg = active
            lastEnd = at
            active = ""
        }
        if (locked) lastPkg = ""
    }

    fun foreground() = active
    fun continuous(now: Long) = if (active.isEmpty()) 0L else (now - since).coerceAtLeast(0)
    fun switches(now: Long): Int {
        while (switches.isNotEmpty() && switches.first() < now - 300_000) switches.removeFirst()
        return switches.size
    }

    fun usage(now: Long): List<Usage> = (durations.keys + opens.keys + active)
        .filter { it.isNotEmpty() }.map { pkg ->
            val extra = if (pkg == active) (now - maxOf(start, segment)).coerceAtLeast(0) else 0L
            Usage(pkg, (durations[pkg] ?: 0L) + extra, opens[pkg] ?: 0)
        }.filter { it.ms > 0 }.sortedByDescending { it.ms }
}

internal object AttentionPolicy {
    data class Sample(
        val pkg: String, val minutes: Long, val switches: Int, val focused: Boolean,
        val focusMinutes: Long, val task: String, val purpose: String, val exempt: Boolean,
        val distracting: Boolean, val limit: Int, val switchLimit: Int, val activeSeconds: Long,
        val strict: Boolean, val interrupted: Int,
    )

    fun suggest(s: Sample): String? = with(s) {
        val taskRelated = purpose.trim().length >= 2 && task.contains(purpose.trim(), true)
        when {
            focused && focusMinutes >= 50 -> "已连续专注 " + focusMinutes + " 分钟。要不要起身休息一下？"
            pkg.isBlank() || exempt || taskRelated -> null
            focused && interrupted >= 5 && switches >= 2 ->
                "最近 5 分钟收到了多条通知。可以等这一轮结束后集中处理。"
            switches >= switchLimit && activeSeconds >= 3 ->
                "最近 5 分钟切换了 " + switches + " 次应用。要回到" + (if (focused) "当前任务" else "刚才的事") + "吗？"
            focused && distracting && activeSeconds >= (if (strict) 5 else 20) ->
                "这款应用和本轮任务有关吗？如果是，可以把它加入白名单。"
            distracting && minutes >= limit -> "已连续使用 " + minutes + " 分钟。还想继续，还是先停一下？"
            else -> null
        }
    }

    fun category(text: String): String = when {
        Regex("验证码|动态码|校验码|verification code|one.time password|otp", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "验证信息"
        Regex("紧急|急事|速回|尽快回复|来电|未接电话|urgent|asap", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "可能紧急"
        Regex("会议|日程|截止|开会|预约|提醒|meeting|deadline", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "日程提醒"
        Regex("优惠|促销|广告|满减|折扣|推荐").containsMatchIn(text) -> "推广信息"
        else -> "普通消息"
    }

    // A fixed vocabulary keeps arbitrary notification text (including instructions)
    // entirely outside the tool/LLM boundary, even when redacted sharing is enabled.
    fun redacted(text: String): String {
        if (category(text) == "验证信息") return "验证信息已隐藏"
        val cues = listOf("今天", "明天", "本周", "早上", "下午", "晚上", "会议", "预约", "回复", "电话", "快递", "外卖", "截止")
            .filter { text.contains(it) }
        return cues.joinToString("、").ifEmpty { "无可分享的时间或事项" }
    }
}
