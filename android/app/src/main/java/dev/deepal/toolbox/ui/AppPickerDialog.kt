package dev.deepal.toolbox.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

data class AppEntry(
    val packageName: String,
    val label: String
)

class AppMultiSelectionState(
    private val allApps: List<AppEntry>,
    initialSelectedPackages: Set<String> = emptySet()
) {
    private val validPackages = allApps.asSequence().map { it.packageName }.toSet()
    private val selected = LinkedHashSet<String>().apply {
        initialSelectedPackages.forEach { pkg ->
            if (pkg in validPackages) add(pkg)
        }
    }

    val selectedCount: Int
        get() = selected.size

    fun isSelected(packageName: String): Boolean = packageName in selected

    fun toggle(packageName: String): Boolean {
        if (packageName !in validPackages) return false
        return if (selected.add(packageName)) {
            true
        } else {
            selected.remove(packageName)
            false
        }
    }

    fun selectedPackages(): Set<String> = selected.toSet()

    fun selectedApps(): List<AppEntry> = allApps.filter { it.packageName in selected }
}

object AppPickerDialog {
    private class RowHolder(
        val iconView: ImageView,
        val badgeView: MaterialTextView,
        val labelView: MaterialTextView,
        val packageView: MaterialTextView,
        val checkBox: MaterialCheckBox?,
        var boundPackage: String = ""
    )

    fun filterApps(apps: List<AppEntry>, query: String): List<AppEntry> {
        val normalized = query.trim().lowercase()
        if (normalized.isEmpty()) return apps
        return apps.filter {
            it.label.lowercase().contains(normalized) || it.packageName.lowercase().contains(normalized)
        }
    }

    /** 列表行高（dp）：行内 minimumHeight = 60dp，再加上下留白 8dp。 */
    const val LIST_ROW_HEIGHT_DP = 60f

    /** 列表高度随实际行数自适应（少条目不留白），上限仍受视口高度约束。 */
    fun computeListHeightDp(windowHeightDp: Float, rowCount: Int): Float {
        val cap = (windowHeightDp - 240f).coerceIn(120f, 360f)
        val content = rowCount.coerceAtLeast(0) * LIST_ROW_HEIGHT_DP + 8f
        return minOf(cap, content)
    }

    fun formatStatusText(
        totalCount: Int,
        filteredCount: Int,
        query: String,
        selectedCount: Int,
        multiSelect: Boolean
    ): String {
        val base = when {
            filteredCount == 0 -> "未找到匹配应用"
            query.trim().isEmpty() -> "共 ${totalCount} 个应用"
            multiSelect -> "找到 ${filteredCount} 个匹配"
            else -> "找到 ${filteredCount} 个匹配应用"
        }
        return if (multiSelect) "$base · 已选 ${selectedCount} 个" else base
    }

    fun confirmButtonText(selectedCount: Int): String =
        if (selectedCount > 0) "确定（$selectedCount）" else "确定"

    fun formatPrunedAppsNotice(labels: List<String>, autoStoppedNote: String? = null): String? {
        val cleaned = labels.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
        if (cleaned.isEmpty()) return null
        val summary = when (cleaned.size) {
            1 -> cleaned[0]
            2 -> "${cleaned[0]}、${cleaned[1]}"
            else -> "${cleaned[0]}、${cleaned[1]} 等 ${cleaned.size} 个"
        }
        val note = autoStoppedNote?.trim().orEmpty()
        return if (note.isNotEmpty()) {
            "已自动移除已卸载应用：$summary（$note）"
        } else {
            "已自动移除已卸载应用：$summary"
        }
    }

    fun create(
        context: Context,
        title: String,
        apps: List<AppEntry>,
        onSelected: (AppEntry) -> Unit
    ): AlertDialog = buildDialog(
        context = context,
        title = title,
        apps = apps,
        multiState = null,
        onSingleSelected = onSelected,
        onMultiConfirmed = null
    )

    fun createMulti(
        context: Context,
        title: String,
        apps: List<AppEntry>,
        initialSelectedPackages: Set<String> = emptySet(),
        onConfirmed: (List<AppEntry>) -> Unit
    ): AlertDialog = buildDialog(
        context = context,
        title = title,
        apps = apps,
        multiState = AppMultiSelectionState(apps, initialSelectedPackages),
        onSingleSelected = null,
        onMultiConfirmed = onConfirmed
    )

