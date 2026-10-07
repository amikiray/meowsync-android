package app.meowsync.di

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
import app.meowsync.core.playback.StreamResolvingDataSourceFactory
import app.meowsync.core.playback.StreamUrlResolver
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient

/**
 * §8.2/§8.5 播放层装配：
 * `OkHttpDataSource`（共享 OkHttpClient——Cookie/UA 回带，§6.1）
 * → `DefaultDataSource`（file:/content: 分流）→ `ResolvingDataSource`（meowsync:// 懒解析）
 * → `DefaultMediaSourceFactory` → `ExoPlayer`（非单例——Service 生命周期宿主）。
 */
@Module
@InstallIn(SingletonComponent::class)
object PlaybackModule {

    /** 媒体请求复用同一 OkHttpClient（ms_session cookie + UA + 超时矩阵不覆盖流路径） */
    @Provides
    fun okHttpDataSourceFactory(client: OkHttpClient): OkHttpDataSource.Factory =
        OkHttpDataSource.Factory(client)

    @Provides
    fun defaultDataSourceFactory(
        @ApplicationContext context: Context,
        upstream: OkHttpDataSource.Factory,
    ): DefaultDataSource.Factory = DefaultDataSource.Factory(context, upstream)

    /** meowsync://resolve/<id> → 终链（每次 open 重新解析，§8.5 方案 C） */
    @Provides
    fun resolvingDataSourceFactory(
        upstream: DefaultDataSource.Factory,
        resolver: StreamUrlResolver,
    ): DataSource.Factory = StreamResolvingDataSourceFactory(upstream, resolver)

    @Provides
    fun mediaSourceFactory(
        @ApplicationContext context: Context,
        dataSourceFactory: DataSource.Factory,
    ): MediaSource.Factory =
        DefaultMediaSourceFactory(context).setDataSourceFactory(dataSourceFactory)

    /**
     * §8.2 ExoPlayer 配置。注意：**不加 @Singleton**——实例归
     * `MeowSyncPlaybackService` onCreate/onDestroy 生命周期（§3.7/§8.1）。
     */
    @OptIn(UnstableApi::class)    // setLoadControl/DefaultLoadControl 为 unstable
    @Provides
    fun exoPlayer(
        @ApplicationContext context: Context,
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
}
