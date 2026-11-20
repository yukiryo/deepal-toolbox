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

object AppPickerDialog {
    private class RowHolder(
        val iconView: ImageView,
        val badgeView: MaterialTextView,
        val labelView: MaterialTextView,
        val packageView: MaterialTextView,
        var boundPackage: String = ""
    )

    fun filterApps(apps: List<AppEntry>, query: String): List<AppEntry> {
        val normalized = query.trim().lowercase()
        if (normalized.isEmpty()) return apps
        return apps.filter {
            it.label.lowercase().contains(normalized) || it.packageName.lowercase().contains(normalized)
        }
    }

    fun create(
        context: Context,
        title: String,
        apps: List<AppEntry>,
        onSelected: (AppEntry) -> Unit
    ): AlertDialog {
        var filteredApps = apps.toList()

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
            text = "共 ${apps.size} 个应用"
        }
        root.addView(
            statusText,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val emptyText = MaterialTextView(context).apply {
            setTextAppearance(TextStyles.BodyMedium)
            setTextColor(ContextCompat.getColor(context, R.color.deepal_on_surface_variant))
            gravity = Gravity.CENTER
            text = "未找到匹配的应用"
            visibility = View.GONE
            setPadding(0, context.dp(36f), 0, context.dp(36f))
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
        val heightDp = displayHeight / density
        val listHeightDp = if (heightDp > 600f) 360f else 260f
        root.addView(
            listView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.dp(listHeightDp))
        )

        var dialogRef: AlertDialog? = null
        val iconScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val iconCache = ConcurrentHashMap<String, Drawable>()
        val missingIcons = ConcurrentHashMap.newKeySet<String>()
        val packageManager = context.applicationContext.packageManager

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
                    holder = RowHolder(iconView, badgeView, labelView, packageView)
                    row.tag = holder
                }

                holder.boundPackage = item.packageName
                holder.badgeView.text = item.label.trim().firstOrNull()?.uppercase() ?: "?"
                holder.labelView.text = item.label
                holder.packageView.text = item.packageName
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
                    dialogRef?.dismiss()
                    onSelected(item)
                }
                return row
            }
        }
        listView.adapter = adapter

        searchEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString()?.trim().orEmpty()
                filteredApps = filterApps(apps, query)
                adapter.notifyDataSetChanged()
                if (filteredApps.isEmpty()) {
                    if (emptyText.visibility != View.VISIBLE) {
                        root.beginSmoothLayoutChange(durationMs = 190L)
                    }
                    emptyText.visibility = View.VISIBLE
                    listView.visibility = View.GONE
                    statusText.text = "未找到匹配应用"
                } else {
                    if (emptyText.visibility == View.VISIBLE) {
                        root.beginSmoothLayoutChange(durationMs = 190L)
                    }
                    emptyText.visibility = View.GONE
                    listView.visibility = View.VISIBLE
                    statusText.text = if (query.isEmpty()) "共 ${apps.size} 个应用" else "找到 ${filteredApps.size} 个匹配应用"
                }
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(root)
            .setNegativeButton("取消", null)
            .setOnDismissListener { iconScope.cancel() }
            .create()

        dialogRef = dialog
        return dialog
    }
}
