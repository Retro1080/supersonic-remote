package com.supersonic.ma

import com.supersonic.ma.model.MaMediaType
import com.supersonic.ma.model.MaQueueOption
import com.supersonic.ma.model.MaRepeatMode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.util.UUID

@Serializable
data class MaRequest(
    @SerialName("command") val command: String,
    @SerialName("args") val args: JsonObject? = null,
    @SerialName("message_id") val messageId: String = UUID.randomUUID().toString(),
)

object MaRequests {
    fun auth(token: String, deviceName: String) = MaRequest(
        command = "auth",
        args = buildJsonObject {
            put("token", JsonPrimitive(token))
            put("device_name", JsonPrimitive(deviceName))
        },
    )

    fun login(username: String, password: String, deviceName: String) = MaRequest(
        command = "auth/login",
        args = buildJsonObject {
            put("username", JsonPrimitive(username))
            put("password", JsonPrimitive(password))
            put("device_name", JsonPrimitive(deviceName))
        },
    )

    fun playersAll() = MaRequest(command = "players/all")

    fun playerCmd(playerId: String, cmd: String) = MaRequest(
        command = "players/cmd/$cmd",
        args = buildJsonObject {
            put("player_id", JsonPrimitive(playerId))
        },
    )

    fun setPower(playerId: String, powered: Boolean) = MaRequest(
        command = "players/cmd/power",
        args = buildJsonObject {
            put("player_id", JsonPrimitive(playerId))
            put("powered", JsonPrimitive(powered))
        },
    )

    fun seek(playerId: String, positionSec: Long) = MaRequest(
        command = "players/cmd/seek",
        args = buildJsonObject {
            put("player_id", JsonPrimitive(playerId))
            put("position", JsonPrimitive(positionSec.coerceAtLeast(0L)))
        },
    )

    fun setVolume(playerId: String, level: Int) = MaRequest(
        command = "players/cmd/volume_set",
        args = buildJsonObject {
            put("player_id", JsonPrimitive(playerId))
            put("volume_level", JsonPrimitive(level.coerceIn(0, 100)))
        },
    )

    fun setMute(playerId: String, muted: Boolean) = MaRequest(
        command = "players/cmd/volume_mute",
        args = buildJsonObject {
            put("player_id", JsonPrimitive(playerId))
            put("muted", JsonPrimitive(muted))
        },
    )

    fun setGroupVolume(playerId: String, level: Int) = MaRequest(
        command = "players/cmd/group_volume",
        args = buildJsonObject {
            put("player_id", JsonPrimitive(playerId))
            put("volume_level", JsonPrimitive(level.coerceIn(0, 100)))
        },
    )

    fun setGroupMute(playerId: String, muted: Boolean) = MaRequest(
        command = "players/cmd/group_volume_mute",
        args = buildJsonObject {
            put("player_id", JsonPrimitive(playerId))
            put("muted", JsonPrimitive(muted))
        },
    )

    fun setGroupMembers(
        targetPlayerId: String,
        addIds: List<String>? = null,
        removeIds: List<String>? = null,
    ) = MaRequest(
        command = "players/cmd/set_members",
        args = buildJsonObject {
            put("target_player", JsonPrimitive(targetPlayerId))
            if (!addIds.isNullOrEmpty()) {
                put("player_ids_to_add", JsonArray(addIds.map(::JsonPrimitive)))
            }
            if (!removeIds.isNullOrEmpty()) {
                put("player_ids_to_remove", JsonArray(removeIds.map(::JsonPrimitive)))
            }
        },
    )

    fun ungroup(playerId: String) = MaRequest(
        command = "players/cmd/ungroup",
        args = buildJsonObject {
            put("player_id", JsonPrimitive(playerId))
        },
    )

    fun queuesAll() = MaRequest(command = "player_queues/all")

    fun queueItems(queueId: String, limit: Int = 100, offset: Int = 0) = MaRequest(
        command = "player_queues/items",
        args = buildJsonObject {
            put("queue_id", JsonPrimitive(queueId))
            put("limit", JsonPrimitive(limit))
            put("offset", JsonPrimitive(offset))
        },
    )

    fun playIndex(queueId: String, queueItemId: String) = MaRequest(
        command = "player_queues/play_index",
        args = buildJsonObject {
            put("queue_id", JsonPrimitive(queueId))
            put("index", JsonPrimitive(queueItemId))
        },
    )

    fun deleteQueueItem(queueId: String, itemId: String) = MaRequest(
        command = "player_queues/delete_item",
        args = buildJsonObject {
            put("queue_id", JsonPrimitive(queueId))
            put("item_id_or_index", JsonPrimitive(itemId))
        },
    )

