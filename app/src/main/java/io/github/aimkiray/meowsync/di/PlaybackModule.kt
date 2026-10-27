package io.github.aimkiray.meowsync.di

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import io.github.aimkiray.meowsync.core.lyrics.LyricsRepository
import io.github.aimkiray.meowsync.core.playback.MediaItemMapper
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.playback.PlaybackErrorHandler
import io.github.aimkiray.meowsync.core.playback.PlayingTrackCoverHydrator
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.playback.ServerArtifactProber
import io.github.aimkiray.meowsync.core.playback.StreamPrefetcher
import io.github.aimkiray.meowsync.core.playback.StreamResolvingDataSourceFactory
import io.github.aimkiray.meowsync.core.playback.StreamUrlResolver
import io.github.aimkiray.meowsync.core.playback.TrackRegistry
import io.github.aimkiray.meowsync.core.unlock.UnlockRepository
import okhttp3.OkHttpClient
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

/**
 * §8.2/§8.5 播放层装配 + playback/lyrics 域单体：
 * `OkHttpDataSource`（共享 OkHttpClient——Cookie/UA 回带，§6.1）
 * → `DefaultDataSource`（file:/content: 分流）→ `ResolvingDataSource`（meowsync:// 懒解析）
 * → `DefaultMediaSourceFactory` → `ExoPlayer`（非单例——Service 生命周期宿主）。
 */
val playbackModule =
    module {
        /** 媒体请求复用同一 OkHttpClient（ms_session cookie + UA + 超时矩阵不覆盖流路径） */
        factory<OkHttpDataSource.Factory> { OkHttpDataSource.Factory(get<OkHttpClient>()) }

        factory<DefaultDataSource.Factory> {
            // upstream 必须是 OkHttpDataSource.Factory——裸 get() 会按 DataSource.Factory
            // 解析回 StreamResolving 包装层（互踢 StackOverflow），原 Hilt 签名亦为此型
            DefaultDataSource.Factory(androidContext(), get<OkHttpDataSource.Factory>())
        }

        /** meowsync://resolve/<id> → 终链（每次 open 重新解析，§8.5 方案 C）；
         *  第三参 prober——/file 工件 404 自愈径（status-enrich §4） */
        factory<DataSource.Factory> { StreamResolvingDataSourceFactory(get(), get(), get()) }

        factory<MediaSource.Factory> {
            DefaultMediaSourceFactory(androidContext()).setDataSourceFactory(get())
        }

        /**
         * §8.2 ExoPlayer 配置。注意：**factory 非单例**——实例归
         * `MeowSyncPlaybackService` onCreate/onDestroy 生命周期（§3.7/§8.1）。
         */
        factory { buildExoPlayer(androidContext(), get()) }

        // ── playback 域 @Inject 构造器类（scope 与原注解同口径） ──

        single {
            QueueManager(
                snapshotDao = get(),
                json = get(),
                registry = get(),
                settings = get(),
                scope = get(applicationScopeQualifier),
            )
        }
        single { TrackRegistry() }
        /**
         * local-file-shortcut 工件探测闸——播放/下载两腿共用单例（下载腿经
         * `ApiDownloadPlanResolver`/`TrackDownloadManager` 消费同实例）：
         * 绑定判决窄口由 `UnlockRepository`（同模块注册）实现；verdict/floor
         * 缓存按 host 键段隔离，epoch 墙钟与 `DownloadRefreshScanner` 同口径。
         */
        single {
            ServerArtifactProber(
                api = get(),
                bindings = get<UnlockRepository>(),
                serverUrlProvider = get(),
                // br-gate：audioQuality 顶层快照源（databaseModule 单例）
                settings = get(),
                clock = System::currentTimeMillis,
                logger = get(),
            )
        }
        single {
            StreamUrlResolver(
                music = get(),
                downloads = get(),
                settings = get(),
                connectivity = get(),
                registry = get(),
                baseUrlStore = get(),
                prober = get(),
            )
        }
        /**
         * §12.9 在播曲封面水合（slimTrack 历史条/下载 stub 进队后封面兜底——
         * `start()` 由 `MeowSyncApp.onCreate` 驱动，iOS `iosPlaybackModule` 同条目）。
         */
        single {
            PlayingTrackCoverHydrator(
                queueManager = get(),
                music = get(),
                connectivity = get(),
                appScope = get(applicationScopeQualifier),
                localCovers = get(),
            )
        }
        single {
            StreamPrefetcher(
                queueManager = get(),
                resolver = get(),
                client = get(),
                serverUrlStore = get(),
                scope = get(applicationScopeQualifier),
            )
        }
        single {
            PlaybackErrorHandler(
                queueManager = get(),
                sessionManager = get(),
                scope = get(applicationScopeQualifier),
            )
        }
        single {
            PlaybackController(
                context = androidContext(),
                queueManager = get(),
                settings = get(),
                prefetcher = get(),
                scope = get(applicationScopeQualifier),
            )
        }

        // 原 unscoped → factory
        factory { MediaItemMapper(get(), get()) }

        // lyrics 域单体（消费侧挂播放链，归本模块）
        single { LyricsRepository(api = get(), music = get(), downloads = get(), json = get()) }

        // unlock-manual 域单体（手选媒体源绑定 repo——消费侧挂换源面板链，
        // 与 LyricsRepository 同条目口径）
        single { UnlockRepository(api = get(), json = get()) }
    }

@OptIn(UnstableApi::class)    // setLoadControl/DefaultLoadControl 为 unstable
private fun buildExoPlayer(
    context: Context,
    mediaSourceFactory: MediaSource.Factory,
): ExoPlayer =
    ExoPlayer.Builder(context)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            /* handleAudioFocus = */ true,          // 电话/其他 app 抢占 → 自动暂停，恢复续播
        )
        .setHandleAudioBecomingNoisy(true)          // 耳机拔出/蓝牙断开 → 暂停
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .setMediaSourceFactory(mediaSourceFactory)
        .setSeekBackIncrementMs(10_000)
        .setSeekForwardIncrementMs(30_000)
        .setLoadControl(
            // 流媒体前向缓冲加大
            androidx.media3.exoplayer.DefaultLoadControl.Builder()
                .setBufferDurationsMs(50_000, 120_000, 2_500, 5_000)
                .build(),
        )
        .build()
        .also {
            it.repeatMode = Player.REPEAT_MODE_OFF
            it.shuffleModeEnabled = false           // §9.2：队列物理序=播放序，恒 false
        }
