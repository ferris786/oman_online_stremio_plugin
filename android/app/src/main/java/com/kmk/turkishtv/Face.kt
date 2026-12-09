package com.kmk.turkishtv

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView

/**
 * A person's round face at any size, for the shared shelf.
 *
 * It is the same disc the profile screen draws - the initial on the
 * person's colour underneath, then their picture on top - painted by
 * Avatars.paint, so all three kinds of picture work: the painted set,
 * the drawn icons, and a photo made on a phone. A phone photo is a link
 * to the server's /avatars, so it loads on every TV, not only the one
 * it was made on; if it ever fails, the initial is still there.
 */
object Face {

    fun make(ctx: Context, sizeDp: Int, ring: Boolean = false): FrameLayout {
        val px = Ui.dp(ctx, sizeDp)
        val frame = FrameLayout(ctx)
        val letter = TextView(ctx).apply {
            setBackgroundResource(R.drawable.avatar_circle)
            gravity = Gravity.CENTER
            setTextColor(0xFF1A1408.toInt())
            textSize = (sizeDp * 0.42f).coerceAtLeast(7f)
            typeface = resources.getFont(R.font.cinzel_bold)
            includeFontPadding = false
        }
        // Avatars.paint reads this width to size a drawn icon's inset
        frame.addView(letter, FrameLayout.LayoutParams(px, px))
        frame.addView(ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = android.view.View.GONE
        }, FrameLayout.LayoutParams(px, px))
        if (ring) {
            frame.foreground = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke(Ui.dp(ctx, if (sizeDp >= 24) 2 else 1), 0xFFE0B34D.toInt())
            }
        }
        frame.layoutParams = FrameLayout.LayoutParams(px, px)
        return frame
    }

    fun paint(frame: FrameLayout, p: Profiles.Profile) {
        val letter = frame.getChildAt(0) as? TextView ?: return
        val image = frame.getChildAt(1) as? ImageView
        Avatars.paint(frame.context, letter, image, p)
    }
}
