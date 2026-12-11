package app.frvokabeln.ui

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import androidx.core.content.ContextCompat
import app.frvokabeln.R
import app.frvokabeln.core.Dist
import app.frvokabeln.core.Note
import app.frvokabeln.core.NoteType

/** Hinweise (Rechtschreibung usw.) farbig darstellen: falsche Buchstaben rot, richtige gruen. */
object ResultRenderer {
    private fun SpannableStringBuilder.span(text: String, vararg spans: Any) {
        val s = length; append(text); val e = length
        for (sp in spans) setSpan(sp, s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    fun notes(ctx: Context, notes: List<Note>): CharSequence {
        val red = ContextCompat.getColor(ctx, R.color.bad)
        val green = ContextCompat.getColor(ctx, R.color.ok)
        val sb = SpannableStringBuilder()
        for (n in notes) {
            if (sb.isNotEmpty()) sb.append("\n")
            when (n.type) {
                NoteType.SPELLING, NoteType.UMLAUT, NoteType.CASE -> {
                    sb.span(
                        when (n.type) {
                            NoteType.UMLAUT -> ctx.getString(R.string.note_umlaut)
                            NoteType.CASE -> ctx.getString(R.string.note_case)
                            else -> ctx.getString(R.string.note_spelling)
                        } + " ", StyleSpan(Typeface.BOLD)
                    )
                    val segs = n.segs.ifEmpty { Dist.align(n.user, n.ref) }
                    sb.append("„")
                    for (s in segs) when (s.op) {
                        Dist.Op.SAME -> sb.append(s.user)
                        Dist.Op.DEL -> {}
                        else -> sb.span(s.user, ForegroundColorSpan(red), StrikethroughSpan(), BackgroundColorSpan(0x22B91C1C))
                    }
                    sb.append("“ → „")
                    for (s in segs) when (s.op) {
                        Dist.Op.SAME -> sb.append(s.ref)
                        Dist.Op.INS -> {}
                        else -> sb.span(s.ref, ForegroundColorSpan(green), StyleSpan(Typeface.BOLD), BackgroundColorSpan(0x2215803D))
                    }
                    sb.append("“")
                }
                NoteType.JOIN -> {
                    sb.span(ctx.getString(R.string.note_join) + " ", StyleSpan(Typeface.BOLD))
                    sb.append("„"); sb.span(n.user, ForegroundColorSpan(red)); sb.append("“ → „")
                    sb.span(n.ref, ForegroundColorSpan(green), StyleSpan(Typeface.BOLD)); sb.append("“")
                }
                NoteType.MISSING_WORD -> {
                    sb.span(ctx.getString(R.string.note_missing) + " ", StyleSpan(Typeface.BOLD))
                    sb.append("„"); sb.span(n.ref, ForegroundColorSpan(green), StyleSpan(Typeface.BOLD)); sb.append("“")
                }
                NoteType.SYNONYM -> {
                    sb.span(ctx.getString(R.string.note_synonym) + " ", StyleSpan(Typeface.BOLD))
                    sb.append("„${n.user}“ ≈ „"); sb.span(n.ref, StyleSpan(Typeface.BOLD)); sb.append("“")
                }
            }
        }
        return sb
    }
}
