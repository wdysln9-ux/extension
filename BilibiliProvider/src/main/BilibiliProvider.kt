package com.wdysln9ux.bilibili

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import com.fasterxml.jackson.annotation.JsonProperty
import java.net.URLEncoder

private data class BiliPlaybackResponse(
    @JsonProperty("code") val code: Int? = null,
    @JsonProperty("message") val message: String? = null,
    @JsonProperty("data") val data: BiliPlaybackData? = null
)

private data class BiliPlaybackData(
    @JsonProperty("playurl") val playurl: BiliPlayUrl? = null
)

private data class BiliPlayUrl(
    @JsonProperty("video") val video: List<BiliVideoEntry>? = null,
    @JsonProperty("audio_resource") val audioResource: List<BiliAudioEntry>? = null
)

private data class BiliVideoEntry(
    @JsonProperty("video_resource") val videoResource: BiliVideoResource? = null,
    @JsonProperty("stream_info") val streamInfo: BiliStreamInfo? = null
)

private data class BiliVideoResource(
    @JsonProperty("url") val url: String? = null,
    @JsonProperty("width") val width: Int? = null,
    @JsonProperty("height") val height: Int? = null,
    @JsonProperty("bandwidth") val bandwidth: Long? = null,
    @JsonProperty("codecs") val codecs: String? = null
)

private data class BiliStreamInfo(
    @JsonProperty("desc_words") val description: String? = null
)

private data class BiliAudioEntry(
    @JsonProperty("url") val url: String? = null,
    @JsonProperty("bandwidth") val bandwidth: Long? = null,
    @JsonProperty("codecs") val codecs: String? = null
)



private data class BiliEpisodeResponse(
    @JsonProperty("data") val data: BiliEpisodeData? = null
)

private data class BiliEpisodeData(
    @JsonProperty("sections") val sections: List<BiliEpisodeSection>? = null
)

private data class BiliEpisodeSection(
    @JsonProperty("episodes") val episodes: List<BiliEpisodeEntry>? = null
)

private data class BiliEpisodeEntry(
    @JsonProperty("episode_id") val episodeId: Long? = null,
    @JsonProperty("title_display") val titleDisplay: String? = null,
    @JsonProperty("title") val title: String? = null,
    @JsonProperty("episode_number") val episodeNumber: Int? = null,
    @JsonProperty("cover") val cover: String? = null
)

private data class BiliSubtitleResponse(
    @JsonProperty("data") val data: BiliSubtitleData? = null
)

private data class BiliSubtitleData(
    @JsonProperty("subtitles") val subtitles: List<BiliSubtitleEntry>? = null,
    @JsonProperty("video_subtitle") val videoSubtitle: List<BiliSubtitleEntry>? = null
)

private data class BiliSubtitleEntry(
    @JsonProperty("lang") val lang: String? = null,
    @JsonProperty("lang_key") val langKey: String? = null,
    @JsonProperty("url") val url: String? = null,
    @JsonProperty("ass") val ass: BiliSubtitleResource? = null,
    @JsonProperty("srt") val srt: BiliSubtitleResource? = null
)

private data class BiliSubtitleResource(
    @JsonProperty("url") val url: String? = null
)

