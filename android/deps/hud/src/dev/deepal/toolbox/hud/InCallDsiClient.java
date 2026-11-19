package dev.deepal.toolbox.hud;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

final class InCallDsiClient {
    interface Listener {
        void onLog(String message);

        void onMediaStatus(int status);

        void onMediaInfo(String info);

        void onFocusChange(int focus);

        void onBinderDied();
    }

    private static final String SVR_MANAGER_DESCRIPTOR =
            "com.incall.serversdk.server.ISvrManager";
    private static final String INTERACTIVE_DESCRIPTOR =
            "com.incall.serversdk.interactive.IDouInteractiveManager";
    private static final String MEDIA_CALLBACK_DESCRIPTOR =
            "com.incall.serversdk.interactive.callback.IMediaCallback";
    private static final String MEDIA_FOCUS_DESCRIPTOR =
            "com.incall.serversdk.interactive.callback.IMediaFocusCallback";

    private static volatile boolean hiddenApiReady;

    private final Listener listener;
    private IBinder managerBinder;
    private IBinder interactiveBinder;
    private Binder mediaCallback;
    private Binder focusCallback;
    private IBinder.DeathRecipient managerDeath;
    private IBinder.DeathRecipient interactiveDeath;

    InCallDsiClient(Listener listener) {
        this.listener = listener;
    }

    boolean connect() {
        if (!ensureHiddenApi()) return false;
        try {
            managerBinder = getSystemBinder("com.incall.SVR_MNG_SERVICE");
            if (managerBinder == null) {
                log("系统服务 com.incall.SVR_MNG_SERVICE 不可用");
                return false;
            }
            managerDeath = new IBinder.DeathRecipient() {
                @Override
                public void binderDied() {
                    listener.onBinderDied();
                }
            };
            managerBinder.linkToDeath(managerDeath, 0);
            interactiveBinder = getServerBinder(
                    managerBinder, "com.incall.double.INTERACTIVE_SERVICE");
            if (interactiveBinder == null) {
                log("车机仪表通道不可用");
                return false;
            }
            interactiveDeath = new IBinder.DeathRecipient() {
                @Override
                public void binderDied() {
                    listener.onBinderDied();
                }
            };
            interactiveBinder.linkToDeath(interactiveDeath, 0);
            return true;
        } catch (Throwable error) {
            log("连接仪表通道失败：" + shortError(error));
            return false;
        }
    }

    boolean registerMediaCallback() {
        if (interactiveBinder == null) return false;
        if (mediaCallback != null) return true;
        mediaCallback = new Binder(MEDIA_CALLBACK_DESCRIPTOR) {
            @Override
            protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                    throws RemoteException {
                try {
                    if (code == 1) {
                        data.enforceInterface(MEDIA_CALLBACK_DESCRIPTOR);
                        listener.onMediaStatus(data.readInt());
                        if (reply != null) reply.writeNoException();
                        return true;
                    }
                    if (code == 2) {
                        data.enforceInterface(MEDIA_CALLBACK_DESCRIPTOR);
                        listener.onMediaInfo(data.readString());
                        if (reply != null) reply.writeNoException();
                        return true;
                    }
                } catch (Throwable error) {
                    log("仪表媒体回调失败：" + shortError(error));
                }
                return super.onTransact(code, data, reply, flags);
            }
        };
        return transactBinder(interactiveBinder, 40, new BinderWriter() {
            @Override
            public void write(Parcel data) {
                data.writeStrongBinder(mediaCallback);
            }
        }, "注册媒体回调");
    }

    boolean requestFocus(String packageName) {
        if (interactiveBinder == null) return false;
        if (focusCallback == null) {
            focusCallback = new Binder(MEDIA_FOCUS_DESCRIPTOR) {
                @Override
                protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                        throws RemoteException {
                    try {
                        if (code == 1) {
                            data.enforceInterface(MEDIA_FOCUS_DESCRIPTOR);
                            listener.onMediaStatus(data.readInt());
                            if (reply != null) reply.writeNoException();
                            return true;
                        }
                        if (code == 2) {
                            data.enforceInterface(MEDIA_FOCUS_DESCRIPTOR);
                            listener.onMediaInfo(data.readString());
                            if (reply != null) reply.writeNoException();
                            return true;
                        }
                        if (code == 3) {
                            data.enforceInterface(MEDIA_FOCUS_DESCRIPTOR);
                            listener.onFocusChange(data.readInt());
                            if (reply != null) reply.writeNoException();
                            return true;
                        }
                    } catch (Throwable error) {
                        log("仪表焦点回调失败：" + shortError(error));
                    }
                    return super.onTransact(code, data, reply, flags);
                }
            };
        }
        final String requestedPackage = packageName == null ? "" : packageName;
        return transactBinder(interactiveBinder, 61, new BinderWriter() {
            @Override
            public void write(Parcel data) {
                data.writeString(requestedPackage);
                data.writeStrongBinder(focusCallback);
            }
        }, "申请仪表焦点");
    }

