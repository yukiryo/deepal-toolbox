package dev.deepal.toolbox.hud

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.provider.Settings

object HudLyricsBridge {
    fun interface DiagnosticsSink {
        fun onEvent(stage: String?, result: String?, detail: String?)
    }

    fun setDiagnosticsSink(sink: DiagnosticsSink?) {
        val target = sink
        HudDiagnostics.setSink(
            target?.let {
                HudDiagnostics.Sink { stage, result, detail ->
                    it.onEvent(stage, result, detail)
                }
            }
        )
    }

    fun state(context: Context): String = HudLyricsSettings.stateJson(context)

    fun enabled(context: Context): Boolean = HudLyricsSettings.enabled(context)

    fun hasAccess(context: Context): Boolean = HudLyricsSettings.notificationAccess(context)

    fun preferredSource(context: Context): String =
        HudLyricsSettings.preferredSource(context.applicationContext)

    fun showIcon(context: Context): Boolean =
        HudLyricsSettings.showIcon(context.applicationContext)

    fun sourceLatencies(context: Context): Map<String, Long> =
        HudLyricsSettings.sourceLatencies(context.applicationContext)

    fun writeSourceLatencies(context: Context, latencies: Map<String, Long>) {
        HudLyricsSettings.writeSourceLatencies(context.applicationContext, latencies)
    }

    fun setEnabled(context: Context, enabled: Boolean): String {
        val app = context.applicationContext
        if (!HudLyricsSettings.writeEnabled(app, enabled)) {
            writeError(app, "设置未能保存，请重试。")
            return HudLyricsSettings.stateJson(app)
        }
        if (enabled) {
            if (HudLyricsSettings.notificationAccess(app)) {
                start(app)
            } else {
                HudLyricsSettings.writeStopped(app, "需要允许工具箱读取正在播放的音乐。")
            }
        } else {
            stop(app)
        }
        return HudLyricsSettings.stateJson(app)
    }

    fun setPreferredSource(context: Context, source: String?): String {
        val app = context.applicationContext
        val normalized = HudLyricSources.normalize(source)
        if (!HudLyricsSettings.writePreferredSource(app, normalized)) {
            writeError(app, "歌词来源设置未能保存，请重试。")
            return HudLyricsSettings.stateJson(app)
        }
        if (HudLyricsSettings.enabled(app) && HudLyricsSettings.notificationAccess(app)) {
            if (!HudLyricsService.notifySourceChanged(normalized)) {
                startCommand(app, HudLyricsService.ACTION_SOURCE_CHANGED, normalized)
            }
        }
        return HudLyricsSettings.stateJson(app)
    }

    fun setShowIcon(context: Context, showIcon: Boolean): String {
        val app = context.applicationContext
        if (!HudLyricsSettings.writeShowIcon(app, showIcon)) {
            writeError(app, "图标显示设置未能保存，请重试。")
            return HudLyricsSettings.stateJson(app)
        }
        if (HudLyricsSettings.enabled(app) && HudLyricsSettings.notificationAccess(app)) {
            if (!HudLyricsService.notifyShowIconChanged(showIcon)) {
                startCommand(app, HudLyricsService.ACTION_ICON_CHANGED) { intent ->
                    intent.putExtra(HudLyricsService.EXTRA_SHOW_ICON, showIcon)
                }
            }
        }
        return HudLyricsSettings.stateJson(app)
    }

    fun refresh(context: Context): String {
        val app = context.applicationContext
        if (!HudLyricsSettings.enabled(app)) return HudLyricsSettings.stateJson(app)
        if (!HudLyricsSettings.notificationAccess(app)) {
            HudLyricsSettings.writeStopped(app, "需要允许工具箱读取正在播放的音乐。")
            return HudLyricsSettings.stateJson(app)
        }
        if (!HudLyricsService.notifyRefresh()) {
            startCommand(app, HudLyricsService.ACTION_REFRESH, null)
        }
        return HudLyricsSettings.stateJson(app)
    }

    fun setPureMusicDisplay(context: Context, mode: String?, custom: String?): String =
        setDisplay(context, true, mode, custom)

    fun setUnmatchedDisplay(context: Context, mode: String?, custom: String?): String =
        setDisplay(context, false, mode, custom)

    fun ensure(context: Context): String {
        val app = context.applicationContext
        if (!HudLyricsSettings.enabled(app)) return HudLyricsSettings.stateJson(app)
        if (!HudLyricsSettings.notificationAccess(app)) {
            HudLyricsSettings.writeStopped(app, "需要允许工具箱读取正在播放的音乐。")
            return HudLyricsSettings.stateJson(app)
        }
        start(app)
        return HudLyricsSettings.stateJson(app)
    }

    fun restore(context: Context): Boolean {
        val app = context.applicationContext
        if (!HudLyricsSettings.enabled(app) || !HudLyricsSettings.notificationAccess(app)) {
            return false
        }
        return start(app)
    }

    fun openAccessSettings(activity: Activity) {
        try {
            val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            detail.putExtra(
                Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                HudLyricsSettings.listenerComponent(activity).flattenToString()
            )
            activity.startActivity(detail)
            return
        } catch (_: Throwable) {
        }
        try {
            activity.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        } catch (_: Throwable) {
            try {
                activity.startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (_: Throwable) {
            }
        }
    }

    private fun start(context: Context): Boolean = startCommand(context, null, null)

    private fun startCommand(
        context: Context,
        action: String?,
        source: String? = null,
        configure: (Intent) -> Unit = {}
    ): Boolean {
        return try {
            val intent = Intent(context, HudLyricsService::class.java)
            if (!action.isNullOrEmpty()) intent.action = action
            if (!source.isNullOrEmpty()) intent.putExtra(HudLyricsService.EXTRA_SOURCE, source)
            configure(intent)
            context.startForegroundService(intent)
            true
        } catch (_: Throwable) {
            writeError(context, "HUD 歌词桥未能启动，请重新打开工具箱后再试。")
            false
        }
    }

    private fun setDisplay(
        context: Context,
        pureMusic: Boolean,
        mode: String?,
        custom: String?
    ): String {
        val app = context.applicationContext
        if (!HudLyricsSettings.writeDisplay(app, pureMusic, mode, custom)) {
            writeError(app, "显示设置未能保存，请重试。")
        }
        return HudLyricsSettings.stateJson(app)
    }

    private fun stop(context: Context) {
        try {
            context.stopService(Intent(context, HudLyricsService::class.java))
        } catch (_: Throwable) {
        }
        HudLyricsSettings.writeStopped(context, "")
    }

    private fun writeError(context: Context, message: String) {
        try {
            val runtime = HudLyricsSettings.runtime(context)
                .put("running", false)
                .put("phase", "failed")
                .put("lastError", message)
            HudLyricsSettings.writeRuntime(context, runtime)
        } catch (_: Throwable) {
        }
    }
}
