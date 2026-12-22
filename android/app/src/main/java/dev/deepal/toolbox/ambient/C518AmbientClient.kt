package dev.deepal.toolbox.ambient

import android.content.Context
import android.os.Build
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Parcel
import android.provider.Settings
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * L06 (WUTONG C518) 三区 256 色氛围灯 Binder 协议客户端。
 * 沿用实车验通的精确 Parcel 编码、Binder 缓存与温和起亮/基线恢复逻辑；
 * 在模拟器或非深蓝车机上安全降级为 previewOnly=true。
 */
internal object C518AmbientClient {
    private const val MODULE = "ambient"

    private const val VIRTUAL_CAR_DESCRIPTOR = "com.openos.virtualcar.IVirtualCar"
    private const val VCAR_PROP_DESCRIPTOR = "com.openos.virtualcar.IVirturalCarProperty"
    private const val ATOM_DESCRIPTOR = "com.openos.systemadapter.atom.IAtomInterface"
    private const val VCAR_PROP_SERVICE_NAME = "virtualcar_property_service"

    private const val TX_VCAR_GET_SERVICE = 2
    private const val TX_PROP_SET_VALUE = 2
    private const val TX_PROP_GET_VALUE = 3
    private const val TX_PROP_IS_CONNECTED = 7
    private const val TX_ATOM_SET_VALUE = 1

    private const val PROP_NODE_CTRL = 0x317003a5
    private const val PROP_SCENE_MODE = 0x31400374
    private const val PROP_SCENE_MODE_ACT = 0x31400375
    private const val PROP_ATMO_LIGHT_ON = 0x31400399
    private const val PROP_ATMO_LIGHT_BRIGHT_NORMAL = 0x3140039a
    private const val PROP_RHYTHM_BRIGHT = 0x314003a7
    private const val PROP_RHYTHM_COLOR = 0x314003a6
    private const val PROP_THREE_ZONE_BRIGHT = 0x314027fd
    private const val PROP_MAIN_COLOR = 0x314006f5
    private const val PROP_SUB_COLOR = 0x3140039b
    private const val PROP_AUX_COLOR = 0x314006f6
    private const val PROP_ATMO_LAMP_MODE = 0x314003c7
    private const val PROP_AL_MODE_REQ = 0x314006f7
    private const val PROP_AL_MODE_MUSIC = 0x314008f9
    private const val PROP_OFFLINE_DATA = 0x31700a03

    private val NODE_OPEN = byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
    private val NODE_CLOSE = byteArrayOf(0, 0, 0)

    data class BaselineSnapshot(
        val baseBright: Int = 100,
        val baseColor: Int = 9,
        val origSceneMode: Int = 1,
        val origAlModeReq: Int = 0,
        val origNormalBright: Int = -1,
        val carIdByte: Int = -1,
        val carModelName: String = "",
        val atomAlive: Boolean = false,
        val propAlive: Boolean = false,
        val propConnected: Boolean = false
    )

    data class FrameWriteResult(
        val previewOnly: Boolean = false,
        val atomOk: Boolean = false,
        val atomFallbackBright: Boolean = false,
        val propBrightRet: Int = Int.MIN_VALUE,
        val error: String? = null
    )

    data class ResetHoldResult(
        val atomPresent: Boolean,
        val sceneResetOk: Boolean,
        val nodeCloseOk: Boolean,
        val error: String? = null
    )

    private data class PropReadResult(
        val ok: Boolean,
        val status: Int,
        val value: Any?
    ) {
        fun asInt(fallback: Int): Int = (value as? Int) ?: fallback
    }

    @Volatile
    private var hiddenApiAttempted = false

    private val binderLock = Any()
    private var cachedAtom: IBinder? = null
    private var cachedVcar: IBinder? = null
    private var cachedProp: IBinder? = null

    private fun ensureHiddenApi() {
        if (hiddenApiAttempted) return
        hiddenApiAttempted = true
        runCatching {
            HiddenApiBypass.addHiddenApiExemptions("Landroid/os/ServiceManager;", "")
        }
    }

