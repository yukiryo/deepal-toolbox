package dev.deepal.toolbox.ui

import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import androidx.appcompat.widget.PopupMenu
import androidx.annotation.DrawableRes
import androidx.annotation.StyleRes
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.radiobutton.MaterialRadioButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.R
import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import kotlin.math.roundToInt

interface ToolPage {
    val view: View
    val isBusy: Boolean
    fun refreshLayout()
    fun cancel()
    fun dispose()
}

object TextStyles {
    val HeadlineLarge = com.google.android.material.R.style.TextAppearance_Material3_HeadlineLarge
    val HeadlineMedium = com.google.android.material.R.style.TextAppearance_Material3_HeadlineMedium
    val HeadlineSmall = com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall
    val TitleLarge = com.google.android.material.R.style.TextAppearance_Material3_TitleLarge
    val TitleMedium = com.google.android.material.R.style.TextAppearance_Material3_TitleMedium
    val BodyLarge = com.google.android.material.R.style.TextAppearance_Material3_BodyLarge
    val BodyMedium = com.google.android.material.R.style.TextAppearance_Material3_BodyMedium
    val BodySmall = com.google.android.material.R.style.TextAppearance_Material3_BodySmall
    val LabelLarge = com.google.android.material.R.style.TextAppearance_Material3_LabelLarge
}

fun Context.dp(value: Float): Int = (value * resources.displayMetrics.density + 0.5f).roundToInt()

fun Context.text(value: String, @StyleRes appearance: Int): MaterialTextView =
    MaterialTextView(this).apply {
        text = value
        setTextAppearance(appearance)
    }

fun Context.column(padding: Int = 24): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    val space = dp(padding.toFloat())
    setPadding(space, space, space, space)
}

fun Context.addSpace(column: LinearLayout, height: Int) {
    column.addView(View(this), LinearLayout.LayoutParams(1, dp(height.toFloat())))
}

fun Context.card(child: View): MaterialCardView = MaterialCardView(this).apply {
    child.layoutParams = FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.WRAP_CONTENT
    )
    addView(child)
}

fun Context.addCard(column: LinearLayout, child: View) {
    column.addView(
        card(child),
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    )
}

fun Context.addPanel(panels: LinearLayout, child: View, wide: Boolean, first: Boolean): MaterialCardView {
    val card = card(child)
    val params = if (wide) {
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (first) marginEnd = dp(16f)
        }
    } else {
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { if (first) bottomMargin = dp(16f) }
    }
    panels.addView(card, params)
    return card
}

fun Context.scroll(child: View): ScrollView = ScrollView(this).apply {
    isFillViewport = true
    child.layoutParams = FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.WRAP_CONTENT
    )
    addView(child)
}

fun Context.button(label: String, outlined: Boolean = false, onClick: () -> Unit): MaterialButton {
    val button = if (outlined) {
        MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
    } else {
        MaterialButton(this)
    }
    return button.apply {
        text = label
        minimumHeight = dp(56f)
        setSingleLine(false)
        maxLines = 3
        setOnClickListener { onClick() }
    }
}

fun Context.checkBox(label: String, checked: Boolean = false, onChange: (Boolean) -> Unit): MaterialCheckBox =
    MaterialCheckBox(this).apply {
        text = label
        isChecked = checked
        minimumHeight = dp(56f)
        setOnCheckedChangeListener { _, value -> onChange(value) }
    }

fun Context.materialSwitch(label: String, checked: Boolean = false, onChange: (Boolean) -> Unit): MaterialSwitch =
    MaterialSwitch(this).apply {
        text = label
        isChecked = checked
        minimumHeight = dp(56f)
        setOnCheckedChangeListener { _, value -> onChange(value) }
    }

fun Context.radioButton(label: String): MaterialRadioButton = MaterialRadioButton(this).apply {
    text = label
    id = View.generateViewId()
    minimumHeight = dp(56f)
}

fun Context.radioGroup(horizontal: Boolean): RadioGroup = RadioGroup(this).apply {
    orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
}

fun Context.spinner(): Spinner = Spinner(this).apply { minimumHeight = dp(56f) }

fun Context.expandableOptionView(
    title: String,
    items: List<String>,
    selectedIndex: Int = -1,
    onSelect: (Int) -> Unit
): ExpandableOptionView = ExpandableOptionView(this).apply {
    setHeaderText(title)
    setItems(items, selectedIndex, onSelect)
}

fun Context.progress(indeterminate: Boolean = true): LinearProgressIndicator =
    LinearProgressIndicator(this).apply {
        max = 100
        setIndeterminate(indeterminate)
        visibility = View.GONE
    }

