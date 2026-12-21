package com.wdysln9ux.bilibili

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import java.net.URLEncoder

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
        // The public play page contains the season navigation as .ep-item links.
        // Keep the full media/episode IDs; reducing these URLs to the media ID loses
        // the selected episode and previously resulted in an empty episode list.
        val episodes = document.select(".ep-item[href]").mapNotNull { item ->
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

        val episodeList = if (episodes.isNotEmpty()) {
            episodes
        } else {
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
        val page = app.get(data, headers = headers).document
        var found = false
        val seen = mutableSetOf<String>()

        // Use only media URLs exposed directly in the public HTML. No DRM or private API bypass.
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
                referer = "$mainUrl/"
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
