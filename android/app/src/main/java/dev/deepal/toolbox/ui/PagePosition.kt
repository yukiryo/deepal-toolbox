package dev.deepal.toolbox.ui

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import androidx.core.view.doOnLayout

/** 文件选择器返回时，目标界面可能因旋转暂时离开。先取走回调再执行，防止重入。 */
internal class PendingUiResult {
    private var pending: (() -> Unit)? = null
    val waiting get() = pending != null

    fun receive(mounted: Boolean, callback: () -> Unit) {
        pending = callback
        if (mounted) deliver()
    }

    fun deliver() {
        val callback = pending ?: return
        pending = null
        callback()
    }
}

/** 仅记录滚动距离和光标位置，不读取输入内容，不写入 Bundle。 */
internal class PagePosition {
    private var offsets = emptyList<Float>()
    private var selection: Triple<Int, Int, Int>? = null

    private fun View.nodes(): Sequence<View> = sequence {
        yield(this@nodes)
        if (this@nodes is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).nodes())
    }

    fun remember(root: View) {
        if (!root.isLaidOut || !root.isAttachedToWindow) return
        val scrolls = root.nodes().filterIsInstance<ScrollView>().toList()
        offsets = scrolls.map { it.scrollY / it.resources.displayMetrics.density } + offsets.drop(scrolls.size)
        val focused = root.findFocus() as? EditText
        selection = focused?.let {
            Triple(root.nodes().filterIsInstance<EditText>().indexOf(it), it.selectionStart, it.selectionEnd)
        }
    }

    fun restore(root: View) {
        val saved = offsets
        val cursor = selection
        root.doOnLayout {
            cursor?.let { (index, start, end) ->
                val field = root.nodes().filterIsInstance<EditText>().elementAtOrNull(index)
                if (field != null && field.isShown && field.isEnabled && start >= 0 && end >= 0) {
                    field.requestFocus()
                    field.setSelection(start.coerceAtMost(field.length()), end.coerceAtMost(field.length()))
                }
            }
            root.nodes().filterIsInstance<ScrollView>().forEachIndexed { i, scroll ->
                saved.getOrNull(i)?.let { scroll.scrollTo(0, (it * scroll.resources.displayMetrics.density).toInt()) }
            }
        }
    }
}
