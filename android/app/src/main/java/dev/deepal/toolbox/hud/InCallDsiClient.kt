package dev.deepal.toolbox.hud

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import org.lsposed.hiddenapibypass.HiddenApiBypass

internal class InCallDsiClient(private val listener: Listener) {
    internal interface Listener {
        fun onLog(message: String)
        fun onMediaStatus(status: Int)
        fun onMediaInfo(info: String?)
        fun onFocusChange(focus: Int)
        fun onBinderDied()
    }

    private var managerBinder: IBinder? = null
    private var interactiveBinder: IBinder? = null
    private var mediaCallback: Binder? = null
    private var focusCallback: Binder? = null
    private var managerDeath: IBinder.DeathRecipient? = null
    private var interactiveDeath: IBinder.DeathRecipient? = null

    fun connect(): Boolean {
        if (!ensureHiddenApi()) return false
        try {
            val manager = getSystemBinder("com.incall.SVR_MNG_SERVICE") ?: run {
                log("系统服务 com.incall.SVR_MNG_SERVICE 不可用")
                return false
            }
            managerBinder = manager
            val managerRecipient = IBinder.DeathRecipient { listener.onBinderDied() }
            managerDeath = managerRecipient
            manager.linkToDeath(managerRecipient, 0)
            val interactive = getServerBinder(
                manager, "com.incall.double.INTERACTIVE_SERVICE"
            ) ?: run {
                log("车机仪表通道不可用")
                return false
            }
            interactiveBinder = interactive
            val interactiveRecipient = IBinder.DeathRecipient { listener.onBinderDied() }
            interactiveDeath = interactiveRecipient
            interactive.linkToDeath(interactiveRecipient, 0)
            return true
        } catch (error: Throwable) {
            log("连接仪表通道失败：" + shortError(error))
            return false
        }
    }

