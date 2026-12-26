package com.github.tvbox.osc.mobile.ext.emby.bridge

import com.github.tvbox.osc.mobile.ext.emby.api.EmbyApiClient
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyResolvedStream
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyServerAccount
import com.github.tvbox.osc.mobile.ext.emby.model.msToTicks
import com.github.tvbox.osc.mobile.ext.emby.store.EmbyStore
import com.github.tvbox.osc.mobile.extension.PlaybackListener
import com.github.tvbox.osc.mobile.extension.PlaybackProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * 宿主视频播放器 -> Emby / Jellyfin 服务端播放会话与进度双向同步器：
 * - 起播时登记 `PlaySessionId` 与实际播放的单集/电影 `ItemId` 并上报 `/Sessions/Playing`
 * - 播放中每 10 秒上报一次 `/Sessions/Playing/Progress`（驱动 Emby / Jellyfin 跨端「继续观看」）
 * - 播放进度达到 92% 时自动标记服务端已观看
 */
object EmbyPlaybackTracker : PlaybackListener {
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private data class ActivePlaySession(
        val serverId: String,
        val vodId: String,
        val episodeItemId: String,
        val mediaSourceId: String,
        val playSessionId: String,
        val isTranscoding: Boolean,
        @Volatile var lastReportAtMs: Long = 0L,
        @Volatile var lastPositionTicks: Long = 0L,
        @Volatile var markedPlayed: Boolean = false,
    )

    // sourceKey -> 当前正在播放的会话
    private val activeBySourceKey = ConcurrentHashMap<String, ActivePlaySession>()

    // "$sourceKey|$vodId|$episodeIndex" -> 对应的单集 Emby ItemId（防止剧集 vodId 为 SeriesId 时回传错目标）
    private val episodeIdLookup = ConcurrentHashMap<String, String>()

    fun registerEpisodeMapping(sourceKey: String, vodId: String, episodeIndex: Int, episodeItemId: String) {
        if (episodeItemId.isNotBlank()) {
            episodeIdLookup["$sourceKey|$vodId|$episodeIndex"] = episodeItemId
        }
    }

    fun onStreamResolved(
        server: EmbyServerAccount,
        vodId: String,
        episodeItemId: String,
        resolved: EmbyResolvedStream,
    ) {
        if (!EmbyStore.prefs.value.syncWatchProgress) return
        val previous = activeBySourceKey.put(
            server.sourceKey,
            ActivePlaySession(
                serverId = server.id,
                vodId = vodId,
                episodeItemId = episodeItemId,
                mediaSourceId = resolved.mediaSourceId,
                playSessionId = resolved.playSessionId,
                isTranscoding = resolved.isTranscoding,
                lastPositionTicks = msToTicks(resolved.startPositionMs),
            ),
        )
        ioScope.launch {
            if (previous != null && previous.episodeItemId != episodeItemId && previous.lastPositionTicks > 0L) {
                val prevServer = EmbyStore.serverById(previous.serverId)
                if (prevServer != null) {
                    EmbyApiClient.reportPlaybackStopped(
                        server = prevServer,
                        itemId = previous.episodeItemId,
                        mediaSourceId = previous.mediaSourceId,
                        playSessionId = previous.playSessionId,
                        positionTicks = previous.lastPositionTicks,
                    )
                }
            }
            EmbyApiClient.reportPlaybackStart(
                server = server,
                itemId = episodeItemId,
                mediaSourceId = resolved.mediaSourceId,
                playSessionId = resolved.playSessionId,
                positionTicks = msToTicks(resolved.startPositionMs),
                isTranscoding = resolved.isTranscoding,
            )
        }
    }

    override fun onProgress(progress: PlaybackProgress) {
        if (progress.position <= 0L || !progress.sourceKey.startsWith("emby_")) return
        if (!EmbyStore.prefs.value.syncWatchProgress) return
        val server = EmbyStore.serverBySourceKey(progress.sourceKey) ?: return

        val mappedEpisodeId = progress.episodeIndex?.let { idx ->
            episodeIdLookup["${progress.sourceKey}|${progress.vodId}|$idx"]
        }
        val active = activeBySourceKey[progress.sourceKey]
        val targetItemId = mappedEpisodeId
            ?: active?.takeIf { it.vodId == progress.vodId }?.episodeItemId
            ?: progress.vodId
        if (targetItemId.isBlank()) return

        val now = System.currentTimeMillis()
        val ticks = msToTicks(progress.position)
        val fraction = if (progress.duration > 0L) {
            progress.position.toDouble() / progress.duration.toDouble()
        } else {
            0.0
        }

        if (active != null && active.episodeItemId == targetItemId) {
            active.lastPositionTicks = ticks
            if (!active.markedPlayed && fraction >= 0.92 && progress.duration >= 90_000L) {
                active.markedPlayed = true
                ioScope.launch { EmbyApiClient.setPlayed(server, targetItemId, true) }
            }
            if (now - active.lastReportAtMs < 10_000L) return
            active.lastReportAtMs = now
            ioScope.launch {
                EmbyApiClient.reportPlaybackProgress(
                    server = server,
                    itemId = targetItemId,
                    mediaSourceId = active.mediaSourceId,
                    playSessionId = active.playSessionId,
                    positionTicks = ticks,
                    isPaused = false,
                    isTranscoding = active.isTranscoding,
                )
            }
        } else {
            // 兜底会话（如从历史记录直接恢复）
            val created = ActivePlaySession(
                serverId = server.id,
                vodId = progress.vodId,
                episodeItemId = targetItemId,
                mediaSourceId = targetItemId,
                playSessionId = "koreplay-${server.id}",
                isTranscoding = false,
                lastReportAtMs = now,
                lastPositionTicks = ticks,
            )
            activeBySourceKey[progress.sourceKey] = created
            ioScope.launch {
                EmbyApiClient.reportPlaybackProgress(
                    server = server,
                    itemId = targetItemId,
                    mediaSourceId = created.mediaSourceId,
                    playSessionId = created.playSessionId,
                    positionTicks = ticks,
                    isPaused = false,
                    isTranscoding = false,
                )
            }
        }
    }
}
