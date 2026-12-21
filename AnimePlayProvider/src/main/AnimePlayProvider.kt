package com.wdysln9ux.animeplay

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLEncoder

class AnimePlayProvider : MainAPI() {
    override var mainUrl = "https://anime-play.id"
    override var name = "AnimePlay"
    override var lang = "id"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val instantLinkLoading = false
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie, TvType.OVA)

    override val mainPage = mainPageOf(
        "updated" to "Terbaru",
        "popular" to "Populer",
        "ongoing" to "Sedang Tayang",
        "completed" to "Tamat"
    )

    private val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Referer" to "$mainUrl/"
    )

    private val adultTerms = Regex(
        """(?i)(^|[^a-z])(hentai|erotica|ecchi|porn(?:ography)?|adult[- ]only|18\+)([^a-z]|$)"""
    )

    private fun isAdult(title: String, genres: List<String> = emptyList()): Boolean {
        if (adultTerms.containsMatchIn(title)) return true
        return genres.any { genre ->
            genre.trim().lowercase() in setOf("ecchi", "erotica", "hentai", "adult", "adult-only", "adult only")
        }
    }

    private fun absolute(url: String?): String? {
        val value = url?.trim().orEmpty()
        if (value.isBlank()) return null
        return when {
            value.startsWith("http", true) -> value
            value.startsWith("//") -> "https:$value"
            else -> mainUrl + (if (value.startsWith("/")) "" else "/") + value
        }
    }

    private fun Document.animeCards(): List<SearchResponse> {
        return select("article.anime-card").mapNotNull { card ->
            val title = card.selectFirst("a.card-title")?.text()?.trim()
                ?: card.selectFirst("a.poster-link")?.attr("aria-label")
                    ?.removePrefix("Detail ")?.trim()
                ?: return@mapNotNull null
            if (isAdult(title)) return@mapNotNull null
            val href = card.selectFirst("a.poster-link")?.attr("href")
                ?: card.selectFirst("a.card-title")?.attr("href")
                ?: return@mapNotNull null
            val poster = absolute(card.selectFirst("img")?.let {
                it.absUrl("src").takeIf(String::isNotBlank) ?: it.attr("src")
            })
            val typeText = card.select(".card-meta").text().lowercase()
            val type = when {
                typeText.contains("movie") || typeText.contains("film") -> TvType.AnimeMovie
                typeText.contains("ova") -> TvType.OVA
                else -> TvType.Anime
            }
            newAnimeSearchResponse(title, absolute(href) ?: href, type) {
                posterUrl = poster
            }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val section = request.data.lowercase()
        val url = when (section) {
            "popular" -> "$mainUrl/anime?sort=popular&page=$page"
            "ongoing" -> "$mainUrl/anime?status=ongoing&sort=updated&page=$page"
            "completed" -> "$mainUrl/anime?status=completed&sort=updated&page=$page"
            else -> "$mainUrl/anime?sort=updated&page=$page"
        }
        val document = app.get(url, headers = headers).document
        val results = document.animeCards()
        val hasNext = document.selectFirst("a[rel=next], a[aria-label*=Berikutnya], .pagination a[href*=page]")
            ?.let { true } ?: false
        return newHomePageResponse(request.name, results, hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val clean = query.trim()
        if (clean.isBlank()) return emptyList()
        val url = "$mainUrl/anime?q=" + URLEncoder.encode(clean, "UTF-8")
        return app.get(url, headers = headers).document.animeCards()
    }

    override suspend fun quickSearch(query: String): List<SearchResponse>? = search(query)

    private fun pageType(document: Document): TvType {
        val typeLink = document.selectFirst(".detail-badges a[href*='/type/'], .detail-facts a[href*='/type/']")
            ?.attr("href").orEmpty().lowercase()
        val typeText = document.select(".detail-badges, .detail-facts").text().lowercase()
        return when {
            typeLink.contains("movie") || typeText.contains("movie") -> TvType.AnimeMovie
            typeText.contains("ova") || typeLink.contains("ova") -> TvType.OVA
            else -> TvType.Anime
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val pageUrl = url.substringBefore("#")
        val document = app.get(pageUrl, headers = headers).document
        val title = document.selectFirst(".detail-main h1")?.text()?.trim()
            ?: document.selectFirst("h1")?.text()?.trim()
            ?: throw ErrorLoadingException("Judul AnimePlay tidak ditemukan")

        val genres = document.select(".detail-genres a").map { it.text().trim() }.filter { it.isNotBlank() }
        if (isAdult(title, genres)) {
            throw ErrorLoadingException("Judul ini tidak tersedia karena termasuk kategori dewasa")
        }

        val poster = absolute(document.selectFirst("img.detail-poster")?.attr("src"))
        val plot = document.selectFirst(".synopsis")?.text()?.trim()
        val type = pageType(document)
        val episodes = document.select(".episode-list a[href]").mapNotNull { item ->
            val episodeUrl = absolute(item.attr("href")) ?: return@mapNotNull null
            val episodeTitle = item.selectFirst(".ep-info > span")?.text()?.trim()
                ?: item.attr("aria-label").ifBlank { item.attr("title") }
            if (episodeTitle.isBlank()) return@mapNotNull null
            val number = item.selectFirst(".ep-number")?.text()?.trim()?.toIntOrNull()
                ?: Regex("""(?i)episode\s*(\d+)""").find(episodeTitle)?.groupValues?.getOrNull(1)?.toIntOrNull()
            newEpisode(episodeUrl) {
                name = episodeTitle
                episode = number
            }
        }

        if (episodes.isNotEmpty()) {
            return newTvSeriesLoadResponse(title, pageUrl, type, episodes) {
                posterUrl = poster
                this.plot = plot
            }
        }
        return newAnimeLoadResponse(title, pageUrl, type) {
            posterUrl = poster
            this.plot = plot
            tags = genres
        }
    }

    private fun extractMediaObject(document: Document): JsonObject? {
        // Next.js streams page data as escaped JSON inside self.__next_f.push().
        val scriptText = document.select("script").joinToString("\n") { it.data() }
            .replace("\\\"", "\"")
            .replace("\\n", "\n")
        val marker = "\"media\":{"
        val start = scriptText.lastIndexOf(marker)
        if (start < 0) return null
        val objectStart = start + marker.length - 1
        var depth = 0
        var inString = false
        var escaped = false
        for (index in objectStart until scriptText.length) {
            val char = scriptText[index]
            if (inString) {
                if (escaped) escaped = false
                else if (char == '\\') escaped = true
                else if (char == '"') inString = false
            } else {
                when (char) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return runCatching {
                                JsonParser.parseString(scriptText.substring(objectStart, index + 1)).asJsonObject
                            }.getOrNull()
                        }
                    }
                }
            }
        }
        return null
    }

    private fun qualityValue(value: String): Int {
        val quality = Regex("""(\d{3,4})p""", RegexOption.IGNORE_CASE)
            .find(value)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: return Qualities.Unknown.value
        return when {
            quality >= 2160 -> Qualities.P2160.value
            quality >= 1440 -> Qualities.P1440.value
            quality >= 1080 -> Qualities.P1080.value
            quality >= 720 -> Qualities.P720.value
            quality >= 480 -> Qualities.P480.value
            quality >= 360 -> Qualities.P360.value
            else -> Qualities.Unknown.value
        }
    }

    private fun isDirectMedia(url: String): Boolean =
        url.matches(Regex("""(?i)^https?://.+\.(m3u8|mp4|mpd)(\?.*)?$"""))

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val document = app.get(data, headers = headers).document
        val media = extractMediaObject(document) ?: return false
        val streams = media.getAsJsonArray("streams") ?: return false
        var found = false
        val seen = mutableSetOf<String>()

        for (item in streams) {
            if (!item.isJsonObject) continue
            val stream = item.asJsonObject
            val label = stream.get("label")?.asString?.trim().orEmpty()
            val quality = stream.get("quality")?.asString?.trim().orEmpty()
            val mode = stream.get("mode")?.asString?.trim()?.lowercase().orEmpty()
            val streamUrl = stream.get("url")?.asString?.trim().orEmpty()
            if (label.isBlank() || streamUrl.isBlank() || !streamUrl.startsWith("http")) continue
            if (!seen.add(streamUrl)) continue

            val displayName = "AnimePlay • $label • $quality"
            if (mode == "video" || isDirectMedia(streamUrl)) {
                callback(newExtractorLink(name, displayName, streamUrl, INFER_TYPE) {
                    this.referer = "$mainUrl/"
                    this.quality = qualityValue(quality)
                })
                found = true
            } else if (mode == "embed") {
                runCatching {
                    loadExtractor(streamUrl, "$mainUrl/", subtitleCallback) { link ->
                        if (seen.add(link.url)) {
                            callback(link)
                            found = true
                        }
                    }
                }
            }
        }
        return found
    }
}
