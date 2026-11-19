package dev.deepal.toolbox.ui

import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.R

data class AppEntry(
    val packageName: String,
    val label: String
)

object AppPickerDialog {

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
        }

        val searchLayout = TextInputLayout(context).apply {
            hint = "搜索应用名称或包名"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            setBoxCornerRadii(
                context.dp(12f).toFloat(),
                context.dp(12f).toFloat(),
                context.dp(12f).toFloat(),
                context.dp(12f).toFloat()
            )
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

        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = filteredApps.size
            override fun getItem(position: Int): AppEntry = filteredApps[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val item = getItem(position)
                val row: LinearLayout
                val labelView: MaterialTextView
                val packageView: MaterialTextView

                if (convertView != null) {
                    row = convertView as LinearLayout
                    labelView = row.getChildAt(0) as MaterialTextView
                    packageView = row.getChildAt(1) as MaterialTextView
                } else {
                    row = LinearLayout(parent.context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(
                            context.dp(12f),
                            context.dp(10f),
                            context.dp(12f),
                            context.dp(10f)
                        )
                        val typedValue = TypedValue()
                        if (context.theme.resolveAttribute(android.R.attr.selectableItemBackground, typedValue, true)) {
                            setBackgroundResource(typedValue.resourceId)
                        }
                        isClickable = true
                        isFocusable = true
                    }
                    labelView = MaterialTextView(parent.context).apply {
                        setTextAppearance(TextStyles.TitleMedium)
                        setTextColor(ContextCompat.getColor(context, R.color.deepal_on_surface))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    packageView = MaterialTextView(parent.context).apply {
                        setTextAppearance(TextStyles.BodySmall)
                        setTextColor(ContextCompat.getColor(context, R.color.deepal_on_surface_variant))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    row.addView(labelView)
                    row.addView(packageView)
                }

                labelView.text = item.label
                packageView.text = item.packageName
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
                val query = s?.toString()?.trim().orEmpty().lowercase()
                filteredApps = if (query.isEmpty()) {
                    apps
                } else {
                    apps.filter {
                        it.label.lowercase().contains(query) || it.packageName.lowercase().contains(query)
                    }
                }
                adapter.notifyDataSetChanged()
                if (filteredApps.isEmpty()) {
                    emptyText.visibility = View.VISIBLE
                    listView.visibility = View.GONE
                    statusText.text = "未找到匹配应用"
                } else {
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
            .create()

        dialogRef = dialog
        return dialog
    }
}
