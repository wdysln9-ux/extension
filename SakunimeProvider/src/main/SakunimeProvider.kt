package com.wdysln9ux.sakunime

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import org.jsoup.nodes.Document
import java.net.URI
import java.net.URLEncoder

class SakunimeProvider : MainAPI() {
    override var mainUrl = "https://sakunime.com"
    override var name = "Sakunime"
    override var lang = "id"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val instantLinkLoading = false
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie, TvType.OVA)

    override val mainPage = mainPageOf(
        "$mainUrl/anime/" to "Semua Anime",
        "$mainUrl/anime/ongoing/" to "Ongoing",
        "$mainUrl/anime/completed/" to "Completed"
    )

    private val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
        "Accept-Language" to "id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7",
        "Referer" to "$mainUrl/"
    )

    private fun absolute(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isBlank() || value == "#" ||
            value.startsWith("javascript:", true) ||
            value.startsWith("data:", true) ||
            value.startsWith("mailto:", true)
        ) return null

        return try {
            val resolved = URI(mainUrl).resolve(value)
            if (resolved.scheme !in listOf("http", "https")) null else resolved.toString()
        } catch (_: Exception) {
            null
        }
    }

    private fun isSakunimeUrl(url: String): Boolean {
        return try {
            URI(url).host.equals(URI(mainUrl).host, ignoreCase = true)
        } catch (_: Exception) {
            false
        }
    }

    // Sakunime sekarang memakai ID seperti sm~slug dan si~angka pada URL detail.
    private fun animeUrl(raw: String?): String? {
        val url = absolute(raw) ?: return null
        if (!isSakunimeUrl(url)) return null

        return try {
            val path = URI(url).path.trimEnd('/')
            val parts = path.split('/').filter { it.isNotBlank() }
            if (parts.size == 2 && parts[0].equals("anime", true)) url.substringBefore('#')
            else null
        } catch (_: Exception) {
            null
        }
    }

    // URL episode Sakunime memakai /watch/ dan dapat memiliki beberapa segmen ID.
    private fun watchUrl(raw: String?): String? {
        val url = absolute(raw) ?: return null
        if (!isSakunimeUrl(url)) return null

        return try {
            if (URI(url).path.startsWith("/watch/")) url.substringBefore('#') else null
        } catch (_: Exception) {
            null
        }
    }

    private fun imageUrl(element: Element?): String? {
        if (element == null) return null
        val raw = listOf(
            "data-src", "data-lazy-src", "data-original", "data-original-src",
            "data-lazy", "src"
        ).asSequence()
            .map { element.attr(it).trim() }
            .firstOrNull { it.isNotBlank() && !it.startsWith("data:", true) }

        if (!raw.isNullOrBlank()) return absolute(raw)

        val style = element.attr("style")
        val background = Regex("""url\(['"]?([^'")]+)['"]?\)""", RegexOption.IGNORE_CASE)
            .find(style)?.groupValues?.getOrNull(1)
        return absolute(background)
    }

    private fun cleanTitle(value: String?): String {
        return value.orEmpty()
            .replace(Regex("""\s+"""), " ")
            .replace(Regex("""(?i)\s*(subtitle indonesia|sub indo)\s*$"""), "")
            .trim()
    }

    private fun parseCard(anchor: Element): SearchResponse? {
        val detailUrl = animeUrl(anchor.attr("href")) ?: return null
        val card = anchor.parents().firstOrNull {
            it.hasClass("acard") || it.hasClass("sresult")
        } ?: anchor

        // Beranda memakai .acard-title, sedangkan hasil pencarian memakai
        // .sresult-title. Jangan memakai attr() kosong sebagai fallback,
        // karena Jsoup mengembalikan string kosong (bukan null).
        val image = card.selectFirst("img.acard-poster")
            ?: card.selectFirst(".sresult-poster img")
            ?: card.selectFirst("img")
        val title = cleanTitle(
            card.selectFirst(".acard-title")?.text()?.takeIf { it.isNotBlank() }
                ?: card.selectFirst(".sresult-title")?.text()?.takeIf { it.isNotBlank() }
                ?: card.attr("data-title").takeIf { it.isNotBlank() }
                ?: image?.attr("data-title")?.takeIf { it.isNotBlank() }
                ?: image?.attr("alt")?.takeIf { it.isNotBlank() }
                ?: anchor.attr("title").takeIf { it.isNotBlank() }
                ?: anchor.text()
        )
        if (title.isBlank()) return null

        val poster = imageUrl(image)
        val cardText = card.text()
        val type = if (cardText.contains("ANIME MOVIE", true) || title.contains("movie", true)) {
            TvType.AnimeMovie
        } else {
            TvType.Anime
        }

        return newAnimeSearchResponse(title, detailUrl, type) {
            posterUrl = poster
        }
    }

    private fun parseListing(document: Document): List<SearchResponse> {
        val results = linkedMapOf<String, SearchResponse>()

        // Kartu anime aktual memakai <a class="acard" href="/anime/...">.
        document.select("a.acard[href], a.sresult[href], a[href*='/anime/']").forEach { anchor ->
            val result = parseCard(anchor) ?: return@forEach
            results.putIfAbsent(result.url, result)
        }

        // Beberapa section memakai data-anime atau data-href pada kartu.
        document.select("[data-href], [data-url]").forEach { element ->
            val raw = element.attr("data-href").ifBlank { element.attr("data-url") }
            val detailUrl = animeUrl(raw) ?: return@forEach
            val card = element.parents().firstOrNull {
                it.hasClass("acard") || it.hasClass("sresult")
            } ?: element
            val image = card.selectFirst("img.acard-poster")
                ?: card.selectFirst(".sresult-poster img")
                ?: card.selectFirst("img")
            val title = cleanTitle(
                card.selectFirst(".acard-title")?.text()?.takeIf { it.isNotBlank() }
                    ?: card.selectFirst(".sresult-title")?.text()?.takeIf { it.isNotBlank() }
                    ?: element.attr("data-title").takeIf { it.isNotBlank() }
                    ?: element.attr("data-name").takeIf { it.isNotBlank() }
                    ?: image?.attr("data-title")?.takeIf { it.isNotBlank() }
                    ?: image?.attr("alt")?.takeIf { it.isNotBlank() }
            )
            if (title.isBlank()) return@forEach

            val poster = imageUrl(image)
            results.putIfAbsent(detailUrl, newAnimeSearchResponse(title, detailUrl, TvType.Anime) {
                posterUrl = poster
            })
        }

        return results.values.toList()
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val baseUrl = request.data.ifBlank { "$mainUrl/anime/" }.trimEnd('/')
        val pageUrl = if (page <= 1) "$baseUrl/" else "$baseUrl/$page/"
        val document = app.get(pageUrl, headers = headers).document
        val results = parseListing(document)
        val hasNext = document.select(".pagination a[href], a.page-btn[href]").isNotEmpty()

        return newHomePageResponse(request.name, results, hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")
        val document = app.get("$mainUrl/search/$encoded/", headers = headers).document
        return parseListing(document)
    }

    override suspend fun load(url: String): LoadResponse {
        val pageUrl = animeUrl(url) ?: throw ErrorLoadingException("URL anime Sakunime tidak valid")
        val document = app.get(pageUrl, headers = headers).document

        val title = cleanTitle(
            document.selectFirst("h1.tp-title")?.text()
                ?: document.selectFirst("meta[property=og:title]")?.attr("content")
                ?: document.title().substringBefore("|").substringBefore("- Sakunime")
        )
        if (title.isBlank()) throw ErrorLoadingException("Judul anime tidak ditemukan")

        val poster = absolute(
            document.selectFirst("meta[property=og:image]")?.attr("content")
                ?: document.selectFirst("meta[name=twitter:image]")?.attr("content")
        ) ?: imageUrl(
            document.selectFirst(".tp-poster img, .tp-cover img, .tp-side img, .tp-hero img")
                ?: document.selectFirst("img")
        )

        val plot = (
            document.selectFirst("#tpSynopsis")?.text()
                ?: document.selectFirst(".tp-synopsis")?.text()
                ?: document.selectFirst("meta[name=description]")?.attr("content")
        )?.let(::cleanTitle)?.takeIf { it.isNotBlank() }

        val typeLabel = document.select(".tp-info-row").firstOrNull {
            it.selectFirst("span")?.text()?.equals("Tipe", true) == true
        }?.selectFirst("b")?.text().orEmpty()

        val episodes = document.select(".tp-eplist a.tp-ep[href], a.tp-ep[href]")
            .mapNotNull { anchor ->
                val episodeLink = watchUrl(anchor.attr("href")) ?: return@mapNotNull null
                val numberText = anchor.selectFirst(".tp-ep-num")?.text()
                    ?: anchor.attr("data-ep-key")
                    ?: anchor.text()
                val number = Regex("""\d+(?:\.\d+)?""").find(numberText)
                    ?.value?.toDoubleOrNull()?.toInt()
                    ?: return@mapNotNull null
                val episodeTitle = cleanTitle(
                    anchor.selectFirst(".tp-ep-title")?.text()
                        ?: anchor.attr("title")
                        ?: anchor.text()
                ).ifBlank { "Episode $number" }

                newEpisode(episodeLink) {
                    name = episodeTitle
                    episode = number
                }
            }
            .distinctBy { it.data }
            .sortedBy { it.episode ?: Int.MAX_VALUE }

        val tvType = when {
            typeLabel.contains("OVA", true) -> TvType.OVA
            typeLabel.contains("Movie", true) || typeLabel.contains("Film", true) -> TvType.AnimeMovie
            else -> TvType.Anime
        }

        if (episodes.isNotEmpty()) {
            return newTvSeriesLoadResponse(title, pageUrl, tvType, episodes) {
                posterUrl = poster
                this.plot = plot
            }
        }

        // Film/OVA kadang hanya menampilkan tombol Tonton Eps tanpa daftar episode.
        val firstWatch = watchUrl(document.selectFirst("a.tp-cta[href*='/watch/']")?.attr("href"))
        if (firstWatch != null) {
            return newMovieLoadResponse(title, pageUrl, tvType, firstWatch) {
                posterUrl = poster
                this.plot = plot
            }
        }

        throw ErrorLoadingException("Daftar episode Sakunime tidak ditemukan pada halaman ini")
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val episodeUrl = watchUrl(data) ?: return false
        val document = app.get(episodeUrl, headers = headers).document
        var found = false

        // Subtitle yang memang dicantumkan pada halaman episode.
        document.select("track[src]").forEach { track ->
            val subtitleUrl = absolute(track.attr("src")) ?: return@forEach
            val language = track.attr("label").ifBlank {
                track.attr("srclang").ifBlank { "Subtitle" }
            }
            subtitleCallback(SubtitleFile(language, subtitleUrl))
        }

        // Sakunime menaruh player aktif pada data-default milik #playerShell.
        // Jangan menebak token server alternatif; gunakan URL embed yang benar-benar
        // diberikan oleh halaman episode dan biarkan extractor Cloudstream menanganinya.
        val playerShell = document.selectFirst("#playerShell")
        val candidates = buildList {
            absolute(playerShell?.attr("data-default"))?.let { add(it) }
            document.select(
                "#playerShell iframe[src], .player-frame iframe[src], " +
                    ".player-frame video[src], .player-frame video source[src], " +
                    "iframe[src], video[src], video source[src], source[src]"
            ).forEach { element ->
                absolute(element.attr("src"))?.let { add(it) }
            }
        }.distinct().filter { it != episodeUrl }

        candidates.forEach { candidate ->
            try {
                if (candidate.matches(Regex("""(?i)^https?://.+\.(m3u8|mp4|mpd)(\?.*)?$"""))) {
                    callback(newExtractorLink(name, "Sakunime", candidate, INFER_TYPE) {
                        this.referer = episodeUrl
                        this.quality = Qualities.Unknown.value
                    })
                    found = true
                } else {
                    loadExtractor(candidate, episodeUrl, subtitleCallback, callback)
                    found = true
                }
            } catch (_: Exception) {
                // Satu embed gagal tidak boleh menghentikan pemeriksaan embed lain.
            }
        }

        return found
    }
}