    fun registerMediaCallback(): Boolean {
        val target = interactiveBinder ?: return false
        if (mediaCallback != null) return true
        mediaCallback = object : Binder(MEDIA_CALLBACK_DESCRIPTOR) {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                try {
                    if (code == 1) {
                        data.enforceInterface(MEDIA_CALLBACK_DESCRIPTOR)
                        listener.onMediaStatus(data.readInt())
                        reply?.writeNoException()
                        return true
                    }
                    if (code == 2) {
                        data.enforceInterface(MEDIA_CALLBACK_DESCRIPTOR)
                        listener.onMediaInfo(data.readString())
                        reply?.writeNoException()
                        return true
                    }
                } catch (error: Throwable) {
                    log("仪表媒体回调失败：" + shortError(error))
                }
                return super.onTransact(code, data, reply, flags)
            }
        }
        return transactBinder(
            target, 40,
            { data -> data.writeStrongBinder(mediaCallback) },
            "注册媒体回调"
        )
    }

    fun requestFocus(packageName: String?): Boolean {
        val target = interactiveBinder ?: return false
        if (focusCallback == null) {
            focusCallback = object : Binder(MEDIA_FOCUS_DESCRIPTOR) {
                override fun onTransact(
                    code: Int,
                    data: Parcel,
                    reply: Parcel?,
                    flags: Int
                ): Boolean {
                    try {
                        if (code == 1) {
                            data.enforceInterface(MEDIA_FOCUS_DESCRIPTOR)
                            listener.onMediaStatus(data.readInt())
                            reply?.writeNoException()
                            return true
                        }
                        if (code == 2) {
                            data.enforceInterface(MEDIA_FOCUS_DESCRIPTOR)
                            listener.onMediaInfo(data.readString())
                            reply?.writeNoException()
                            return true
                        }
                        if (code == 3) {
                            data.enforceInterface(MEDIA_FOCUS_DESCRIPTOR)
                            listener.onFocusChange(data.readInt())
                            reply?.writeNoException()
                            return true
                        }
                    } catch (error: Throwable) {
                        log("仪表焦点回调失败：" + shortError(error))
                    }
                    return super.onTransact(code, data, reply, flags)
                }
            }
        }
        val requestedPackage = packageName ?: ""
        return transactBinder(
            target, 61,
            { data ->
                data.writeString(requestedPackage)
                data.writeStrongBinder(focusCallback)
            },
            "申请仪表焦点"
        )
    }

    fun sendMediaSource(json: String?): Boolean {
        val target = interactiveBinder ?: return false
        val payload = json ?: "{}"
        return transactBinder(
            target, 37,
            { data -> data.writeString(payload) },
            "发送歌词"
        )
    }

    fun sendMediaPlayTime(sourceId: Int, positionMs: Int, durationMs: Int): Boolean {
        val target = interactiveBinder ?: return false
        return transactBinder(
            target, 38,
            { data ->
                data.writeInt(sourceId)
                data.writeInt(positionMs)
                data.writeInt(durationMs)
            },
            "发送播放进度"
        )
    }

    fun sendMediaAlbum(sourceId: Int, name: String?, albumPath: String?): Boolean {
        val target = interactiveBinder ?: return false
        val albumName = name ?: ""
        val path = albumPath ?: ""
        return transactBinder(
            target, 39,
            { data ->
                data.writeInt(sourceId)
                data.writeString(albumName)
                data.writeString(path)
            },
            "发送专辑信息"
        )
    }

    fun unregisterMediaCallback() {
        val target = interactiveBinder ?: return
        val callback = mediaCallback ?: return
        transactBinder(
            target, 41,
            { data -> data.writeStrongBinder(callback) },
            "注销媒体回调"
        )
        mediaCallback = null
    }

    fun abandonFocus(packageName: String?) {
        val target = interactiveBinder ?: return
        val callback = focusCallback ?: return
        val requestedPackage = packageName ?: ""
        transactBinder(
            target, 62,
            { data ->
                data.writeString(requestedPackage)
                data.writeStrongBinder(callback)
            },
            "释放仪表焦点"
        )
        focusCallback = null
    }

    fun isAlive(): Boolean {
        return try {
            val manager = managerBinder
            val interactive = interactiveBinder
            manager != null && manager.isBinderAlive &&
                interactive != null && interactive.isBinderAlive
        } catch (_: Throwable) {
            false
        }
    }

    fun close() {
        val manager = managerBinder
        val managerRecipient = managerDeath
        if (manager != null && managerRecipient != null) {
            try {
                manager.unlinkToDeath(managerRecipient, 0)
            } catch (_: Throwable) {
            }
        }
        val interactive = interactiveBinder
        val interactiveRecipient = interactiveDeath
        if (interactive != null && interactiveRecipient != null) {
            try {
                interactive.unlinkToDeath(interactiveRecipient, 0)
            } catch (_: Throwable) {
            }
        }
        managerDeath = null
        interactiveDeath = null
        managerBinder = null
        interactiveBinder = null
        mediaCallback = null
        focusCallback = null
    }

    private fun getSystemBinder(name: String): IBinder? {
        return try {
            val serviceManager = Class.forName("android.os.ServiceManager")
            serviceManager.getMethod("getService", String::class.java)
                .invoke(null, name) as IBinder?
        } catch (error: Throwable) {
            log("读取系统服务失败：" + shortError(error))
            null
        }
    }

    private fun getServerBinder(manager: IBinder, name: String): IBinder? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(SVR_MANAGER_DESCRIPTOR)
            data.writeString(name)
            manager.transact(6, data, reply, 0)
            reply.readException()
            return reply.readStrongBinder()
        } catch (error: Throwable) {
            log("读取仪表子服务失败：" + shortError(error))
            return null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun transactBinder(
        target: IBinder,
        code: Int,
        writer: (Parcel) -> Unit,
        label: String
    ): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(INTERACTIVE_DESCRIPTOR)
            writer(data)
            target.transact(code, data, reply, 0)
            reply.readException()
            return true
        } catch (error: Throwable) {
            log(label + "失败：" + shortError(error))
            return false
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun log(message: String) {
        listener.onLog(message)
    }

    companion object {
        private const val SVR_MANAGER_DESCRIPTOR = "com.incall.serversdk.server.ISvrManager"
        private const val INTERACTIVE_DESCRIPTOR =
            "com.incall.serversdk.interactive.IDouInteractiveManager"
        private const val MEDIA_CALLBACK_DESCRIPTOR =
            "com.incall.serversdk.interactive.callback.IMediaCallback"
        private const val MEDIA_FOCUS_DESCRIPTOR =
            "com.incall.serversdk.interactive.callback.IMediaFocusCallback"

        @Volatile
        private var hiddenApiReady = false

        private fun ensureHiddenApi(): Boolean {
            if (hiddenApiReady) return true
            return try {
                HiddenApiBypass.addHiddenApiExemptions("Landroid/os/ServiceManager;")
                hiddenApiReady = true
                true
            } catch (_: Throwable) {
                false
            }
        }

        private fun shortError(error: Throwable): String {
            val message = error.message
            if (message.isNullOrEmpty()) return error.javaClass.simpleName
            return error.javaClass.simpleName + " " + message
        }
    }
}
