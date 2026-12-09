package dev.deepal.toolbox.autoscale

import dev.deepal.toolbox.privilege.AutoScaleDirectoryPolicy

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
