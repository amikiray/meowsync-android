package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.lyrics.isInstrumentalPlaceholder
import io.github.aimkiray.meowsync.core.lyrics.lyricSearchFeedOf
import io.github.aimkiray.meowsync.core.lyrics.mergeLrcText
import io.github.aimkiray.meowsync.core.lyrics.neteaseLyricBody
import io.github.aimkiray.meowsync.core.model.LyricResponse
import io.github.aimkiray.meowsync.core.model.QqLyricResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.isPlayable
import io.github.aimkiray.meowsync.core.model.isTrialLike
import io.github.aimkiray.meowsync.core.network.HttpUrlBuilder
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.absoluteUrl
import io.github.aimkiray.meowsync.core.network.apiCall
import io.github.aimkiray.meowsync.core.network.platformHttpUrlBuilder
import io.github.aimkiray.meowsync.core.playback.ServerArtifactProber
import io.github.aimkiray.meowsync.core.util.BV_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.FILE_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.NETEASE_ID_RE
import io.github.aimkiray.meowsync.core.util.QQ_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.YT_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.proxiedCoverUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * [DownloadPlanResolver] 生产实现：§8.6 各 provider 分支直调 `MeowSyncApi`/
 * `MusicRepository` + `ServerUrlProvider`（纯 URL 路径，不含本地自检）。
 *
 * P1 上提单源（F-05：原 androidMain `ApiDownloadPlanResolver` 与 iosMain
 * `IosDownloadPlanResolver` ~79% 逐环同构合并）。两处平台差异缝全部经既有
 * common 桥收口，行为逐字不变：
 * - URL 构建：`platformHttpUrlBuilder` expect/actual——android actual 直委
 *   `HttpUrl.newBuilder()`（序列化/编码产出与原 `base().newBuilder()…
 *   .build().toString()` 链逐字节等价），iOS actual 为 ktor `URLBuilder`
 *   同构实现；
 * - `qq/lyric` 取数：统一 `api.neteaseApi("qq/lyric", …)` 动态代理通道——
 *   android 原裸 OkHttp 直调 `{base}/qq/lyric`（端点不在 Retrofit 面），
 *   经 `KtorMeowSyncApi` 占位 host 重写后同端点同凭据链（cookie/`_t`/token
 *   插件链回带，与 `LyricsRepository.qqBundle` 同传输通道——encoded apiName
 *   保 '/'）；非 2xx 经传输层 ApiException 由 runCatching 归一 null，
 *   与原 `!isSuccessful → null` 同口径。下载侧调用以
 *   `exemptUiRequestTimeout` 豁免 `/qq/lyric` 命中的 §6.4b 20s
 *   requestTimeout 硬顶（基线裸 OkHttp 径无总时限覆写、无 callTimeout——
 *   现留 socket 30s 档+引擎级 callTimeout 兜底）；缺 base 仍先抛
 *   `NO_SERVER_URL`（基线 `base()` 首句同语义）。
 *
 * 取舍备注：
 * - Track 凭据内存化（manager `trackRefs`）+ `downloads.trackJson` 持久化
 *   （F-01/R1：worker 摘头回填后 track!=null 走完整解析）；凭据仍缺席时
 *   仅凭 id 前缀解析——`bv_`/`yt_`/`qq_`/`file_` id 自带最小凭据；缺
 *   `page`/`mmid` 用缺省值（§8.6 同口径）。
 * - 网易数字 id 走 `song_url` 单曲懒请求（服务端 30/min 限流，禁批量），
 *   `isPlayable` 判定链与 §4.5/§8.6 一致：试听/解锁失败 → 同曲 provider
 *   回退 → 降档 192000 重试一次 → 抛 `DownloadUnplayableException`。
 * - 歌词链顶为手选绑定覆盖层（`GET /lyric/manual`——服务端
 *   file-downloader 下载相位与播放链 `bundle()` 链顶同口径：用户点名的
 *   词是终审，压过全部自动词源；未绑 404/空槽/读故障归 null 放行级联）；
 *   `file_` 歌词走 `kind=lyrics` 工件端点；`qq_` 走 `{base}/qq/lyric`
 *   （响应复用 `QqLyricResponse` 模型，占位词归缺词——服务端对 qq
 *   合成包过 `neteaseLyricOf` 同口径；播放侧 `qqBundle` 不做判定，
 *   与 web `getQQLyric` 一致）；网易系 `lyric → lyric_new →
 *   external` 级联（两级均过 `neteaseLyricBody` 归一——nolyric/
 *   uncollected/占位词归缺词）；`bv_/yt_` 仅 external 链（track 缺失则跳过，
 *   检索喂料与播放链 `lyricSearchFeedOf` 同口径——无 "未知艺术家" 哨兵）。
 */
