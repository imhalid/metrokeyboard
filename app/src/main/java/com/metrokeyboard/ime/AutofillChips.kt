package com.metrokeyboard.ime

import android.content.Context
import android.os.Build
import android.util.Size
import android.view.inputmethod.InlineSuggestionsRequest
import android.widget.inline.InlinePresentationSpec
import android.annotation.TargetApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.ImageViewStyle
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import com.metrokeyboard.ui.MetroTheme

/**
 * What the keyboard asks the autofill service for (Android 11+): up to [MAX] chips, as high as the
 * bar, styled like the keyboard (flat key-coloured tiles, the keyboard's text colours). The
 * service draws them in its own process; the keyboard only places them ([AutofillStrip]).
 */
@TargetApi(Build.VERSION_CODES.R)
object AutofillChips {
    const val MAX = 6
    /** a chip's height: the bar less its margins */
    const val HEIGHT_DP = 32f

    fun request(ctx: Context, t: MetroTheme): InlineSuggestionsRequest {
        val dp = ctx.resources.displayMetrics.density
        fun px(v: Float) = (v * dp).toInt()
        val tile = ViewStyle.Builder()
            .setBackgroundColor(t.letterKey)
            .setPadding(px(12f), 0, px(12f), 0)
            .build()
        val style = InlineSuggestionUi.newStyleBuilder()
            .setChipStyle(tile)
            .setSingleIconChipStyle(tile)
            .setStartIconStyle(ImageViewStyle.Builder().setLayoutMargin(0, 0, px(8f), 0).build())
            .setEndIconStyle(ImageViewStyle.Builder().setLayoutMargin(px(8f), 0, 0, 0).build())
            .setTitleStyle(
                TextViewStyle.Builder().setLayoutMargin(0, 0, px(6f), 0).setTextColor(t.text).setTextSize(16f).build(),
            )
            .setSubtitleStyle(
                TextViewStyle.Builder().setTextColor(t.subText).setTextSize(14f).build(),
            )
            .build()
        val styles = UiVersions.newStylesBuilder().addStyle(style).build()
        val h = px(HEIGHT_DP)
        val spec = InlinePresentationSpec.Builder(Size(px(48f), h), Size(ctx.resources.displayMetrics.widthPixels, h))
            .setStyle(styles)
            .build()
        return InlineSuggestionsRequest.Builder(listOf(spec)).setMaxSuggestionCount(MAX).build()
    }
}