    fun clearBinderCache() {
        synchronized(binderLock) {
            cachedAtom = null
            cachedVcar = null
            cachedProp = null
        }
    }

    private fun getServiceBinder(serviceName: String): IBinder? {
        ensureHiddenApi()
        return runCatching {
            val sm = Class.forName("android.os.ServiceManager")
            val getService = sm.getDeclaredMethod("getService", String::class.java)
            getService.isAccessible = true
            getService.invoke(null, serviceName) as? IBinder
        }.getOrNull()
    }

    private fun getAtomBinder(forceRefresh: Boolean): IBinder? {
        synchronized(binderLock) {
            if (!forceRefresh) {
                val alive = cachedAtom
                if (alive != null && alive.isBinderAlive) return alive
            }
            cachedAtom = getServiceBinder("wt.atom")
            return cachedAtom
        }
    }

    private fun getVcarPropertyBinder(forceRefresh: Boolean): IBinder? {
        synchronized(binderLock) {
            if (!forceRefresh) {
                val aliveProp = cachedProp
                if (aliveProp != null && aliveProp.isBinderAlive) return aliveProp
            }
            if (forceRefresh || cachedVcar == null || cachedVcar?.isBinderAlive != true) {
                cachedVcar = getServiceBinder("virtualcar_service")
            }
            val vcar = cachedVcar ?: run {
                cachedProp = null
                return null
            }
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(VIRTUAL_CAR_DESCRIPTOR)
                data.writeString(VCAR_PROP_SERVICE_NAME)
                val ok = vcar.transact(TX_VCAR_GET_SERVICE, data, reply, 0)
                if (!ok) {
                    cachedProp = null
                    return null
                }
                reply.readException()
                val prop = reply.readStrongBinder()
                cachedProp = prop
                prop
            } catch (_: Throwable) {
                cachedProp = null
                null
            } finally {
                reply.recycle()
                data.recycle()
            }
        }
    }

    private fun propIsConnected(prop: IBinder?): Boolean {
        if (prop == null) return false
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(VCAR_PROP_DESCRIPTOR)
            prop.transact(TX_PROP_IS_CONNECTED, data, reply, 0)
            reply.readException()
            reply.readInt() != 0
        } catch (_: Throwable) {
            false
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun atomSetValue(atom: IBinder, funcId: Int, areaId: Int, value: Any): Boolean {
        val data = Parcel.obtain()
        return try {
            data.writeInterfaceToken(ATOM_DESCRIPTOR)
            data.writeInt(1)
            data.writeInt(funcId)
            data.writeInt(areaId)
            data.writeString(value.javaClass.name)
            data.writeValue(value)
            data.writeInt(200)
            atom.transact(TX_ATOM_SET_VALUE, data, null, IBinder.FLAG_ONEWAY)
        } finally {
            data.recycle()
        }
    }

    private fun propSetValue(prop: IBinder, funcId: Int, areaId: Int, value: Any): Int {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(VCAR_PROP_DESCRIPTOR)
            data.writeInt(1)
            data.writeInt(funcId and 0x0000FF00)
            data.writeInt(funcId)
            data.writeInt(areaId)
            data.writeInt(0)
            data.writeLong(0L)
            data.writeString(value.javaClass.name)
            data.writeValue(value)
            val ok = prop.transact(TX_PROP_SET_VALUE, data, reply, 0)
            if (!ok) return -999
            reply.readException()
            reply.readInt()
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun propGetValue(prop: IBinder?, funcId: Int, areaId: Int): PropReadResult {
        if (prop == null) return PropReadResult(false, -1, null)
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(VCAR_PROP_DESCRIPTOR)
            data.writeInt(funcId)
            data.writeInt(areaId)
            val ok = prop.transact(TX_PROP_GET_VALUE, data, reply, 0)
            if (!ok) return PropReadResult(false, -2, null)
            reply.readException()
            val present = reply.readInt()
            if (present == 0) return PropReadResult(false, -3, null)
            reply.readInt()
            reply.readInt()
            reply.readInt()
            val status = reply.readInt()
            reply.readLong()
            val clsName = reply.readString()
            val classLoader = if (!clsName.isNullOrEmpty() && clsName != "null") {
                runCatching { Class.forName(clsName).classLoader }.getOrElse { Any::class.java.classLoader }
            } else {
                null
            }
            val value = reply.readValue(classLoader)
            PropReadResult(true, status, value)
        } catch (_: Throwable) {
            PropReadResult(false, -4, null)
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    fun decodeCarModelByte(idByte: Int): String = when (idByte.toByte().toInt()) {
        105 -> "C518"
        118 -> "C363"
        -84 -> "C363_1"
        124 -> "C363_G"
        125 -> "C363PHEV"
        -123 -> "C363HEV"
        -122 -> "C363HEV_G"
        -108 -> "C363E"
        120 -> "C655"
        121 -> "C655_G"
        122 -> "C655_1"
        123 -> "C655_G_1"
        -121 -> "B216"
        -120 -> "B216_G"
        119 -> "B216_C"
        111 -> "C281MCA2"
        -128 -> "C281MCA2G"
        else -> "型号(${idByte and 0xFF})"
    }

    fun readBaseline(context: Context): BaselineSnapshot {
        ensureHiddenApi()
        val atom = getAtomBinder(forceRefresh = true)
        val prop = getVcarPropertyBinder(forceRefresh = true)
        val atomAlive = runCatching { atom != null && atom.pingBinder() }.getOrDefault(false)
        val propAlive = runCatching { prop != null && prop.pingBinder() }.getOrDefault(false)
        val propConnected = propIsConnected(prop)

        if (prop == null) {
            // 兜底读系统全局条亮/色号
            val gColorRaw = runCatching {
                Settings.Global.getInt(context.contentResolver, "chinatsp.global.LIGHT_COLORBAR_CTL", 9)
            }.getOrDefault(9)
            val gColor = AmbientRhythmEngine.normalizeColor(if (gColorRaw in 1..256) gColorRaw else 9)
            val gBrightRaw = runCatching {
                Settings.Global.getInt(context.contentResolver, "chinatsp.global.LIGHT_BRIGHTNESS_CTL", -1)
            }.getOrDefault(-1)
            val gBright = AmbientRhythmPolicy.decodeThreeZoneBaseBrightness(-1, -1, -1, gBrightRaw)
            return BaselineSnapshot(
                baseBright = gBright,
                baseColor = gColor,
                carModelName = if (atomAlive) "直连(仅atom)" else "",
                atomAlive = atomAlive,
                propAlive = false,
                propConnected = false
            )
        }

        val b0 = propGetValue(prop, PROP_THREE_ZONE_BRIGHT, 0).asInt(-1)
        val b1 = propGetValue(prop, PROP_THREE_ZONE_BRIGHT, 1).asInt(-1)
        val b2 = propGetValue(prop, PROP_THREE_ZONE_BRIGHT, 2).asInt(-1)
        val gBrightRaw = runCatching {
            Settings.Global.getInt(context.contentResolver, "chinatsp.global.LIGHT_BRIGHTNESS_CTL", -1)
        }.getOrDefault(-1)
        val gColorRaw = runCatching {
            Settings.Global.getInt(context.contentResolver, "chinatsp.global.LIGHT_COLORBAR_CTL", -1)
        }.getOrDefault(-1)
        val baseBright = AmbientRhythmPolicy.decodeThreeZoneBaseBrightness(b0, b1, b2, gBrightRaw)

        val cMain = propGetValue(prop, PROP_MAIN_COLOR, 0).asInt(0)
        val cSub = propGetValue(prop, PROP_SUB_COLOR, 1).asInt(0)
        val cAux = propGetValue(prop, PROP_AUX_COLOR, 0).asInt(0)
        val baseColor = when {
            b0 >= 2 && cMain > 0 -> cMain
            b1 >= 2 && cSub > 0 -> cSub
            b2 >= 2 && cAux > 0 -> cAux
            cMain > 0 -> cMain
            gColorRaw in 1..256 -> gColorRaw
            else -> 9
        }.let { AmbientRhythmEngine.normalizeColor(it) }

        val scene = propGetValue(prop, PROP_SCENE_MODE, 0).asInt(1)
        val origSceneMode = if (scene <= 0) 1 else scene
        val origAlModeReq = propGetValue(prop, PROP_AL_MODE_REQ, 0).asInt(0)
        val origNormalBright = propGetValue(prop, PROP_ATMO_LIGHT_BRIGHT_NORMAL, 0).asInt(-1)

        var carIdByte = -1
        var carModelName = ""
        val off = propGetValue(prop, PROP_OFFLINE_DATA, 0)
        val offBytes = off.value as? ByteArray
        if (off.ok && offBytes != null && offBytes.size > 64) {
            carIdByte = offBytes[64].toInt() and 0xFF
            carModelName = decodeCarModelByte(carIdByte)
        }

        return BaselineSnapshot(
            baseBright = baseBright,
            baseColor = baseColor,
            origSceneMode = origSceneMode,
            origAlModeReq = origAlModeReq,
            origNormalBright = origNormalBright,
            carIdByte = carIdByte,
            carModelName = carModelName,
            atomAlive = atomAlive,
            propAlive = propAlive,
            propConnected = propConnected
        )
    }

    /** 返回是否接入到真实车机硬件；false 表示非车机环境，自动进入安全预览模式。 */
    fun openRhythm(initialBright: Int, initialColor: Int, snapshot: BaselineSnapshot): Boolean {
        val safeBright = initialBright.coerceIn(5, 100)
        val safeColor = AmbientRhythmEngine.normalizeColor(if (initialColor <= 0) 9 else initialColor)
        val atom = getAtomBinder(forceRefresh = false)
        val prop = getVcarPropertyBinder(forceRefresh = false)
        if (atom == null && prop == null) {
            ToolboxDiagnostics.event(
                MODULE,
                "open",
                DiagnosticResult.SUCCESS,
                "非车机环境（设备=${Build.MODEL}），进入安全预览模式"
            )
            return false
        }

        var atomNodeOk = false
        var atomColorOk = false
        var atomSceneOk = false
        var propRet = Int.MIN_VALUE
        var fallbackBrightOk = false

        runCatching {
            if (atom != null) {
                atomNodeOk = atomSetValue(atom, PROP_NODE_CTRL, 0, NODE_OPEN)
                atomColorOk = atomSetValue(atom, PROP_RHYTHM_COLOR, 1, safeColor)
                atomSceneOk = atomSetValue(atom, PROP_SCENE_MODE, 0, 2)
            }
            var needFallback = prop == null
            if (prop != null) {
                try {
                    propRet = propSetValue(prop, PROP_RHYTHM_BRIGHT, 0, safeBright)
                    if (propRet != 0) needFallback = true
                } catch (_: Throwable) {
                    needFallback = true
                }
            }
            if (needFallback && atom != null) {
                fallbackBrightOk = atomSetValue(atom, PROP_RHYTHM_BRIGHT, 0, safeBright)
            }
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain(MODULE, "open", "开启车机律动通道异常", error)
        }

        ToolboxDiagnostics.event(
            MODULE,
            "open",
            if (atomSceneOk || propRet == 0 || fallbackBrightOk) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "机型=${snapshot.carModelName.ifBlank { "未知" }}；基线(场景=${snapshot.origSceneMode},色=${snapshot.baseColor},亮=${snapshot.baseBright})；节点=$atomNodeOk 色=$atomColorOk 场景2=$atomSceneOk prop=$propRet 兜底亮=$fallbackBrightOk"
        )
        return true
    }

    fun sendRhythmFrame(bright: Int, colorOrNeg: Int, quickPushColor: Boolean = false): FrameWriteResult {
        val first = sendRhythmFrameInternal(bright, colorOrNeg, quickPushColor = quickPushColor, forceRefresh = false)
        if (first.error != null && first.error.contains("DeadObject")) {
            clearBinderCache()
            return sendRhythmFrameInternal(bright, colorOrNeg, quickPushColor = quickPushColor, forceRefresh = true)
        }
        return first
    }

    private fun sendRhythmFrameInternal(
        bright: Int,
        colorOrNeg: Int,
        quickPushColor: Boolean,
        forceRefresh: Boolean
    ): FrameWriteResult {
        val safeBright = bright.coerceIn(5, 100)
        val atom = getAtomBinder(forceRefresh)
        val prop = getVcarPropertyBinder(forceRefresh)
        if (atom == null && prop == null) {
            return FrameWriteResult(previewOnly = true)
        }
        return try {
            var okAll = atom != null
            if (atom != null) {
                if (quickPushColor && colorOrNeg > 0) {
                    // 受控快速切色：仅在切歌等大跨度色号跳变时短瞬释放并重入节点，让灯珠直接落位目标色
                    atomSetValue(atom, PROP_NODE_CTRL, 0, NODE_CLOSE)
                    try {
                        Thread.sleep(30L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                    okAll = okAll and atomSetValue(atom, PROP_NODE_CTRL, 0, NODE_OPEN)
                    okAll = okAll and atomSetValue(atom, PROP_RHYTHM_COLOR, 1, colorOrNeg)
                    okAll = okAll and atomSetValue(atom, PROP_SCENE_MODE, 0, 2)
                } else {
                    okAll = okAll and atomSetValue(atom, PROP_SCENE_MODE, 0, 2)
                    if (colorOrNeg > 0) {
                        okAll = okAll and atomSetValue(atom, PROP_NODE_CTRL, 0, NODE_OPEN)
                        okAll = okAll and atomSetValue(atom, PROP_RHYTHM_COLOR, 1, colorOrNeg)
                    }
                }
            }
            var propRet = Int.MIN_VALUE
            var fallback = false
            var needFallback = prop == null
            if (prop != null) {
                try {
                    propRet = propSetValue(prop, PROP_RHYTHM_BRIGHT, 0, safeBright)
                    if (propRet != 0) needFallback = true
                } catch (doe: DeadObjectException) {
                    throw doe
                } catch (_: Throwable) {
                    needFallback = true
                    propRet = -998
                }
            }
            if (needFallback && atom != null) {
                okAll = okAll and atomSetValue(atom, PROP_RHYTHM_BRIGHT, 0, safeBright)
                fallback = true
            }
            FrameWriteResult(
                previewOnly = false,
                atomOk = okAll,
                atomFallbackBright = fallback,
                propBrightRet = propRet
            )
        } catch (error: Throwable) {
            FrameWriteResult(
                previewOnly = false,
                error = error.javaClass.simpleName + (error.message?.let { ":$it" } ?: "")
            )
        }
    }

    /** 仅释放律动场景与节点占位，不触碰原车亮度或色号，用于重新握手前制造干净的 1→2 切换沿。 */
    fun resetRhythmHold(forceRefresh: Boolean = true): ResetHoldResult {
        val atom = getAtomBinder(forceRefresh = forceRefresh)
            ?: return ResetHoldResult(atomPresent = false, sceneResetOk = false, nodeCloseOk = false)
        var sceneOk = false
        var nodeOk = false
        val err = runCatching {
            sceneOk = atomSetValue(atom, PROP_SCENE_MODE, 0, 1)
            nodeOk = atomSetValue(atom, PROP_NODE_CTRL, 0, NODE_CLOSE)
        }.exceptionOrNull()
        return ResetHoldResult(
            atomPresent = true,
            sceneResetOk = sceneOk,
            nodeCloseOk = nodeOk,
            error = err?.javaClass?.simpleName?.take(32)
        )
    }

    fun restoreBaseline(snapshot: BaselineSnapshot?, reason: String) {
        val base = snapshot ?: BaselineSnapshot()
        val targetScene = if (base.origSceneMode <= 0) 1 else base.origSceneMode
        val atom = getAtomBinder(forceRefresh = false)
        if (atom == null) {
            ToolboxDiagnostics.event(
                MODULE,
                "restore",
                DiagnosticResult.SUCCESS,
                "恢复原车状态跳过(非车机环境)；原因=$reason"
            )
            return
        }
        var sOk = false
        var nOk = false
        var cOk = false
        var bOk = false
        val err = runCatching {
            sOk = atomSetValue(atom, PROP_SCENE_MODE, 0, targetScene)
            nOk = atomSetValue(atom, PROP_NODE_CTRL, 0, NODE_CLOSE)
            cOk = atomSetValue(atom, PROP_RHYTHM_COLOR, 1, base.baseColor)
            bOk = atomSetValue(atom, PROP_RHYTHM_BRIGHT, 0, base.baseBright)
        }.exceptionOrNull()

        ToolboxDiagnostics.event(
            MODULE,
            "restore",
            if (err == null && sOk) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "恢复原车氛围灯；原因=$reason；基线(场景=$targetScene,色=${base.baseColor},亮=${base.baseBright})；回写=场景:$sOk 关节点:$nOk 色:$cOk 亮:$bOk" +
                (err?.let { " 错误=${it.javaClass.simpleName}" } ?: "")
        )
    }

    /** 只读采集车机氛围灯当前数值状态（用于诊断原车氛围灯开关关开后律动失效），不做任何写入。 */
    fun readCarAmbientState(context: Context): AmbientRhythmPolicy.CarAmbientSnapshot {
        ensureHiddenApi()
        val atom = getAtomBinder(forceRefresh = false)
        val prop = getVcarPropertyBinder(forceRefresh = false)
        val atomAlive = runCatching { atom != null && atom.pingBinder() }.getOrDefault(false)
        val propAlive = runCatching { prop != null && prop.pingBinder() }.getOrDefault(false)
        val propConnected = if (propAlive) propIsConnected(prop) else false

        fun readInt(funcId: Int, areaId: Int = 0): Int =
            if (prop == null) -1 else propGetValue(prop, funcId, areaId).let { if (it.ok) it.asInt(-1) else -1 }

        fun global(key: String): Int = runCatching {
            Settings.Global.getInt(context.contentResolver, key, -1)
        }.getOrDefault(-1)

        return AmbientRhythmPolicy.CarAmbientSnapshot(
            sceneMode = readInt(PROP_SCENE_MODE),
            alModeReq = readInt(PROP_AL_MODE_REQ),
            normalBright = readInt(PROP_ATMO_LIGHT_BRIGHT_NORMAL),
            rhythmCtl = global("chinatsp.global.LIGHT_RHYTHM_CTL"),
            lightModeCtl = global("chinatsp.global.LIGHT_MODE_CTL"),
            colorbarCtl = global("chinatsp.global.LIGHT_COLORBAR_CTL"),
            brightnessCtl = global("chinatsp.global.LIGHT_BRIGHTNESS_CTL"),
            sceneModeAct = readInt(PROP_SCENE_MODE_ACT),
            atmoLightOn = readInt(PROP_ATMO_LIGHT_ON),
            zone0Bright = readInt(PROP_THREE_ZONE_BRIGHT, 0),
            zone1Bright = readInt(PROP_THREE_ZONE_BRIGHT, 1),
            zone2Bright = readInt(PROP_THREE_ZONE_BRIGHT, 2),
            atmoLampMode = readInt(PROP_ATMO_LAMP_MODE),
            alModeMusic = readInt(PROP_AL_MODE_MUSIC),
            rhythmMode = global("chinatsp.global.LIGHT_RHYTHM_MODE"),
            atomAlive = atomAlive,
            propAlive = propAlive,
            propConnected = propConnected
        )
    }
}
