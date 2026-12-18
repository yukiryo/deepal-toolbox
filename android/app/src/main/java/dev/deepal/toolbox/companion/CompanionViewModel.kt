package dev.deepal.toolbox.companion

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.deepal.toolbox.adb.*
import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.installer.ApkFileNamingPolicy
import dev.deepal.toolbox.installer.ApkInvalidInputException
import dev.deepal.toolbox.installer.ApkValidationResult
import dev.deepal.toolbox.ui.queryDisplayName
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

enum class CompanionAction { CONNECT, DISCONNECT, SCAN, RECENT, LOCAL_APPS, INSTALL, PUSH_FILE, SCREENSHOT, SAVE_SCREENSHOT, CAR_APPS, OPEN_APP, FORCE_STOP, UNINSTALL, SHIZUKU, TRANSPORT }

data class PendingExternalApk(val file: File, val displayName: String, val sizeBytes: Long)

data class CompanionState(
    val session: RemoteAdbSessionSnapshot = RemoteAdbSessionSnapshot(RemoteSessionPhase.DISCONNECTED),
    val recent: List<RecentAdbDevice> = emptyList(),
    val candidates: List<AdbEndpoint> = emptyList(),
    val localApps: List<LocalInstalledApp> = emptyList(),
    val carApps: List<CarInstalledApp> = emptyList(),
    val localAppsLoaded: Boolean = false,
    val localAppsLoading: Boolean = false,
    val carAppsLoaded: Boolean = false,
    val action: CompanionAction? = null,
    val message: String = "",
    val connectionHint: String = "",
    val progress: Int? = null,
    val screenshot: File? = null,
    val quickInstall: CompanionQuickInstallState = CompanionQuickInstallState(),
    val pendingExternalApk: PendingExternalApk? = null
) {
    val busy: Boolean get() = action != null || session.operationBusy || quickInstall.busy
}

