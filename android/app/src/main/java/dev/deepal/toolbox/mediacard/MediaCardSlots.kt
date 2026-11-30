package dev.deepal.toolbox.mediacard

import android.content.Context
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import org.json.JSONObject

data class MediaCardSlot(val packageName: String, val label: String) {
    val displayName: String
        get() = if (label == packageName) packageName else "$label（$packageName）"
}

/**
 * 车机主页卡片可用的来源槽位。
 *
 * 槽位清单和包名来自 L06 实车体检：这些包名在车机主页有卡片样式，桥安装到某个槽位后由车机把它当成该来源。
 * 槽位已被真实应用占用时不可用，避免把桥装到用户真正在用的应用上。
 */
object MediaCardSlots {
    const val TEMPLATE_PACKAGE = "dev.deepal.medicard.bridge.tpl"
    const val AUTHORITY = "dev.deepal.medicard.bridge"
    const val ASSET_TEMPLATE = "bridge/template.apk"
    const val ASSET_SHA256 = "bridge/template.sha256"
    const val ASSET_SLOTS = "bridge/slots.json"
    const val XIMALAYA_PRIMARY = "com.ximalaya.ting.android.car"

    val ALL: List<MediaCardSlot> = listOf(
        MediaCardSlot("com.ximalaya.ting.android.car", "喜马拉雅"),
        MediaCardSlot("com.ximalaya.ting.android.carkids", "喜马拉雅儿童"),
        MediaCardSlot("cn.kuwo.kwmusiccar", "酷我音乐"),
        MediaCardSlot("cn.kuwo.autolite", "酷我音乐极速版"),
        MediaCardSlot("cn.kuwo.tingshucar", "酷我听书"),
        MediaCardSlot("com.hiby.music", "海贝音乐"),
        MediaCardSlot("com.migu.car.music", "咪咕音乐"),
        MediaCardSlot("com.edog.car", "com.edog.car"),
        MediaCardSlot("com.lizhi.smartlife.lzbk.car", "荔枝"),
        MediaCardSlot("com.ifeng.ecarxfm", "凤凰FM"),
        MediaCardSlot("cn.cbct.seefmcar", "cn.cbct.seefmcar"),
        MediaCardSlot("com.qiwu.watch", "com.qiwu.watch"),
        MediaCardSlot("io.dushu.car", "io.dushu.car"),
        MediaCardSlot("com.sohu.newsautoplatform", "com.sohu.newsautoplatform"),
        MediaCardSlot("com.leting.car", "com.leting.car"),
        MediaCardSlot("fm.qingting.qtradio", "蜻蜓FM"),
        MediaCardSlot("com.sohu.newsclient", "com.sohu.newsclient"),
        MediaCardSlot("bubei.tingshu.hd", "bubei.tingshu.hd"),
        MediaCardSlot("com.hhdd.kadahd", "com.hhdd.kadahd"),
        MediaCardSlot("com.koudaistory.car.changan", "com.koudaistory.car.changan"),
        MediaCardSlot("com.ubestkid.beilehu.car", "贝乐虎"),
        MediaCardSlot("com.sinyee.babybus.story.car", "宝宝巴士"),
        MediaCardSlot("com.mampod.ergedd.car", "com.mampod.ergedd.car"),
        MediaCardSlot("com.qinlin.ahaschool", "com.qinlin.ahaschool"),
        MediaCardSlot("com.duoduo.child.storyhd", "com.duoduo.child.storyhd"),
        MediaCardSlot("com.qiwu.story", "com.qiwu.story")
    )

    @Volatile
    private var cached: List<MediaCardSlot>? = null

    /** 页面下拉用的槽位：优先读打进来的 slots.json，读不到时退回编译期常量。 */
    fun load(context: Context): List<MediaCardSlot> {
        cached?.let { return it }
        val parsed = runCatching {
            val raw = context.assets.open(ASSET_SLOTS).use { it.readBytes().toString(Charsets.UTF_8) }
            parse(raw)
        }.onFailure { error ->
            ToolboxDiagnostics.event(
                MODULE,
                "slots",
                DiagnosticResult.FAILURE,
                "读取卡片来源清单失败，改用内置槽位：${error.message.orEmpty().take(120)}"
            )
        }.getOrNull()
        val result = parsed?.takeIf { it.isNotEmpty() } ?: ALL
        cached = result
        return result
    }

    fun parse(raw: String): List<MediaCardSlot> {
        val json = JSONObject(raw)
        if (json.optString("templatePackage") != TEMPLATE_PACKAGE) {
            throw IllegalArgumentException("卡片模板包名不匹配")
        }
        if (json.optString("authority") != AUTHORITY) {
            throw IllegalArgumentException("卡片通道标识不匹配")
        }
        val array = json.getJSONArray("slots")
        val result = ArrayList<MediaCardSlot>(array.length())
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            val packageName = item.optString("package").trim()
            val label = item.optString("label").trim().ifEmpty { packageName }
            if (packageName.isEmpty()) throw IllegalArgumentException("卡片来源缺少包名")
            result.add(MediaCardSlot(packageName, label))
        }
        if (result.any { find(it.packageName) == null }) {
            throw IllegalArgumentException("卡片来源不在内置清单中")
        }
        if (result.map { it.packageName }.distinct().size != result.size) {
            throw IllegalArgumentException("卡片来源重复")
        }
        return result
    }

    fun find(packageName: String?): MediaCardSlot? {
        val target = packageName?.trim().orEmpty()
        if (target.isEmpty()) return null
        return ALL.firstOrNull { it.packageName == target }
    }

    fun label(packageName: String?): String {
        val target = packageName?.trim().orEmpty()
        if (target.isEmpty()) return ""
        return find(target)?.label ?: target
    }

    fun displayName(packageName: String?): String {
        val target = packageName?.trim().orEmpty()
        if (target.isEmpty()) return ""
        val slot = find(target) ?: return target
        return slot.displayName
    }

    /** 只问 PackageManager：`<queries>` 已列出全部槽位包，批量扫占用时不必逐个起 shell 进程。 */
    fun visibleInstalled(context: Context, packageName: String?): Boolean {
        val target = packageName?.trim().orEmpty()
        if (target.isEmpty()) return false
        return runCatching {
            context.packageManager.getApplicationInfo(target, 0)
            true
        }.getOrDefault(false)
    }

    /**
     * 是否已经装着这个包。PackageManager 受包可见性限制，看不见时再用 Shizuku 的 `pm path` 复核，
     * 避免把“已经装好但查不到”的槽位当成可用。
     */
    fun isInstalled(context: Context, packageName: String?): Boolean {
        val target = packageName?.trim().orEmpty()
        if (target.isEmpty()) return false
        return MediaCardInstallPolicy.isInstalled(
            packageVisible = { visibleInstalled(context, target) },
            shellInstalled = { MediaCardPackageQuery.pmPathAvailable(context, target) }
        )
    }

    private const val MODULE = "mediacard"
}
