package com.example.valstore

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Only user-entered notes and non-secret identifiers. Never saves Riot tokens or cookies. */
class LocalProfile(context: Context) {
    private val prefs = context.getSharedPreferences("local_profiles_v24", Context.MODE_PRIVATE)
    private val legacy = context.getSharedPreferences("public_favorites", Context.MODE_PRIVATE)
    fun key(account: RiotAccount?): String = account?.puuid?.let { raw ->
        MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }
    } ?: "guest"
    fun favorites(key: String): Set<String> = prefs.getStringSet("fav:$key",
        if (key == "guest") legacy.getStringSet("ids", emptySet()) else emptySet()).orEmpty().toSet()
    fun toggleFavorite(key: String, id: String) = toggle("fav:$key", id, favorites(key))
    fun owned(key: String): Set<String> = prefs.getStringSet("owned:$key", emptySet()).orEmpty().toSet()
    fun toggleOwned(key: String, id: String) = toggle("owned:$key", id, owned(key))
    private fun toggle(pref: String, id: String, values: Set<String>) {
        prefs.edit().putStringSet(pref, if (id in values) values - id else values + id).apply()
    }
    fun loadout(key: String, category: String): String = prefs.getString("gear:$key:$category", "").orEmpty()
    fun equip(key: String, category: String, id: String) {
        prefs.edit().putString("gear:$key:$category", id).apply()
    }
    fun profile(key: String): JSONObject = runCatching { JSONObject(prefs.getString("profile:$key", "{}")!!) }.getOrDefault(JSONObject())
    fun saveProfile(key: String, rank: String, rr: String, level: String) {
        prefs.edit().putString("profile:$key", JSONObject().put("rank", rank).put("rr", rr).put("level", level).toString()).apply()
    }
    fun matches(key: String): List<JSONObject> = runCatching {
        val a = JSONArray(prefs.getString("matches:$key", "[]"))
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }.getOrDefault(emptyList())
    fun addMatch(key: String, win: Boolean, kills: Int, deaths: Int, assists: Int) {
        val row = JSONObject().put("win", win).put("k", kills).put("d", deaths).put("a", assists)
            .put("time", System.currentTimeMillis())
        val rows = (listOf(row) + matches(key)).take(200)
        prefs.edit().putString("matches:$key", JSONArray(rows).toString()).apply()
    }
    fun removeMatch(key: String, index: Int) {
        prefs.edit().putString("matches:$key", JSONArray(matches(key).filterIndexed { i, _ -> i != index }).toString()).apply()
    }
    fun clear(key: String) {
        val editor = prefs.edit()
        prefs.all.keys.filter { it.endsWith(":$key") || it.startsWith("gear:$key:") }.forEach { editor.remove(it) }
        if (key == "guest") {
            legacy.edit().remove("ids").apply()
            editor.putStringSet("fav:guest", emptySet())
        }
        editor.apply()
    }
}