/** 一份 Activity ViewModel 持有一个远端会话，换 Tab、重绘和旋转不重新建立连接。 */
class CompanionViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application.applicationContext
    private val recentDevices = RecentAdbDeviceStore.from(app)
    private val record = CompanionDiagnostics()
    private val installer = AdbInstaller(app, initialMode = AdbMode.L06_COMPATIBLE, diagnostic = record)
    private val session = RemoteAdbSessionManager(installer, recentDevices)
    private val capabilities = RemoteCarCapabilities(session, app)
    private val mutableState = MutableStateFlow(CompanionState())
    val state = mutableState.asStateFlow()
    private val operations = CompanionOperations(viewModelScope)
    private val localOperations = CompanionOperations(viewModelScope)
    private val recentOperations = CompanionOperations(viewModelScope)
    private var boundCarEndpoint: String? = null
    @Volatile private var quickRunGeneration = 0L
    private val quickSessionMonitor = Any()
    private var quickCoordinator: QuickCarInstallCoordinator? = null
    private var quickInstaller: AdbInstaller? = null
    private var reusedQuickJob: Job? = null
    @Volatile private var reusedPasswordDeferred: CompletableDeferred<CharArray>? = null
    @Volatile private var reusedPasswordHolder: AtomicReference<CharArray?>? = null
    private val listener = session.addListener { snapshot ->
        val identity = snapshot.endpoint?.let { "${it.host}:${it.port}" }
        val switched = identity != boundCarEndpoint
        boundCarEndpoint = identity
        mutableState.update { current ->
            val displayedSnapshot = CompanionUiPolicy.sessionAfterUpdate(current.session, snapshot)
            if (!switched) {
                current.copy(session = displayedSnapshot)
            } else {
                // 换了车机或断开后，上一台车机的应用列表与截图必须失效，
                // 否则可能在新的车机上照旧列表里的包名执行启动、强停或卸载。
                current.copy(
                    session = displayedSnapshot,
                    carApps = emptyList(),
                    carAppsLoaded = false,
                    screenshot = null
                )
            }
        }
    }

    // 进程重建后只展示最近设备，由用户手动选择重连，不静默恢复远程控制会话。
    init {
        ToolboxDiagnostics.event("companion_ui", "session_restore", DiagnosticResult.SUCCESS, "policy=manual_reconnect phase=disconnected")
        refreshRecent()
    }

    fun refreshRecent() {
        recentOperations.launch(replace = true) {
            runCatching { CompanionUiPolicy.recentDevices(recentDevices.list()) }
                .onSuccess { devices -> publish {
                    mutableState.update { it.copy(recent = devices) }
                    record(CompanionAction.RECENT, DiagnosticResult.SUCCESS, devices.size)
                } }
                .onFailure { record(CompanionAction.RECENT, DiagnosticResult.FAILURE, error = it) }
        }
    }

    fun connect(host: String, port: String) = connectEndpoint(CompanionUiPolicy.manualTarget(host, port), AdbMode.L06_COMPATIBLE)

    fun connect(device: RecentAdbDevice) = connectEndpoint(AdbEndpoint(device.host, device.port,
        kind = if (device.mode == AdbMode.L06_COMPATIBLE) AdbServiceKind.LEGACY else AdbServiceKind.TLS_CONNECT), device.mode)

    fun connect(endpoint: AdbEndpoint) = connectEndpoint(endpoint, AdbMode.L06_COMPATIBLE, scannedCandidate = true)

    private fun connectEndpoint(endpoint: AdbEndpoint, mode: AdbMode, scannedCandidate: Boolean = false) =
        runAction(CompanionAction.CONNECT, "正在连接车机…", "车机已连接") {
            CompanionUiPolicy.connect(installer, endpoint, scannedCandidate) { session.connect(it, mode) }
            refreshRecent()
        }

    fun disconnect() {
        if (mutableState.value.action == CompanionAction.DISCONNECT) return
        runAction(CompanionAction.DISCONNECT, "正在断开车机…", "车机已断开", force = true) { previous ->
            // 先关闭网络以中止在途传输，再在 IO 线程等旧任务及临时资源收尾。
            try { session.disconnect() } finally {
                previous?.join()
                if (session.snapshot.phase != RemoteSessionPhase.DISCONNECTED) session.disconnect()
            }
        }
    }

    fun scan() = runAction(CompanionAction.SCAN, CompanionUiPolicy.SCAN_PENDING, SCAN_SUCCESS) {
        var acceptingProgress = true
        var nextProgressAt = 0L
        val devices = try {
            interruptible {
                installer.discover(allConnectedNetworks = false, mode = AdbMode.L06_COMPATIBLE,
                    onProgress = AdbDiscoveryListener { update, _ ->
                        publish {
                            val now = SystemClock.elapsedRealtime()
                            if (acceptingProgress && now >= nextProgressAt) {
                                val message = CompanionUiPolicy.scanProgressMessage(update.scannedHosts, update.totalHosts, update.foundCount)
                                if (mutableState.value.message != message) {
                                    nextProgressAt = now + SCAN_PROGRESS_INTERVAL_MS
                                    mutableState.update { it.copy(message = message) }
                                }
                            }
                        }
                    })
            }
        } finally {
            publish { acceptingProgress = false }
        }
        publish { mutableState.update { completeScan(it, devices) } }
    }

    fun loadLocalApps() {
        // 本机包列表不使用远端会话，可以在搜索或连接车机期间独立加载。
        localOperations.launch(prepare = { mutableState.update { it.copy(localAppsLoading = true) } }) {
            record(CompanionAction.LOCAL_APPS, DiagnosticResult.START)
            try {
                val apps = interruptible { LocalInstalledAppsProvider(app).list(includeSystem = true) }
                publish {
                    mutableState.update { it.copy(localApps = apps, localAppsLoaded = true) }
                    record(CompanionAction.LOCAL_APPS, DiagnosticResult.SUCCESS, apps.size)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                record(CompanionAction.LOCAL_APPS, DiagnosticResult.FAILURE, error = error)
                publish { mutableState.update { it.copy(message = "读取本机应用失败，请点击刷新重试。") } }
            } finally {
                publish { mutableState.update { it.copy(localAppsLoading = false) } }
            }
        }
    }

    fun install(app: LocalInstalledApp) = runAction(CompanionAction.INSTALL, "正在安装到车机…", "车机安装完成") {
        val pieces = listOf(File(app.sourceDir)) + app.splitSourceDirs.map(::File)
        installPieces(pieces, packageName = app.packageName)
    }

    fun installDocuments(uris: List<Uri>) {
        runAction(CompanionAction.INSTALL, "正在读取安装包…", "车机安装完成") {
            require(uris.isNotEmpty())
            val job = currentCoroutineContext()[Job]
            withTemporaryDirectory { directory ->
                val pieces = uris.mapIndexed { index, uri ->
                    val target = File(directory, "$index.apk")
                    val rawName = uri.queryDisplayName(app, fallback = "")
                    val kind = ApkFileNamingPolicy.kindLabel(rawName)
                    when (val validation = ApkFileNamingPolicy.copyStreamAndValidateApk(
                        openInput = { app.contentResolver.openInputStream(uri) },
                        destination = target,
                        checkCancelled = {
                            if (job?.isActive == false) throw CancellationException("读取安装包已取消")
                        }
                    )) {
                        is ApkValidationResult.Valid -> target
                        is ApkValidationResult.Invalid -> {
                            ToolboxDiagnostics.event(
                                "companion_ui",
                                "apk_validate",
                                DiagnosticResult.FAILURE,
                                ApkFileNamingPolicy.formatDiagnosticDetail("companion_pick", kind, reason = validation.reasonCode)
                            )
                            throw ApkInvalidInputException(validation.reasonCode, validation.userMessage)
                        }
                    }
                }
                val totalBytes = pieces.sumOf { runCatching { it.length() }.getOrDefault(0L) }
                ToolboxDiagnostics.event(
                    "companion_ui",
                    "apk_validate",
                    DiagnosticResult.SUCCESS,
                    ApkFileNamingPolicy.formatDiagnosticDetail("companion_pick", "batch_${pieces.size}", sizeBytes = totalBytes)
                )
                installPieces(pieces, pickedFiles = true)
            }
        }
    }

    fun installExternalApkFile(file: File, displayName: String) {
        val started = runAction(CompanionAction.INSTALL, "正在将外部安装包安装到车机…", "车机安装完成") {
            try {
                when (val validation = ApkFileNamingPolicy.validateApkFile(file)) {
                    is ApkValidationResult.Valid -> installPieces(listOf(file), pickedFiles = true)
                    is ApkValidationResult.Invalid -> {
                        ToolboxDiagnostics.event(
                            "companion_ui",
                            "apk_validate",
                            DiagnosticResult.FAILURE,
                            ApkFileNamingPolicy.formatDiagnosticDetail("external_car", "apk", reason = validation.reasonCode)
                        )
                        throw ApkInvalidInputException(validation.reasonCode, validation.userMessage)
                    }
                }
            } finally {
                deleteIfExternalCache(file)
            }
        }
        if (!started) {
            deleteIfExternalCache(file)
        }
    }

    fun stagePendingExternalApk(file: File, displayName: String, sizeBytes: Long) {
        val previous = mutableState.value.pendingExternalApk
        if (previous != null && previous.file.absolutePath != file.absolutePath) {
            deleteIfExternalCache(previous.file)
        }
        mutableState.update { it.copy(pendingExternalApk = PendingExternalApk(file, displayName, sizeBytes)) }
    }

    fun installPendingExternalApk() {
        var taken: PendingExternalApk? = null
        mutableState.update { current ->
            taken = current.pendingExternalApk
            if (taken == null) current else current.copy(pendingExternalApk = null)
        }
        taken?.let { pending ->
            installExternalApkFile(pending.file, pending.displayName)
        }
    }

    fun clearPendingExternalApk() {
        var taken: PendingExternalApk? = null
        mutableState.update { current ->
            taken = current.pendingExternalApk
            if (taken == null) current else current.copy(pendingExternalApk = null)
        }
        taken?.let { deleteIfExternalCache(it.file) }
    }

    private fun deleteIfExternalCache(file: File) {
        val externalRoot = File(app.cacheDir, "installer/external")
        val matches = runCatching { file.canonicalFile.parentFile == externalRoot.canonicalFile }.getOrDefault(false)
        if (matches) runCatching { file.delete() }
    }

    private suspend fun CompanionOperations.Operation.installPieces(
        pieces: List<File>,
        packageName: String = "",
        pickedFiles: Boolean = false
    ) {
        // 先取得实际 shell 授权；底层仅在真实密码提示后自动认证，不在认证前上传 APK。
        check(session.executeShell("true").exitCode == 0)
        currentCoroutineContext().ensureActive()
        val totalBytes = pieces.sumOf { runCatching { it.length() }.getOrDefault(0L) }
        ToolboxDiagnostics.event(
            "companion_ui",
            "install_target",
            DiagnosticResult.SUCCESS,
            CompanionDiagnostics.formatInstallTarget(packageName, pickedFiles, pieces.size, totalBytes)
        )
        if (pieces.size == 1) {
            session.install(pieces.single()) { _, percent -> updateProgress(percent) }
        } else {
            val job = currentCoroutineContext()[Job]!!
            session.installSplitApks(pieces, { _, _, _, percent -> updateProgress(percent) }, { !job.isActive })
        }
        publish { record(CompanionAction.INSTALL, DiagnosticResult.SUCCESS, pieces.size) }
    }

    fun pushDocument(uri: Uri) = runAction(CompanionAction.PUSH_FILE, "正在传送文件…", "文件已保存到车机的 Download 文件夹，同名文件已保留") {
        withTemporaryDirectory { directory ->
            val name = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }.orEmpty().substringAfterLast('/').substringAfterLast('\\')
                .filter { !it.isISOControl() }.take(120).takeUnless { it.isBlank() || it == "." || it == ".." } ?: "传送文件"
            val file = copyDocument(uri, File(directory, name))
            val job = currentCoroutineContext()[Job]!!
            capabilities.pushFile(file, conflict = FileConflictAction.KEEP_BOTH,
                progress = { sent, total -> updateProgress(CompanionUiPolicy.progress(sent, total)) }, isCancelled = { !job.isActive })
        }
    }

    fun screenshot() = runAction(CompanionAction.SCREENSHOT, "正在截取车机屏幕…", "车机截屏已就绪，可保存到手机") {
        val job = currentCoroutineContext()[Job]!!
        val file = capabilities.screenshot({ sent, total -> updateProgress(CompanionUiPolicy.progress(sent, total)) }, { !job.isActive })
        // 文件返回时可能已断开或销毁；未被当前代次接收的截图必须自行回收。
        if (!publish {
            val previous = mutableState.value.screenshot
            mutableState.update { it.copy(screenshot = file) }
            previous?.delete()
        }) file.delete()
    }

    fun saveScreenshot(destination: Uri) = runAction(CompanionAction.SAVE_SCREENSHOT, "正在保存截屏…", "截屏已保存到手机") {
        val file = checkNotNull(mutableState.value.screenshot)
        check(capabilities.saveScreenshotToDocument(file, destination))
        publish { file.delete(); mutableState.update { it.copy(screenshot = null) } }
    }

    fun loadCarApps() = runAction(CompanionAction.CAR_APPS, "正在读取车机应用…", "车机应用已刷新") {
        val apps = capabilities.listApps()
        publish {
            mutableState.update { it.copy(carApps = apps, carAppsLoaded = true) }
            record(CompanionAction.CAR_APPS, DiagnosticResult.SUCCESS, apps.size)
        }
    }

    fun openApp(app: CarInstalledApp) = runAction(CompanionAction.OPEN_APP, "正在启动车机应用…", "已发送车机应用启动指令") {
        check(mutableState.value.session.connected) { "车机未连接，请先连接车机。" }
        check(capabilities.openApp(app.packageName))
    }

    fun forceStop(app: CarInstalledApp) = runAction(CompanionAction.FORCE_STOP, "正在停止车机应用…", "车机应用已停止") {
        check(mutableState.value.session.connected) { "车机未连接，请先连接车机。" }
        check(capabilities.forceStop(app.packageName))
    }

    fun uninstall(app: CarInstalledApp) = runAction(CompanionAction.UNINSTALL, "正在卸载车机应用…", "车机应用已卸载") {
        check(mutableState.value.session.connected) { "车机未连接，请先连接车机。" }
        check(capabilities.uninstall(app.packageName))
        val apps = capabilities.listApps()
        publish { mutableState.update { it.copy(carApps = apps, carAppsLoaded = true) } }
    }

    fun activateShizuku() = runAction(CompanionAction.SHIZUKU, "正在激活车机 Shizuku…", "车机 Shizuku 已激活") {
        check(capabilities.activateShizuku())
    }

    fun pickerUnavailable() {
        mutableState.update { it.copy(message = "无法打开系统文件选择器，请启用手机的文件管理应用后重试。") }
        record(CompanionAction.TRANSPORT, DiagnosticResult.FAILURE)
    }

    fun startQuickCarInstall() {
        val current = mutableState.value
        if (!CompanionUiPolicy.canStartQuickInstall(current)) {
            recordQuick("start", DiagnosticResult.FAILURE)
            return
        }
        val snapshot = current.session
        val reuse = CompanionUiPolicy.shouldReuseConnectedSessionForQuickInstall(snapshot)
        val runToken = ++quickRunGeneration
        mutableState.update {
            it.copy(quickInstall = CompanionQuickInstallState(
                visible = true,
                stage = QuickCarInstallStage.CheckingPrerequisites,
                reusedConnection = reuse
            ))
        }
        val prevPair: Pair<QuickCarInstallCoordinator?, AdbInstaller?>
        val prevDeferred: CompletableDeferred<CharArray>?
        val prevHolder: AtomicReference<CharArray?>?
        val prevJob: Job?
        synchronized(quickSessionMonitor) {
            prevPair = quickCoordinator to quickInstaller
            quickCoordinator = null
            quickInstaller = null
            prevDeferred = reusedPasswordDeferred
            reusedPasswordDeferred = null
            prevHolder = reusedPasswordHolder
            reusedPasswordHolder = null
            prevJob = reusedQuickJob
            reusedQuickJob = null
        }
        prevHolder?.getAndSet(null)?.fill('\u0000')
        prevDeferred?.cancel()
        prevJob?.cancel()

        if (reuse) {
            val endpoint = checkNotNull(snapshot.endpoint)
            val mode = snapshot.mode ?: AdbMode.L06_COMPATIBLE
            val relaunch = "${app.packageName}/dev.deepal.toolbox.MainActivity"
            val job = viewModelScope.launch(Dispatchers.IO) {
                val started = System.nanoTime()
                var currentVerification: CharArray? = null
                try {
                    releaseQuickResources(prevPair.first, prevPair.second)
                    recordQuick("start", DiagnosticResult.START, detail = "reused_session")
                    val apk = SelfApkLocator.resolve(app).getOrThrow()
                    SelfApkPolicy.validate(apk.file.path, apk.file.isFile && apk.file.canRead(), apk.file.length(), null).getOrThrow()
                    currentCoroutineContext().ensureActive()
                    val installJob = currentCoroutineContext()[Job]!!
                    if (mode == AdbMode.L06_COMPATIBLE) {
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            recordQuick("install", DiagnosticResult.START, detail = "reused_session")
                            val manual = currentVerification?.isNotEmpty() == true
                            try {
                                session.install(
                                    apk = apk.file,
                                    verification = currentVerification,
                                    autoSubmitDefaultOnPrompt = true,
                                    relaunchComponent = relaunch
                                ) { msg, pct ->
                                    if (installJob.isActive) {
                                        updateQuickStage(runToken, QuickCarInstallStage.UploadingAndInstalling(endpoint, msg, pct.coerceIn(0, 100)))
                                    }
                                }
                                currentCoroutineContext().ensureActive()
                                recordQuick("install", DiagnosticResult.SUCCESS, detail = "reused_session", elapsedMs = quickElapsedMs(started))
                                break
                            } catch (error: AdbVerificationRequiredException) {
                                currentVerification?.fill('\u0000')
                                currentVerification = awaitReusedPassword(runToken, endpoint, rejectedManual = false)
                            } catch (error: AdbVerificationRejectedException) {
                                currentVerification?.fill('\u0000')
                                currentVerification = awaitReusedPassword(runToken, endpoint, rejectedManual = manual)
                            }
                        }
                    } else {
                        currentCoroutineContext().ensureActive()
                        recordQuick("install", DiagnosticResult.START, detail = "reused_session")
                        session.install(
                            apk = apk.file,
                            verification = null,
                            autoSubmitDefaultOnPrompt = false,
                            relaunchComponent = null
                        ) { msg, pct ->
                            if (installJob.isActive) {
                                updateQuickStage(runToken, QuickCarInstallStage.UploadingAndInstalling(endpoint, msg, pct.coerceIn(0, 100)))
                            }
                        }
                        currentCoroutineContext().ensureActive()
                        recordQuick("install", DiagnosticResult.SUCCESS, detail = "standard_relaunch", elapsedMs = quickElapsedMs(started))
                        runCatching { capabilities.openApp(app.packageName) }
                    }
                    recordQuick("success", DiagnosticResult.SUCCESS, detail = "complete", elapsedMs = quickElapsedMs(started))
                    updateQuickStage(runToken, QuickCarInstallStage.Succeeded(endpoint, relaunch))
                } catch (cancelled: CancellationException) {
                    recordQuick("cancel", DiagnosticResult.SUCCESS, elapsedMs = quickElapsedMs(started))
                    throw cancelled
                } catch (error: Throwable) {
                    val errorType = safeQuickErrorType(error)
                    val failureCode = quickFailureCode(error)
                    recordQuick("failure", DiagnosticResult.FAILURE, elapsedMs = quickElapsedMs(started),
                        errorType = errorType, failureCode = failureCode)
                    updateQuickStage(runToken, QuickCarInstallStage.Failed("", errorType, failureCode))
                } finally {
                    currentVerification?.fill('\u0000')
                }
            }
            synchronized(quickSessionMonitor) {
                if (runToken == quickRunGeneration) reusedQuickJob = job else job.cancel()
            }
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                releaseQuickResources(prevPair.first, prevPair.second)
                if (runToken != quickRunGeneration) return@launch
                val qInstaller = AdbInstaller(app, initialMode = AdbMode.L06_COMPATIBLE, diagnostic = record)
                val coordinator = QuickCarInstallCoordinator(
                    context = app,
                    source = QuickInstallSource.COMPANION_INSTALL,
                    installer = qInstaller
                ) { stage ->
                    if (stage is QuickCarInstallStage.Succeeded) {
                        runCatching {
                            recentDevices.record(RecentAdbDevice(
                                stage.endpoint.host,
                                stage.endpoint.port,
                                AdbMode.L06_COMPATIBLE,
                                stage.endpoint.name.take(80),
                                System.currentTimeMillis()
                            ))
                            refreshRecent()
                        }
                    }
                    updateQuickStage(runToken, stage)
                }
                val startedOk = synchronized(quickSessionMonitor) {
                    if (runToken != quickRunGeneration) false
                    else {
                        quickInstaller = qInstaller
                        quickCoordinator = coordinator
                        true
                    }
                }
                if (!startedOk) {
                    releaseQuickResources(coordinator, qInstaller)
                    return@launch
                }
                coordinator.start()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                val errorType = safeQuickErrorType(error)
                val failureCode = quickFailureCode(error)
                recordQuick("failure", DiagnosticResult.FAILURE, errorType = errorType, failureCode = failureCode)
                updateQuickStage(runToken, QuickCarInstallStage.Failed("", errorType, failureCode))
            }
        }
    }

    fun selectQuickInstallTarget(endpoint: AdbEndpoint) {
        val currentQuick = mutableState.value.quickInstall
        if (!currentQuick.visible || currentQuick.cancelling || currentQuick.stage !is QuickCarInstallStage.MultipleCandidates) return
        val runToken = quickRunGeneration
        val coordinator = synchronized(quickSessionMonitor) { quickCoordinator } ?: return
        mutableState.update { it.copy(quickInstall = it.quickInstall.copy(commandPending = true)) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                coordinator.continueWithSelectedEndpoint(endpoint)
            } catch (error: Throwable) {
                val errorType = safeQuickErrorType(error)
                val failureCode = quickFailureCode(error)
                recordQuick("failure", DiagnosticResult.FAILURE, errorType = errorType, failureCode = failureCode)
                updateQuickStage(runToken, QuickCarInstallStage.Failed("", errorType, failureCode))
            }
        }
    }

    fun submitQuickInstallPassword(password: CharArray) {
        val copy = password.copyOf()
        password.fill('\u0000')
        val currentQuick = mutableState.value.quickInstall
        if (!currentQuick.visible || currentQuick.cancelling || currentQuick.stage !is QuickCarInstallStage.PasswordRequired) {
            copy.fill('\u0000')
            return
        }
        val runToken = quickRunGeneration
        mutableState.update { it.copy(quickInstall = it.quickInstall.copy(commandPending = true)) }
        if (currentQuick.reusedConnection) {
            val (deferred, holder) = synchronized(quickSessionMonitor) {
                val d = reusedPasswordDeferred
                val h = reusedPasswordHolder
                reusedPasswordDeferred = null
                reusedPasswordHolder = null
                d to h
            }
            if (deferred == null) {
                holder?.getAndSet(null)?.fill('\u0000')
                copy.fill('\u0000')
                return
            }
            holder?.set(copy)
            if (!deferred.complete(copy)) {
                holder?.compareAndSet(copy, null)
                copy.fill('\u0000')
            }
            return
        }
        val coordinator = synchronized(quickSessionMonitor) { quickCoordinator }
        if (coordinator == null) {
            copy.fill('\u0000')
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                coordinator.retryWithPassword(copy)
            } catch (error: Throwable) {
                val errorType = safeQuickErrorType(error)
                val failureCode = quickFailureCode(error)
                recordQuick("failure", DiagnosticResult.FAILURE, errorType = errorType, failureCode = failureCode)
                updateQuickStage(runToken, QuickCarInstallStage.Failed("", errorType, failureCode))
            } finally {
                copy.fill('\u0000')
            }
        }
    }

    fun cancelQuickCarInstall() {
        val currentQuick = mutableState.value.quickInstall
        if (!currentQuick.visible || currentQuick.cancelling) return
        val wasReused = currentQuick.reusedConnection
        val wasPasswordPrompt = currentQuick.stage is QuickCarInstallStage.PasswordRequired
        val cancelToken = ++quickRunGeneration
        mutableState.update {
            it.copy(quickInstall = it.quickInstall.copy(cancelling = true, commandPending = false))
        }
        val deferredToCancel: CompletableDeferred<CharArray>?
        val holderToClear: AtomicReference<CharArray?>?
        val jobToCancel: Job?
        val coordToCancel: QuickCarInstallCoordinator?
        val instToCancel: AdbInstaller?
        synchronized(quickSessionMonitor) {
            deferredToCancel = reusedPasswordDeferred
            reusedPasswordDeferred = null
            holderToClear = reusedPasswordHolder
            reusedPasswordHolder = null
            jobToCancel = reusedQuickJob
            reusedQuickJob = null
            coordToCancel = quickCoordinator
            quickCoordinator = null
            instToCancel = quickInstaller
            quickInstaller = null
        }
        holderToClear?.getAndSet(null)?.fill('\u0000')
        deferredToCancel?.cancel(CancellationException("用户取消输入密码"))
        if (wasReused) {
            jobToCancel?.cancel(CancellationException("用户取消一键安装"))
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    if (!wasPasswordPrompt && mutableState.value.session.operationBusy) {
                        runCatching { session.disconnect() }
                    }
                    runCatching { jobToCancel?.join() }
                } finally {
                    mutableState.update { state ->
                        if (cancelToken != quickRunGeneration) state
                        else state.copy(quickInstall = state.quickInstall.copy(
                            cancelling = false,
                            commandPending = false,
                            stage = QuickCarInstallStage.Cancelled("")
                        ))
                    }
                }
            }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                releaseQuickResources(coordToCancel, instToCancel)
            } finally {
                mutableState.update { state ->
                    if (cancelToken != quickRunGeneration) state
                    else state.copy(quickInstall = state.quickInstall.copy(
                        cancelling = false,
                        commandPending = false,
                        stage = QuickCarInstallStage.Cancelled("")
                    ))
                }
            }
        }
    }

    fun dismissQuickCarInstall() {
        val currentQuick = mutableState.value.quickInstall
        if (!currentQuick.visible || !CompanionUiPolicy.canDismissQuickInstallSheet(currentQuick)) return
        val coordToRelease: QuickCarInstallCoordinator?
        val instToRelease: AdbInstaller?
        synchronized(quickSessionMonitor) {
            coordToRelease = quickCoordinator
            quickCoordinator = null
            instToRelease = quickInstaller
            quickInstaller = null
            if (reusedQuickJob?.isCompleted == true) reusedQuickJob = null
        }
        mutableState.update { it.copy(quickInstall = CompanionQuickInstallState()) }
        if (coordToRelease != null || instToRelease != null) {
            viewModelScope.launch(Dispatchers.IO) { releaseQuickResources(coordToRelease, instToRelease) }
        }
    }

    private suspend fun awaitReusedPassword(runToken: Long, endpoint: AdbEndpoint, rejectedManual: Boolean): CharArray {
        val deferred = CompletableDeferred<CharArray>()
        val holder = AtomicReference<CharArray?>(null)
        synchronized(quickSessionMonitor) {
            check(runToken == quickRunGeneration) { "安装任务已取消。" }
            reusedPasswordDeferred = deferred
            reusedPasswordHolder = holder
        }
        recordQuick("password_prompt", DiagnosticResult.START, detail = if (rejectedManual) "manual_rejected" else "manual_required")
        updateQuickStage(runToken, QuickCarInstallStage.PasswordRequired(endpoint, rejectedManual))
        return try {
            val pwd = deferred.await()
            holder.compareAndSet(pwd, null)
            pwd
        } catch (error: Throwable) {
            holder.getAndSet(null)?.fill('\u0000')
            throw error
        } finally {
            holder.getAndSet(null)?.fill('\u0000')
            synchronized(quickSessionMonitor) {
                if (reusedPasswordDeferred === deferred) reusedPasswordDeferred = null
                if (reusedPasswordHolder === holder) reusedPasswordHolder = null
            }
        }
    }

    private fun updateQuickStage(runToken: Long, stage: QuickCarInstallStage) {
        mutableState.update { current ->
            if (runToken != quickRunGeneration || current.quickInstall.cancelling) current
            else current.copy(quickInstall = current.quickInstall.copy(stage = stage, commandPending = false))
        }
    }

    private fun releaseQuickResources(coordinator: QuickCarInstallCoordinator?, installer: AdbInstaller?) {
        runCatching { coordinator?.cancel() }.onFailure { recordQuick("failure", DiagnosticResult.FAILURE, errorType = safeQuickErrorType(it)) }
        runCatching { installer?.cancelOperationAndAwait() }.onFailure { recordQuick("failure", DiagnosticResult.FAILURE, errorType = safeQuickErrorType(it)) }
        runCatching { installer?.close() }.onFailure { recordQuick("failure", DiagnosticResult.FAILURE, errorType = safeQuickErrorType(it)) }
    }

    private fun quickElapsedMs(startedNano: Long): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNano)

    private fun safeQuickErrorType(error: Throwable): String =
        QuickCarInstallDiagnostics.formatDetail("failure", errorType = error.javaClass.simpleName)
            .substringAfter("error_type=", "Other")

    private fun quickFailureCode(error: Throwable): String = (error as? LocalAdbPackageRejectedException)
        ?.failureCode?.let(LocalAdbPolicy::formatPackageFailureToken).orEmpty()

    private fun recordQuick(stage: String, result: DiagnosticResult, detail: String = "", elapsedMs: Long? = null,
        errorType: String = "", failureCode: String = "") {
        runCatching {
            ToolboxDiagnostics.event(
                "quick_car_install",
                stage,
                result,
                QuickCarInstallDiagnostics.formatDetail(
                    stage = stage,
                    source = QuickInstallSource.COMPANION_INSTALL,
                    detailCode = detail,
                    elapsedMs = elapsedMs,
                    errorType = errorType,
                    failureCode = failureCode
                )
            )
        }
    }

    private fun runAction(action: CompanionAction, pending: String, success: String, force: Boolean = false,
        block: suspend CompanionOperations.Operation.(Job?) -> Unit): Boolean {
        if (!force && (mutableState.value.session.operationBusy || mutableState.value.quickInstall.busy)) return false
        return operations.launch(replace = force, prepare = {
            mutableState.update { it.begin(action, pending) }
            record(action, DiagnosticResult.START)
        }) { previous ->
            try {
                currentCoroutineContext().ensureActive()
                block(previous)
                publish {
                    mutableState.update { it.copy(message = if (it.message == pending) success else it.message) }
                    record.success(action, mutableState.value)
                }
            } catch (cancelled: CancellationException) {
                record(action, DiagnosticResult.FAILURE, error = cancelled)
                throw cancelled
            } catch (error: Exception) {
                val connectionFailure = record(action, DiagnosticResult.FAILURE, error = error)
                val hint = when (action) {
                    CompanionAction.CONNECT -> if (connectionFailure == CompanionUiPolicy.ConnectionFailure.INVALID_PORT) ""
                        else "$CONNECTION_HELP 若车机弹出调试授权，请点允许。"
                    CompanionAction.SCAN -> SCAN_HELP
                    else -> ""
                }
                val message = connectionFailure?.message
                    ?: (error as? ApkInvalidInputException)?.message
                    ?: (if (action == CompanionAction.INSTALL) CompanionUiPolicy.installFailureMessage(error) else null)
                    ?: failureMessage(action)
                publish { mutableState.update { it.copy(message = message, connectionHint = hint) } }
            } finally {
                publish { mutableState.update { it.copy(action = null, progress = null) } }
            }
        }
    }

    private fun CompanionOperations.Operation.updateProgress(percent: Int?) {
        publish { mutableState.update { it.copy(progress = percent?.coerceIn(0, 100)) } }
    }

    private suspend fun copyDocument(uri: Uri, output: File): File {
        requireNotNull(app.contentResolver.openInputStream(uri)).use { input ->
            output.outputStream().use { target ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    target.write(buffer, 0, count)
                }
            }
        }
        require(output.length() > 0)
        return output
    }

    private suspend fun <T> withTemporaryDirectory(block: suspend (File) -> T): T {
        val directory = File(app.cacheDir, "companion-${UUID.randomUUID()}").apply { check(mkdirs()) }
        return try { block(directory) } finally { directory.deleteRecursively() }
    }

    private fun failureMessage(action: CompanionAction): String = when (action) {
        CompanionAction.CONNECT -> "连接失败，请核对车机 IP 和连接端口。"
        CompanionAction.INSTALL -> "安装失败，请确认车机已授权、空间足够，并选择完整且签名兼容的 APK（含全部分片）。"
        CompanionAction.SHIZUKU -> "激活失败，请先在车机安装 Shizuku，并确认调试授权。"
        CompanionAction.SCAN -> "搜索失败，请检查手机网络后重试。"
        CompanionAction.UNINSTALL -> "卸载失败，请确认应用可卸载、车机已授权后刷新列表。"
        CompanionAction.OPEN_APP -> "启动失败，请确认该应用有启动入口、车机连接正常且已授权。"
        CompanionAction.FORCE_STOP -> "停止失败，请检查车机连接和调试授权后重试。"
        else -> "操作失败，请检查车机连接、调试授权和存储空间后重试。"
    }

    override fun onCleared() {
        quickRunGeneration++
        val deferredToCancel: CompletableDeferred<CharArray>?
        val holderToClear: AtomicReference<CharArray?>?
        val jobToCancel: Job?
        val coordToCancel: QuickCarInstallCoordinator?
        val instToCancel: AdbInstaller?
        synchronized(quickSessionMonitor) {
            deferredToCancel = reusedPasswordDeferred
            reusedPasswordDeferred = null
            holderToClear = reusedPasswordHolder
            reusedPasswordHolder = null
            jobToCancel = reusedQuickJob
            reusedQuickJob = null
            coordToCancel = quickCoordinator
            quickCoordinator = null
            instToCancel = quickInstaller
            quickInstaller = null
        }
        holderToClear?.getAndSet(null)?.fill('\u0000')
        deferredToCancel?.cancel()
        jobToCancel?.cancel()
        AdbUpdateCancellation.cancel(AdbUpdateCancellationPort {
            releaseQuickResources(coordToCancel, instToCancel)
        }) { }
        listener.close()
        recentOperations.close()
        localOperations.close()
        operations.close(interrupt = {
            runCatching { session.close() }.onFailure { record(CompanionAction.DISCONNECT, DiagnosticResult.FAILURE, error = it) }
        }, cleanup = {
            mutableState.value.screenshot?.delete()
            mutableState.value.pendingExternalApk?.let { deleteIfExternalCache(it.file) }
        })
        super.onCleared()
    }

    companion object {
        private const val SCAN_PROGRESS_INTERVAL_MS = 300L
        private const val SCAN_SUCCESS = "搜索完成，点击设备连接"
        private const val CONNECTION_HELP = "在车机开发者选项打开「无线调试」，确认手机与车机连同一 Wi-Fi，路由器未开启 AP 隔离（客户端隔离）。"
        private const val SCAN_HELP = "$CONNECTION_HELP 也可手动输入车机 IP 直连。"

        internal fun completeScan(state: CompanionState, devices: List<AdbEndpoint>) = state.copy(
            candidates = devices, message = if (devices.isEmpty()) "没有发现车机。" else SCAN_SUCCESS,
            connectionHint = if (devices.isEmpty()) SCAN_HELP else "")
    }
}

