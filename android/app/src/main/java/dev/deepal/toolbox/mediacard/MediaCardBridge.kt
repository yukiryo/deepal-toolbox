package dev.deepal.toolbox.mediacard

import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Bundle
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import java.util.concurrent.atomic.AtomicInteger

/**
 * 工具箱和媒体卡片桥之间的唯一 IPC：固定 authority 的 ContentProvider。
 *
 * 每次 publish 都带一个指向本应用的 PendingIntent（MediaCardService 的控制入口），
 * 桥在用户点卡片上的播放/暂停/上一首/下一首时通过它回传动作。
 */
object MediaCardBridge {
    const val MODULE = "mediacard"
    const val AUTHORITY = MediaCardSlots.AUTHORITY

    const val METHOD_PUBLISH = "publish"
    const val METHOD_STOP = "stop"
    const val METHOD_STATUS = "status"

    const val KEY_TITLE = "title"
    const val KEY_ARTIST = "artist"
    const val KEY_ALBUM = "album"
    const val KEY_MEDIA_ID = "mediaId"
    const val KEY_DURATION = "durationMs"
    const val KEY_STATE = "state"
    const val KEY_POSITION = "positionMs"
    const val KEY_SPEED = "speed"
    const val KEY_ACTIONS = "actions"
    const val KEY_ART = "art"
    const val KEY_TARGET_PACKAGE = "targetPackage"
    const val KEY_EXTRAS_KEY_VALUES = "extrasKeyValues"
    const val KEY_CONTROL_INTENT_SENDER = "control_intent_sender"

    const val CONTROL_PLAY = "play"
    const val CONTROL_PAUSE = "pause"
    const val CONTROL_NEXT = "next"
    const val CONTROL_PREV = "prev"

    private const val FAILURE_LIMIT = 3
    private val uri: Uri = Uri.parse("content://$AUTHORITY")
    private val failures = AtomicInteger(0)
    private val statusFailures = AtomicInteger(0)

    @Volatile
    var available: Boolean = true
        private set

    data class BridgeStatus(
        val publishing: Boolean,
        val lastTitle: String,
        val lastAgeMs: Long
    )

    fun reset() {
        failures.set(0)
        statusFailures.set(0)
        available = true
    }

    fun publish(
        context: Context,
        payload: MediaCardPayload,
        art: ByteArray?,
        targetPackage: String,
        controlSender: IntentSender?,
        extrasKeyValues: Bundle? = null
    ): Boolean {
        if (!available) return false
        if (controlSender == null) {
            return fail("发布", "控制回传通道不可用")
        }
        val bundle = Bundle().apply {
            putString(KEY_TITLE, payload.title)
            putString(KEY_ARTIST, payload.artist)
            putString(KEY_ALBUM, payload.album)
            putString(KEY_MEDIA_ID, payload.mediaId)
            putLong(KEY_DURATION, payload.durationMs)
            putInt(KEY_STATE, payload.state)
            putLong(KEY_POSITION, payload.positionMs)
            putFloat(KEY_SPEED, payload.speed)
            putInt(KEY_ACTIONS, payload.actions)
            if (art != null && art.isNotEmpty()) putByteArray(KEY_ART, art)
            putString(KEY_TARGET_PACKAGE, targetPackage)
            if (extrasKeyValues != null && !extrasKeyValues.isEmpty) {
                putBundle(KEY_EXTRAS_KEY_VALUES, extrasKeyValues)
            }
            putParcelable(KEY_CONTROL_INTENT_SENDER, controlSender)
        }
        val result = runCatching {
            context.applicationContext.contentResolver.call(uri, METHOD_PUBLISH, null, bundle)
        }.getOrElse { error ->
            return fail("发布", readable(error))
        }
        if (result == null) return fail("发布", "桥未返回结果")
        if (failures.getAndSet(0) > 0 || !available) {
            ToolboxDiagnostics.event(
                MODULE,
                "publish",
                DiagnosticResult.SUCCESS,
                "卡片桥已恢复响应"
            )
        }
        available = true
        return true
    }

    fun stop(context: Context): Boolean {
        if (!available) return false
        val result = runCatching {
            context.applicationContext.contentResolver.call(uri, METHOD_STOP, null, Bundle.EMPTY)
        }.getOrElse { error ->
            ToolboxDiagnostics.eventChain(MODULE, "stop", "停止卡片桥失败", error)
            return false
        }
        if (result == null) {
            ToolboxDiagnostics.event(MODULE, "stop", DiagnosticResult.FAILURE, "停止卡片桥未返回结果")
            return false
        }
        return true
    }

    fun status(context: Context): BridgeStatus? {
        val result = runCatching {
            context.applicationContext.contentResolver.call(uri, METHOD_STATUS, null, Bundle.EMPTY)
        }.getOrElse { error ->
            val count = statusFailures.incrementAndGet()
            ToolboxDiagnostics.eventChain(
                MODULE,
                "status",
                "读取卡片桥状态失败（连续 $count 次）",
                error
            )
            return null
        }
        if (result == null) {
            ToolboxDiagnostics.event(MODULE, "status", DiagnosticResult.FAILURE, "卡片桥未返回状态")
            return null
        }
        statusFailures.set(0)
        return BridgeStatus(
            publishing = result.getBoolean("publishing", false),
            lastTitle = result.getString("lastTitle").orEmpty(),
            lastAgeMs = result.getLong("lastNameAgeMs", -1L)
        )
    }

    /** 喜马拉雅槽位需要会话 extras 里带 initialized=true，车机才会点亮卡片。 */
    fun extrasForKey(slotPackage: String?): Bundle? {
        if (slotPackage?.trim() != MediaCardSlots.XIMALAYA_PRIMARY) return null
        return Bundle().apply { putBoolean("initialized", true) }
    }

    private fun fail(stage: String, reason: String): Boolean {
        val count = failures.incrementAndGet()
        if (count >= FAILURE_LIMIT && available) {
            available = false
            ToolboxDiagnostics.event(
                MODULE,
                "error",
                DiagnosticResult.FAILURE,
                "卡片桥连续 $count 次无响应，已置为不可用：$reason"
            )
        } else {
            ToolboxDiagnostics.event(
                MODULE,
                stage,
                DiagnosticResult.FAILURE,
                "卡片桥调用失败（连续 $count 次）：$reason"
            )
        }
        return false
    }

    private fun readable(error: Throwable): String {
        if (error is SecurityException) return "卡片桥拒绝调用"
        val message = error.message
        return if (message.isNullOrBlank()) error.javaClass.simpleName else {
            error.javaClass.simpleName + " " + message.take(120)
        }
    }
}
