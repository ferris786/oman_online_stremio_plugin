package com.kmk.turkishtv

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

/**
 * Rating something on the shared shelf.
 *
 * This replaced a plain list in a dialog, which worked but gave the
 * verdict no weight - and the verdict is the entire reason for the shelf.
 * Here it is four big cards, each showing who already picked it, and the
 * choice is stamped onto the poster: it lands oversized, settles with a
 * bounce, and a ring pulses out from it. The stamp IS the confirmation,
 * so there is no toast to read.
 *
 * It also says which profile is rating, because two people share most of
 * these TVs and a verdict left under the wrong name is worse than none.
 */
class RateActivity : Activity() {

    companion object {
        private const val EXTRA = "item"
        /** long enough to see the stamp land before the screen closes */
        private const val LINGER_MS = 950L

        fun open(from: Activity, item: Shared.Item) {
            from.startActivity(Intent(from, RateActivity::class.java).putExtra(EXTRA, item.raw))
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var item: Shared.Item
    private lateinit var stamp: TextView
    private lateinit var ring: View
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val raw = intent.getStringExtra(EXTRA) ?: run { finish(); return }
        item = runCatching { Shared.parseItem(JSONObject(raw)) }.getOrNull() ?: run { finish(); return }
        setContentView(R.layout.activity_rate)

        Ui.loadImage(findViewById(R.id.rPoster), item.poster, 6f, R.drawable.placeholder_poster)
        item.background?.let { Ui.loadBackdrop(findViewById(R.id.rBackdrop), it) }

        val face = Face.make(this, 28, ring = true)
        findViewById<FrameLayout>(R.id.rSharerFace).addView(face)
        Face.paint(face, item.sharer)
        val ago = DateUtils.getRelativeTimeSpanString(item.at, System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS).toString()
        findViewById<TextView>(R.id.rSharer).text = "${item.by} shared this  ·  $ago"
        findViewById<TextView>(R.id.rTitle).text = item.name
        findViewById<TextView>(R.id.rNote).apply {
            if (item.note.isNotBlank()) { text = "“${item.note}”"; visibility = View.VISIBLE }
        }
        val me = Profiles.activeName(this).ifBlank { "you" }
        findViewById<TextView>(R.id.rAs).text = "What did you think?   Rating as $me"

        stamp = Stamp.make(this, big = true).apply { visibility = View.INVISIBLE }
        findViewById<FrameLayout>(R.id.rStampSlot).addView(stamp, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        ring = findViewById(R.id.rRing)

        // whatever this viewer already said sits on the poster at rest
        Shared.option(item.mine)?.let { mine ->
            Stamp.apply(stamp, Shared.Lead(mine.label.uppercase(), mine.emoji, null, mine.colour))
            stamp.visibility = View.VISIBLE
        }

        buildOptions()
        buildExtras()
    }

    private fun buildOptions() {
        val host = findViewById<LinearLayout>(R.id.rOptions)
        var focus: View? = null
        for (o in Shared.options()) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setBackgroundResource(R.drawable.rate_card)
                isFocusable = true
                isClickable = true
                val ph = Ui.dp(this@RateActivity, 8)
                setPadding(ph, Ui.dp(this@RateActivity, 14), ph, Ui.dp(this@RateActivity, 12))
            }
            card.addView(TextView(this).apply {
                text = o.emoji; textSize = 30f; gravity = Gravity.CENTER; includeFontPadding = false
            })
            card.addView(TextView(this).apply {
                text = o.label.uppercase(); textSize = 13.5f; paint.isFakeBoldText = true
                letterSpacing = 0.08f; setTextColor(o.colour); gravity = Gravity.CENTER
                setPadding(0, Ui.dp(this@RateActivity, 8), 0, 0)
            })
            card.addView(TextView(this).apply {
                text = o.hint; textSize = 10.5f; gravity = Gravity.CENTER
                setTextColor(resources.getColor(R.color.text_dim))
            })
            card.addView(whoPicked(o))
            Ui.focusLift(card, 1.05f)
            card.setOnClickListener { choose(o) }
            host.addView(card, LinearLayout.LayoutParams(Ui.dp(this, 132),
                LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = Ui.dp(this@RateActivity, 10) })
            if (o.id == item.mine || focus == null) focus = if (o.id == item.mine) card else (focus ?: card)
        }
        host.post { focus?.requestFocus() }
    }