class BilibiliProvider : MainAPI() {
    override var mainUrl = "https://www.bilibili.tv"
    override var name = "BiliBili TV"
    override var lang = "id"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val instantLinkLoading = false
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie, TvType.OVA)

    override val mainPage = mainPageOf(
        "anime" to "Anime Populer"
    )

    private val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "id-ID,id;q=0.9,en;q=0.8",
        "Referer" to "$mainUrl/id/"
    )

    private fun absolute(url: String?): String? {
        val value = url?.trim().orEmpty()
        if (value.isBlank()) return null
        return when {
            value.startsWith("http", true) -> value
            value.startsWith("//") -> "https:$value"
            value.startsWith("/") -> "$mainUrl$value"
            else -> "$mainUrl/$value"
        }
    }

    private fun cleanPlayUrl(url: String): String =
        (absolute(url) ?: url).substringBefore("?").substringBefore("#")

    private fun Document.videoCards(): List<SearchResponse> {
        val cards = select(".bstar-video-card, .video-card, .section__list__item")
        return cards.mapNotNull { card ->
            val link = card.selectFirst("a.bstar-video-card__title-text[href], a.bstar-video-card__cover-link[href], a[href*='/play/']")
                ?: return@mapNotNull null
            val href = cleanPlayUrl(link.attr("href"))
            if (!href.contains("/play/")) return@mapNotNull null
            val title = card.selectFirst(".bstar-video-card__title-text, .bstar-video-card__title, img[alt]")
                ?.let { if (it.tagName() == "img") it.attr("alt") else it.text() }
                ?.trim()?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val poster = card.selectFirst("img[src], source[srcset]")?.let {
                if (it.tagName() == "source") it.attr("srcset").substringBefore(" ") else it.attr("src")
            }?.let { absolute(it) }
            newAnimeSearchResponse(title, href, TvType.Anime) {
                posterUrl = poster
            }
        }.distinctBy { it.url }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = "$mainUrl/id/anime"
        val document = app.get(url, headers = headers).document
        val results = document.videoCards()
        return newHomePageResponse(request.name, results, false)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val keyword = URLEncoder.encode(query.trim(), "UTF-8")
        if (keyword.isBlank()) return emptyList()
        val document = app.get("$mainUrl/id/search?keyword=$keyword", headers = headers).document
        return document.videoCards()
    }

    override suspend fun quickSearch(query: String): List<SearchResponse>? = search(query)

    private fun episodeUrlFrom(url: String): String {
        val clean = cleanPlayUrl(url)
        val match = Regex("/play/(\\d+)(?:/(\\d+))?").find(clean) ?: return clean
        val mediaId = match.groupValues[1]
        val episodeId = match.groupValues.getOrNull(2).orEmpty()
        return if (episodeId.isNotBlank()) {
            "$mainUrl/id/play/$mediaId/$episodeId"
        } else {
            "$mainUrl/id/play/$mediaId"
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val playUrl = episodeUrlFrom(url)
        val document = app.get(playUrl, headers = headers).document
        val title = document.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("meta[property=og:title]")?.attr("content")
                ?.substringBefore(" HD")?.trim()
            ?: throw ErrorLoadingException("Judul BiliBili tidak ditemukan")

        val description = document.selectFirst("meta[property=og:description]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("meta[name=description]")?.attr("content")
        val poster = absolute(
            document.selectFirst("meta[property=og:image]")?.attr("content")
                ?: document.selectFirst("meta[property='og:image']")?.attr("content")
        )
        // Fetch the complete season episode index. The HTML list is retained as a
        // fallback because some older/region-specific pages expose only that markup.
        val seasonId = Regex("/play/(\\d+)").find(playUrl)?.groupValues?.getOrNull(1).orEmpty()
        val apiEpisodes = if (seasonId.isNotBlank()) runCatching {
            app.get(
                "https://api.bilibili.tv/intl/gateway/web/v2/ogv/play/episodes?season_id=$seasonId&platform=web",
                headers = mapOf("User-Agent" to headers["User-Agent"].orEmpty(), "Referer" to playUrl)
            ).parsedSafe<BiliEpisodeResponse>()?.data?.sections.orEmpty()
                .flatMap { it.episodes.orEmpty() }
                .mapNotNull { item ->
                    val id = item.episodeId?.takeIf { it > 0 } ?: return@mapNotNull null
                    val label = item.titleDisplay?.takeIf { it.isNotBlank() }
                        ?: item.title?.takeIf { it.isNotBlank() }
                        ?: "Episode"
                    val number = item.episodeNumber
                        ?: Regex("(?i)^E(\\d+)").find(label)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    newEpisode("$mainUrl/id/play/$seasonId/$id") {
                        name = label
                        episode = number
                        posterUrl = absolute(item.cover)
                    }
                }
        }.getOrDefault(emptyList()) else emptyList()

        val htmlEpisodes = document.select(".ep-item[href], a[href*='/play/$seasonId/']").mapNotNull { item ->
            val episodeUrl = absolute(item.attr("href")) ?: return@mapNotNull null
            if (!episodeUrl.contains("/play/")) return@mapNotNull null
            val label = item.text().trim().ifBlank { "Episode" }
            val number = Regex("(?i)(?:episode|ep|e)\\s*[-:]?\\s*(\\d+)")
                .find(label)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: Regex("\\d+").find(label)?.value?.toIntOrNull()
            newEpisode(episodeUrl) {
                name = label
                episode = number
            }
        }.distinctBy { it.data }

        val episodes = (apiEpisodes + htmlEpisodes).distinctBy { it.data }
            .sortedWith(compareBy<Episode> { it.episode ?: Int.MAX_VALUE }.thenBy { it.name.orEmpty() })

        val episodeList = if (episodes.isNotEmpty()) episodes else {
            val currentNumber = Regex("(?i)(?:episode|ep|e)\\s*[-:]?\\s*(\\d+)")
                .find(title)?.groupValues?.getOrNull(1)?.toIntOrNull()
            listOf(newEpisode(playUrl) {
                name = document.selectFirst(".ep-item--active")?.text()?.trim() ?: title
                episode = currentNumber
            })
        }

        return newTvSeriesLoadResponse(title, playUrl, TvType.Anime, episodeList) {
            posterUrl = poster
            this.plot = description
        }
    }

    private fun qualityFrom(text: String): Int {
        val value = Regex("(2160|1440|1080|720|480|360)").find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: return Qualities.Unknown.value
        return when {
            value >= 2160 -> Qualities.P2160.value
            value >= 1440 -> Qualities.P1440.value
            value >= 1080 -> Qualities.P1080.value
            value >= 720 -> Qualities.P720.value
            value >= 480 -> Qualities.P480.value
            value >= 360 -> Qualities.P360.value
            else -> Qualities.Unknown.value
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        var found = false
        val seen = mutableSetOf<String>()
        val referer = episodeUrlFrom(data)
        val idMatch = Regex("/play/(\\d+)(?:/(\\d+))?").find(referer)
        val mediaId = idMatch?.groupValues?.getOrNull(1).orEmpty()
        val episodeId = idMatch?.groupValues?.getOrNull(2).orEmpty()

        // BiliBili TV exposes separate public video and audio resources through its web
        // playback endpoint. CloudStream supports attaching audio-only tracks to a video link.
        if (episodeId.isNotBlank() || mediaId.isNotBlank()) {
            val query = if (episodeId.isNotBlank()) {
                "ep_id=$episodeId"
            } else {
                "aid=$mediaId"
            }
            val apiUrl = "https://api.bilibili.tv/intl/gateway/web/playurl?platform=web&$query&qn=64&type=0&device=wap&tf=0&s_locale=id_ID"
            val playbackHeaders = mapOf(
                "User-Agent" to headers["User-Agent"].orEmpty(),
                "Referer" to "$mainUrl/"
            )
            val playback = runCatching {
                app.get(apiUrl, headers = playbackHeaders).parsedSafe<BiliPlaybackResponse>()
            }.getOrNull()

            val playurl = playback?.data?.playurl
            val audioFiles = playurl?.audioResource.orEmpty().mapNotNull { audio ->
                val audioUrl = audio.url?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                    ?: return@mapNotNull null
                newAudioFile(audioUrl) {
                    this.headers = playbackHeaders
                }
            }

            if (playback?.code == 0 && audioFiles.isNotEmpty()) {
                playurl?.video.orEmpty().forEach { entry ->
                    val resource = entry.videoResource ?: return@forEach
                    val videoUrl = resource.url?.takeIf {
                        it.startsWith("https://") || it.startsWith("http://")
                    } ?: return@forEach
                    if (!seen.add(videoUrl)) return@forEach

                    val qualityLabel = entry.streamInfo?.description.orEmpty()
                    val quality = qualityFrom(
                        qualityLabel.ifBlank { "${resource.height ?: 0}p" }
                    )
                    callback(newExtractorLink(name, "BiliBili TV", videoUrl, INFER_TYPE) {
                                headers = playbackHeaders
                        this.quality = quality
                        audioTracks = audioFiles
                    })
                    found = true
                }
            }
        }

        // BiliBili TV subtitle metadata is provided by the public subtitle endpoint.
        if (episodeId.isNotBlank()) {
            val subtitleUrl = "https://api.bilibili.tv/intl/gateway/web/v2/subtitle?platform=web&s_locale=id_ID&episode_id=$episodeId"
            val subtitleData = runCatching {
                app.get(subtitleUrl, headers = mapOf(
                    "User-Agent" to headers["User-Agent"].orEmpty(),
                    "Referer" to referer
                )).parsedSafe<BiliSubtitleResponse>()?.data
            }.getOrNull()
            val subtitleEntries = (subtitleData?.subtitles.orEmpty() + subtitleData?.videoSubtitle.orEmpty())
                .distinctBy { it.langKey to (it.ass?.url ?: it.srt?.url ?: it.url) }
            val emittedSubtitles = mutableSetOf<String>()
            subtitleEntries.forEach { sub ->
                val subtitleLink = sub.ass?.url ?: sub.srt?.url ?: sub.url ?: return@forEach
                if (!emittedSubtitles.add(subtitleLink)) return@forEach
                val lang = sub.lang?.takeIf { it.isNotBlank() }
                    ?: sub.langKey?.takeIf { it.isNotBlank() }
                    ?: "Unknown"
                val extension = subtitleLink.substringBefore("?").substringAfterLast(".", "").lowercase()
                if (extension in setOf("ass", "srt", "vtt")) {
                    subtitleCallback(SubtitleFile(lang, subtitleLink))
                }
            }
        }

        val page = app.get(data, headers = headers).document

        // Keep the direct-public-HTML fallback for episodes where BiliBili exposes
        // a single muxed media URL. Protected or login-only streams are not bypassed.
        page.select("video[src], video source[src], source[src], a[href]").forEach { element ->
            val raw = when (element.tagName()) {
                "a" -> element.attr("href")
                else -> element.attr("src")
            }
            val mediaUrl = absolute(raw) ?: return@forEach
            val lower = mediaUrl.lowercase()
            if (!lower.contains(".m3u8") && !lower.contains(".mp4") && !lower.contains(".mpd")) return@forEach
            if (!seen.add(mediaUrl)) return@forEach
            callback(newExtractorLink(name, "BiliBili TV", mediaUrl, INFER_TYPE) {
                quality = qualityFrom(mediaUrl)
            })
            found = true
        }

        page.select("track[src], a[href]").forEach { element ->
            val raw = if (element.tagName() == "a") element.attr("href") else element.attr("src")
            val subtitleUrl = absolute(raw) ?: return@forEach
            val lower = subtitleUrl.lowercase()
            if (lower.endsWith(".vtt") || lower.endsWith(".srt") || lower.contains(".ass?")) {
                val lang = element.attr("srclang").ifBlank { element.text().ifBlank { "Unknown" } }
                subtitleCallback(SubtitleFile(lang, subtitleUrl))
            }
        }

        return found
    }
}