    fun clearQueue(queueId: String) = MaRequest(
        command = "player_queues/clear",
        args = buildJsonObject {
            put("queue_id", JsonPrimitive(queueId))
        },
    )

    fun setRepeat(queueId: String, mode: MaRepeatMode) = MaRequest(
        command = "player_queues/repeat",
        args = buildJsonObject {
            put("queue_id", JsonPrimitive(queueId))
            put("repeat_mode", JsonPrimitive(mode.serverValue))
        },
    )

    fun setShuffle(queueId: String, enabled: Boolean) = MaRequest(
        command = "player_queues/shuffle",
        args = buildJsonObject {
            put("queue_id", JsonPrimitive(queueId))
            put("shuffle_enabled", JsonPrimitive(enabled))
        },
    )

    fun transferQueue(sourceId: String, targetId: String, autoPlay: Boolean = true) = MaRequest(
        command = "player_queues/transfer",
        args = buildJsonObject {
            put("source_queue_id", JsonPrimitive(sourceId))
            put("target_queue_id", JsonPrimitive(targetId))
            put("auto_play", JsonPrimitive(autoPlay))
        },
    )

    fun playMedia(
        queueId: String,
        uris: List<String>,
        option: MaQueueOption? = MaQueueOption.PLAY,
        radioMode: Boolean = false,
    ) = MaRequest(
        command = "player_queues/play_media",
        args = buildJsonObject {
            put("queue_id", JsonPrimitive(queueId))
            put("media", JsonArray(uris.map(::JsonPrimitive)))
            option?.let { put("option", JsonPrimitive(it.serverValue)) }
            put("radio_mode", JsonPrimitive(radioMode))
        },
    )

    fun listLibrary(
        kind: String,
        limit: Int = 50,
        offset: Int = 0,
        favorite: Boolean? = null,
        search: String? = null,
    ) = MaRequest(
        command = "music/$kind/library_items",
        args = buildJsonObject {
            put("limit", JsonPrimitive(limit))
            put("offset", JsonPrimitive(offset))
            favorite?.let { put("favorite", JsonPrimitive(it)) }
            search?.takeIf { it.isNotBlank() }?.let { put("search", JsonPrimitive(it)) }
        },
    )

    fun albumTracks(itemId: String, provider: String) = MaRequest(
        command = "music/albums/album_tracks",
        args = buildJsonObject {
            put("item_id", JsonPrimitive(itemId))
            put("provider_instance_id_or_domain", JsonPrimitive(provider))
        },
    )

    fun playlistTracks(itemId: String, provider: String) = MaRequest(
        command = "music/playlists/playlist_tracks",
        args = buildJsonObject {
            put("item_id", JsonPrimitive(itemId))
            put("provider_instance_id_or_domain", JsonPrimitive(provider))
        },
    )

    fun artistAlbums(itemId: String, provider: String) = MaRequest(
        command = "music/artists/artist_albums",
        args = buildJsonObject {
            put("item_id", JsonPrimitive(itemId))
            put("provider_instance_id_or_domain", JsonPrimitive(provider))
        },
    )

    fun artistTracks(itemId: String, provider: String) = MaRequest(
        command = "music/artists/artist_tracks",
        args = buildJsonObject {
            put("item_id", JsonPrimitive(itemId))
            put("provider_instance_id_or_domain", JsonPrimitive(provider))
        },
    )

    fun search(
        query: String,
        mediaTypes: List<MaMediaType> = listOf(
            MaMediaType.TRACK,
            MaMediaType.ALBUM,
            MaMediaType.ARTIST,
            MaMediaType.PLAYLIST,
            MaMediaType.RADIO,
        ),
        limit: Int = 20,
        libraryOnly: Boolean = false,
    ) = MaRequest(
        command = "music/search",
        args = buildJsonObject {
            put("search_query", JsonPrimitive(query.replace("-", " ").trim()))
            put("media_types", JsonArray(mediaTypes.map { JsonPrimitive(it.serverValue) }))
            put("limit", JsonPrimitive(limit))
            put("library_only", JsonPrimitive(libraryOnly))
        },
    )

    fun addFavorite(uri: String) = MaRequest(
        command = "music/favorites/add_item",
        args = buildJsonObject {
            put("item", JsonPrimitive(uri))
        },
    )

    fun removeFavorite(itemId: String, mediaType: MaMediaType) = MaRequest(
        command = "music/favorites/remove_item",
        args = buildJsonObject {
            put("library_item_id", JsonPrimitive(itemId))
            put("media_type", JsonPrimitive(mediaType.serverValue))
        },
    )
}
