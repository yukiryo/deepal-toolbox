package dev.deepal.toolbox.island

import android.content.Context
import android.graphics.drawable.Icon
import dev.deepal.toolbox.R

data class IslandIconSpec(
    val key: String,
    val sourcePackage: String?,
    val resId: Int,
    val isFallback: Boolean
)

/**
 * 灵动岛左侧图标解析器。
 * 严格约束：车机 SystemUI 仅安全支持资源型 Icon（跨包或本包静态资源 ID），
 * 严禁使用任何动态位图，避免触发车机系统界面异常重启。
 */
object SceneIslandIcons {
    val FALLBACK_SPEC = IslandIconSpec(
        key = "fallback",
        sourcePackage = null,
        resId = R.drawable.ic_island_generic,
        isFallback = true
    )

    fun resolveForResId(packageName: String?, appIconResId: Int): IslandIconSpec {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty() || appIconResId == 0) {
            return FALLBACK_SPEC
        }
        return IslandIconSpec(
            key = "app:$pkg:${Integer.toHexString(appIconResId)}",
            sourcePackage = pkg,
            resId = appIconResId,
            isFallback = false
        )
    }

    fun resolve(context: Context, packageName: String?): IslandIconSpec {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty()) {
            return FALLBACK_SPEC
        }
        val appIconResId = runCatching {
            context.packageManager.getApplicationInfo(pkg, 0).icon
        }.getOrDefault(0)
        return resolveForResId(pkg, appIconResId)
    }

    fun toNotificationIcon(context: Context, spec: IslandIconSpec): Icon {
        if (!spec.isFallback && !spec.sourcePackage.isNullOrBlank() && spec.resId != 0) {
            return Icon.createWithResource(spec.sourcePackage, spec.resId)
        }
        return Icon.createWithResource(context, FALLBACK_SPEC.resId)
    }
}
