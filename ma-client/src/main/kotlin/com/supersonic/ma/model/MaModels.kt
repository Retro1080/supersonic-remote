package com.supersonic.ma.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class MaServerInfo(
    @SerialName("server_id") val serverId: String = "",
    @SerialName("server_version") val serverVersion: String? = null,
    @SerialName("schema_version") val schemaVersion: Int? = null,
    @SerialName("min_supported_schema_version") val minSupportedSchemaVersion: Int? = null,
    @SerialName("base_url") val baseUrl: String? = null,
    @SerialName("internal_url") val internalUrl: String? = null,
    @SerialName("name") val name: String? = null,
)

@Serializable
enum class MaPlayerState {
    @SerialName("idle")
    IDLE,

    @SerialName("paused")
    PAUSED,

    @SerialName("playing")
    PLAYING,
}

enum class MaRepeatMode(val serverValue: String) {
    OFF("off"),
    ONE("one"),
    ALL("all"),
    ;

    fun next(): MaRepeatMode = when (this) {
        OFF -> ALL
        ALL -> ONE
        ONE -> OFF
    }

    companion object {
        private val byValue = values().associateBy { it.serverValue }
        fun fromServer(raw: String?): MaRepeatMode = byValue[raw] ?: OFF
    }
}

enum class MaQueueOption(val serverValue: String) {
    PLAY("play"),
    REPLACE("replace"),
    NEXT("next"),
    ADD("add"),
    REPLACE_NEXT("replace_next"),
    ;

    companion object {
        private val byValue = values().associateBy { it.serverValue }
        fun fromServer(raw: String?): MaQueueOption? = raw?.let { byValue[it] }
    }
}

enum class MaMediaType(val serverValue: String) {
    ARTIST("artist"),
    ALBUM("album"),
    TRACK("track"),
    PLAYLIST("playlist"),
    RADIO("radio"),
    AUDIOBOOK("audiobook"),
    PODCAST("podcast"),
    PODCAST_EPISODE("podcast_episode"),
    GENRE("genre"),
    FOLDER("folder"),
    UNKNOWN("unknown"),
    ;

    companion object {
        private val byValue = values().associateBy { it.serverValue }
        fun fromServer(raw: String?): MaMediaType = byValue[raw] ?: UNKNOWN
    }
}

object MaPlayerFeature {
    const val POWER = "power"
    const val VOLUME_SET = "volume_set"
    const val VOLUME_MUTE = "volume_mute"
    const val PAUSE = "pause"
    const val SET_MEMBERS = "set_members"
    const val SEEK = "seek"
    const val NEXT_PREVIOUS = "next_previous"
    const val ENQUEUE = "enqueue"
}

@Serializable
data class MaPlayer(
    @SerialName("player_id") val playerId: String,
    @SerialName("provider") val provider: String = "",
    @SerialName("type") val type: String? = null,
    @SerialName("available") val available: Boolean = false,
    @SerialName("enabled") val enabled: Boolean = true,
    @SerialName("display_name") val displayName: String = "",
    @SerialName("icon") val icon: String? = null,
    @SerialName("state") val state: MaPlayerState? = null,
    @SerialName("powered") val powered: Boolean? = null,
    @SerialName("power_control") val powerControl: String? = null,
    @SerialName("volume_level") val volumeLevel: Float? = null,
    @SerialName("volume_muted") val volumeMuted: Boolean? = null,
    @SerialName("volume_control") val volumeControl: String = "",
    @SerialName("mute_control") val muteControl: String? = null,
    @SerialName("group_volume") val groupVolume: Float? = null,
    @SerialName("group_volume_muted") val groupVolumeMuted: Boolean? = null,
    @SerialName("group_members") val groupMembers: Set<String>? = null,
    @SerialName("can_group_with") val canGroupWith: List<String>? = null,
    @SerialName("synced_to") val syncedTo: String? = null,
    @SerialName("active_group") val activeGroup: String? = null,
    @SerialName("active_source") val activeSource: String? = null,
    @SerialName("supported_features") val supportedFeatures: List<String> = emptyList(),
    @SerialName("current_media") val currentMedia: MaPlayerMedia? = null,
    @SerialName("hide_in_ui") val hideInUi: Boolean? = null,
    @SerialName("hidden") val hidden: Boolean? = null,
) {
    val label: String
        get() = displayName.ifBlank { playerId }

    val isGroupedLeader: Boolean
        get() = type == "group" || (groupMembers?.size ?: 0) > 1

    val effectiveVolume: Float
        get() = if (isGroupedLeader) {
            groupVolume ?: volumeLevel ?: 0f
        } else {
            volumeLevel ?: 0f
        }

    val effectiveMuted: Boolean
        get() = if (isGroupedLeader) {
            groupVolumeMuted ?: volumeMuted ?: false
        } else {
            volumeMuted ?: false
        }

    val canControlPower: Boolean
        get() = supportedFeatures.contains(MaPlayerFeature.POWER) ||
            (powerControl != null && powerControl != "none")
}

