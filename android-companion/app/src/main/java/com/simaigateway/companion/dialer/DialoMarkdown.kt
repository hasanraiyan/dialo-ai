package com.simaigateway.companion.dialer

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.text.Layout
import android.text.Spanned
import android.text.style.LeadingMarginSpan
import android.text.style.LineHeightSpan
import android.util.TypedValue
import android.widget.TextView
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.MarkwonConfiguration
import io.noties.markwon.MarkwonSpansFactory
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.ext.latex.JLatexMathPlugin
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin
import io.noties.markwon.ext.tables.TableTheme
import io.noties.markwon.inlineparser.MarkwonInlineParserPlugin
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableBody
import org.commonmark.node.Document
import org.commonmark.node.ThematicBreak

@Composable
internal fun rememberDialoMarkdown(onInternalLink: ((String) -> Boolean)? = null): Markwon {
    val context = LocalContext.current
    val colors = LocalDialerColors.current
    val density = LocalDensity.current
    val linkHandler = androidx.compose.runtime.rememberUpdatedState(onInternalLink)
    return remember(context, colors, density) {
        val fontSize = with(density) { 15.sp.toPx() }
        val padding = with(density) { 8.dp.roundToPx() }
        val dividerWidth = with(density) { 1.dp.roundToPx().coerceAtLeast(1) }
        val thematicBreakTopMargin = with(density) { 12.dp.roundToPx() }
        Markwon.builder(context)
            .usePlugin(MarkwonInlineParserPlugin.create())
            .usePlugin(JLatexMathPlugin.create(fontSize) { builder ->
                builder.inlinesEnabled(true)
                builder.theme().textColor(colors.text.toArgb())
            })
            .usePlugin(TablePlugin.create(
                TableTheme.emptyBuilder()
                    .tableCellPadding(padding)
                    .tableBorderColor(colors.divider.toArgb())
                    .tableBorderWidth(dividerWidth)
                    .tableHeaderRowBackgroundColor(colors.card.toArgb())
                    .build()
            ))
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureTheme(builder: MarkwonTheme.Builder) {
                    builder.linkColor(colors.accent.toArgb())
                        .codeBackgroundColor(colors.card.toArgb())
                        .codeTextColor(colors.text.toArgb())
                        .thematicBreakColor(colors.divider.toArgb())
                        .thematicBreakHeight(dividerWidth)
                }

                override fun configureSpansFactory(builder: MarkwonSpansFactory.Builder) {
                    builder.setFactory(ThematicBreak::class.java) { _, _ ->
                        PaddedThematicBreakSpan(
                            color = colors.divider.toArgb(),
                            thickness = dividerWidth,
                            topMargin = thematicBreakTopMargin,
                        )
                    }
                }

                override fun configureConfiguration(builder: MarkwonConfiguration.Builder) {
                    builder.linkResolver linkResolver@{ view, link ->
                        if (linkHandler.value?.invoke(link) == true) return@linkResolver
                        val uri = Uri.parse(link)
                        if (uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("http", ignoreCase = true)) {
                            try {
                                view.context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                            } catch (_: ActivityNotFoundException) {
                                // No browser is available for this link.
                            }
                        }
                    }
                }
            })
            .build()
    }
}

private data class MarkdownBlock(val content: Spanned, val columns: Int = 0)

