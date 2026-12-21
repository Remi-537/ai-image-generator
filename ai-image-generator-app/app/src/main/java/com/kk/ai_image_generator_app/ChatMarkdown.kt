package com.kk.ai_image_generator_app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.webkit.WebView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

import androidx.appcompat.app.AlertDialog

import io.noties.markwon.Markwon
import io.noties.markwon.ext.latex.JLatexMathPlugin
import io.noties.markwon.ext.tables.TablePlugin
import io.noties.markwon.inlineparser.MarkwonInlineParserPlugin

import org.json.JSONObject

internal class ChatMarkdown(private val context: Context) {
    private val markwon = Markwon.builder(context)
        .usePlugin(MarkwonInlineParserPlugin.create())
        .usePlugin(TablePlugin.create(context))
        .usePlugin(JLatexMathPlugin.create(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, 16f, context.resources.displayMetrics
        )) { builder -> builder.inlinesEnabled(true) })
        .build()
    private val fences = Regex("(?m)^ {0,3}(```+|~~~+)([^\\r\\n]*)\\r?\\n([\\s\\S]*?)(?:^ {0,3}\\1[ \\t]*(?:\\r?\\n|$)|\\z)")
    private val syntax = Regex(
        """(?m)//[^\r\n]*|#[^\r\n]*|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\b(?:class|def|fn|function|let|const|var|val|new|if|else|while|for|return|import|from|public|private|select|SELECT|FROM|where|WHERE|true|false|null|None|True|False)\b|\b\d+(?:\.\d+)?\b"""
    )

    fun render(container: LinearLayout, source: String, citations: List<ChatSource> = emptyList()) {
        container.removeAllViews()
        var cursor = 0
        val text = StringBuilder(source)
        citations.withIndex().sortedByDescending { it.value.end }.forEach { (index, citation) ->
            val count = source.codePointCount(0, source.length)
            if (citation.end in 1..count && citation.url.startsWithHttp()) {
                val url = citation.url.replace("<", "%3C").replace(">", "%3E")
                text.insert(source.offsetByCodePoints(0, citation.end), " [${index + 1}](<$url>)")
            }
        }
        for (block in fences.findAll(text)) {
            paragraph(container, text.substring(cursor, block.range.first))
            code(container, block.groupValues[2].trim().substringBefore(' '), block.groupValues[3].trimEnd('\n'))
            cursor = block.range.last + 1
        }
        paragraph(container, text.substring(cursor))
    }

    private fun paragraph(container: LinearLayout, markdown: String) {
        if (markdown.isBlank()) return
        val view = text(16).apply {
            setLineSpacing(dp(5).toFloat(), 1f)
            movementMethod = LinkMovementMethod.getInstance()
            setTextIsSelectable(true)
        }
        container.addView(view)
        markwon.setMarkdown(view, markdown.trim())
    }

    private fun code(container: LinearLayout, language: String, source: String) {
        val block = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xfff7f8fa.toInt())
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), 0xffe5e5e5.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, dp(8)) }
        }
        val bar = LinearLayout(context).apply { setPadding(dp(12), dp(4), dp(8), dp(4)) }
        val label = text(13).apply {
            text = language.ifBlank { "代码" }
            typeface = Typeface.MONOSPACE
        }
        bar.addView(label, LinearLayout.LayoutParams(0, -2, 1f))
        if (language.equals("mermaid", ignoreCase = true)) {
            bar.addView(action("图表") { diagram(source) })
        }
        val copy = text(13).apply {
            text = "复制"
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        copy.setOnClickListener {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, source))
            copy.text = "已复制"
            copy.postDelayed({ copy.text = "复制" }, 1000)
        }
        bar.addView(copy)
        block.addView(bar)
        val code = text(13).apply {
            typeface = Typeface.MONOSPACE
            text = if (language.isBlank()) source else highlight(source)
            setPadding(dp(12), dp(6), dp(12), dp(12))
            setTextIsSelectable(true)
        }
        block.addView(HorizontalScrollView(context).apply { addView(code) })
        container.addView(block)
    }

    @Suppress("SetJavaScriptEnabled")
    private fun diagram(source: String) {
        val data = JSONObject.quote(source).replace("<", "\\u003c")
        val viewer = WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.blockNetworkLoads = true
            minimumHeight = dp(300)
            loadDataWithBaseURL("file:///android_asset/chat-diagrams/", """
                <!doctype html><html><head><meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'self' 'unsafe-inline' file:; style-src 'unsafe-inline'">
                <script src="mermaid.min.js"></script></head><body><div id="diagram"></div>
                <script>
                (async () => {
                  const target = document.querySelector('#diagram');
                  try {
                    mermaid.initialize({startOnLoad:false, securityLevel:'strict', theme:'neutral'});
                    target.innerHTML = (await mermaid.render('chat-diagram', $data)).svg;
                  } catch {
                    target.textContent = '图表渲染失败';
                  }
                })();
                </script></body></html>
            """.trimIndent(), "text/html", "UTF-8", null)
        }
        AlertDialog.Builder(context).setTitle("图表").setView(viewer).setPositiveButton("关闭", null)
            .create().apply {
                setOnDismissListener { viewer.destroy() }
                show()
            }
    }

    private fun highlight(source: String) = SpannableString(source).apply {
        syntax.findAll(source).forEach { token ->
            val color = when (token.value.first()) {
                '#', '/' -> 0xff61666b.toInt()
                '\'', '"' -> 0xff0a715e.toInt()
                in '0'..'9' -> 0xff7247aa.toInt()
                else -> 0xff315bb4.toInt()
            }
            setSpan(ForegroundColorSpan(color), token.range.first, token.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun text(size: Int) = TextView(context).apply {
        textSize = size.toFloat()
        setTextColor(0xff0f1115.toInt())
    }

    private fun action(title: String, click: () -> Unit) = text(13).apply {
        text = title
        setPadding(dp(10), dp(5), dp(10), dp(5))
        setOnClickListener { click() }
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density + 0.5f).toInt()
}

internal fun String.startsWithHttp() = startsWith("https://", true) || startsWith("http://", true)
