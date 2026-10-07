package app.meowsync.feature.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.meowsync.core.data.PlaylistCacheRepository
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.download.TrackDownloadManager
import app.meowsync.core.model.Track
import app.meowsync.core.playback.PlaybackController
import app.meowsync.core.playback.QueueItemSourceType
import app.meowsync.core.playback.QueueManager
import app.meowsync.core.playback.QueueSource
import app.meowsync.ui.components.userMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/**
 * §13.4 history 屏 ViewModel：两条 `synced_kv` 整文档流
 *（`doc:meowsync-play-history` / `doc:meowsync-playlist-history`）直通渲染；
 * 行点击 = 以整条历史为队列播放（QueueSource.HISTORY）。
 */
@HiltViewModel
class HistoryViewModel @Inject constructor(
    playlistCache: PlaylistCacheRepository,
    private val controller: PlaybackController,
    private val queueManager: QueueManager,
    private val downloads: TrackDownloadManager,
    settings: SettingsRepository,
    private val json: Json,
) : ViewModel() {

    val recentTracks: StateFlow<List<Track>> =
        playlistCache.observeDoc(HistoryDocCodec.DOC_PLAY_HISTORY.removePrefix("doc:"))
            .map { entity ->
                if (entity == null || entity.deleted) emptyList()
                else HistoryDocCodec.tracks(entity.valueJson, json).take(CAP)
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentPlaylists: StateFlow<List<HistoryDocCodec.PlaylistEntry>> =
        playlistCache.observeDoc(HistoryDocCodec.DOC_PLAYLIST_HISTORY.removePrefix("doc:"))
            .map { entity ->
                if (entity == null || entity.deleted) emptyList()
                else HistoryDocCodec.playlists(entity.valueJson, json).take(CAP)
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _notice = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val notice: SharedFlow<String> = _notice.asSharedFlow()

    val qqLoggedIn: StateFlow<Boolean> = settings.qqLoggedIn
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun playAt(index: Int) = viewModelScope.launch {
        val tracks = recentTracks.value
        if (tracks.isEmpty()) return@launch
        runCatching {
            controller.playQueue(
                tracks,
                index.coerceIn(0, tracks.size - 1),
                QueueSource(QueueItemSourceType.HISTORY, null, "最近播放"),
            )
        }.onFailure { _notice.tryEmit(it.userMessage()) }
    }

    fun addNext(track: Track) = viewModelScope.launch {
        runCatching { queueManager.addNext(track) }
            .onSuccess { _notice.tryEmit("已添加到下一首播放") }
            .onFailure { _notice.tryEmit(it.userMessage()) }
    }

    fun addToQueue(track: Track) = viewModelScope.launch {
        runCatching { queueManager.addToQueue(listOf(track)) }
            .onSuccess { _notice.tryEmit("已加入队列") }
            .onFailure { _notice.tryEmit(it.userMessage()) }
    }

    fun downloadTrack(track: Track) {
        downloads.enqueue(track, null)
        _notice.tryEmit("已加入下载队列")
    }

    private companion object { const val CAP = 20 }
}