@Composable
internal fun DialoMarkdown(
    text: String,
    markwon: Markwon,
    normalizeMath: Boolean = true,
    streaming: Boolean = false,
) {
    val markdown = remember(text, normalizeMath) { if (normalizeMath) normalizeChatMath(text) else text }
    val blocks = remember(text, markdown, markwon, streaming) {
        try {
            val root = markwon.parse(markdown)
            buildList {
                var prose = Document()
                while (root.firstChild != null) {
                    val node = checkNotNull(root.firstChild)
                    node.unlink()
                    if (node is TableBlock) {
                        if (prose.firstChild != null) {
                            add(MarkdownBlock(markwon.render(prose)))
                            prose = Document()
                        }
                        if (streaming && root.firstChild == null &&
                            !markdown.endsWith('\n') && !markdown.trimEnd().endsWith('|')
                        ) {
                            (node.lastChild as? TableBody)?.lastChild?.unlink()
                        }
                        val header = node.firstChild?.firstChild
                        val columns = generateSequence(header?.firstChild) { it.next }.count()
                        val table = Document().apply { appendChild(node) }
                        add(MarkdownBlock(markwon.render(table), columns))
                    } else {
                        prose.appendChild(node)
                    }
                }
                if (prose.firstChild != null) add(MarkdownBlock(markwon.render(prose)))
            }
        } catch (_: RuntimeException) {
            listOf(MarkdownBlock(android.text.SpannedString(text)))
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (block in blocks) {
            if (block.columns == 0) {
                MarkdownText(block.content, markwon, Modifier.fillMaxWidth())
            } else {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val tableWidth = maxOf(maxWidth, 144.dp * block.columns)
                    val scroll = rememberScrollState()
                    MarkdownText(block.content, markwon, Modifier.horizontalScroll(scroll).width(tableWidth))
                }
            }
        }
    }
}

@Composable
private fun MarkdownText(content: Spanned, markwon: Markwon, modifier: Modifier) {
    val colors = LocalDialerColors.current
    AndroidView(
        modifier = modifier,
        factory = { viewContext ->
            TextView(viewContext).apply {
                includeFontPadding = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextIsSelectable(true)
                isHorizontalScrollBarEnabled = false
            }
        },
        update = { view ->
            view.setTextColor(colors.text.toArgb())
            val rendered = markwon to content
            if (view.tag != rendered) {
                markwon.setParsedMarkdown(view, content)
                view.tag = rendered
            }
        }
    )
}

// Keep fenced and inline code intact while adapting common model math delimiters to Markwon.
private val markdownCode = Regex(
    """(?ms)^ {0,3}(\x60{3,}|~{3,})[^\r\n]*\r?\n.*?(?:^ {0,3}\1[ \t]*(?=\r?$)|\z)|(\x60+)[^\r\n]*?\2"""
)
private val mathDelimiters = Regex(
    """(?s)(?<!\\)(?:\\\[(.*?)\\\]|\\\(([^\r\n]*?)\\\)|(?<!\x24)\x24(?![\x24\s])([^\x24\r\n]+?)(?<![\s\\])\x24(?![\x24\d]))"""
)

internal fun normalizeChatMath(text: String): String {
    val math = "$$"
    fun rewrite(segment: String) = mathDelimiters.replace(segment) { match ->
        val display = match.groups[1]?.value
        if (display != null) "\n\n$math\n" + display.trim() + "\n$math\n\n"
        else math + (match.groups[2]?.value ?: match.groupValues[3]).trim() + math
    }
    return buildString {
        var previous = 0
        markdownCode.findAll(text).forEach { code ->
            append(rewrite(text.substring(previous, code.range.first)))
            append(code.value)
            previous = code.range.last + 1
        }
        append(rewrite(text.substring(previous)))
    }
}

private class PaddedThematicBreakSpan(
    private val color: Int,
    private val thickness: Int,
    private val topMargin: Int,
) : LeadingMarginSpan, LineHeightSpan {
    override fun getLeadingMargin(first: Boolean): Int = 0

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
        layout: Layout,
    ) {
        val middle = top + topMargin + (bottom - top - topMargin) / 2
        val half = thickness / 2
        val previousColor = p.color
        val previousStyle = p.style
        p.color = color
        p.style = Paint.Style.FILL
        val left = if (dir > 0) x.toFloat() else (x - layout.width).toFloat()
        val right = if (dir > 0) (x + layout.width).toFloat() else x.toFloat()
        c.drawRect(left, (middle - half).toFloat(), right, (middle - half + thickness).toFloat(), p)
        p.color = previousColor
        p.style = previousStyle
    }

    override fun chooseHeight(
        text: CharSequence,
        start: Int,
        end: Int,
        spanstartv: Int,
        v: Int,
        fm: Paint.FontMetricsInt,
    ) {
        if ((text as? Spanned)?.getSpanStart(this) == start) {
            fm.ascent -= topMargin
            fm.top -= topMargin
        }
    }
}