internal fun CompanionState.begin(action: CompanionAction, pending: String) = copy(
    action = action, message = pending, progress = null, connectionHint = "",
    candidates = if (action == CompanionAction.SCAN) emptyList() else candidates,
    session = if (action == CompanionAction.SCAN && session.phase == RemoteSessionPhase.ERROR) session.copy(message = "") else session)

internal class CompanionDiagnostics(
    private val emit: (String, String, DiagnosticResult, String, Throwable?) -> Unit = ToolboxDiagnostics::event
) : AdbDiagnosticSink {
    override fun record(record: AdbDiagnosticRecord) {
        val result = if (record.result == "success") DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE
        if (record.stage == "discovery") {
            emit("adb", record.stage, result, record.format(), null)
        } else {
            invoke(CompanionAction.TRANSPORT, result, record.count, extra = record.formatExtra())
        }
    }

    fun success(action: CompanionAction, state: CompanionState) =
        invoke(action, DiagnosticResult.SUCCESS, state.candidates.size.takeIf { action == CompanionAction.SCAN })

    operator fun invoke(action: CompanionAction, result: DiagnosticResult, count: Int? = null, error: Throwable? = null,
        extra: String = ""): CompanionUiPolicy.ConnectionFailure? {
        val failure = if (action == CompanionAction.CONNECT && error != null && error !is CancellationException)
            CompanionUiPolicy.connectionFailure(error) else null
        val suffix = failure?.let { " reason=${it.reason}" } ?: count?.let { " count=${it.coerceAtLeast(0)}" }.orEmpty()
        val tail = if (extra.isBlank()) "" else " $extra"
        val codeSuffix = (error as? LocalAdbPackageRejectedException)?.failureCode
            ?.let(LocalAdbPolicy::formatPackageFailureToken)?.takeIf { it.isNotEmpty() }
            ?.let { " failure_code=$it" }.orEmpty()
        emit("companion_ui", action.name.lowercase(), result, "action=${action.name}$suffix$tail$codeSuffix", error)
        return failure
    }

    companion object {
        /** 只记录安装对象来源、包名摘要与大小/分片数，不落盘包名、文件名或路径。 */
        fun formatInstallTarget(packageName: String, pickedFiles: Boolean, pieces: Int, totalBytes: Long): String =
            "source=${if (pickedFiles) "picked_files" else "local_app"} app=${DiagnosticRedactor.digest(packageName.trim())} " +
                "pieces=${pieces.coerceAtLeast(1)} size_bytes=${totalBytes.coerceAtLeast(0L)}"
    }
}

