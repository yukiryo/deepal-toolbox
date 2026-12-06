package dev.deepal.toolbox.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.ReplacementSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.View
import dev.deepal.toolbox.R

sealed interface MarkdownBlock {
    data class Heading(val level: Int, val inlines: List<MarkdownInline>) : MarkdownBlock
    data class BulletItem(val indentLevel: Int, val inlines: List<MarkdownInline>) : MarkdownBlock
    data class OrderedItem(val number: String, val indentLevel: Int, val inlines: List<MarkdownInline>) : MarkdownBlock
    data class Quote(val inlines: List<MarkdownInline>) : MarkdownBlock
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock
    data object HorizontalRule : MarkdownBlock
    data class Paragraph(val inlines: List<MarkdownInline>) : MarkdownBlock
}

sealed interface MarkdownInline {
    data class Text(val value: String) : MarkdownInline
    data class Bold(val children: List<MarkdownInline>) : MarkdownInline
    data class Italic(val children: List<MarkdownInline>) : MarkdownInline
    data class Strikethrough(val children: List<MarkdownInline>) : MarkdownInline
    data class InlineCode(val code: String) : MarkdownInline
    data class Link(val label: String, val url: String) : MarkdownInline
}

object MarkdownParser {

    fun parse(markdown: String): List<MarkdownBlock> {
        val normalized = markdown.replace("\r\n", "\n").replace('\r', '\n')
        if (normalized.isBlank()) return emptyList()

        val lines = normalized.split('\n')
        val blocks = mutableListOf<MarkdownBlock>()
        var index = 0

        while (index < lines.size) {
            val line = lines[index]
            val trimmed = line.trim()

            if (trimmed.isEmpty()) {
                index++
                continue
            }

            if (trimmed.startsWith("```")) {
                val language = trimmed.removePrefix("```").trim()
                val codeLines = mutableListOf<String>()
                index++
                while (index < lines.size && !lines[index].trim().startsWith("```")) {
                    codeLines += lines[index]
                    index++
                }
                if (index < lines.size && lines[index].trim().startsWith("```")) {
                    index++
                }
                blocks += MarkdownBlock.CodeBlock(language, codeLines.joinToString("\n"))
                continue
            }

            if (isHorizontalRule(trimmed)) {
                blocks += MarkdownBlock.HorizontalRule
                index++
                continue
            }

            val heading = parseHeading(trimmed)
            if (heading != null) {
                blocks += heading
                index++
                continue
            }

            if (trimmed.startsWith(">")) {
                val quoteLines = mutableListOf<String>()
                while (index < lines.size) {
                    val qTrimmed = lines[index].trim()
                    if (!qTrimmed.startsWith(">")) break
                    quoteLines += qTrimmed.removePrefix(">").trimStart()
                    index++
                }
                blocks += MarkdownBlock.Quote(parseInlines(quoteLines.joinToString("\n")))
                continue
            }

            val bullet = parseBulletItem(line)
            if (bullet != null) {
                blocks += bullet
                index++
                continue
            }

            val ordered = parseOrderedItem(line)
            if (ordered != null) {
                blocks += ordered
                index++
                continue
            }

            val paragraphLines = mutableListOf<String>()
            while (index < lines.size) {
                val current = lines[index]
                val currentTrimmed = current.trim()
                if (currentTrimmed.isEmpty() ||
                    currentTrimmed.startsWith("```") ||
                    isHorizontalRule(currentTrimmed) ||
                    parseHeading(currentTrimmed) != null ||
                    currentTrimmed.startsWith(">") ||
                    parseBulletItem(current) != null ||
                    parseOrderedItem(current) != null
                ) {
                    break
                }
                paragraphLines += currentTrimmed
                index++
            }
            if (paragraphLines.isNotEmpty()) {
                blocks += MarkdownBlock.Paragraph(parseInlines(paragraphLines.joinToString("\n")))
            }
        }

        return blocks
    }

    fun isSafeWebUrl(url: String): Boolean {
        val lower = url.trim().lowercase()
        return lower.startsWith("https://") || lower.startsWith("http://")
    }

