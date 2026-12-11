package app.frvokabeln.ui

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import app.frvokabeln.R
import app.frvokabeln.core.KeyWords
import app.frvokabeln.core.Template

/**
 * V3: Schluesselwoerter markieren. Jede Uebersetzungszeile erscheint als Reihe antippbarer Woerter;
 * markierte Woerter allein entscheiden ueber "richtig" (gespeichert als [Wort] in der Zeile).
 */
object KeyWordDialog {
    fun show(a: AppCompatActivity, lines: List<String>, onResult: (List<String>) -> Unit) {
        val dp = a.resources.displayMetrics.density
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding((22 * dp).toInt(), (8 * dp).toInt(), (22 * dp).toInt(), 0) }
        root.addView(TextView(a).apply {
            setText(R.string.keywords_help)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        })
        val state = ArrayList<Triple<String, List<KeyWords.Word>, MutableSet<Int>>?>()
        if (lines.isEmpty()) root.addView(TextView(a).apply { setText(R.string.keywords_no_lines); setPadding(0, (12 * dp).toInt(), 0, 0) })
        lines.forEachIndexed { li, line ->
            root.addView(TextView(a).apply {
                text = if (li == 0) a.getString(R.string.best_translation) else "${li + 1}."
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelMedium)
                setTextColor(ContextCompat.getColor(a, R.color.muted))
                setPadding(0, (14 * dp).toInt(), 0, (2 * dp).toInt())
            })
            if (KeyWords.isTemplate(line)) {
                root.addView(TextView(a).apply {
                    text = Template.display(line) + "\n" + a.getString(R.string.keywords_template)
                    setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
                })
                state += null
                return@forEachIndexed
            }
            val (plain, words) = KeyWords.parse(line)
            val marked = words.indices.filter { words[it].marked }.toMutableSet()
            val group = ChipGroup(a).apply { chipSpacingVertical = (2 * dp).toInt() }
            words.forEachIndexed { wi, w ->
                if (!w.selectable) {
                    group.addView(TextView(a).apply { text = w.text; setPadding((4 * dp).toInt(), (14 * dp).toInt(), (4 * dp).toInt(), 0) })
                    return@forEachIndexed
                }
                group.addView(Chip(a).apply {
                    text = w.text
                    isCheckable = true
                    isCheckedIconVisible = true
                    chipBackgroundColor = android.content.res.ColorStateList(
                        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                        intArrayOf(ContextCompat.getColor(a, R.color.key_bg), android.graphics.Color.TRANSPARENT))
                    isChecked = wi in marked
                    setOnCheckedChangeListener { _, c -> if (c) marked += wi else marked -= wi }
                })
            }
            root.addView(group)
            state += Triple(plain, words, marked)
        }
        val sv = ScrollView(a).apply { addView(root) }
        MaterialAlertDialogBuilder(a)
            .setTitle(R.string.keywords_title)
            .setView(sv)
            .setPositiveButton(R.string.save) { _, _ ->
                val out = lines.mapIndexed { i, l ->
                    val st = state.getOrNull(i) ?: return@mapIndexed l
                    KeyWords.build(st.first, st.second, st.third)
                }
                onResult(out)
            }
            .setNeutralButton(R.string.keywords_clear) { _, _ ->
                onResult(lines.map { if (KeyWords.isTemplate(it)) it else KeyWords.strip(it) })
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Darstellung einer Zeile: Schluesselwoerter fett und unterstrichen, ohne Klammern. */
    fun styled(text: String, color: Int? = null): CharSequence {
        if (!KeyWords.has(text)) return text
        val sb = SpannableStringBuilder()
        var i = 0
        var start = -1
        while (i < text.length) {
            val c = text[i]
            when (c) {
                '[' -> start = sb.length
                ']' -> if (start >= 0) {
                    sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(UnderlineSpan(), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (color != null) sb.setSpan(ForegroundColorSpan(color), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    start = -1
                }
                else -> sb.append(c)
            }
            i++
        }
        return sb
    }

    @Suppress("unused")
    private fun View.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
