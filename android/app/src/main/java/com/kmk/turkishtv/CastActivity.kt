package com.kmk.turkishtv

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import coil.Coil
import coil.request.ImageRequest
import coil.transform.CircleCropTransformation
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Who is in this.
 *
 * The app has had a cast for a long time and nobody ever saw it: Cinemeta's
 * meta carries four bare names, and they were printed as one dim,
 * single-line, ellipsized row of grey text at the bottom of the movie page.
 * No photos, nothing to press, nothing to notice.
 *
 * The pieces for the real thing were already here too - the server could
 * search people and list an actor's films, and the search screen already
 * accepts a person and shows their work - but nothing ever called any of
 * it. This screen is the missing middle: portraits from TMDB's credits,
 * and picking one hands straight over to that existing screen.
 */
class CastActivity : Activity() {

    companion object {
        private const val COLUMNS = 6

        /** @param type "movie" or "series" */
        fun open(from: Activity, imdbId: String, title: String, type: String) {
            from.startActivity(Intent(from, CastActivity::class.java)
                .putExtra("imdbId", imdbId)
                .putExtra("title", title)
                .putExtra("type", type))
        }
    }

    private lateinit var grid: RecyclerView
    private lateinit var status: TextView
    private var cast: List<Api.CastMember> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_cast)

        val imdbId = intent.getStringExtra("imdbId") ?: run { finish(); return }
        val title = intent.getStringExtra("title") ?: ""
        val type = intent.getStringExtra("type") ?: "movie"

        findViewById<TextView>(R.id.castTitle).text = if (title.isEmpty()) "Cast" else title
        status = findViewById(R.id.castStatus)
        status.text = "Loading the cast…"

        grid = findViewById(R.id.castGrid)
        grid.layoutManager = GridLayoutManager(this, COLUMNS)

        Thread {
            val list = try { Api.cast(imdbId, type) } catch (e: Exception) {
                Diag.warn("cast", "load failed", mapOf("imdb" to imdbId, "err" to e.message))
                emptyList()
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                cast = list
                if (list.isEmpty()) {
                    status.text = "No cast listed for this one"
                    return@runOnUiThread
                }
                status.text = "${list.size} in the cast   ·   pick anyone to see their films"
                grid.adapter = CastAdapter()
                grid.post { grid.getChildAt(0)?.requestFocus() }
            }
        }.start()
    }

    private inner class CastAdapter : RecyclerView.Adapter<CastAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val photo: ImageView = v.findViewById(R.id.cPhoto)
            val name: TextView = v.findViewById(R.id.cName)
            val character: TextView = v.findViewById(R.id.cChar)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_cast, parent, false))

        override fun getItemCount() = cast.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val p = cast[position]
            holder.name.text = p.name
            holder.character.text = p.character ?: ""
            holder.character.visibility =
                if (p.character.isNullOrEmpty()) View.GONE else View.VISIBLE
            // CircleCropTransformation, not a corner radius: the portraits
            // are 2:3 and a radius would round a rectangle, not cut a disc.
            // This is the same call the profile pictures already use.
            Coil.imageLoader(this@CastActivity).enqueue(
                ImageRequest.Builder(this@CastActivity)
                    .data(p.photo)
                    .transformations(CircleCropTransformation())
                    .placeholder(R.drawable.avatar_circle)
                    .error(R.drawable.avatar_circle)
                    .crossfade(180)
                    .target(holder.photo)
                    .build())
            Ui.focusLift(holder.itemView, 1.10f)
            holder.itemView.setOnClickListener {
                // the search screen already lists an actor's films
                startActivity(Intent(this@CastActivity, SearchActivity::class.java)
                    .putExtra("personId", p.personId)
                    .putExtra("personName", p.name))
            }
        }
    }
}