    boolean sendMediaSource(String json) {
        if (interactiveBinder == null) return false;
        final String payload = json == null ? "{}" : json;
        return transactBinder(interactiveBinder, 37, new BinderWriter() {
            @Override
            public void write(Parcel data) {
                data.writeString(payload);
            }
        }, "发送歌词");
    }

    boolean sendMediaPlayTime(int sourceId, int positionMs, int durationMs) {
        if (interactiveBinder == null) return false;
        return transactBinder(interactiveBinder, 38, new BinderWriter() {
            @Override
            public void write(Parcel data) {
                data.writeInt(sourceId);
                data.writeInt(positionMs);
                data.writeInt(durationMs);
            }
        }, "发送播放进度");
    }

    boolean sendMediaAlbum(int sourceId, String name, String albumPath) {
        if (interactiveBinder == null) return false;
        final String albumName = name == null ? "" : name;
        final String path = albumPath == null ? "" : albumPath;
        return transactBinder(interactiveBinder, 39, new BinderWriter() {
            @Override
            public void write(Parcel data) {
                data.writeInt(sourceId);
                data.writeString(albumName);
                data.writeString(path);
            }
        }, "发送专辑信息");
    }

    void unregisterMediaCallback() {
        if (interactiveBinder == null || mediaCallback == null) return;
        final Binder callback = mediaCallback;
        transactBinder(interactiveBinder, 41, new BinderWriter() {
            @Override
            public void write(Parcel data) {
                data.writeStrongBinder(callback);
            }
        }, "注销媒体回调");
        mediaCallback = null;
    }

    void abandonFocus(String packageName) {
        if (interactiveBinder == null || focusCallback == null) return;
        final String requestedPackage = packageName == null ? "" : packageName;
        final Binder callback = focusCallback;
        transactBinder(interactiveBinder, 62, new BinderWriter() {
            @Override
            public void write(Parcel data) {
                data.writeString(requestedPackage);
                data.writeStrongBinder(callback);
            }
        }, "释放仪表焦点");
        focusCallback = null;
    }

    boolean isAlive() {
        try {
            return managerBinder != null && managerBinder.isBinderAlive()
                    && interactiveBinder != null && interactiveBinder.isBinderAlive();
        } catch (Throwable ignored) {
            return false;
        }
    }

    void close() {
        if (managerBinder != null && managerDeath != null) {
            try {
                managerBinder.unlinkToDeath(managerDeath, 0);
            } catch (Throwable ignored) {
            }
        }
        if (interactiveBinder != null && interactiveDeath != null) {
            try {
                interactiveBinder.unlinkToDeath(interactiveDeath, 0);
            } catch (Throwable ignored) {
            }
        }
        managerDeath = null;
        interactiveDeath = null;
        managerBinder = null;
        interactiveBinder = null;
        mediaCallback = null;
        focusCallback = null;
    }

    private interface BinderWriter {
        void write(Parcel data);
    }

    private static boolean ensureHiddenApi() {
        if (hiddenApiReady) return true;
        try {
            HiddenApiBypass.addHiddenApiExemptions("Landroid/os/ServiceManager;");
            hiddenApiReady = true;
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private IBinder getSystemBinder(String name) {
        try {
            Class<?> serviceManager = Class.forName("android.os.ServiceManager");
            Object binder = serviceManager.getMethod("getService", String.class)
                    .invoke(null, name);
            return (IBinder) binder;
        } catch (Throwable error) {
            log("读取系统服务失败：" + shortError(error));
            return null;
        }
    }

    private IBinder getServerBinder(IBinder manager, String name) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SVR_MANAGER_DESCRIPTOR);
            data.writeString(name);
            manager.transact(6, data, reply, 0);
            reply.readException();
            return reply.readStrongBinder();
        } catch (Throwable error) {
            log("读取仪表子服务失败：" + shortError(error));
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private boolean transactBinder(IBinder target, int code, BinderWriter writer, String label) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(INTERACTIVE_DESCRIPTOR);
            writer.write(data);
            target.transact(code, data, reply, 0);
            reply.readException();
            return true;
        } catch (Throwable error) {
            log(label + "失败：" + shortError(error));
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static String shortError(Throwable error) {
        String message = error.getMessage();
        if (message == null || message.length() == 0) return error.getClass().getSimpleName();
        return error.getClass().getSimpleName() + " " + message;
    }

    private void log(String message) {
        listener.onLog(message);
    }
}