@Serializable
data class MaPlayerMedia(
    @SerialName("uri") val uri: String? = null,
    @SerialName("media_type") val mediaType: String = "unknown",
    @SerialName("title") val title: String? = null,
    @SerialName("artist") val artist: String? = null,
    @SerialName("album") val album: String? = null,
    @SerialName("image_url") val imageUrl: String? = null,
    @SerialName("duration") val duration: Double? = null,
    @SerialName("elapsed_time") val elapsedTime: Double? = null,
    @SerialName("elapsed_time_last_updated") val elapsedTimeLastUpdated: Double? = null,
    @SerialName("queue_item_id") val queueItemId: String? = null,
)

@Serializable
data class MaQueue(
    @SerialName("queue_id") val queueId: String,
    @SerialName("available") val available: Boolean = false,
    @SerialName("items") val items: Int? = null,
    @SerialName("shuffle_enabled") val shuffleEnabled: Boolean = false,
    @SerialName("repeat_mode") val repeatMode: String? = null,
    @SerialName("current_index") val currentIndex: Int? = null,
    @SerialName("ended") val ended: Boolean = false,
    @SerialName("elapsed_time") val elapsedTime: Double? = null,
    @SerialName("elapsed_time_last_updated") val elapsedTimeLastUpdated: Double? = null,
    @SerialName("state") val state: MaPlayerState? = null,
    @SerialName("current_item") val currentItem: MaQueueItem? = null,
) {
    val parsedRepeatMode: MaRepeatMode
        get() = MaRepeatMode.fromServer(repeatMode)
}

@Serializable
data class MaQueueItem(
    @SerialName("queue_item_id") val queueItemId: String,
    @SerialName("media_item") val mediaItem: MaMediaItem? = null,
    @SerialName("name") val name: String? = null,
    @SerialName("duration") val duration: Double? = null,
    @SerialName("image") val image: MaMediaImage? = null,
    @SerialName("streamdetails") val streamDetails: MaStreamDetails? = null,
) {
    val displayTitle: String
        get() = mediaItem?.name?.takeIf { it.isNotBlank() }
            ?: name?.takeIf { it.isNotBlank() }
            ?: "Unknown Track"

    val displayArtist: String
        get() = mediaItem?.artistLine.orEmpty()

    val displayDurationSec: Double
        get() = duration ?: mediaItem?.duration ?: 0.0

    val bestImage: MaMediaImage?
        get() = image ?: mediaItem?.bestImage

    val streamMetadataImageUrl: String?
        get() = streamDetails?.streamMetadata?.imageUrl
}

@Serializable
data class MaStreamDetails(
    @SerialName("provider") val provider: String? = null,
    @SerialName("item_id") val itemId: String? = null,
    @SerialName("stream_metadata") val streamMetadata: MaStreamMetadata? = null,
)

