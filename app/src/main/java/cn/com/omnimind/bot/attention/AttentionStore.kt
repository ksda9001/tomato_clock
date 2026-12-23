package cn.com.omnimind.bot.attention

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.time.ZoneId
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject

object AttentionStore {
    private val json = Json { ignoreUnknownKeys = true }
    private var cache: CachedState? = null

    private data class CachedState(val path: File, val data: AttentionData)

    @Synchronized
    fun snapshot(context: Context): JSONObject = read(context, ::project)

    @Synchronized
    fun apply(context: Context, action: String, args: JSONObject, fromAgent: Boolean): JSONObject {
        val now = time(context)
        val data = settled(context, now)
        val updated = AttentionEngine.apply(data, action, args.toValues(), fromAgent, now)
        store(context, data, updated)
        return project(updated, now)
    }

    @Synchronized
    internal fun tick(context: Context): AttentionTick? {
        val now = time(context)
        val data = settled(context, now)
        val (updated, message) = AttentionEngine.tick(data, now)
        store(context, data, updated)
        return message
    }

    @Synchronized
    fun nextWakeAt(context: Context): Long = read(context, AttentionEngine::nextWakeAt)

    @Synchronized
    fun mode(context: Context): String = read(context) { data, _ -> data.mode }

    @Synchronized
    fun mayAutomate(context: Context): Boolean = mode(context) == "normal"

    @Synchronized
    fun mayMonitor(context: Context): Boolean = read(context) { data, _ -> data.monitor && data.mode != "paused" }

    @Synchronized
    fun mayNudge(context: Context): Boolean = read(context, AttentionEngine::mayNudge)

    @Synchronized
    fun suppressedThrough(context: Context): Long = read(context) { data, now ->
        AttentionEngine.suppressedThrough(data, now)
    }

    @Synchronized
    internal fun automationPolicyState(context: Context): Pair<String, Long> = read(context) { data, now ->
        data.mode to AttentionEngine.suppressedThrough(data, now)
    }

    @Synchronized
    fun record(context: Context, text: String): Boolean {
        val now = time(context)
        val data = settled(context, now)
        val updated = AttentionEngine.record(data, text, now)
        store(context, data, updated)
        return updated != data
    }

    private fun <T> read(context: Context, block: (AttentionData, AttentionTime) -> T): T {
        val now = time(context)
        return block(settled(context, now), now)
    }

    private fun time(context: Context): AttentionTime = AttentionTime(
        wall = System.currentTimeMillis(), elapsed = SystemClock.elapsedRealtime(),
        boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1),
        zone = ZoneId.systemDefault(),
    )

    private fun statePath(context: Context) = File(context.noBackupFilesDir, "attention.json")

    private fun settled(context: Context, now: AttentionTime): AttentionData {
        val path = statePath(context)
        val data = cache?.takeIf { it.path == path }?.data ?: load(path)
        val updated = AttentionEngine.settle(data, now)
        store(context, data, updated)
        return updated
    }

    private fun load(path: File): AttentionData {
        val data = try {
            json.decodeFromString<AttentionData>(String(AtomicFile(path).readFully(), Charsets.UTF_8))
        } catch (error: FileNotFoundException) {
            check(!path.exists() && !File(path.parentFile, "${path.name}.bak").exists()) {
                "无法读取注意力计划。"
            }
            AttentionData()
        }
        cache = CachedState(path, data)
        return data
    }

    private fun store(context: Context, before: AttentionData, after: AttentionData) {
        if (after == before) return
        val path = statePath(context)
        val file = AtomicFile(path)
        val encoded = json.encodeToString(after).toByteArray(Charsets.UTF_8)
        try {
            val stream = file.startWrite()
            try {
                stream.write(encoded)
                stream.fd.sync()
                file.finishWrite(stream)
            } catch (error: IOException) {
                file.failWrite(stream)
                throw error
            }
            // AtomicFile reports an unsuccessful rename in the log. Check the committed state
            // before treating a protection change as applied in this process.
            check(file.readFully().contentEquals(encoded)) { "保存注意力计划失败，请重试。" }
        } catch (error: IOException) {
            throw IllegalStateException("保存注意力计划失败，请重试。", error)
        }
        cache = CachedState(path, after)
    }

    private fun project(data: AttentionData, now: AttentionTime): JSONObject {
        val focus = data.focus
        val remaining = AttentionEngine.remaining(focus, now)
        val today = data.days[now.today.toString()] ?: AttentionDay()
        val rules = data.rules
        return JSONObject().apply {
            put("mode", data.mode)
            put("until", data.until)
            put("autoResume", data.autoResume)
            put("monitor", data.monitor)
            put("snoozeUntil", data.snoozeUntil)
            put("focus", JSONObject().apply {
                put("status", focus.status)
                put("taskId", focus.taskId)
                put("title", focus.title)
                put("minutes", focus.minutes)
                put("endAt", if (focus.status == "running") now.wall + remaining else 0L)
                put("remainingMs", remaining)
                put("kind", focus.kind)
            })
            put("pomodoro", JSONObject().apply {
                val cycle = data.pomodoro
                put("workMinutes", cycle.workMinutes)
                put("shortMinutes", cycle.shortMinutes)
                put("longMinutes", cycle.longMinutes)
                put("auto", cycle.auto)
                put("alert", cycle.alert)
                put("completed", cycle.completed)
                put("nextKind", cycle.nextKind)
                put("nextMinutes", cycle.minutes(cycle.nextKind))
            })
            put("todos", JSONArray().apply {
                data.todos.forEach { todo ->
                    put(JSONObject().apply {
                        put("id", todo.id)
                        put("title", todo.title)
                        put("priority", todo.priority)
                        put("dueAt", todo.dueAt)
                        put("done", todo.done)
                        put("minutes", todo.minutes)
                    })
                }
            })
            put("rules", JSONObject().apply {
                put("level", rules.level)
                put("cooldown", rules.cooldown)
                put("limit", rules.limit)
                put("switches", rules.switches)
                put("allow", JSONArray(rules.allow))
                put("distract", JSONArray(rules.distract))
                put("purposes", JSONObject(rules.purposes))
                put("reviewHour", rules.reviewHour)
            })
            put("todayMinutes", today.workMs / ATTENTION_MINUTE_MS)
            put("todayCount", today.count)
            put("todayNudges", today.nudges)
            put("lastNudgeAt", data.nudges.lastOrNull()?.at ?: 0L)
            put("suggestion", AttentionEngine.suggestion(data, now))
            put("week", JSONArray().apply {
                for (daysAgo in 6L downTo 0L) {
                    val date = now.today.minusDays(daysAgo).toString()
                    val day = data.days[date] ?: AttentionDay()
                    put(JSONObject().apply {
                        put("date", date)
                        put("minutes", day.workMs / ATTENTION_MINUTE_MS)
                        put("count", day.count)
                        put("nudges", day.nudges)
                    })
                }
            })
        }
    }

    private fun JSONObject.toValues(): Map<String, Any?> = keys().asSequence().associateWith { key ->
        unpack(get(key))
    }

    private fun unpack(value: Any?): Any? = when (value) {
        JSONObject.NULL -> null
        is JSONObject -> value.toValues()
        is JSONArray -> List(value.length()) { index -> unpack(value.get(index)) }
        else -> value
    }
}