fun Context.input(
    column: LinearLayout,
    hint: String,
    value: String,
    inputType: Int = InputType.TYPE_CLASS_TEXT,
    onChange: (String) -> Unit
): TextInputEditText {
    val box = TextInputLayout(this).apply { this.hint = hint }
    val edit = TextInputEditText(this).apply {
        this.inputType = inputType
        setText(value)
        setSingleLine()
        minimumHeight = dp(56f)
    }
    box.addView(
        edit,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    )
    column.addView(
        box,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8f) }
    )
    edit.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) =
            onChange(s?.toString().orEmpty())
        override fun afterTextChanged(s: Editable) = Unit
    })
    return edit
}

class InlineInputField(
    val layout: TextInputLayout,
    val editText: TextInputEditText
) {
    var text: String
        get() = editText.text?.toString().orEmpty()
        set(value) {
            if (text != value) {
                editText.setText(value)
                editText.setSelection(editText.text?.length ?: 0)
            }
        }

    var visibility: Int
        get() = layout.visibility
        set(value) {
            layout.visibility = value
        }

    val isFocused: Boolean
        get() = editText.isFocused

    fun requestFocusAndKeyboard() {
        layout.visibility = View.VISIBLE
        editText.requestFocus()
        val imm = editText.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        imm?.showSoftInput(editText, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
    }
}

fun Context.inlineInput(
    parent: LinearLayout,
    hint: String,
    value: String,
    maxLength: Int = 80,
    helperText: String? = null,
    onChange: (String) -> Unit
): InlineInputField {
    val box = TextInputLayout(this).apply {
        this.hint = hint
        boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        setBoxCornerRadii(dp(12f).toFloat(), dp(12f).toFloat(), dp(12f).toFloat(), dp(12f).toFloat())
        if (maxLength > 0) {
            isCounterEnabled = true
            counterMaxLength = maxLength
        }
        helperText?.let { this.helperText = it }
    }
    val edit = TextInputEditText(box.context).apply {
        inputType = InputType.TYPE_CLASS_TEXT
        setText(value)
        setSingleLine(true)
        if (maxLength > 0) {
            filters = arrayOf(android.text.InputFilter.LengthFilter(maxLength))
        }
        minimumHeight = dp(52f)
    }
    box.addView(
        edit,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    )
    parent.addView(
        box,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(4f)
            bottomMargin = dp(8f)
        }
    )
    edit.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) =
            onChange(s?.toString().orEmpty())
        override fun afterTextChanged(s: Editable) = Unit
    })
    return InlineInputField(box, edit)
}

fun View.showAnchorMenu(
    items: List<String>,
    selectedIndex: Int = -1,
    onSelect: (Int) -> Unit
): PopupMenu {
    val popup = PopupMenu(context, this)
    val menu = popup.menu
    val groupId = 1
    items.forEachIndexed { index, title ->
        val item = menu.add(groupId, index, index, title)
        if (index == selectedIndex) {
            item.isChecked = true
        }
    }
    if (selectedIndex in items.indices) {
        menu.setGroupCheckable(groupId, true, true)
    }
    popup.setOnMenuItemClickListener { menuItem ->
        onSelect(menuItem.itemId)
        true
    }
    popup.show()
    return popup
}

fun Context.icon(@DrawableRes id: Int): ImageView = ImageView(this).apply {
    setImageResource(id)
    imageTintList = ContextCompat.getColorStateList(this@icon, R.color.deepal_primary)
}

fun safeError(error: Throwable): String =
    DiagnosticRedactor.redact(error.message ?: error.javaClass.simpleName)

fun logAction(
    module: String,
    stage: String,
    detail: String,
    result: DiagnosticResult = DiagnosticResult.START
) = ToolboxDiagnostics.event(module, stage, result, detail)

fun logResult(module: String, stage: String, action: String, result: Result<*>) {
    result.fold(
        onSuccess = { value ->
            ToolboxDiagnostics.event(
                module, stage, DiagnosticResult.SUCCESS,
                "$action 成功${value?.let { "：$it" }.orEmpty()}".take(512)
            )
        },
        onFailure = { error -> ToolboxDiagnostics.eventChain(module, stage, "$action 失败", error) }
    )
}

fun diagnosticMessage(result: Result<*>, successPrefix: String): String = result.fold(
    onSuccess = { value -> "$successPrefix${value?.let { "：$it" }.orEmpty()}" },
    onFailure = { error -> safeError(error) }
)
