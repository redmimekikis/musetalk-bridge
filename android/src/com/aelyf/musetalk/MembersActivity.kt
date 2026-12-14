package com.aelyf.musetalk

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast

/** Layar Anggota — daftar anggota ruangan beserta avatar. */
class MembersActivity : BaseActivity() {

    companion object {
        const val EXTRA_ROOM = "room"
    }

    private lateinit var lvMembers: ListView
    private lateinit var progress: ProgressBar
    private val avatarCache = mutableMapOf<String, Bitmap>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Session.init(this)
        val room = intent.getStringExtra(EXTRA_ROOM) ?: "umum"
        setContentView(R.layout.activity_members)

        lvMembers = findViewById(R.id.lvMembers)
        progress = findViewById(R.id.progressMembers)
        findViewById<TextView>(R.id.tvMembersTitle).text =
            "Anggota · ${roomDisplayName(room)}"
        findViewById<Button>(R.id.btnBackMembers).setOnClickListener { finish() }

        progress.visibility = View.VISIBLE
        Thread {
            try {
                val list = Supabase.getRoomMembers(room)
                runOnUiThread {
                    progress.visibility = View.GONE
                    lvMembers.adapter = MemberAdapter(list)
                }
            } catch (e: AuthExpiredException) {
                runOnUiThread {
                    progress.visibility = View.GONE
                    Session.clear()
                    startActivity(Intent(this, LoginActivity::class.java))
                    finish()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    progress.visibility = View.GONE
                    Toast.makeText(this, getString(R.string.network_error), Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun avatarBitmap(name: String): Bitmap {
        val cached = avatarCache[name]
        if (cached != null) return cached
        val sizePx = (48 * resources.displayMetrics.density).toInt()
        val bmp = Avatars.circular(resources, Avatars.resIdFor(name), sizePx)
        avatarCache[name] = bmp
        return bmp
    }

    private inner class MemberAdapter(private val items: List<Member>) : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(this@MembersActivity)
                .inflate(R.layout.item_member, parent, false)
            val member = items[position]
            view.findViewById<ImageView>(R.id.ivMemberAvatar)
                .setImageBitmap(avatarBitmap(member.name))
            view.findViewById<TextView>(R.id.tvMemberName).text = member.name
            // v1.5: label kerja ikut tampil di samping peran.
            val workLabel = workStatusLabel(member.workStatus)
            view.findViewById<TextView>(R.id.tvMemberRole).text = when {
                workLabel.isNotEmpty() && member.role.isNotEmpty() ->
                    "${member.role} · $workLabel"
                workLabel.isNotEmpty() -> workLabel
                else -> member.role
            }
            return view
        }
    }
}
