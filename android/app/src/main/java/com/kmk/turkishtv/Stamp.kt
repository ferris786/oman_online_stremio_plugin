package com.kmk.turkishtv

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.widget.TextView

/**
 * A verdict, stamped across a poster like a rubber stamp.
 *
 * The point is to be read from the sofa before the word itself is: the
 * icon and the ink colour carry it. Two of the verdicts begin with "KAK",
 * so the colour is not decoration - gold, green, grey and red are what
 * actually tell Kak Tops from Kak across a room.
 *
 * Drawn with ordinary views - a double rule around a dark translucent
 * fill, tilted - so it needs no artwork and takes the server's colours.
 */
object Stamp {

    /** the small stamp on a row tile, or the big one on the rating screen */
    fun make(ctx: Context, big: Boolean): TextView = TextView(ctx).apply {
        textSize = if (big) 24f else 11.5f
        paint.isFakeBoldText = true
        letterSpacing = if (big) 0.08f else 0.05f
        maxLines = 1
        gravity = Gravity.CENTER
        includeFontPadding = false
        rotation = -14f
        val h = Ui.dp(ctx, if (big) 14 else 6)
        val v = Ui.dp(ctx, if (big) 8 else 4)
        setPadding(h, v, h, v)
        setShadowLayer(6f, 0f, 1f, 0xAA000000.toInt())
        tag = big
    }

    fun apply(tv: TextView, lead: Shared.Lead) {
        val big = tv.tag == true
        tv.text = buildString {
            if (lead.leftEmoji.isNotEmpty()) append(lead.leftEmoji).append("  ")
            append(lead.text)
            lead.rightEmoji?.let { append("  ").append(it) }
        }
        tv.setTextColor(lead.colour)
        tv.background = ink(tv.context, lead.colour, big)
    }

    /** the double rule: a heavy outer line and a fine inner one */
    private fun ink(ctx: Context, colour: Int, big: Boolean): LayerDrawable {
        val r = Ui.dp(ctx, if (big) 9 else 5).toFloat()
        val outer = GradientDrawable().apply {
            cornerRadius = r
            setColor(0x8C0A0A0E.toInt())
            setStroke(Ui.dp(ctx, if (big) 4 else 2), colour)
        }
        val inner = GradientDrawable().apply {
            cornerRadius = (r - Ui.dp(ctx, 2)).coerceAtLeast(1f)
            setColor(0x00000000)
            setStroke(Ui.dp(ctx, 1), colour)
        }
        val gap = Ui.dp(ctx, if (big) 7 else 4)
        return LayerDrawable(arrayOf(outer, inner)).apply {
            setLayerInset(1, gap, gap, gap, gap)
        }
    }
}
