package dev.deepal.toolbox.autoscale

import dev.deepal.toolbox.privilege.AutoScaleDirectoryPolicy
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeSession
import org.json.JSONObject

/**
 * 本机 ADB 守护进程启动与 IPC 注册协议常量、鉴权与命令校验。
 */
object AutoScaleDaemonProtocol {
    const val METHOD_REGISTER = "register"
    const val EXTRA_DAEMON = "daemon"
    const val EXTRA_TOKEN = "token"
    const val EXTRA_VERSION = "version"
    const val EXTRA_PID = "pid"
    const val EXTRA_CLIENT = "client"

    private const val SHELL_UID = 2000
    private const val ROOT_UID = 0

    private val packageRegex = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    private val tokenRegex = Regex("^[A-Za-z0-9-]{16,128}$")

    fun isAuthorizedCaller(callingUid: Int): Boolean =
        callingUid == SHELL_UID || callingUid == ROOT_UID

    fun callingPackageForUid(uid: Int): String? = when (uid) {
        SHELL_UID -> "com.android.shell"
        ROOT_UID -> null
        else -> throw IllegalArgumentException("Unsupported daemon identity")
    }

    fun isValidPackage(value: String?): Boolean =
        !value.isNullOrEmpty() && value.length <= 128 && packageRegex.matches(value)

    fun isValidAuthority(value: String?, packageName: String): Boolean =
        value == "$packageName.autoscale.daemon"

    fun isValidToken(value: String?): Boolean =
        !value.isNullOrEmpty() && tokenRegex.matches(value)

    fun matchesToken(expected: String?, received: String?): Boolean =
        isValidToken(expected) && expected == received

    /**
     * 守护注册/绑定回调的统一验收：版本、令牌、Binder 存活、后端与代次必须与当前会话一致，
     * 且门禁不处于切换/恢复阶段；晚到的旧后端注册在这里被拒。
     */
    fun acceptsRegistration(
        expectedVersion: Int,
        receivedVersion: Int,
        tokenMatches: Boolean,
        binderAlive: Boolean,
        expected: PrivilegeSession,
        current: PrivilegeSession,
        gateCurrent: Boolean,
        canBind: Boolean
    ): Boolean = expectedVersion > 0 && receivedVersion == expectedVersion &&
        tokenMatches && binderAlive && canBind && gateCurrent && expected == current

    /** 服务状态快照必须携带相同后端与服务版本；旧后端或旧版本快照一律拒绝。 */
    fun acceptsSnapshot(expectedBackend: PrivilegeBackend, expectedVersion: Int, snapshot: String): Boolean =
        runCatching {
            val json = JSONObject(snapshot)
            json.getString("backend") == expectedBackend.name &&
                json.getInt("serviceVersion") == expectedVersion
        }.getOrDefault(false)

    fun buildLaunchCommand(
        packageName: String,
        ownerUid: Int,
        authority: String,
        token: String,
        serviceVersion: Int
    ): String {
        require(isValidPackage(packageName)) { "非法的工具箱包名" }
        require(ownerUid > 0) { "非法的工具箱 UID" }
        require(isValidAuthority(authority, packageName)) { "非法的守护进程注册通道" }
        require(isValidToken(token)) { "非法的注册令牌" }
        require(serviceVersion > 0) { "非法的服务版本号" }
        val mainClass = AutoScaleDaemonMain::class.java.name
        return AutoScaleDirectoryPolicy.prepareShellCommand(ownerUid) + " && " +
            "apk=\$(pm path '$packageName' | tr -d '\\r' | sed 's/^package://' | tr '\\n' ':' | sed 's/:\$//') && " +
            "[ -n \"\$apk\" ] && " +
            "(trap '' HUP; CLASSPATH=\"\$apk\" app_process / '$mainClass' " +
            "--pkg '$packageName' --uid $ownerUid --authority '$authority' --token '$token' --version $serviceVersion " +
            ">\"\$autoscale_dir/daemon.out\" 2>&1 </dev/null &)"
    }
}
