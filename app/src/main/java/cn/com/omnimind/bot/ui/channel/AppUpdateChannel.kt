package cn.com.omnimind.bot.ui.channel

import android.content.Context
import cn.com.omnimind.bot.BuildConfig
import cn.com.omnimind.bot.update.AppUpdateManager
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

class AppUpdateChannel {
    private val channelName = "cn.com.omnimind.bot/app_update"
    private var context: Context? = null
    private var channel: MethodChannel? = null

    fun onCreate(context: Context) {
        this.context = context
    }

    fun setChannel(flutterEngine: FlutterEngine) {
        channel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, channelName)
        channel?.setMethodCallHandler { call, result ->
            handleMethodCall(call, result)
        }
    }

    private fun handleMethodCall(call: MethodCall, result: MethodChannel.Result) {
        val safeContext = context
        if (safeContext == null) {
            result.error("CONTEXT_ERROR", "Context not initialized", null)
            return
        }

        when (call.method) {
            "getBetaOptIn" -> {
                result.success(AppUpdateManager.isBetaOptIn(safeContext))
            }

            "getApkDownloadSource" -> {
                result.success(AppUpdateManager.getApkDownloadSource(safeContext).value)
            }

            "setBetaOptIn" -> {
                val enabled = call.argument<Boolean>("enabled") == true
                result.success(AppUpdateManager.setBetaOptIn(safeContext, enabled))
            }

            "setApkDownloadSource" -> {
                val source = call.argument<String>("source")
                result.success(AppUpdateManager.setApkDownloadSource(safeContext, source).value)
            }

            "getCachedStatus", "checkNow" -> {
                result.success(disabledUpdateStatus())
            }

            "installLatestApk" -> {
                result.success(
                    mapOf(
                        "success" to false,
                        "status" to "disabled",
                        "message" to "当前版本不支持在线更新",
                        "filePath" to null
                    )
                )
            }

            else -> result.notImplemented()
        }
    }

    private fun disabledUpdateStatus(): Map<String, Any> = mapOf(
        "currentVersion" to BuildConfig.VERSION_NAME,
        "latestVersion" to "",
        "hasUpdate" to false,
        "checkedAt" to 0L,
        "publishedAt" to 0L,
        "releaseUrl" to "",
        "releaseNotes" to "",
        "apkName" to "",
        "apkDownloadUrl" to "",
        "cloudServicePolicyKnown" to false,
        "cloudServicePolicyEnabled" to false,
        "cloudServiceAccessAllowed" to false,
        "cloudServiceMinimumVersion" to "",
        "cloudServicePolicyMessage" to "",
        "cloudServicePolicyCheckedAt" to 0L,
    )

    fun clear() {
        channel?.setMethodCallHandler(null)
        channel = null
    }
}
