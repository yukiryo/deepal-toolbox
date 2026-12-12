package dev.deepal.toolbox.ui

import android.content.pm.PackageManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics

internal object LabCoexistence {
    private var activeDialog: androidx.appcompat.app.AlertDialog? = null
    fun requiresConfirmation(currentPackage: String, releaseInstalled: Boolean): Boolean =
        currentPackage.endsWith(".lab") && releaseInstalled

    fun confirm(activity: MainActivity, proceed: () -> Unit) {
        if (activeDialog?.isShowing == true) return
        val installed = try {
            activity.packageManager.getPackageInfo("dev.deepal.toolbox", 0)
            true
        } catch (_: PackageManager.NameNotFoundException) { false }
        if (!requiresConfirmation(activity.packageName, installed)) { proceed(); return }
        ToolboxDiagnostics.event("privilege", "lab_coexistence", DiagnosticResult.START, "confirmation_required=true")
        val dialog = MaterialAlertDialogBuilder(activity.uiContext)
            .setTitle("启用实验版前先停用正式版")
            .setMessage("检测到已安装正式版深蓝L06工具箱。请先在正式版停用「应用自动缩放」和「强制锁定横屏」，避免两版同时修改窗口或系统规则。")
            .setPositiveButton("我已停用，继续启用") { _, _ ->
                ToolboxDiagnostics.event("privilege", "lab_coexistence", DiagnosticResult.SUCCESS, "user_confirmed=true")
                proceed()
            }
            .setNegativeButton("取消") { _, _ ->
                ToolboxDiagnostics.event("privilege", "lab_coexistence", DiagnosticResult.SUCCESS, "user_confirmed=false")
            }.setOnDismissListener { activeDialog = null }.create()
        activeDialog = dialog
        dialog.show()
        activity.fitDialogWindow(dialog, maxWidthDp = 560f)
    }
}
