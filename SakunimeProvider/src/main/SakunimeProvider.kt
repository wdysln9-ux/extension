package com.wdysln9ux.sakunime

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import java.net.URLEncoder
import java.net.URLDecoder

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

    private suspend fun apiAt(prefix: String, path: String): JsonObject {
        val response = app.get("${mainUrl}/${prefix}/${path}", headers = headers)
        val root = runCatching { JsonParser.parseString(response.text).asJsonObject }
            .getOrElse { throw ErrorLoadingException("Respons Sakunime bukan JSON yang valid") }
        if (root.get("status").stringOrNull() != "success") {
            val message = root.get("message").stringOrNull() ?: "Sakunime API gagal"
            throw ErrorLoadingException(message)
        }
        return root
    }

    private suspend fun api(path: String): JsonObject = apiAt("sanka-anime", path)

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

    private fun normalizeTitle(value: String): String =
        value.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

    private suspend fun resolveSankaEnAnime(
        title: String,
        japanese: String?,
        alternatives: String?
    ): JsonObject? {
        val candidates = listOfNotNull(title, japanese)
            .plus(alternatives.orEmpty().split(";"))
            .map { it.trim() }
            .filter { it.length >= 2 }
            .distinctBy { normalizeTitle(it) }

        for (candidate in candidates) {
            val encoded = URLEncoder.encode(candidate, "UTF-8")
            val root = runCatching { apiAt("sanka-en", "search?q=$encoded") }.getOrNull() ?: continue
            val rows = root.obj("data")?.array("list") ?: continue
            val normalized = normalizeTitle(candidate)
            val match = rows.mapNotNull { if (it.isJsonObject) it.asJsonObject else null }
                .firstOrNull { row ->
                    listOfNotNull(
                        row.get("title").stringOrNull(),
                        row.get("jtitle").stringOrNull()
                    ).plus(row.get("alt").stringOrNull().orEmpty().split(";"))
                        .any { normalizeTitle(it) == normalized }
                }
            if (match != null) return match
        }
        return null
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

        // Server 1 (Sanka EN) has its own anime slug and episode IDs.
        val sankaAnime = resolveSankaEnAnime(
            title,
            data.get("japanese").stringOrNull(),
            data.get("alternativeTitle").stringOrNull()
        ) ?: throw ErrorLoadingException("Anime ini tidak ditemukan di Sanka EN")

        val slug = sankaAnime.get("id").stringOrNull()
            ?.takeIf { it.matches(Regex("[a-zA-Z0-9-]{1,180}")) }
            ?: throw ErrorLoadingException("ID anime Sanka EN tidak valid")
        val infoRoot = apiAt("sanka-en", "info/${URLEncoder.encode(slug, "UTF-8")}")
        val info = infoRoot.obj("data")
            ?: throw ErrorLoadingException("Info anime Sanka EN kosong")
        val episodeRows = info.array("episodes") ?: JsonArray()

        val episodes = episodeRows.mapNotNull { item ->
            if (!item.isJsonObject) return@mapNotNull null
            val row = item.asJsonObject
            val number = row.get("n").intOrNull() ?: return@mapNotNull null
            val episodeId = row.get("ep").stringOrNull() ?: number.toString()
            if (!episodeId.matches(Regex("[a-zA-Z0-9._-]{1,40}"))) return@mapNotNull null
            newEpisode("$mainUrl/watch/hi~$slug~$episodeId~$number") {
                name = row.get("title").stringOrNull()?.takeIf { it.isNotBlank() }
                    ?: "Episode $number"
                episode = number
            }
        }.distinctBy { it.data }.sortedByDescending { it.episode ?: 0 }

        val pageUrl = "$mainUrl/anime/sm~$animeId"
        if (tvType == TvType.AnimeMovie && episodes.size == 1) {
            return newMovieLoadResponse(title, pageUrl, tvType, episodes.first().data) {
                posterUrl = poster
                this.plot = plot
            }
        }
        if (episodes.isEmpty()) {
            throw ErrorLoadingException("Daftar episode Sanka EN tidak tersedia")
        }
        return newTvSeriesLoadResponse(title, pageUrl, tvType, episodes) {
            posterUrl = poster
            this.plot = plot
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
        // Official Server 1 format: hi~{animeSlug}~{episodeId}~{episodeNumber}
        val episodePath = data.substringBefore("?").trimEnd('/').substringAfterLast("/")
        val parts = runCatching { URLDecoder.decode(episodePath, "UTF-8").split("~") }
            .getOrNull() ?: return false
        if (parts.size < 4 || parts[0] != "hi") return false
        val slug = parts[1].takeIf { it.matches(Regex("[a-zA-Z0-9-]{1,180}")) } ?: return false
        val episodeId = parts[2].takeIf { it.matches(Regex("[a-zA-Z0-9._-]{1,40}")) } ?: return false
        val episodeNumber = parts[3].toIntOrNull()?.takeIf { it > 0 } ?: return false

        val serverRoot = runCatching {
            apiAt("sanka-en", "servers/${URLEncoder.encode(slug, "UTF-8")}?ep=${URLEncoder.encode(episodeId, "UTF-8")}")
        }.getOrElse { return false }
        val serverRows = serverRoot.obj("data")?.array("list") ?: return false
        var found = false
        val seen = mutableSetOf<String>()

        for (item in serverRows) {
            if (!item.isJsonObject) continue
            val server = item.asJsonObject
            val serverId = server.get("id").stringOrNull() ?: continue
            val type = server.get("type").stringOrNull()?.lowercase()
                ?.takeIf { it == "sub" || it == "dub" } ?: continue
            val serverName = server.get("name").stringOrNull() ?: serverId
            if (!seen.add("$serverId|$type")) continue

            val streamRoot = runCatching {
                apiAt(
                    "sanka-en",
                    "stream/${URLEncoder.encode(slug, "UTF-8")}?ep=${URLEncoder.encode(episodeId, "UTF-8")}&server=${URLEncoder.encode(serverId, "UTF-8")}&type=$type"
                )
            }.getOrNull() ?: continue
            val stream = streamRoot.obj("data") ?: continue
            val streamUrl = stream.get("url").stringOrNull() ?: continue
            val label = "$serverName • ${type.uppercase()}"

            val tracks = stream.array("tracks") ?: JsonArray()
            for (track in tracks) {
                if (!track.isJsonObject) continue
                val subtitle = track.asJsonObject
                val file = subtitle.get("file").stringOrNull() ?: continue
                val language = subtitle.get("label").stringOrNull()
                    ?: subtitle.get("lang").stringOrNull()
                    ?: "Subtitle"
                val subtitleUrl = if (file.startsWith("http", true)) file else "${mainUrl}${if (file.startsWith("/")) "" else "/"}$file"
                subtitleCallback(SubtitleFile(language, subtitleUrl))
            }

            if (isDirectMedia(streamUrl)) {
                callback(newExtractorLink(name, "Sakunime • Server 1 • $label", streamUrl, INFER_TYPE) {
                    this.referer = stream.get("embed").stringOrNull() ?: "${mainUrl}/"
                    this.quality = Qualities.Unknown.value
                })
                found = true
            } else {
                runCatching {
                    loadExtractor(streamUrl, "${mainUrl}/", subtitleCallback) { link ->
                        callback(link)
                        found = true
                    }
                }
            }
        }
        return found
    }
}
