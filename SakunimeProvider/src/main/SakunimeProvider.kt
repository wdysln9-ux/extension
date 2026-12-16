package com.wdysln9ux.sakunime

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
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
        "recent" to "Terbaru",
        "ongoing" to "Ongoing",
        "completed" to "Completed",
        "popular" to "Popular"
    )

    private val headers = mapOf(
        "Accept" to "application/json, text/plain, */*",
        "Origin" to mainUrl,
        "Referer" to "$mainUrl/",
        "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    )

    private fun JsonElement?.stringOrNull(): String? =
        this?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString
            ?.trim()?.takeIf { it.isNotEmpty() }

    private fun JsonElement?.intOrNull(): Int? =
        this?.takeIf { !it.isJsonNull && it.isJsonPrimitive }
            ?.let { runCatching { it.asInt }.getOrNull() }

    private fun JsonObject.obj(key: String): JsonObject? =
        get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.array(key: String): JsonArray? =
        get(key)?.takeIf { it.isJsonArray }?.asJsonArray

    private suspend fun api(path: String): JsonObject {
        val response = app.get("$mainUrl/sanka-anime/$path", headers = headers)
        val root = runCatching { JsonParser.parseString(response.text).asJsonObject }
            .getOrElse { throw ErrorLoadingException("Respons Sakunime bukan JSON yang valid") }
        if (root.get("status").stringOrNull() != "success") {
            val message = root.get("message").stringOrNull() ?: "Sakunime API gagal"
            throw ErrorLoadingException(message)
        }
        return root
    }

    private fun typeFrom(raw: String?): TvType {
        val value = raw.orEmpty().lowercase()
        return when {
            value.contains("movie") || value.contains("film") -> TvType.AnimeMovie
            value.contains("ova") -> TvType.OVA
            else -> TvType.Anime
        }
    }

    private fun animeIdFromUrl(url: String): String? {
        val segment = url.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/')
        val id = segment.removePrefix("sm~")
        return id.takeIf { it.isNotBlank() && it.matches(Regex("[a-zA-Z0-9-]{1,180}")) }
    }

    private fun animeResponse(row: JsonObject): SearchResponse? {
        val id = row.get("animeId").stringOrNull()
            ?: row.get("id").stringOrNull()
            ?: return null
        val title = row.get("title").stringOrNull()
            ?: row.get("jtitle").stringOrNull()
            ?: return null

        if (row.get("type").stringOrNull()?.startsWith("eps", true) == true) return null

        val poster = row.get("poster").stringOrNull()
        val type = typeFrom(row.get("type").stringOrNull())
        return newAnimeSearchResponse(title, "$mainUrl/anime/sm~$id", type) {
            posterUrl = poster
        }
    }

    private fun responseRows(root: JsonObject): List<SearchResponse> {
        val data = root.obj("data") ?: return emptyList()
        return (data.array("animeList") ?: data.array("list") ?: JsonArray())
            .mapNotNull { item ->
                if (item.isJsonObject) animeResponse(item.asJsonObject) else null
            }
            .distinctBy { it.url }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val currentPage = page.coerceAtLeast(1)
        val section = request.data.ifBlank { "recent" }
            .lowercase()
            .takeIf { it in setOf("recent", "ongoing", "completed", "popular") }
            ?: "recent"

        val root = api("$section?page=$currentPage")
        val results = responseRows(root)
        val hasNext = root.obj("pagination")
            ?.get("hasNextPage")?.let { runCatching { it.asBoolean }.getOrNull() }
            ?: false

        return newHomePageResponse(request.name, results, hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(cleanQuery, "UTF-8")
        return responseRows(api("search?q=$encoded"))
    }

    override suspend fun load(url: String): LoadResponse {
        val animeId = animeIdFromUrl(url)
            ?: throw ErrorLoadingException("ID anime Sakunime tidak valid")

        val root = api("anime/${URLEncoder.encode(animeId, "UTF-8")}")
        val data = root.obj("data")
            ?: throw ErrorLoadingException("Detail anime Sakunime kosong")

        val title = data.get("title").stringOrNull()
            ?: data.get("japanese").stringOrNull()
            ?: throw ErrorLoadingException("Judul anime tidak ditemukan")
        val poster = data.get("poster").stringOrNull()
            ?: data.get("banner").stringOrNull()
        val plot = data.obj("synopsis")?.array("paragraphs")
            ?.mapNotNull { it.stringOrNull() }
            ?.filter { it.isNotBlank() }
            ?.joinToString("\n\n")
        val tvType = typeFrom(data.get("type").stringOrNull())

        val episodes = (data.array("episodeList") ?: JsonArray())
            .mapNotNull { item ->
                if (!item.isJsonObject) return@mapNotNull null
                val row = item.asJsonObject
                val episodeId = row.get("episodeId").stringOrNull() ?: return@mapNotNull null
                val number = row.get("title").intOrNull()
                    ?: Regex("""episode[- ]?(\d+)""", RegexOption.IGNORE_CASE)
                        .find(episodeId)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: return@mapNotNull null
                newEpisode("$mainUrl/watch/sm~$episodeId") {
                    name = "Episode $number"
                    episode = number
                }
            }
            .distinctBy { it.data }
            .sortedByDescending { it.episode ?: 0 }

        val pageUrl = "$mainUrl/anime/sm~$animeId"
        if (tvType == TvType.AnimeMovie && episodes.size == 1) {
            return newMovieLoadResponse(title, pageUrl, tvType, episodes.first().data) {
                posterUrl = poster
                this.plot = plot
            }
        }
        if (episodes.isEmpty()) {
            throw ErrorLoadingException("Daftar episode anime ini tidak tersedia di Sakunime")
        }
        return newTvSeriesLoadResponse(title, pageUrl, tvType, episodes) {
            posterUrl = poster
            this.plot = plot
        }
    }

    private fun JsonObject.serverEntries(): List<Pair<String, String>> {
        val server = obj("server") ?: return emptyList()
        val qualities = server.array("qualities") ?: return emptyList()
        return qualities.flatMap { quality ->
            if (!quality.isJsonObject) return@flatMap emptyList()
            val qualityRow = quality.asJsonObject
            val qualityName = qualityRow.get("title").stringOrNull()
            qualityRow.array("serverList")?.mapNotNull { item ->
                if (!item.isJsonObject) return@mapNotNull null
                val row = item.asJsonObject
                val rawId = row.get("serverId").stringOrNull() ?: return@mapNotNull null
                // Sakunime's frontend removes the "sms~" wrapper before calling /server/{id}.
                val id = rawId.trim().let { value ->
                    when {
                        value.startsWith("sms~", true) -> value.substring(4)
                        value.startsWith("sm~", true) -> value.substring(3)
                        else -> value
                    }
                }.takeIf { it.matches(Regex("[a-zA-Z0-9-]{1,220}")) }
                    ?: return@mapNotNull null
                val title = row.get("title").stringOrNull() ?: "Server"
                val label = if (qualityName.isNullOrBlank() || qualityName.equals("unknown", true)) title else "$title ($qualityName)"
                id to label
            } ?: emptyList()
        }.distinctBy { it.first }
    }
    private suspend fun resolveVipEmbed(
        embedUrl: String,
        label: String,
        callback: (ExtractorLink) -> Unit
    ): Int {
        val encoded = URLEncoder.encode(embedUrl, "UTF-8")
        val root = runCatching { api("vip?u=$encoded") }.getOrNull() ?: return 0
        val data = root.obj("data") ?: return 0
        var emitted = 0
        val sources = data.array("sources") ?: JsonArray()
        for (item in sources) {
            if (!item.isJsonObject) continue
            val row = item.asJsonObject
            val qualityName = row.get("quality").stringOrNull() ?: label
            val streamUrl = row.get("url").stringOrNull() ?: continue
            if (!isDirectMedia(streamUrl)) continue
            val quality = Regex("(\\d{3,4})p", RegexOption.IGNORE_CASE)
                .find(qualityName)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: Qualities.Unknown.value
            callback(newExtractorLink(name, "Sakunime • $label • $qualityName", streamUrl, INFER_TYPE) {
                this.referer = "https://sametv.online/"
                this.quality = quality
            })
            emitted++
        }
        if (emitted == 0) {
            val hls = data.get("hls").stringOrNull()
            if (!hls.isNullOrBlank() && isDirectMedia(hls)) {
                callback(newExtractorLink(name, "Sakunime • $label • HLS", hls, INFER_TYPE) {
                    this.referer = "https://sametv.online/"
                    this.quality = Qualities.Unknown.value
                })
                emitted++
            }
        }
        return emitted
    }
    private fun isDirectMedia(url: String): Boolean =
        url.matches(Regex("""(?i)^https?://.+\.(m3u8|mp4|mpd)(\?.*)?$"""))

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val episodePath = data.substringBefore("?").trimEnd('/').substringAfterLast("/")
        val episodeId = episodePath.removePrefix("sm~")
            .takeIf { it.matches(Regex("[a-zA-Z0-9-]{1,220}")) }
            ?: return false

        val root = runCatching { api("episode/${URLEncoder.encode(episodeId, "UTF-8")}") }
            .getOrNull() ?: return false
        val episode = root.obj("data") ?: return false
        var found = false
        var emittedCount = 0
        val seenUrls = mutableSetOf<String>()

        val emit: (ExtractorLink) -> Unit = {
            found = true
            emittedCount++
            callback(it)
        }

        suspend fun resolveServer(url: String, label: String) {
            if (!seenUrls.add(url)) return
            if (url.matches(Regex("""(?i)^https?://(?:www\.)?sametv\.online/embed/[a-f0-9]{16,64}/?$"""))) {
                val before = emittedCount
                val resolved = resolveVipEmbed(url, label, emit)
                if (resolved > 0) return
                if (emittedCount > before) return
            }
            if (isDirectMedia(url)) {
                emit(newExtractorLink(name, "Sakunime • $label", url, INFER_TYPE) {
                    this.referer = "$mainUrl/"
                    this.quality = Qualities.Unknown.value
                })
                return
            }

            val emittedBefore = emittedCount
            runCatching { loadExtractor(url, "$mainUrl/", subtitleCallback, emit) }
            if (emittedCount == emittedBefore) {
                emit(newExtractorLink(name, "Sakunime • $label (Embed)", url, INFER_TYPE) {
                    this.referer = "$mainUrl/"
                    this.quality = Qualities.Unknown.value
                })
            }
        }

        val defaultUrl = episode.get("defaultStreamingUrl").stringOrNull()
        if (!defaultUrl.isNullOrBlank()) {
            resolveServer(defaultUrl, "Server Utama")
        }

        for ((serverId, serverLabel) in episode.serverEntries()) {
            val serverRoot = runCatching {
                api("server/${URLEncoder.encode(serverId, "UTF-8")}")
            }.getOrNull() ?: continue
            val serverUrl = serverRoot.obj("data")?.get("url").stringOrNull() ?: continue
            resolveServer(serverUrl, serverLabel)
        }
        return found
    }
}
