package app.jusvoq.android

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan

/** The little markdown an answer card needs: headings, lists, **bold** and `code`. Links become plain text. */
object Markdown {
    private val inline = Regex("""\*\*(.+?)\*\*|`([^`]+)`|\[([^]]*)]\([^)]*\)""")

    fun render(text: String): CharSequence {
        val out = SpannableStringBuilder()
        text.trim().lines().forEachIndexed { n, raw ->
            if (n > 0) out.append('\n')
            val start = out.length
            val heading = raw.startsWith("#")
            val line = raw.trimStart('#').trim().replace(Regex("^[-*] "), "•  ")
            var at = 0
            for (m in inline.findAll(line)) {
                out.append(line, at, m.range.first)
                val (bold, code, link) = m.destructured
                val from = out.length
                out.append(bold + code + link)
                if (bold.isNotEmpty()) out.setSpan(StyleSpan(Typeface.BOLD), from, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (code.isNotEmpty()) out.setSpan(TypefaceSpan("monospace"), from, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                at = m.range.last + 1
            }
            out.append(line, at, line.length)
            if (heading) {
                out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.setSpan(RelativeSizeSpan(1.15f), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return out
    }
}