    internal fun parseInlines(text: String): List<MarkdownInline> {
        if (text.isEmpty()) return emptyList()
        val result = mutableListOf<MarkdownInline>()
        val buffer = StringBuilder()
        var i = 0

        fun flushText() {
            if (buffer.isNotEmpty()) {
                result += MarkdownInline.Text(buffer.toString())
                buffer.clear()
            }
        }

        while (i < text.length) {
            val ch = text[i]

            if (ch == '\\' && i + 1 < text.length) {
                buffer.append(text[i + 1])
                i += 2
                continue
            }

            if (ch == '`') {
                val close = text.indexOf('`', i + 1)
                if (close > i + 1) {
                    flushText()
                    result += MarkdownInline.InlineCode(text.substring(i + 1, close))
                    i = close + 1
                    continue
                }
            }

            if (ch == '[') {
                val linkResult = tryParseLink(text, i)
                if (linkResult != null) {
                    flushText()
                    result += linkResult.first
                    i = linkResult.second
                    continue
                }
            }

            if (text.startsWith("~~", i)) {
                val close = findClosingDelimiter(text, "~~", i + 2)
                if (close > i + 2) {
                    flushText()
                    result += MarkdownInline.Strikethrough(parseInlines(text.substring(i + 2, close)))
                    i = close + 2
                    continue
                }
            }

            if (text.startsWith("**", i) || text.startsWith("__", i)) {
                val delimiter = text.substring(i, i + 2)
                val close = findClosingDelimiter(text, delimiter, i + 2)
                if (close > i + 2) {
                    flushText()
                    result += MarkdownInline.Bold(parseInlines(text.substring(i + 2, close)))
                    i = close + 2
                    continue
                }
            }

            if (ch == '*' || ch == '_') {
                val delimiter = ch.toString()
                val close = findSingleDelimiter(text, ch, i + 1)
                if (close > i + 1) {
                    flushText()
                    result += MarkdownInline.Italic(parseInlines(text.substring(i + 1, close)))
                    i = close + 1
                    continue
                }
            }

            buffer.append(ch)
            i++
        }

        flushText()
        return result
    }

    private fun parseHeading(trimmed: String): MarkdownBlock.Heading? {
        var hashes = 0
        while (hashes < trimmed.length && hashes < 6 && trimmed[hashes] == '#') {
            hashes++
        }
        if (hashes == 0 || hashes >= trimmed.length || trimmed[hashes] != ' ') {
            return null
        }
        val title = trimmed.substring(hashes + 1).trim()
        if (title.isEmpty()) return null
        return MarkdownBlock.Heading(hashes, parseInlines(title))
    }

    private fun isHorizontalRule(trimmed: String): Boolean {
        val compact = trimmed.replace(" ", "")
        if (compact.length < 3) return false
        val first = compact[0]
        if (first != '-' && first != '*' && first != '_') return false
        return compact.all { it == first }
    }

    private fun parseBulletItem(line: String): MarkdownBlock.BulletItem? {
        val leadingSpaces = line.indexOfFirst { it != ' ' && it != '\t' }.let { if (it < 0) return null else it }
        val trimmed = line.substring(leadingSpaces)
        if (trimmed.length < 2) return null
        val marker = trimmed[0]
        if ((marker == '-' || marker == '*' || marker == '+') && trimmed[1] == ' ') {
            val content = trimmed.substring(2).trimStart()
            val indentLevel = (leadingSpaces / 2).coerceIn(0, 3)
            return MarkdownBlock.BulletItem(indentLevel, parseInlines(content))
        }
        return null
    }

    private fun parseOrderedItem(line: String): MarkdownBlock.OrderedItem? {
        val leadingSpaces = line.indexOfFirst { it != ' ' && it != '\t' }.let { if (it < 0) return null else it }
        val trimmed = line.substring(leadingSpaces)
        var digitsEnd = 0
        while (digitsEnd < trimmed.length && trimmed[digitsEnd].isDigit()) {
            digitsEnd++
        }
        if (digitsEnd == 0 || digitsEnd + 1 >= trimmed.length) return null
        if ((trimmed[digitsEnd] == '.' || trimmed[digitsEnd] == ')') && trimmed[digitsEnd + 1] == ' ') {
            val number = trimmed.substring(0, digitsEnd)
            val content = trimmed.substring(digitsEnd + 2).trimStart()
            val indentLevel = (leadingSpaces / 2).coerceIn(0, 3)
            return MarkdownBlock.OrderedItem(number, indentLevel, parseInlines(content))
        }
        return null
    }

    private fun tryParseLink(text: String, startIndex: Int): Pair<MarkdownInline.Link, Int>? {
        val closeBracket = text.indexOf(']', startIndex + 1)
        if (closeBracket <= startIndex + 1) return null
        if (closeBracket + 1 >= text.length || text[closeBracket + 1] != '(') return null
        val closeParen = text.indexOf(')', closeBracket + 2)
        if (closeParen <= closeBracket + 2) return null

        val label = text.substring(startIndex + 1, closeBracket)
        val rawUrl = text.substring(closeBracket + 2, closeParen).trim()
        if (label.contains('\n') || rawUrl.contains('\n') || rawUrl.contains(' ')) return null
        return MarkdownInline.Link(label, rawUrl) to (closeParen + 1)
    }

