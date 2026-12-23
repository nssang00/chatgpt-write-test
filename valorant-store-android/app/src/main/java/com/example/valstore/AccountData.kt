package com.example.valstore

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class AccountField<T>(val value: T? = null, val error: String? = null)
data class EquippedGun(val weaponId: String, val skinId: String, val levelId: String, val chromaId: String, val buddyId: String)
data class EquippedGear(val guns: List<EquippedGun>, val sprays: List<String>, val card: String, val title: String, val level: Int?)
data class RankedMatch(
    val id: String, val mapId: String, val start: Long?, val tier: Int?, val rr: Int?,
    val delta: Int?, val agent: String = "", val kills: Int? = null, val deaths: Int? = null,
    val assists: Int? = null, val result: String? = null,
    val queue: String = "competitive", val ownRounds: Int? = null,
    val opponentRounds: Int? = null, val detailError: String? = null
)
data class AccountData(
    val owned: Map<String, AccountField<Set<String>>> = emptyMap(),
    val gear: AccountField<EquippedGear> = AccountField(),
    val ranked: AccountField<List<RankedMatch>> = AccountField(),
    val detailNote: String? = null,
    val allMatches: AccountField<List<RankedMatch>> = AccountField()
)

object AccountParser {
    fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else
        (0 until length()).mapNotNull { optJSONObject(it) }
    fun JSONObject.string(key: String): String = optString(key).takeUnless { it == "null" }.orEmpty()
    fun JSONObject.intOrNull(key: String): Int? = if (has(key) && !isNull(key)) optString(key).toIntOrNull() else null
    fun owner(root: JSONObject, expected: String) {
        require(root.string("Subject").equals(expected, ignoreCase = true)) { "계정 정보 불일치" }
    }
    fun owned(root: JSONObject, type: String): Set<String> {
        val groups = root.optJSONArray("EntitlementsByTypes")
        val rows = if (groups != null) {
            val matching = groups.objects().filter { it.string("ItemTypeID").equals(type, true) }
            require(groups.length() == 0 || matching.isNotEmpty()) { "아이템 분류 불일치" }
            matching.flatMap { it.getJSONArray("Entitlements").objects() }
        } else root.getJSONArray("Entitlements").objects()
        return rows.mapNotNull {
            val typeId = it.string("TypeID")
            it.string("ItemID").lowercase(Locale.ROOT).takeIf { id ->
                id.isNotBlank() && (typeId.isBlank() || typeId.equals(type, true))
            }
        }.toSet()
    }
    fun gear(root: JSONObject, expected: String): EquippedGear {
        owner(root, expected)
        val identity = root.getJSONObject("Identity")
        val sprays = if (root.has("ActiveExpressions")) {
            root.getJSONArray("ActiveExpressions").objects().filter {
                it.string("TypeID").equals("d5f120f8-ff8c-4aac-92ea-f2b5acbe9475", true)
            }.map { it.string("AssetID") }
        } else root.getJSONArray("Sprays").objects().map { it.string("SprayID") }
        return EquippedGear(root.getJSONArray("Guns").objects().map {
            EquippedGun(it.string("ID"), it.string("SkinID"), it.string("SkinLevelID"), it.string("ChromaID"),
                it.string("CharmID").ifBlank { it.string("CharmLevelID") })
        }, sprays.filter(String::isNotBlank),
            identity.string("PlayerCardID"), identity.string("PlayerTitleID"), identity.intOrNull("AccountLevel"))
    }
    fun ranked(root: JSONObject, expected: String): List<RankedMatch> {
        owner(root, expected)
        return root.getJSONArray("Matches").objects().map {
            RankedMatch(it.string("MatchID"), it.string("MapID"), it.optString("MatchStartTime").toLongOrNull(),
                it.intOrNull("TierAfterUpdate"), it.intOrNull("RankedRatingAfterUpdate"), it.intOrNull("RankedRatingEarned"))
        }.filter { it.id.isNotBlank() }.distinctBy { it.id }.sortedByDescending { it.start ?: 0L }.take(10)
    }
    fun history(root: JSONObject, expected: String, queue: String? = null): List<RankedMatch> {
        owner(root, expected)
        return root.getJSONArray("History").objects().map {
            RankedMatch(it.string("MatchID"), "", it.optString("GameStartTime").toLongOrNull(),
                null, null, null, queue = it.string("QueueID"))
        }.filter { it.id.isNotBlank() && (queue == null || it.queue.equals(queue, true)) }
            .distinctBy { it.id.lowercase(Locale.ROOT) }.sortedByDescending { it.start ?: 0L }.take(10)
    }
    /** Attach RR data only when the same match ID was returned for the current account. */
    fun mergeRanked(history: List<RankedMatch>, updates: List<RankedMatch>): List<RankedMatch> {
        val byId = updates.associateBy { it.id.lowercase(Locale.ROOT) }
        return history.map { match ->
            val update = byId[match.id.lowercase(Locale.ROOT)]
            if (!match.queue.equals("competitive", true) || update == null) match
            else match.copy(mapId = match.mapId.ifBlank { update.mapId }, tier = update.tier,
                rr = update.rr, delta = update.delta, start = match.start ?: update.start)
        }
    }
    fun detail(match: RankedMatch, root: JSONObject, expected: String): RankedMatch {
        val info = root.getJSONObject("matchInfo")
        val queue = info.string("queueID")
        // Details are only queried for IDs from this player's own history.
        require(info.string("matchId").equals(match.id, true) && info.optBoolean("isCompleted") &&
            (match.queue.isBlank() || match.queue.equals(queue, true))) { "경기 정보 불일치 또는 미완료" }
        val me = root.getJSONArray("players").objects().firstOrNull { it.string("subject").equals(expected, true) }
            ?: error("본인의 경기 정보가 없습니다.")
        val stats = me.optJSONObject("stats")
        val teams = root.optJSONArray("teams").objects()
        val teamId = me.string("teamId")
        val team = teams.firstOrNull { teamId.isNotBlank() && it.string("teamId").equals(teamId, true) }
        val opponent = if (teams.size == 2 && team != null)
            teams.firstOrNull { !it.string("teamId").equals(teamId, true) } else null
        val pointsMode = queue.equals("hurm", true) || queue.equals("teamdeathmatch", true)
        val ownScore = team?.intOrNull(if (pointsMode) "numPoints" else "roundsWon")
        val otherScore = opponent?.intOrNull(if (pointsMode) "numPoints" else "roundsWon")
        val result = when {
            info.string("completionState").equals("VoteDraw", true) -> "무승부"
            team?.has("won") == true && !team.isNull("won") && team.optBoolean("won") -> "승리"
            team?.has("won") == true && !team.isNull("won") && opponent?.has("won") == true &&
                !opponent.isNull("won") && opponent.optBoolean("won") -> "패배"
            team?.has("won") == true && !team.isNull("won") && opponent?.has("won") == true &&
                !opponent.isNull("won") && !team.optBoolean("won") && !opponent.optBoolean("won") &&
                ownScore != null && ownScore == otherScore && ownScore > 0 -> "무승부"
            else -> null
        }
        return match.copy(mapId = info.string("mapId").ifBlank { match.mapId },
            start = info.optString("gameStartMillis").toLongOrNull() ?: match.start,
            queue = queue.ifBlank { match.queue }, agent = me.string("characterId"), kills = stats?.intOrNull("kills"),
            deaths = stats?.intOrNull("deaths"), assists = stats?.intOrNull("assists"), result = result,
            ownRounds = if (opponent != null) ownScore else null,
            opponentRounds = if (opponent != null) otherScore else null, detailError = null)
    }
}


data class AccountMetadata(
    val items: Map<String, SkinInfo> = emptyMap(),
    val weapons: Map<String, String> = emptyMap(),
    val maps: Map<String, String> = emptyMap(),
    val agents: Map<String, String> = emptyMap(),
    val tiers: Map<Int, String> = emptyMap()
) {
    fun item(id: String) = items[id.lowercase(Locale.ROOT)] ?: SkinInfo("미확인 아이템 (${id.take(8)})", "")
    fun name(id: String) = if (id.isBlank()) "—" else item(id).name
    fun tier(id: Int?) = id?.let { tiers[it] ?: "티어 $it" } ?: "—"
}
