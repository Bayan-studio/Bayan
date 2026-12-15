package com.bayan.studio.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import com.bayan.studio.R
import com.bayan.studio.data.QuranFonts

private val markTypeface = SpanStyle(fontFamily = FontFamily(Font(R.font.amiri_quran)))

internal fun quranGlyphRuns(text: AnnotatedString, hafsFace: Boolean): AnnotatedString {
    if (!hafsFace || !QuranFonts.needsMarkFallback(text)) return text
    return buildAnnotatedString {
        append(text)
        var index = 0
        while (index < text.length) {
            while (index < text.length && text[index].isWhitespace()) index++
            val first = index
            while (index < text.length && !text[index].isWhitespace()) index++
            if (first < index && QuranFonts.needsMarkFallback(text.text.substring(first, index))) addStyle(markTypeface, first, index)
        }
    }
}