/** 任务持有自己的 Job 和代次；取消后直到收尾完成前，禁止接入下一任务。 */
internal class CompanionOperations(private val scope: CoroutineScope, private val io: CoroutineDispatcher = Dispatchers.IO) {
    private val lock = Any()
    private var current: Job? = null
    private val inFlight = mutableSetOf<Job>()
    private var generation = 0
    private var closed = false

    inner class Operation(private val expected: Int) {
        lateinit var job: Job
        fun publish(change: () -> Unit): Boolean = synchronized(lock) {
            if (closed || expected != generation || current !== job || !job.isActive) false
            else { change(); true }
        }
        suspend fun <T> interruptible(block: () -> T): T = runInterruptible(block = block)
    }

    fun launch(replace: Boolean = false, prepare: () -> Unit = {}, block: suspend Operation.(Job?) -> Unit): Boolean = synchronized(lock) {
        if (closed || (!replace && current?.isCompleted == false)) return false
        val previous = current
        if (replace) previous?.cancel()
        val operation = Operation(++generation)
        val next = scope.launch(io, start = CoroutineStart.LAZY) { operation.block(previous) }
        operation.job = next
        current = next
        inFlight += next
        next.invokeOnCompletion { synchronized(lock) { inFlight -= next } }
        prepare()
        next.start()
        true
    }

    fun close(interrupt: () -> Unit = {}, cleanup: () -> Unit = {}): Job {
        val pending = synchronized(lock) {
            closed = true
            generation++
            inFlight.toList().also { jobs -> jobs.forEach { it.cancel() } }
        }
        return CoroutineScope(io).launch {
            try { interrupt() } finally {
                pending.joinAll()
                cleanup()
            }
        }
    }
}
