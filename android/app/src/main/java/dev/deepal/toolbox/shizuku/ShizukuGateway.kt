package dev.deepal.toolbox.shizuku

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import org.json.JSONObject

data class ShizukuState(
    val installed: Boolean,
    val running: Boolean,
    val granted: Boolean,
    val apiVersion: Int,
    val androidSupported: Boolean,
    val message: String
)

object ShizukuGateway {
    private const val MANAGER_PACKAGE = "moe.shizuku.privileged.api"
    private const val PERMISSION_REQUEST = 6104
    private const val CONNECT_TIMEOUT_MS = 35_000L

    fun state(context: Context): ShizukuState {
        ToolboxDiagnostics.initialize(context.applicationContext)
        val installed = runCatching {
            context.packageManager.getApplicationInfo(MANAGER_PACKAGE, 0)
            true
        }.getOrDefault(false)
        val shizuku = shizukuClass()
        if (shizuku == null) {
            val state = ShizukuState(installed, false, false, -1, Build.VERSION.SDK_INT >= 34, "Shizuku 运行库不可用")
            logState(state)
            return state
        }
        val running = callBoolean(shizuku, "pingBinder").getOrDefault(false)
        val granted = if (running) {
            when (callInt(shizuku, "checkSelfPermission").getOrDefault(-1)) {
                PackageManager.PERMISSION_GRANTED -> true
                else -> false
            }
        } else false
        val apiVersion = if (running) callInt(shizuku, "getVersion").getOrDefault(-1) else -1
        val message = when {
            Build.VERSION.SDK_INT < 34 -> "需要 Android 14 或更高版本"
            !running -> "请先启动 Shizuku"
            !granted -> "请授权 Shizuku"
            else -> "Shizuku 已就绪"
        }
        val state = ShizukuState(installed || running, running, granted, apiVersion, Build.VERSION.SDK_INT >= 34, message)
        logState(state)
        return state
    }

    fun requestPermission(context: Context): Result<Boolean> = runCatching {
        ToolboxDiagnostics.event("shizuku", "permission", DiagnosticResult.START, "申请 Shizuku 授权")
        val shizuku = shizukuClass() ?: throw IllegalStateException("Shizuku 运行库不可用")
        if (!callBoolean(shizuku, "pingBinder").getOrDefault(false)) {
            throw IllegalStateException("请先启动 Shizuku")
        }
        if (callInt(shizuku, "checkSelfPermission").getOrDefault(-1) == PackageManager.PERMISSION_GRANTED) {
            ToolboxDiagnostics.event("shizuku", "permission", DiagnosticResult.SUCCESS, "已有授权")
            return@runCatching true
        }
        val method = runCatching { shizuku.getMethod("requestPermission", Int::class.javaPrimitiveType) }
            .getOrElse { throw IllegalStateException("当前 Shizuku 版本不支持申请授权", it) }
        method.invoke(null, PERMISSION_REQUEST)
        ToolboxDiagnostics.event("shizuku", "permission", DiagnosticResult.SUCCESS, "已发起授权请求")
        true
    }.onFailure { error -> ToolboxDiagnostics.eventChain("shizuku", "permission", "申请授权失败", error) }

    fun bindUserService(context: Context, serviceClassName: String, tag: String): Result<Boolean> = runCatching {
        val shizuku = shizukuClass() ?: throw IllegalStateException("Shizuku 运行库不可用")
        val state = state(context)
        if (!state.granted) throw IllegalStateException(state.message)
        val argsClass = runCatching { Class.forName("rikka.shizuku.Shizuku\$UserServiceArgs") }
            .getOrElse { throw IllegalStateException("Shizuku UserService 类不可用", it) }
        val componentClass = Class.forName("android.content.ComponentName")
        val constructor = argsClass.getConstructor(componentClass)
        val component = componentClass
            .getConstructor(Context::class.java, Class::class.java)
            .newInstance(context.applicationContext, Class.forName(serviceClassName))
        val args = constructor.newInstance(component)
        runCatching { argsClass.getMethod("daemon", Boolean::class.javaPrimitiveType).invoke(args, true) }
        runCatching { argsClass.getMethod("tag", String::class.java).invoke(args, tag) }
        runCatching { argsClass.getMethod("version", Int::class.javaPrimitiveType).invoke(args, 35) }
        val connectionClass = Class.forName("android.content.ServiceConnection")
        val bindMethod = shizuku.methods.firstOrNull {
            it.name == "bindUserService" && it.parameterTypes.size == 2 &&
                argsClass.isAssignableFrom(it.parameterTypes[0]) && connectionClass.isAssignableFrom(it.parameterTypes[1])
        } ?: throw NoSuchMethodException("bindUserService")
        val connection = java.lang.reflect.Proxy.newProxyInstance(
            connectionClass.classLoader,
            arrayOf(connectionClass)
        ) { _, method, _ ->
            ToolboxDiagnostics.event("shizuku", "service_callback", DiagnosticResult.START, "回调=${method.name}")
            null
        }
        val startedAt = System.currentTimeMillis()
        bindMethod.invoke(null, args, connection)
        if (System.currentTimeMillis() - startedAt > CONNECT_TIMEOUT_MS) {
            throw IllegalStateException("Shizuku 服务绑定超过 35 秒")
        }
        ToolboxDiagnostics.event("shizuku", "bind", DiagnosticResult.SUCCESS, "已发起独立服务绑定")
        true
    }.onFailure { error -> ToolboxDiagnostics.eventChain("shizuku", "bind", "绑定独立服务失败", error) }

    private fun shizukuClass(): Class<*>? = runCatching {
        Class.forName("rikka.shizuku.Shizuku")
    }.getOrNull()

    private fun callBoolean(type: Class<*>, name: String): Result<Boolean> = runCatching {
        type.getMethod(name).invoke(null) as Boolean
    }

    private fun callInt(type: Class<*>, name: String): Result<Int> = runCatching {
        (type.getMethod(name).invoke(null) as Number).toInt()
    }

    private fun logState(state: ShizukuState) {
        val detail = JSONObject()
            .put("installed", state.installed)
            .put("running", state.running)
            .put("granted", state.granted)
            .put("apiVersion", state.apiVersion)
            .put("supported", state.androidSupported)
            .put("message", state.message)
            .toString()
        ToolboxDiagnostics.event("shizuku", "state", DiagnosticResult.SUCCESS, detail)
    }
}
