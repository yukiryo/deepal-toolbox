package dev.deepal.toolbox.autoscale

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle

/**
 * 接收由本机 ADB 拉起的独立自动缩放守护进程投递回来的 Binder。
 * 严格限制仅 shell (uid=2000) 或 root (uid=0) 并持有一致性一次性令牌方可注册。
 */
class AutoScaleDaemonProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val callingUid = Binder.getCallingUid()
        if (!AutoScaleDaemonProtocol.isAuthorizedCaller(callingUid)) {
            throw SecurityException("Unauthorized autoscale daemon caller uid=$callingUid")
        }
        if (method != AutoScaleDaemonProtocol.METHOD_REGISTER || extras == null) {
            return null
        }
        val appContext = context?.applicationContext ?: return null
        val token = extras.getString(AutoScaleDaemonProtocol.EXTRA_TOKEN)
        val version = extras.getInt(AutoScaleDaemonProtocol.EXTRA_VERSION, -1)
        val pid = extras.getInt(AutoScaleDaemonProtocol.EXTRA_PID, -1)
        val daemonBinder = extras.getBinder(AutoScaleDaemonProtocol.EXTRA_DAEMON)
        val clientBinder = AutoScaleBridge.onDaemonRegistered(
            context = appContext,
            token = token,
            serviceVersion = version,
            daemonPid = pid,
            daemonBinder = daemonBinder
        ) ?: return null
        return Bundle().apply {
            putBinder(AutoScaleDaemonProtocol.EXTRA_CLIENT, clientBinder)
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0
}