    /** the faces of whoever already chose this, or "nobody yet" */
    private fun whoPicked(o: Shared.Option): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(this@RateActivity, 9), 0, 0)
        }
        val picked = item.verdicts.filter { it.verdict == o.id }
        if (picked.isEmpty()) {
            row.addView(TextView(this).apply {
                text = "nobody yet"; textSize = 10f
                setTextColor(resources.getColor(R.color.text_dim))
            })
            return row
        }
        for ((i, v) in picked.take(3).withIndex()) {
            val f = Face.make(this, 16)
            Face.paint(f, v.face)
            row.addView(f, LinearLayout.LayoutParams(Ui.dp(this, 16), Ui.dp(this, 16)).apply {
                if (i > 0) marginStart = -Ui.dp(this@RateActivity, 4)
            })
        }
        row.addView(TextView(this).apply {
            text = if (picked.size == 1) picked[0].by else "${picked.size}"
            textSize = 10.5f; maxLines = 1
            setTextColor(resources.getColor(R.color.text_soft))
            setPadding(Ui.dp(this@RateActivity, 5), 0, 0, 0)
        })
        return row
    }

    private fun buildExtras() {
        val host = findViewById<LinearLayout>(R.id.rExtras)
        fun extra(label: String, onPress: () -> Unit) {
            host.addView(TextView(this).apply {
                text = label
                textSize = 12f
                isFocusable = true
                isClickable = true
                setBackgroundResource(R.drawable.key_bg)
                setTextColor(resources.getColorStateList(R.color.key_text, null))
                val p = Ui.dp(this@RateActivity, 12)
                setPadding(p, p / 2, p, p / 2)
                setOnClickListener { onPress() }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = Ui.dp(this@RateActivity, 10) })
        }
        if (item.mine != null) extra("↺  Take my verdict back") { send("") }
        if (item.canRemove) extra("✕  Take it off the shelf") { confirmRemove() }
    }

    private fun choose(o: Shared.Option) {
        if (busy) return
        slam(Shared.Lead(o.label.uppercase(), o.emoji, null, o.colour))
        send(o.id)
    }

    /**
     * The stamp lands: in from twice its size, faded, then settling with
     * an overshoot so it reads as being pressed down. A ring of the same
     * ink pulses out from it a beat later.
     */
    private fun slam(lead: Shared.Lead) {
        Stamp.apply(stamp, lead)
        stamp.visibility = View.VISIBLE
        stamp.scaleX = 2.3f; stamp.scaleY = 2.3f; stamp.alpha = 0f
        stamp.animate().scaleX(1f).scaleY(1f).alpha(1f)
            .setDuration(280).setInterpolator(OvershootInterpolator(1.8f)).start()

        ring.background = GradientDrawable().apply {
            cornerRadius = Ui.dp(this@RateActivity, 16).toFloat()
            setStroke(Ui.dp(this@RateActivity, 3), lead.colour)
        }
        ring.scaleX = 0.9f; ring.scaleY = 0.9f; ring.alpha = 0f
        AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(ring, View.ALPHA, 0.75f, 0f),
                ObjectAnimator.ofFloat(ring, View.SCALE_X, 0.9f, 1.45f),
                ObjectAnimator.ofFloat(ring, View.SCALE_Y, 0.9f, 1.7f))
            startDelay = 170
            duration = 520
            interpolator = DecelerateInterpolator()
            start()
        }
    }

    private fun send(verdict: String) {
        busy = true
        val started = System.currentTimeMillis()
        Thread {
            val err = Shared.react(this, item.shareId, verdict)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (err != null) {
                    busy = false
                    Toast.makeText(this, err, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                if (verdict.isEmpty()) stamp.animate().alpha(0f).setDuration(250).start()
                // let the stamp finish landing before the screen goes
                val wait = (LINGER_MS - (System.currentTimeMillis() - started)).coerceAtLeast(150)
                handler.postDelayed({ if (!isFinishing) finish() }, wait)
            }
        }.start()
    }

    private fun confirmRemove() {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Take it off the shelf?")
            .setMessage("\"${item.name}\" and everyone's verdicts on it will be gone for everybody.")
            .setPositiveButton("Take it off") { _, _ ->
                busy = true
                Thread {
                    val err = Shared.remove(this, item.shareId)
                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        busy = false
                        if (err != null) Toast.makeText(this, err, Toast.LENGTH_LONG).show()
                        else finish()
                    }
                }.start()
            }
            .setNegativeButton("Keep it", null)
            .show()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