    private fun findClosingDelimiter(text: String, delimiter: String, fromIndex: Int): Int {
        var idx = fromIndex
        while (idx <= text.length - delimiter.length) {
            if (text[idx] == '\\') {
                idx += 2
                continue
            }
            if (text.startsWith(delimiter, idx)) {
                return idx
            }
            idx++
        }
        return -1
    }

    private fun findSingleDelimiter(text: String, delimiter: Char, fromIndex: Int): Int {
        var idx = fromIndex
        while (idx < text.length) {
            if (text[idx] == '\\') {
                idx += 2
                continue
            }
            if (text[idx] == delimiter) {
                if (idx + 1 < text.length && text[idx + 1] == delimiter) {
                    idx += 2
                    continue
                }
                return idx
            }
            idx++
        }
        return -1
    }
}

object MarkdownRenderer {

    fun render(
        context: Context,
        markdown: String,
        onLinkClick: ((String) -> Unit)? = null
    ): CharSequence {
        val blocks = MarkdownParser.parse(markdown)
        if (blocks.isEmpty()) return markdown

        val builder = SpannableStringBuilder()
        val primaryTextColor = context.colorOf(R.color.deepal_on_surface)
        val secondaryTextColor = context.colorOf(R.color.deepal_on_surface_variant)
        val linkColor = context.colorOf(R.color.deepal_primary)
        val codeBgColor = context.colorOf(R.color.deepal_surface_container_highest)
        val dividerColor = context.colorOf(R.color.deepal_outline_variant)
        val quoteStripeColor = context.colorOf(R.color.deepal_primary)

        val indentStepPx = context.dp(14f)
        val bulletGapPx = context.dp(12f)
        val quoteStripeWidthPx = context.dp(3f)
        val quoteGapPx = context.dp(10f)
        val ruleHeightPx = context.dp(1f).coerceAtLeast(1)
        val ruleVerticalPadPx = context.dp(6f)

        blocks.forEachIndexed { index, block ->
            if (index > 0) {
                builder.append('\n')
                val prev = blocks[index - 1]
                val needsExtraGap = when {
                    block is MarkdownBlock.Heading -> true
                    prev is MarkdownBlock.BulletItem && block is MarkdownBlock.BulletItem -> false
                    prev is MarkdownBlock.OrderedItem && block is MarkdownBlock.OrderedItem -> false
                    else -> true
                }
                if (needsExtraGap) {
                    builder.append('\n')
                }
            }

            val blockStart = builder.length
            when (block) {
                is MarkdownBlock.Heading -> {
                    appendInlines(builder, block.inlines, codeBgColor, linkColor, onLinkClick)
                    val scale = when (block.level) {
                        1 -> 1.32f
                        2 -> 1.20f
                        3 -> 1.12f
                        else -> 1.05f
                    }
                    builder.setSpan(StyleSpan(Typeface.BOLD), blockStart, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    builder.setSpan(RelativeSizeSpan(scale), blockStart, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    builder.setSpan(ForegroundColorSpan(primaryTextColor), blockStart, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }

                is MarkdownBlock.BulletItem -> {
                    val bulletChar = if (block.indentLevel == 0) "• " else "◦ "
                    builder.append(bulletChar)
                    appendInlines(builder, block.inlines, codeBgColor, linkColor, onLinkClick)
                    val firstIndent = block.indentLevel * indentStepPx
                    val restIndent = firstIndent + bulletGapPx
                    builder.setSpan(
                        LeadingMarginSpan.Standard(firstIndent, restIndent),
                        blockStart,
                        builder.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }

                is MarkdownBlock.OrderedItem -> {
                    val prefix = "${block.number}. "
                    builder.append(prefix)
                    appendInlines(builder, block.inlines, codeBgColor, linkColor, onLinkClick)
                    val firstIndent = block.indentLevel * indentStepPx
                    val restIndent = firstIndent + bulletGapPx + context.dp(6f)
                    builder.setSpan(
                        LeadingMarginSpan.Standard(firstIndent, restIndent),
                        blockStart,
                        builder.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }

                is MarkdownBlock.Quote -> {
                    appendInlines(builder, block.inlines, codeBgColor, linkColor, onLinkClick)
                    builder.setSpan(
                        QuoteLineSpan(quoteStripeColor, quoteStripeWidthPx, quoteGapPx),
                        blockStart,
                        builder.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    builder.setSpan(
                        ForegroundColorSpan(secondaryTextColor),
                        blockStart,
                        builder.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }

                is MarkdownBlock.CodeBlock -> {
                    builder.append(block.code.ifEmpty { " " })
                    builder.setSpan(TypefaceSpan("monospace"), blockStart, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    builder.setSpan(RelativeSizeSpan(0.90f), blockStart, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    builder.setSpan(BackgroundColorSpan(codeBgColor), blockStart, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    builder.setSpan(
                        LeadingMarginSpan.Standard(context.dp(8f), context.dp(8f)),
                        blockStart,
                        builder.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }

                MarkdownBlock.HorizontalRule -> {
                    builder.append(" ")
                    builder.setSpan(
                        HorizontalRuleSpan(dividerColor, ruleHeightPx, ruleVerticalPadPx),
                        blockStart,
                        builder.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }

                is MarkdownBlock.Paragraph -> {
                    appendInlines(builder, block.inlines, codeBgColor, linkColor, onLinkClick)
                }
            }
        }

        return builder
    }

    private fun appendInlines(
        builder: SpannableStringBuilder,
        inlines: List<MarkdownInline>,
        codeBgColor: Int,
        linkColor: Int,
        onLinkClick: ((String) -> Unit)?
    ) {
        inlines.forEach { inline ->
            val start = builder.length
            when (inline) {
                is MarkdownInline.Text -> builder.append(inline.value)
                is MarkdownInline.Bold -> {
                    appendInlines(builder, inline.children, codeBgColor, linkColor, onLinkClick)
                    builder.setSpan(StyleSpan(Typeface.BOLD), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MarkdownInline.Italic -> {
                    appendInlines(builder, inline.children, codeBgColor, linkColor, onLinkClick)
                    builder.setSpan(StyleSpan(Typeface.ITALIC), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MarkdownInline.Strikethrough -> {
                    appendInlines(builder, inline.children, codeBgColor, linkColor, onLinkClick)
                    builder.setSpan(StrikethroughSpan(), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MarkdownInline.InlineCode -> {
                    builder.append(' ').append(inline.code).append(' ')
                    builder.setSpan(TypefaceSpan("monospace"), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    builder.setSpan(RelativeSizeSpan(0.92f), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    builder.setSpan(BackgroundColorSpan(codeBgColor), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MarkdownInline.Link -> {
                    builder.append(inline.label)
                    val safeUrl = inline.url.takeIf { MarkdownParser.isSafeWebUrl(it) }
                    if (safeUrl != null && onLinkClick != null) {
                        builder.setSpan(
                            object : ClickableSpan() {
                                override fun onClick(widget: View) {
                                    onLinkClick(safeUrl)
                                }

                                override fun updateDrawState(ds: TextPaint) {
                                    ds.color = linkColor
                                    ds.isUnderlineText = true
                                }
                            },
                            start,
                            builder.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    } else {
                        builder.setSpan(
                            ForegroundColorSpan(linkColor),
                            start,
                            builder.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    }
                }
            }
        }
    }

    private class QuoteLineSpan(
        private val color: Int,
        private val stripeWidthPx: Int,
        private val gapWidthPx: Int
    ) : LeadingMarginSpan {
        override fun getLeadingMargin(first: Boolean): Int = stripeWidthPx + gapWidthPx

        override fun drawLeadingMargin(
            c: Canvas,
            p: Paint,
            x: Int,
            dir: Int,
            top: Int,
            baseline: Int,
            bottom: Int,
            text: CharSequence,
            start: Int,
            end: Int,
            first: Boolean,
            layout: Layout
        ) {
            val oldStyle = p.style
            val oldColor = p.color
            p.style = Paint.Style.FILL
            p.color = color
            val left = if (dir > 0) x.toFloat() else (x - stripeWidthPx).toFloat()
            val right = left + stripeWidthPx
            c.drawRect(left, top.toFloat(), right, bottom.toFloat(), p)
            p.style = oldStyle
            p.color = oldColor
        }
    }

    private class HorizontalRuleSpan(
        private val color: Int,
        private val lineHeightPx: Int,
        private val verticalPadPx: Int
    ) : ReplacementSpan() {
        private var targetWidth: Int = 200

        override fun getSize(
            paint: Paint,
            text: CharSequence,
            start: Int,
            end: Int,
            fm: Paint.FontMetricsInt?
        ): Int {
            fm?.let {
                val half = verticalPadPx + lineHeightPx / 2
                it.ascent = -half
                it.descent = half
                it.top = it.ascent
                it.bottom = it.descent
            }
            return targetWidth
        }

        override fun draw(
            canvas: Canvas,
            text: CharSequence,
            start: Int,
            end: Int,
            x: Float,
            top: Int,
            y: Int,
            bottom: Int,
            paint: Paint
        ) {
            val width = canvas.width.toFloat().coerceAtLeast(100f)
            targetWidth = width.toInt()
            val oldColor = paint.color
            val oldStyle = paint.style
            paint.color = color
            paint.style = Paint.Style.FILL
            val centerY = (top + bottom) / 2f
            val halfH = lineHeightPx / 2f
            canvas.drawRect(x, centerY - halfH, width - x, centerY + halfH, paint)
            paint.color = oldColor
            paint.style = oldStyle
        }
    }
}
