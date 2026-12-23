package cn.com.omnimind.bot.attention

import android.app.KeyguardManager
import android.app.usage.UsageEvents.Event
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.PowerManager
import cn.com.omnimind.bot.agent.personal.PersonalContextAccess
import cn.com.omnimind.bot.agent.personal.PersonalNotificationHistory
import cn.com.omnimind.bot.agent.personal.PersonalNotificationListener
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

internal object AttentionContext {
    private var window: AttentionEvents? = null
    private var start = 0L
    private var cursor = 0L
    private val names = mutableMapOf<String, String>()
    private val received = linkedMapOf<String, Long>()

    fun prefs(c: Context) = c.getSharedPreferences("attention_local", Context.MODE_PRIVATE)
    fun access(c: Context, id: String) = runCatching { PersonalContextAccess(c).snapshot(id).granted }.getOrDefault(false)
    fun enabled(c: Context, id: String) = AttentionStore.mode(c) != "paused" && access(c, id)
    fun canCapture(c: Context) = AttentionStore.mayMonitor(c) && access(c, "notifications")

    @Synchronized
    fun name(c: Context, pkg: String): String = if (pkg.isEmpty()) "" else names.getOrPut(pkg) {
        runCatching { c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(pkg, 0)).toString() }
            .getOrDefault(pkg)
    }

    @Synchronized
    fun forget() {
        window = null
        received.clear()
        cursor = 0
    }

    data class Reading(val pkg: String, val seconds: Long, val switches: Int, val rows: JSONArray)

    @Synchronized
    fun read(c: Context, includeRows: Boolean): Reading {
        val empty = Reading("", 0, 0, JSONArray())
        if (!enabled(c, "app_usage")) {
            window = null
            return empty
        }
        val now = System.currentTimeMillis()
        val midnight = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        if (window == null || midnight != start || cursor > now) {
            start = midnight
            cursor = midnight - 3_600_000L
            window = AttentionEvents(midnight)
        }
        val acc = window ?: return empty
        val events = runCatching { c.getSystemService(UsageStatsManager::class.java)?.queryEvents(cursor, now) }.getOrNull()
            ?: return empty
        val event = Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            when (event.eventType) {
                Event.ACTIVITY_RESUMED -> acc.resume(event.packageName.orEmpty(), event.timeStamp)
                Event.ACTIVITY_PAUSED -> acc.pause(event.packageName.orEmpty(), event.timeStamp)
                Event.SCREEN_NON_INTERACTIVE, Event.KEYGUARD_SHOWN, Event.DEVICE_SHUTDOWN,
                Event.DEVICE_STARTUP -> acc.end(event.timeStamp, true)
            }
        }
        cursor = now
        if (!interactive(c)) acc.end(now, true)
        if (!enabled(c, "app_usage")) {
            window = null
            return empty
        }
        val rows = JSONArray()
        if (includeRows) acc.usage(now).take(150).forEach {
            rows.put(JSONObject().put("pkg", it.pkg).put("name", name(c, it.pkg))
                .put("ms", it.ms).put("opens", it.opens))
        }
        return Reading(acc.foreground(), acc.continuous(now) / 1000, acc.switches(now), rows)
    }

    fun interactive(c: Context) = c.getSystemService(PowerManager::class.java)?.isInteractive == true &&
        c.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true

    @Synchronized
    fun posted(c: Context, id: String, at: Long, text: String) {
        val now = System.currentTimeMillis()
        if (!canCapture(c) || at !in (now - 60_000)..(now + 1_000)) return
        received.entries.removeAll { now - it.value > 300_000 }
        if (received.put(id, at) != null || AttentionPolicy.category(text) != "可能紧急") return
        AttentionService.nudge(c, "收到一条可能需要及时处理的通知。现在查看，还是等专注结束？")
        AttentionCompanion.onUrgentNoticeEvent(c)
    }

    @Synchronized
    fun interruptions(c: Context): Int {
        if (!canCapture(c)) {
            received.clear()
            return 0
        }
        val cutoff = System.currentTimeMillis() - 300_000
        return received.values.count { it >= cutoff }
    }

    fun sharing(c: Context) = JSONObject(prefs(c).getString("sharing", "{}") ?: "{}")

    @Synchronized
    fun share(c: Context, pkg: String, scope: String) {
        require(pkg.matches(Regex("[A-Za-z0-9_.]{1,250}")) && scope in setOf("off", "category", "redacted")) {
            "请检查通知分享范围"
        }
        val scopes = sharing(c)
        if (scope == "off") scopes.remove(pkg) else scopes.put(pkg, scope)
        prefs(c).edit().putString("sharing", scopes.toString()).apply()
    }

    @Suppress("UNCHECKED_CAST")
    private fun history(c: Context): List<Map<String, Any?>> {
        if (!enabled(c, "notifications")) return emptyList()
        val args = JsonObject(mapOf("limit" to JsonPrimitive(100)))
        return runCatching { PersonalNotificationHistory.get(c).query(args)["items"] as List<Map<String, Any?>> }
            .getOrDefault(emptyList()).filter { it["packageName"] != c.packageName }
    }

    fun local(c: Context, snapshot: JSONObject) {
        val events = JSONArray()
        val counts = mutableMapOf<String, Int>()
        val current = if (enabled(c, "notifications")) runCatching {
            PersonalNotificationListener.current().map { it.key }.toSet()
        }.getOrNull() else null
        for (row in history(c)) {
            val pkg = row["packageName"].toString()
            val title = row["title"]?.toString().orEmpty().take(120)
            val text = row["text"]?.toString().orEmpty().take(360)
            val category = AttentionPolicy.category(title + " " + text)
            if (current == null || row["key"] in current) counts[category] = (counts[category] ?: 0) + 1
            events.put(JSONObject().put("id", row["key"]).put("pkg", pkg).put("name", name(c, pkg))
                .put("title", title).put("text", text).put("at", row["postedAt"])
                .put("category", category).put("urgent", category == "可能紧急"))
        }
        val digest = counts.entries.joinToString(" · ") { it.key + " " + it.value + " 条" }
        snapshot.put("notifications", events).put("sharing", sharing(c))
            .put("digest", if (digest.isBlank()) "暂无待查看的通知" else (if (current == null) "最近记录 · " else "仍在通知栏 · ") + digest)
    }

    fun createTodo(c: Context, id: String) {
        val row = history(c).firstOrNull { it["key"] == id } ?: throw IllegalArgumentException("该通知已过期或权限已关闭")
        // The raw text must not escape through another tool such as todo_list.
        val category = AttentionPolicy.category(row["title"].toString() + " " + row["text"].toString())
        val title = "查看" + name(c, row["packageName"].toString()) + "通知（" + category + "）"
        AttentionStore.apply(c, "todo_create", JSONObject().put("title", title)
            .put("priority", if (category == "可能紧急") 3 else 2), false)
    }

    fun publicRows(c: Context, rows: List<*>): List<Map<String, Any>> {
        if (!enabled(c, "notifications")) return emptyList()
        val scopes = sharing(c)
        return rows.mapNotNull { source ->
            val row = source as? Map<*, *> ?: return@mapNotNull null
            val pkg = row["packageName"]?.toString() ?: return@mapNotNull null
            val scope = scopes.optString(pkg)
            if (scope != "category" && scope != "redacted") return@mapNotNull null
            val text = row["title"].toString() + " " + row["text"].toString()
            buildMap {
                put("packageName", pkg)
                put("category", AttentionPolicy.category(text))
                if (scope == "redacted") {
                    put("summary", AttentionPolicy.redacted(text))
                    put("postedAt", row["postedAt"] ?: 0L)
                }
            }
        }
    }

    fun agentDigest(c: Context) = JSONArray(publicRows(c, history(c)))
}