class ApiDownloadPlanResolver(
    private val api: MeowSyncApi,
    private val music: MusicRepository,
    private val serverUrlProvider: ServerUrlProvider,
    private val settings: SettingsRepository,
    private val json: Json,
    private val prober: ServerArtifactProber,
) : DownloadPlanResolver {

    private fun base(): HttpUrlBuilder =
        serverUrlProvider.currentHttpUrlString()?.let(::platformHttpUrlBuilder)
            ?: throw DownloadUnplayableException("NO_SERVER_URL", "")

    override suspend fun audioUrl(trackId: String, track: Track?): AudioPlan {
        // S3-1 单快照（F-03/R1，对齐 StreamUrlResolver.resolve 顶层口径）：
        // br 与 base 顶层各取一次贯穿全链签名——解析中途切档/切服不产混搭
        // 组合（如 prefer=best 搭 br=192000、回退端点指向新 base 而
        // song_url 打旧服）。base 缺失全分支统一前置 NO_SERVER_URL（对齐
        // 试听腿 SERVER_NOT_CONFIGURED 前置语义；file_/bv_/yt_/qq_ 旧口径
        // 同抛，仅 netease 支原在 song_url 后经 absolutize 归 BAD_URL/传输
        // 错——前置化提前失败且归因更准）。br 仅 netease/qq 支相关，其余
        // id 置 0 不读设置（同试听腿 qualityBitRate 口径）。
        val br = if (NETEASE_ID_RE.matches(trackId) || QQ_TRACK_ID_RE.matches(trackId)) {
            settings.audioQuality.first()
        } else {
            0
        }
        val base = serverUrlProvider.currentHttpUrlString()?.let(::platformHttpUrlBuilder)
            ?: throw DownloadUnplayableException("NO_SERVER_URL", trackId)

        // 服务端已下载工件短路（local-file-shortcut，DOWNLOAD_STRICT 腿——
        // srcTag 血缘取证不全不供工件）：Ready 恒携 ETag → /file 终链 +
        // art:<etag> 桶；Absent → 原链逐位不变（探测失败不升级终败）
        val resumeScope = "${base.build()}|$br"
        val verdict = prober.probe(trackId, ServerArtifactProber.ArtifactProbeMode.DOWNLOAD_STRICT)
        if (verdict is ServerArtifactProber.ArtifactVerdict.Ready && verdict.etag != null) {
            return AudioPlan(
                url = base.addPathSegments("downloads/songs")
                    .addPathSegment(trackId)
                    .addPathSegment("file")
                    .addQueryParameter("playlistId", verdict.audioPlaylistId.toString())
                    .addQueryParameter("kind", "audio")
                    .build(),
                srcTag = "${AudioPlan.TAG_ART_PREFIX}${verdict.etag}",
                resumeScope = resumeScope,
            )
        }

        return (when {
            FILE_TRACK_ID_RE.matches(trackId) -> AudioPlan(
                url = base
                    .addPathSegments("downloads/songs")
                    .addPathSegment(trackId)
                    .addPathSegment("file")
                    .addQueryParameter("playlistId", "local_uploads")
                    .addQueryParameter("kind", "audio")
                    .build(),
                srcTag = fileUploadSrcTag(trackId),
            )

            BV_TRACK_ID_RE.matches(trackId) -> {
                val m = BV_TRACK_ID_RE.find(trackId)!!
                val bvid = track?.bilibili?.bvid ?: m.groupValues[1]
                val p = track?.bilibili?.page ?: m.groupValues[2].toIntOrNull() ?: 1
                AudioPlan(
                    url = base.addPathSegments("bilibili/stream")
                        .addQueryParameter("bvid", bvid)
                        .addQueryParameter("p", p.toString())
                        .addQueryParameter("kind", "audio")
                        .build(),
                    srcTag = AudioPlan.TAG_NET,
                )
            }

            YT_TRACK_ID_RE.matches(trackId) -> {
                val vid = track?.youtube?.videoId
                    ?: YT_TRACK_ID_RE.find(trackId)!!.groupValues[1]
                AudioPlan(
                    url = base.addPathSegments("youtube/stream")
                        .addQueryParameter("v", vid)
                        .addQueryParameter("kind", "audio")
                        .build(),
                    srcTag = AudioPlan.TAG_NET,
                )
            }

            QQ_TRACK_ID_RE.matches(trackId) ->
                AudioPlan(qqStreamUrl(trackId, track, base, br), AudioPlan.TAG_NET)

            NETEASE_ID_RE.matches(trackId) ->
                AudioPlan(resolveNetease(trackId, track, base, br), AudioPlan.TAG_NET)

            else -> throw DownloadUnplayableException("UNSUPPORTED_ID", trackId)
        }).copy(resumeScope = resumeScope)
    }

    /**
     * file_ 上传曲血缘桶（U4b）——`up:<etag>`：HEAD local_uploads 工件取
     * ETag 原文；缺席/传输败 → `"up:none"` 常量桶。如实口径：`up:none`
     * 只保证「连败幂等」——前后同败同桶不误清 `.part`（退回升级前
     * 「同桶续传」语义）；代价是连败窗内真换文件不可辨——重上传缺口
     * 在该窗内仍残留，不声称收口。HEAD 恢复取到真 ETag 后与
     * `up:none`/旧 `up:<etag>` 恒异桶 → 清档重下（保守向：含未换文件
     * 的偶发误清，代价仅重下，不拼错工件）。
     */
    private suspend fun fileUploadSrcTag(trackId: String): String {
        val etag = try {
            api.headSongArtifact(trackId, "local_uploads", ServerArtifactProber.KIND_AUDIO)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        }
        return "${AudioPlan.TAG_UP_PREFIX}${etag ?: "none"}"
    }

    /**
     * qq 取流腿闸（与 `StreamUrlResolver` qq 分支逐字同口径，对齐 web
     * usePlayer.js:qqUseNetease）——QQ 上游关停匿名取流：`neteaseId` 词源
     * 绑定且「明确未登录」（`qqLoggedIn==false`）时不烧必死匿名腿，改走
     * 网易 `song_url` 支（[resolveNetease] 全链——absolutize/回退/降档同
     * 数字 id 口径）；否则保留 `/qq/stream` 原路径（服务端 unlock/凭据仍
     * 可播）。
     *
     * [allowNeteaseLeg] 环回闸：`providerFallbackUrl` 的 qq 凭据回退调入时
     * 必须置 `false`——否则 `resolveNetease → providerFallbackUrl →
     * qqStreamUrl → resolveNetease` 对「qq+neteaseId 双绑」曲无限递归。
     */
    private suspend fun qqStreamUrl(
        trackId: String,
        track: Track?,
        base: HttpUrlBuilder,
        br: Int,
        allowNeteaseLeg: Boolean = true,
    ): String {
        val boundNeteaseId = track?.neteaseId?.takeIf { it.isNotBlank() }
        if (allowNeteaseLeg && boundNeteaseId != null && !settings.qqLoggedIn.first()) {
            return resolveNetease(boundNeteaseId, track, base, br)
        }
        val mid = track?.qq?.mid ?: QQ_TRACK_ID_RE.find(trackId)!!.groupValues[1]
        val builder = base.addPathSegments("qq/stream")
            .addQueryParameter("mid", mid)
        track?.qq?.mediaMid?.let { builder.addQueryParameter("mmid", it) }
        // §8.6 prefer=best 映射高音质档（F-03：读顶层快照 br，同试听腿
        // preferBest(br)——解析中途切档不混搭进本链）
        if (br == SettingsRepository.QUALITY_HIGH) {
            builder.addQueryParameter("prefer", "best")
        }
        return builder.build()
    }

    private suspend fun resolveNetease(
        trackId: String,
        track: Track?,
        base: HttpUrlBuilder,
        br: Int,
    ): String {
        val item = music.songUrl(listOf(trackId), br).firstOrNull { it.id == trackId }
            ?: throw DownloadUnplayableException("NOT_FOUND", trackId)
        if (item.isPlayable()) return absolutize(item.url!!, trackId)
        // §8.6 回退：同曲其他 provider 凭据
        providerFallbackUrl(track, base, br)?.let { return it }
        // §8.6 回退：降档 192000 再试一次
        if (br != SettingsRepository.QUALITY_STANDARD) {
            val retry = music.songUrl(listOf(trackId), SettingsRepository.QUALITY_STANDARD)
                .firstOrNull { it.id == trackId }
            if (retry?.isPlayable() == true) return absolutize(retry.url!!, trackId)
        }
        throw DownloadUnplayableException(
            // F-02/R1：分类谓词归一共享 `isTrialLike`——时长启发式与试听腿
            // 同归 TRIAL_ONLY（原仅 freeTrialInfo 半截判据致两腿归因互斥）
            if (item.isTrialLike()) "TRIAL_ONLY" else "UNLOCK_FAILED",
            trackId,
        )
    }

    private fun absolutize(url: String, trackId: String): String =
        serverUrlProvider.absoluteUrl(url)
            ?: throw DownloadUnplayableException("BAD_URL", trackId)

    /** 同曲 provider 凭据回退链（§8.6 track.bilibili/youtube/qq → 对应 stream 端点） */
    private suspend fun providerFallbackUrl(
        track: Track?,
        base: HttpUrlBuilder,
        br: Int,
    ): String? = when {
        track?.bilibili?.bvid != null -> base
            .addPathSegments("bilibili/stream")
            .addQueryParameter("bvid", track.bilibili.bvid)
            .addQueryParameter("p", (track.bilibili.page ?: 1).toString())
            .addQueryParameter("kind", "audio")
            .build()

        track?.youtube?.videoId != null -> base
            .addPathSegments("youtube/stream")
            .addQueryParameter("v", track.youtube.videoId)
            .addQueryParameter("kind", "audio")
            .build()

        // 环回闸：qq 凭据回退腿只产端点链——再进网易腿会递归回 resolveNetease
        track?.qq?.mid != null -> qqStreamUrl(track.id, track, base, br, allowNeteaseLeg = false)

        else -> null
    }

    override suspend fun coverArtifact(track: Track?): RemoteArtifact? {
        track ?: return null
        if (track.file != null || FILE_TRACK_ID_RE.matches(track.id)) {
            if (track.file?.hasCover != true) return null
            val base = serverUrlProvider.currentHttpUrlString()
                ?.let(::platformHttpUrlBuilder) ?: return null
            return RemoteArtifact.Url(
                base.addPathSegments("downloads/songs")
                    .addPathSegment(track.id)
                    .addPathSegment("file")
                    .addQueryParameter("playlistId", "local_uploads")
                    .addQueryParameter("kind", "cover")
                    .apply {
                        track.file.coverV?.let { addQueryParameter("v", it.toString()) }
                    }
                    .build(),
            )
        }
        // 下载取原图（非 §8.7 缩略档）；http→https 混合内容规避同口径。
        // 远程封面经 img-proxy 代取——ytimg 等图床直连会裂图，与 coverUrl 默认
        // proxied 同口径/同白名单；白名单外 host 归 null=跳过封面侧车（有 base
        // 时不放设备直连源站），无 base 原样透传维持旧直连行为
        val raw = track.picUrl ?: track.albumOrNull?.picUrl ?: return null
        val direct = if (raw.startsWith("http://")) "https://" + raw.removePrefix("http://") else raw
        return proxiedCoverUrl(direct, serverUrlProvider)
            ?.let { RemoteArtifact.Url(it) }
    }

    override suspend fun lyricsArtifact(trackId: String, track: Track?): RemoteArtifact? {
        // 手选绑定覆盖层置顶（服务端 file-downloader 下载相位 + 播放链
        // bundle() 链顶同口径）：song_lyric_manual 有行即终态——压过 file_
        // 工件/QQ/网易/外源级联全部自动词源；404/空槽/读故障归 null 放行
        // 级联（覆盖层永不锁死词载主链）。id 形态闸在服务端 SONG_ID_RES，
        // 本地不预判——全 trackId 一律先查
        manualLyricArtifact(trackId)?.let { return it }
        return when {
            FILE_TRACK_ID_RE.matches(trackId) -> {
                serverUrlProvider.currentHttpUrlString()
                    ?.let(::platformHttpUrlBuilder)?.let { base ->
                        RemoteArtifact.Url(
                            base.addPathSegments("downloads/songs")
                                .addPathSegment(trackId)
                                .addPathSegment("file")
                                .addQueryParameter("playlistId", "local_uploads")
                                .addQueryParameter("kind", "lyrics")
                                .build(),
                        )
                    }
            }

            QQ_TRACK_ID_RE.matches(trackId) -> qqLyrics(trackId, track)

            NETEASE_ID_RE.matches(trackId) -> neteaseLyrics(trackId, track)

            else -> externalLyrics(trackId, track)    // bv_/yt_ 等仅 external 链
        }
    }

    /**
     * `GET /lyric/manual` 手选绑定读口（与 `LyricsRepository.manualHitOrNull`
     * 同归一口径——本处无提示账副作用）：hit 的 `lrc`/`plain` 非空即产
     * [RemoteArtifact.Text]（lrc 优先，纯文本绑定取 plain）；HTTP 404、
     * 体 code 非 200、两槽皆空、读故障一律归 null 放行自动级联；
     * CE 照常外抛（下载相位取消语义不吞）。
     */
    private suspend fun manualLyricArtifact(trackId: String): RemoteArtifact? {
        val hit = try {
            apiCall(json) { api.manualLyric(trackId) }
                .takeIf { it.code == 200 }?.resolvedHit
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        } ?: return null
        val text = hit.lrc?.takeIf { it.isNotBlank() }
            ?: hit.plain?.takeIf { it.isNotBlank() } ?: return null
        return RemoteArtifact.Text(text)
    }

    /**
     * `{base}/qq/lyric?mid=`——端点不在 `MeowSyncApi` 命名面，走
     * `api.neteaseApi` 动态代理通道（与 `LyricsRepository.qqBundle` 同传输
     * 通道——encoded apiName 保 '/'，占位 host 重写+cookie/`_t`/token 插件链
     * 同口径回带；但无 `apiCall`/`unwrap200` 信封断言——裸 JsonObject 直解，
     * 与两端旧 resolver 裸解码口径一致，`code!=200` 带载荷的畸形态下与
     * qqBundle 分叉；android 原裸 OkHttp 直调同端点同凭据链，P1 归一本径）。
     * 非 2xx 经传输层 ApiException 由 runCatching 归一 null。
     * 超时口径：本径为下载侧侧车取数（非 UI 直等）——`exemptUiRequestTimeout`
     * 豁免 `/qq/lyric` 命中的 §6.4b 20s requestTimeout 硬顶，恢复裸 OkHttp
     * 基线「仅 socket 档、无单请求总时限」语义（UI 侧 `qqBundle` 同路径调用
     * 不置位、保持 20s 档）；socket 30s 档与引擎级 callTimeout 兜底不变。
     * 缺 base 先抛 `NO_SERVER_URL`（基线 `base()` 首句同语义——实际不可达：
     * `audioUrl` 先行抛、上游 `fetchLyrics` catch-all 记备注兜底，仅 TOCTOU
     * 边角；产物弃用——本径不经 URL 构建）。
     */
    private suspend fun qqLyrics(trackId: String, track: Track?): RemoteArtifact? {
        val mid = track?.qq?.mid
            ?: QQ_TRACK_ID_RE.find(trackId)?.groupValues?.get(1)
            ?: return null
        base()    // 缺 base 前置抛 NO_SERVER_URL（基线同位语义；builder 产物弃用）
        val resp = try {
            api.neteaseApi(
                "qq/lyric",
                mapOf("mid" to mid),
                exemptUiRequestTimeout = true,
            ).let { json.decodeFromJsonElement(QqLyricResponse.serializer(), it) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        } ?: return null
        // 占位词归缺词：服务端 file-downloader 对 qq 合成包过 neteaseLyricOf
        //（含 isInstrumentalPlaceholder 判定）——「纯音乐，请欣赏」占位稿
        // 不落工件，归 neteaseId 嫁接/external 级联。只限下载侧：播放链
        // qqBundle 不做占位判定，与 web getQQLyric 同口径（占位稿照常播）。
        val lrc = resp.lyric?.takeIf { it.isNotBlank() && !isInstrumentalPlaceholder(it) }
        if (lrc != null) {
            // lyric 非空 → 主词+trans 合并落盘（与服务端 mergeLrcLayers
            // 同形态——播放侧 parseMergedLrc 折叠回双语行）
            return RemoteArtifact.Text(
                mergeLrcText(lrc, resp.trans?.ifBlank { null }),
            )
        }
        // lyric 空 → 服务端 file-downloader 同口径：trans 不作主词（无词即无
        // 工件——播放侧在线链本就以 mergeTranslations 合 trans，不存在「只有
        // 译文没有原词」的落盘形态）；neteaseId 词源嫁接（neteaseLyrics 内含
        // lyric/lyric_new/external 全链）→ external 兜底 → null
        val graftId = track?.neteaseId?.takeIf { NETEASE_ID_RE.matches(it) }
        return graftId?.let { neteaseLyrics(it, track) }
            ?: externalLyrics(trackId, track)
    }

    /**
     * §10.3 级联：`/lyric` → `/lyric_new` → `/lyric/external`。主词携
     * `romalrc`/`tlyric` 经 [mergeLrcText] 合并成同戳多行 LRC 落盘
     * （层序 [roma, trans]，与服务端 file-downloader `mergeLrcLayers`
     * 同序同形态）——此前只写 `lrc.lyric` 主词，已下载曲全程无译文。
     */
    private suspend fun neteaseLyrics(trackId: String, track: Track?): RemoteArtifact? {
        val primary = try {
            music.lyric(trackId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        // F4：两级均过 neteaseLyricBody 归一（nolyric/uncollected/占位词归
        // 缺词——与服务端 file-downloader neteaseLyricOf 同口径）；占位主词
        // 不透 tlyric，lrc 空即跳本级
        val body = primary?.let {
            neteaseLyricBody(it.nolyric, it.uncollected, it.lrc?.lyric, it.tlyric?.lyric)
        }
        val lrc = body?.first?.takeIf { it.isNotEmpty() }
        if (lrc != null) {
            return RemoteArtifact.Text(
                mergeLrcText(lrc, primary.romalrc?.lyric, body.second),
            )
        }
        val alt = try {
            json.decodeFromJsonElement<LyricResponse>(
                music.call("lyric_new", mapOf("id" to trackId)),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        val altBody = alt?.let {
            neteaseLyricBody(it.nolyric, it.uncollected, it.lrc?.lyric, it.tlyric?.lyric)
        }
        val altLrc = altBody?.first?.takeIf { it.isNotEmpty() }
        if (altLrc != null) {
            return RemoteArtifact.Text(
                mergeLrcText(altLrc, alt.romalrc?.lyric, altBody.second),
            )
        }
        return externalLyrics(trackId, track)
    }

    /**
     * `/lyric/external`：检索喂料走 [lyricSearchFeedOf]——provider 原标题/
     * 频道名优先（UGC 曲 name 可能是匹配名），ar 空时 artist 为空串，绝
     * 不用 `artistsText` 的 "未知艺术家" 哨兵（服务端 artistHit 硬滤会拿
     * 哨兵当真实艺人名滤完全部候选——bv_/yt_ 曲 ar 恒空，外源腿恒死）。
     * 判据与 `LyricsRepository.neteaseBundle` 的 external 支同口径：track
     * 缺席即 null（无材料可组），在场即发起——trackId 本身是服务端
     * 检索线索（yt_ 抽 videoId 走 YTM 支路），喂料空场也照常降级而非
     * 本地预杀；404/异常 → null。
     */
    private suspend fun externalLyrics(trackId: String, track: Track?): RemoteArtifact? {
        track ?: return null
        val feed = lyricSearchFeedOf(track)
        val resp = try {
            api.externalLyric(
                id = trackId,
                title = feed.title,
                artist = feed.artist,
                durationSec = feed.durationSec,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        } ?: return null
        val text = resp.lrc?.takeIf { it.isNotBlank() }
            ?: resp.plain?.takeIf { it.isNotBlank() }
        return text?.let(RemoteArtifact::Text)
    }
}
