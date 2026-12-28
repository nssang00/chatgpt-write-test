package com.example.valstore

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Only account names and status are exposed to the Compose UI. */
data class AccountProfile(val account: RiotAccount, val canReconnect: Boolean)
internal data class SavedAccount(val account: RiotAccount, val accessToken: String?) {
    fun usable(now: Long = System.currentTimeMillis()): Boolean =
        accessToken?.let { tokenIsUsable(it, account.puuid, now) } == true
}
internal data class SavedAccounts(
    val entries: List<SavedAccount> = emptyList(),
    val selectedId: String? = null,
    val primaryId: String? = null,
    val cookieOwner: String? = null
) {
    fun put(record: SavedAccount): SavedAccounts {
        val id = record.account.puuid
        val next = if (entries.any { it.account.puuid == id })
            entries.map { if (it.account.puuid == id) record else it }
        else entries + record
        return copy(entries = next, selectedId = id, primaryId = primaryId ?: id)
    }
    fun remove(id: String): SavedAccounts {
        val next = entries.filterNot { it.account.puuid == id }
        val fallback = primaryId?.takeIf { p -> next.any { it.account.puuid == p } } ?: next.firstOrNull()?.account?.puuid
        return copy(entries = next, selectedId = if (selectedId == id) null else selectedId,
            primaryId = fallback, cookieOwner = cookieOwner?.takeUnless { it == id })
    }
    fun encode(): String = JSONObject().apply {
        put("version", 1)
        put("selected", selectedId ?: JSONObject.NULL)
        put("primary", primaryId ?: JSONObject.NULL)
        put("cookieOwner", cookieOwner ?: JSONObject.NULL)
        put("accounts", JSONArray(entries.map { entry ->
            val a = entry.account
            JSONObject().put("id", a.puuid).put("region", a.region).put("shard", a.shard)
                .put("name", a.gameName).put("tag", a.tagLine).put("access", entry.accessToken ?: JSONObject.NULL)
        }))
    }.toString()
    companion object {
        fun decode(raw: String): SavedAccounts {
            val o = JSONObject(raw)
            require(o.getInt("version") == 1)
            val array = o.getJSONArray("accounts")
            val accounts = (0 until array.length()).map { i ->
                val a = array.getJSONObject(i)
                SavedAccount(RiotAccount(a.getString("id"), a.getString("region"), a.getString("shard"),
                    a.getString("name"), a.getString("tag")), a.stringOrNull("access"))
            }.distinctBy { it.account.puuid }
            fun known(id: String?) = id?.takeIf { candidate -> accounts.any { it.account.puuid == candidate } }
            return SavedAccounts(accounts, known(o.stringOrNull("selected")), known(o.stringOrNull("primary")),
                known(o.stringOrNull("cookieOwner")))
        }
    }
}

private fun JSONObject.stringOrNull(key: String): String? =
    if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

/** JWT claims are used only as a local expiry/identity hint; the server still validates the token. */
internal fun tokenIsUsable(token: String, puuid: String, now: Long): Boolean = runCatching {
    val claim = RiotStoreApi.decodeJwtPayload(token)
    claim.optString("sub") == puuid && claim.optLong("exp", 0L) > now / 1000L + 30L
}.getOrDefault(false)

internal class AccountVault(context: Context) {
    private val prefs = context.getSharedPreferences("account_vault_v1", Context.MODE_PRIVATE)
    private val alias = "valdash_account_aes_v1"
    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create) { "계정 저장소 키 없음" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }
    fun read(): SavedAccounts {
        val raw = prefs.getString("encrypted", null) ?: return SavedAccounts()
        val parts = raw.split(":")
        require(parts.size == 2)
        val decoder = Base64.getDecoder()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, decoder.decode(parts[0])))
        return SavedAccounts.decode(String(cipher.doFinal(decoder.decode(parts[1])), Charsets.UTF_8))
    }
    fun write(state: SavedAccounts) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        val encoder = Base64.getEncoder()
        val payload = encoder.encodeToString(cipher.iv) + ":" +
            encoder.encodeToString(cipher.doFinal(state.encode().toByteArray(Charsets.UTF_8)))
        check(prefs.edit().putString("encrypted", payload).commit()) { "계정 저장 실패" }
    }
    /** Explicit reset only, when an existing vault can no longer be decrypted. */
    fun reset() {
        check(prefs.edit().clear().commit())
        KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
    }
}
