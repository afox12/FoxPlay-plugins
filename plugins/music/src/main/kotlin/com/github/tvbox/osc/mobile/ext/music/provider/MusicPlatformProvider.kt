package com.github.tvbox.osc.mobile.ext.music.provider

import com.github.tvbox.osc.mobile.ext.music.model.AudioQuality
import com.github.tvbox.osc.mobile.ext.music.model.LyricResult
import com.github.tvbox.osc.mobile.ext.music.model.MusicAccount
import com.github.tvbox.osc.mobile.ext.music.model.MusicPlaylist
import com.github.tvbox.osc.mobile.ext.music.model.MusicTrack
import com.github.tvbox.osc.mobile.ext.music.model.ResolvedAudioStream

data class QrLoginSession(
    val platformId: String,
    val key: String,
    val qrContent: String,
)

sealed interface QrPollStatus {
    data object WaitingScan : QrPollStatus
    data class WaitingConfirm(val nickname: String = "") : QrPollStatus
    data object Expired : QrPollStatus
    data class Authorized(val cookie: String) : QrPollStatus
    data class Error(val message: String) : QrPollStatus
}

interface MusicPlatformProvider {
    val id: String
    val displayName: String
    val officialWebLoginUrl: String?
    val cookieDomains: List<String>
    val supportsQrLogin: Boolean

    fun hasAuthCookie(cookieHeader: String): Boolean

    suspend fun verifyAccount(
        cookie: String,
        apiBaseUrl: String = "",
        username: String = "",
        secret: String = "",
    ): MusicAccount

    suspend fun createQrSession(apiBaseUrl: String = ""): QrLoginSession? = null
    suspend fun pollQrSession(session: QrLoginSession, apiBaseUrl: String = ""): QrPollStatus =
        QrPollStatus.Error("该平台暂不支持二维码登录")

    suspend fun fetchFeaturedPlaylists(account: MusicAccount): List<MusicPlaylist>
    suspend fun fetchUserPlaylists(account: MusicAccount): List<MusicPlaylist>
    suspend fun fetchDailyRecommend(account: MusicAccount): List<MusicTrack>
    suspend fun fetchPlaylistTracks(playlistId: String, account: MusicAccount): List<MusicTrack>
    suspend fun searchTracks(keyword: String, page: Int, account: MusicAccount): List<MusicTrack>
    suspend fun resolveStream(
        track: MusicTrack,
        quality: AudioQuality,
        account: MusicAccount,
    ): ResolvedAudioStream?
    suspend fun fetchLyric(track: MusicTrack, account: MusicAccount): LyricResult
}

object MusicProviders {
    val netease: MusicPlatformProvider = NeteaseMusicProvider
    val kugou: MusicPlatformProvider = KugouMusicProvider
    val qq: MusicPlatformProvider = QqMusicProvider
    val subsonic: MusicPlatformProvider = SubsonicMusicProvider

    val all: List<MusicPlatformProvider> = listOf(netease, kugou, qq, subsonic)

    fun of(id: String): MusicPlatformProvider? = all.firstOrNull { it.id == id }
}