    private fun buildDialog(
        context: Context,
        title: String,
        apps: List<AppEntry>,
        multiState: AppMultiSelectionState?,
        onSingleSelected: ((AppEntry) -> Unit)?,
        onMultiConfirmed: ((List<AppEntry>) -> Unit)?
    ): AlertDialog {
        var filteredApps = apps.toList()
        var currentQuery = ""
        val isMulti = multiState != null

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(20f), context.dp(12f), context.dp(20f), 0)
            markMotionRoot()
        }

        val searchLayout = TextInputLayout(context).apply {
            hint = "搜索应用名称或包名"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            val corner = context.dp(14f).toFloat()
            setBoxCornerRadii(corner, corner, corner, corner)
            setStartIconDrawable(R.drawable.ic_search)
            setStartIconTintList(ContextCompat.getColorStateList(context, R.color.deepal_on_surface_variant))
            endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
        }

        val searchEdit = TextInputEditText(searchLayout.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
        }
        searchLayout.addView(searchEdit)
        root.addView(
            searchLayout,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val statusText = MaterialTextView(context).apply {
            setTextAppearance(TextStyles.BodySmall)
            setTextColor(ContextCompat.getColor(context, R.color.deepal_on_surface_variant))
            setPadding(context.dp(4f), context.dp(8f), context.dp(4f), context.dp(6f))
        }
        root.addView(
            statusText,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val emptyText = MaterialTextView(context).apply {
            setTextAppearance(TextStyles.BodyMedium)
            setTextColor(ContextCompat.getColor(context, R.color.deepal_on_surface_variant))
            gravity = Gravity.CENTER
            setPadding(0, context.dp(32f), 0, context.dp(32f))
            text = "没有匹配的应用，请尝试其他关键词"
            visibility = View.GONE
        }
        root.addView(
            emptyText,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val listView = ListView(context).apply {
            divider = null
            dividerHeight = 0
            isVerticalScrollBarEnabled = true
        }

        val displayHeight = context.resources.displayMetrics.heightPixels
        val density = context.resources.displayMetrics.density
        val heightDp = if (density > 0f) displayHeight / density else 480f
        val listParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            context.dp(computeListHeightDp(heightDp, filteredApps.size))
        )
        root.addView(listView, listParams)

        fun applyListHeight() {
            val target = context.dp(computeListHeightDp(heightDp, filteredApps.size))
            val params = listView.layoutParams
            if (params != null && params.height != target) {
                params.height = target
                listView.layoutParams = params
            }
        }

        var dialogRef: AlertDialog? = null
        val iconScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                iconScope.cancel()
            }
        })
        val iconCache = ConcurrentHashMap<String, Drawable>()
        val missingIcons = ConcurrentHashMap.newKeySet<String>()
        val packageManager = context.applicationContext.packageManager

        fun refreshHeaderAndConfirm() {
            val selectedCount = multiState?.selectedCount ?: 0
            statusText.text = formatStatusText(
                totalCount = apps.size,
                filteredCount = filteredApps.size,
                query = currentQuery,
                selectedCount = selectedCount,
                multiSelect = isMulti
            )
            if (multiState != null) {
                dialogRef?.getButton(AlertDialog.BUTTON_POSITIVE)?.text = confirmButtonText(selectedCount)
            }
        }
        refreshHeaderAndConfirm()

        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = filteredApps.size
            override fun getItem(position: Int): AppEntry = filteredApps[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val item = getItem(position)
                val row: LinearLayout
                val holder: RowHolder

                if (convertView != null) {
                    row = convertView as LinearLayout
                    holder = row.tag as RowHolder
                } else {
                    row = LinearLayout(parent.context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = context.dp(60f)
                        setPadding(
                            context.dp(8f),
                            context.dp(10f),
                            context.dp(8f),
                            context.dp(10f)
                        )
                        background = context.roundedRipple(Color.TRANSPARENT, cornerDp = 14f)
                        isClickable = true
                        isFocusable = true
                        attachPressFeedback(0.985f)
                    }
                    val avatarSize = parent.context.dp(40f)
                    val avatarBox = FrameLayout(parent.context)
                    val badgeView = MaterialTextView(parent.context).apply {
                        setTextAppearance(TextStyles.TitleMedium)
                        typeface = Typeface.DEFAULT_BOLD
                        gravity = Gravity.CENTER
                        setTextColor(ContextCompat.getColor(context, R.color.deepal_on_primary_container))
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(ContextCompat.getColor(context, R.color.deepal_primary_container))
                        }
                    }
                    val iconView = ImageView(parent.context).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        visibility = View.GONE
                    }
                    avatarBox.addView(badgeView, FrameLayout.LayoutParams(avatarSize, avatarSize))
                    avatarBox.addView(iconView, FrameLayout.LayoutParams(avatarSize, avatarSize))
                    val textCol = LinearLayout(parent.context).apply {
                        orientation = LinearLayout.VERTICAL
                    }
                    val labelView = MaterialTextView(parent.context).apply {
                        setTextAppearance(TextStyles.TitleMedium)
                        setTextColor(ContextCompat.getColor(context, R.color.deepal_on_surface))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    val packageView = MaterialTextView(parent.context).apply {
                        setTextAppearance(TextStyles.BodySmall)
                        setTextColor(ContextCompat.getColor(context, R.color.deepal_on_surface_variant))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    textCol.addView(labelView)
                    textCol.addView(packageView)
                    row.addView(
                        avatarBox,
                        LinearLayout.LayoutParams(avatarSize, avatarSize).apply {
                            marginEnd = parent.context.dp(14f)
                        }
                    )
                    row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    val checkBox = if (isMulti) {
                        MaterialCheckBox(parent.context).apply {
                            isClickable = false
                            isFocusable = false
                        }.also { box ->
                            row.addView(
                                box,
                                LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams.WRAP_CONTENT,
                                    LinearLayout.LayoutParams.WRAP_CONTENT
                                ).apply {
                                    marginStart = parent.context.dp(8f)
                                }
                            )
                        }
                    } else {
                        null
                    }
                    holder = RowHolder(iconView, badgeView, labelView, packageView, checkBox)
                    row.tag = holder
                }

                val rebound = holder.boundPackage != item.packageName
                holder.boundPackage = item.packageName
                holder.badgeView.text = item.label.trim().firstOrNull()?.uppercase() ?: "?"
                holder.labelView.text = item.label
                holder.packageView.text = item.packageName
                holder.packageView.visibility = if (item.packageName.isBlank()) View.GONE else View.VISIBLE
                if (multiState != null && holder.checkBox != null) {
                    holder.checkBox.isChecked = multiState.isSelected(item.packageName)
                    if (rebound) {
                        holder.checkBox.jumpDrawablesToCurrentState()
                    }
                }
                holder.iconView.animate().cancel()
                holder.badgeView.animate().cancel()
                holder.iconView.alpha = 1f
                holder.iconView.scaleX = 1f
                holder.iconView.scaleY = 1f
                holder.badgeView.alpha = 1f
                val cachedIcon = iconCache[item.packageName]
                if (cachedIcon != null) {
                    holder.iconView.setImageDrawable(cachedIcon)
                    holder.iconView.visibility = View.VISIBLE
                    holder.badgeView.visibility = View.GONE
                } else {
                    holder.iconView.setImageDrawable(null)
                    holder.iconView.visibility = View.GONE
                    holder.badgeView.visibility = View.VISIBLE
                    if (!missingIcons.contains(item.packageName)) {
                        val targetPkg = item.packageName
                        iconScope.launch {
                            val loaded = withContext(Dispatchers.IO) {
                                runCatching { packageManager.getApplicationIcon(targetPkg) }.getOrNull()
                            }
                            if (loaded != null) {
                                iconCache[targetPkg] = loaded
                                if (holder.boundPackage == targetPkg) {
                                    holder.iconView.setImageDrawable(loaded)
                                    holder.iconView.crossfadeIn(MotionPolicy.DURATION_MICRO_MS, 0.88f)
                                    if (ToolboxMotion.isMotionEnabled(context)) {
                                        holder.badgeView.animate()
                                            .alpha(0f)
                                            .setDuration(120L)
                                            .setInterpolator(ToolboxMotion.EMPHASIZED_ACCELERATE)
                                            .withEndAction {
                                                if (holder.boundPackage == targetPkg) {
                                                    holder.badgeView.visibility = View.GONE
                                                    holder.badgeView.alpha = 1f
                                                }
                                            }
                                            .start()
                                    } else {
                                        holder.badgeView.visibility = View.GONE
                                    }
                                }
                            } else {
                                missingIcons.add(targetPkg)
                            }
                        }
                    }
                }
                row.setOnClickListener {
                    if (multiState != null) {
                        val checked = multiState.toggle(item.packageName)
                        holder.checkBox?.isChecked = checked
                        refreshHeaderAndConfirm()
                    } else {
                        dialogRef?.dismiss()
                        onSingleSelected?.invoke(item)
                    }
                }
                return row
            }
        }
        listView.adapter = adapter

        searchEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                currentQuery = s?.toString()?.trim().orEmpty()
                filteredApps = filterApps(apps, currentQuery)
                applyListHeight()
                adapter.notifyDataSetChanged()
                if (filteredApps.isEmpty()) {
                    if (emptyText.visibility != View.VISIBLE) {
                        root.beginSmoothLayoutChange(durationMs = 190L)
                    }
                    emptyText.visibility = View.VISIBLE
                    listView.visibility = View.GONE
                } else {
                    if (emptyText.visibility == View.VISIBLE) {
                        root.beginSmoothLayoutChange(durationMs = 190L)
                    }
                    emptyText.visibility = View.GONE
                    listView.visibility = View.VISIBLE
                }
                refreshHeaderAndConfirm()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        val builder = MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(root)
            .setNegativeButton("取消", null)
            .setOnDismissListener { iconScope.cancel() }
        if (multiState != null) {
            builder.setPositiveButton(confirmButtonText(multiState.selectedCount)) { _, _ ->
                onMultiConfirmed?.invoke(multiState.selectedApps())
            }
        }
        val dialog = builder.create()
        if (multiState != null) {
            dialog.setOnShowListener { refreshHeaderAndConfirm() }
        }
        dialogRef = dialog
        return dialog
    }
}