@Serializable
data class MaStreamMetadata(
    @SerialName("image_url") val imageUrl: String? = null,
)

@Serializable
data class MaMediaItem(
    @SerialName("item_id") val itemId: String,
    @SerialName("provider") val provider: String = "",
    @SerialName("name") val name: String = "",
    @SerialName("media_type") val mediaType: String = "unknown",
    @SerialName("uri") val uri: String? = null,
    @SerialName("favorite") val favorite: Boolean? = null,
    @SerialName("image") val image: MaMediaImage? = null,
    @SerialName("metadata") val metadata: MaMetadata? = null,
    @SerialName("artists") val artists: List<MaMediaItem>? = null,
    @SerialName("album") val album: MaMediaItem? = null,
    @SerialName("duration") val duration: Double? = null,
    @SerialName("year") val year: Int? = null,
    @SerialName("track_number") val trackNumber: Int? = null,
    @SerialName("disc_number") val discNumber: Int? = null,
    @SerialName("is_playable") val isPlayable: Boolean? = null,
    @SerialName("provider_mappings") val providerMappings: List<MaProviderMapping>? = null,
) {
    val parsedMediaType: MaMediaType
        get() = MaMediaType.fromServer(mediaType)

    val artistLine: String
        get() = artists?.mapNotNull { it.name.takeIf(String::isNotBlank) }?.joinToString(", ").orEmpty()

    val bestImage: MaMediaImage?
        get() = image
            ?: metadata?.images?.firstOrNull { it.type == "thumb" }
            ?: metadata?.images?.firstOrNull()
            ?: album?.image
            ?: album?.metadata?.images?.firstOrNull()

    val resolvedUri: String
        get() = uri?.takeIf { it.isNotBlank() }
            ?: "$provider://$mediaType/$itemId"
}

@Serializable
data class MaMetadata(
    @SerialName("images") val images: List<MaMediaImage>? = null,
    @SerialName("genres") val genres: List<String>? = null,
    @SerialName("description") val description: String? = null,
)

@Serializable
data class MaMediaImage(
    @SerialName("type") val type: String = "thumb",
    @SerialName("path") val path: String,
    @SerialName("provider") val provider: String = "",
    @SerialName("remotely_accessible") val remotelyAccessible: Boolean = false,
    @SerialName("proxy_id") val proxyId: String? = null,
)

@Serializable
data class MaProviderMapping(
    @SerialName("item_id") val itemId: String = "",
    @SerialName("provider_domain") val providerDomain: String = "",
    @SerialName("provider_instance") val providerInstance: String = "",
    @SerialName("available") val available: Boolean = true,
    @SerialName("in_library") val inLibrary: Boolean? = null,
)

@Serializable
data class MaSearchResult(
    @SerialName("artists") val artists: List<MaMediaItem> = emptyList(),
    @SerialName("albums") val albums: List<MaMediaItem> = emptyList(),
    @SerialName("tracks") val tracks: List<MaMediaItem> = emptyList(),
    @SerialName("playlists") val playlists: List<MaMediaItem> = emptyList(),
    @SerialName("radio") val radio: List<MaMediaItem> = emptyList(),
    @SerialName("podcasts") val podcasts: List<MaMediaItem> = emptyList(),
    @SerialName("audiobooks") val audiobooks: List<MaMediaItem> = emptyList(),
)

@Serializable
data class MaUser(
    @SerialName("user_id") val userId: String? = null,
    @SerialName("username") val username: String? = null,
    @SerialName("display_name") val displayName: String? = null,
    @SerialName("role") val role: String? = null,
)

@Serializable
data class MaLoginResponse(
    @SerialName("success") val success: Boolean = false,
    @SerialName("access_token") val token: String? = null,
    @SerialName("user") val user: MaUser? = null,
    @SerialName("error") val error: String? = null,
)

@Serializable
data class MaAuthResponse(
    @SerialName("user") val user: MaUser? = null,
)
