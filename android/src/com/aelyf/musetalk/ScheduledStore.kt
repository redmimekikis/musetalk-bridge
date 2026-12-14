package com.aelyf.musetalk

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pesan terjadwal (v1.6): disimpan lokal sebagai JSON di SharedPreferences.
 * AlarmManager + ScheduledReceiver yang mengirimkannya pada waktunya.
 * Pesan yang gagal terkirim tetap tersimpan (untuk dikirim manual).
 */
object ScheduledStore {
    private const val PREFS = "musetalk_scheduled"
    private const val KEY_LIST = "scheduled_list"

    fun list(context: Context): List<ScheduledMessage> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_LIST, "") ?: ""
        if (raw.isBlank()) return emptyList()
        val out = mutableListOf<ScheduledMessage>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(
                    ScheduledMessage(
                        id = o.optString("id", ""),
                        room = o.optString("room", ""),
                        to = o.optString("to", ""),
                        text = o.optString("text", ""),
                        replyTo = if (o.isNull("reply_to")) null
                        else o.optLong("reply_to", 0).takeIf { it != 0L },
                        sendAtMillis = o.optLong("send_at", 0)
                    )
                )
            }
        } catch (e: Exception) {
            return emptyList()
        }
        return out.filter { it.id.isNotEmpty() && it.sendAtMillis > 0 }
            .sortedBy { it.sendAtMillis }
    }

    fun add(context: Context, msg: ScheduledMessage) {
        val all = list(context).toMutableList()
        all.removeAll { it.id == msg.id }
        all.add(msg)
        save(context, all)
    }

    fun remove(context: Context, id: String) {
        val all = list(context).filter { it.id != id }
        save(context, all)
    }

    fun get(context: Context, id: String): ScheduledMessage? {
        return list(context).firstOrNull { it.id == id }
    }

    private fun save(context: Context, items: List<ScheduledMessage>) {
        val arr = JSONArray()
        for (m in items) {
            val o = JSONObject()
            o.put("id", m.id)
            o.put("room", m.room)
            o.put("to", m.to)
            o.put("text", m.text)
            if (m.replyTo != null) o.put("reply_to", m.replyTo) else o.put("reply_to", JSONObject.NULL)
            o.put("send_at", m.sendAtMillis)
            arr.put(o)
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_LIST, arr.toString()).apply()
    }
}
