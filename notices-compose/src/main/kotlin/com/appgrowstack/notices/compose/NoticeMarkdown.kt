package com.appgrowstack.notices.compose

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle

public object NoticeMarkdown {
    private val token = Regex("""\*\*(.+?)\*\*|\*(.+?)\*|_(.+?)_|\[([^\]]+)\]\((https://[^)\s]+)\)""")

    public fun render(body: String, linkColor: Color): AnnotatedString = buildAnnotatedString {
        val lines = body.replace("\r\n", "\n").lines()
        lines.forEachIndexed { index, raw ->
            val bullet = Regex("""^\s*[-+*]\s+(.*)$""").find(raw)
            val line = if (bullet != null) "・" + bullet.groupValues[1] else raw
            var at = 0
            for (m in token.findAll(line)) {
                append(line.substring(at, m.range.first))
                val (bold, italic, under, label, url) = m.destructured
                when {
                    bold.isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(bold) }
                    italic.isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(italic) }
                    under.isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(under) }
                    else -> withLink(LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)))) { append(label) }
                }
                at = m.range.last + 1
            }
            append(line.substring(at))
            if (index < lines.lastIndex) append('\n')
        }
    }
}
