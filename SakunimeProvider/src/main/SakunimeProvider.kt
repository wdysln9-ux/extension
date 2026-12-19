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

    private fun animeSourceAndIdFromUrl(url: String): Pair<String, String>? {
        val segment = url.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/')
        val parts = segment.split("~", limit = 2)
        val source = if (parts.size == 2) parts[0] else "sm"
        val id = if (parts.size == 2) parts[1] else segment
        if (source !in setOf("sm", "en", "id")) return null
        val validId = id.takeIf { it.isNotBlank() && it.matches(Regex("[a-zA-Z0-9-]{1,180}")) }
            ?: return null
        return source to validId
    }

    private fun animeResponse(row: JsonObject, source: String): SearchResponse? {
        val id = row.get("animeId").stringOrNull()
            ?: row.get("id").stringOrNull()
            ?: return null
        val title = row.get("title").stringOrNull()
            ?: row.get("jtitle").stringOrNull()
            ?: return null
        if (row.get("type").stringOrNull()?.startsWith("eps", true) == true) return null
        val poster = row.get("poster").stringOrNull()
        val type = typeFrom(row.get("type").stringOrNull())
        return newAnimeSearchResponse(title, "$mainUrl/anime/$source~$id", type) {
            posterUrl = poster
        }
    }

    private fun responseRows(root: JsonObject, source: String): List<SearchResponse> {
        val data = root.obj("data") ?: return emptyList()
        return (data.array("animeList") ?: data.array("list") ?: JsonArray())
            .mapNotNull { item -> if (item.isJsonObject) animeResponse(item.asJsonObject, source) else null }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val currentPage = page.coerceAtLeast(1)
        val section = request.data.ifBlank { "recent" }
            .lowercase()
            .takeIf { it in setOf("recent", "ongoing", "completed", "popular") }
            ?: "recent"

        val root = api("$section?page=$currentPage")
        val results = responseRows(root, "sm")
        val hasNext = root.obj("pagination")
            ?.get("hasNextPage")?.let { runCatching { it.asBoolean }.getOrNull() }
            ?: false

        return newHomePageResponse(request.name, results, hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(cleanQuery, "UTF-8")
        // Search all three catalogs. Server 3 can return HTTP 503 while the
        // English and Indonesian catalogs remain available.
        val sources = listOf("sm", "en", "id")
        val results = sources.flatMap { source ->
            val prefix = when (source) {
                "en" -> "sanka-en"
                "id" -> "sanka-id"
                else -> "sanka-anime"
            }
            val response = runCatching { apiAt(prefix, "search?q=$encoded") }.getOrNull()
                ?: return@flatMap emptyList()
            responseRows(response, source)
        }
        return results.distinctBy { normalizeTitle(it.name) }
    }

    // CloudStream calls quickSearch() when hasQuickSearch is enabled.
    // Delegate it to the same Sakunime API search implementation.
    override suspend fun quickSearch(query: String): List<SearchResponse>? {
        return search(query)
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


    private suspend fun resolveSankaIdAnime(title: String, japanese: String?, alternatives: String?): JsonObject? {
        val candidates = listOfNotNull(title, japanese)
            .plus(alternatives.orEmpty().split(";", ","))
            .map { it.trim() }.filter { it.length >= 2 }
            .distinctBy { normalizeTitle(it) }
        for (candidate in candidates) {
            val encoded = URLEncoder.encode(candidate, "UTF-8")
            val root = runCatching { apiAt("sanka-id", "search?q=$encoded") }.getOrNull() ?: continue
            val rows = root.obj("data")?.array("list") ?: continue
            val normalized = normalizeTitle(candidate)
            val match = rows.mapNotNull { if (it.isJsonObject) it.asJsonObject else null }
                .firstOrNull { row ->
                    listOfNotNull(row.get("title").stringOrNull())
                        .plus(row.get("alt").stringOrNull().orEmpty().split(","))
                        .any { normalizeTitle(it) == normalized }
                }
            if (match != null) return match
        }
        return null
    }

    private fun episodeNumber(value: String?): Int? =
        Regex("""(?i)(?:eps?\s*)?(\d{1,4})""").find(value.orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull()

    private suspend fun resolveSankaAnimeEpisodes(
        title: String,
        existingData: JsonObject? = null
    ): Map<Int, String> {
        fun parseEpisodeRows(rows: JsonArray?): Map<Int, String> {
            if (rows == null) return emptyMap()
            return rows.mapNotNull { item ->
                if (!item.isJsonObject) return@mapNotNull null
                val row = item.asJsonObject
                val id = (row.get("episodeId").stringOrNull() ?: row.get("animeId").stringOrNull())
                    ?.takeIf { it.matches(Regex("[a-zA-Z0-9-]{1,180}")) } ?: return@mapNotNull null
                val number = episodeNumber(row.get("title").stringOrNull())
                    ?: episodeNumber(row.get("type").stringOrNull())
                    ?: episodeNumber(id)
                    ?: return@mapNotNull null
                number to id
            }.toMap()
        }

        // The anime detail endpoint contains the complete episodeList. Prefer it
        // over search results, which are paginated/limited to the newest episodes.
        val fromCurrentDetail = parseEpisodeRows(existingData?.array("episodeList"))
        if (fromCurrentDetail.isNotEmpty()) return fromCurrentDetail

        val encoded = URLEncoder.encode(title, "UTF-8")
        val root = runCatching { apiAt("sanka-anime", "search?q=$encoded") }.getOrNull() ?: return emptyMap()
        val data = root.obj("data") ?: return emptyMap()
        val rows = data.array("animeList") ?: data.array("list") ?: return emptyMap()
        val normalizedTitle = normalizeTitle(title)
        val animeRow = rows.mapNotNull { if (it.isJsonObject) it.asJsonObject else null }
            .firstOrNull { row ->
                val rowTitle = row.get("title").stringOrNull() ?: return@firstOrNull false
                val rowType = row.get("type").stringOrNull().orEmpty()
                !rowType.startsWith("eps", true) &&
                    normalizeTitle(rowTitle).contains(normalizedTitle)
            }
        val animeId = animeRow?.get("animeId").stringOrNull()
            ?.takeIf { it.matches(Regex("[a-zA-Z0-9-]{1,180}")) }
        if (animeId != null) {
            val detail = runCatching {
                apiAt("sanka-anime", "anime/" + URLEncoder.encode(animeId, "UTF-8"))
            }.getOrNull()
            val completeEpisodes = parseEpisodeRows(detail?.obj("data")?.array("episodeList"))
            if (completeEpisodes.isNotEmpty()) return completeEpisodes
        }

        // Fallback for catalogs where the anime detail endpoint is unavailable.
        return rows.mapNotNull { item ->
            if (!item.isJsonObject) return@mapNotNull null
            val row = item.asJsonObject
            val rowTitle = row.get("title").stringOrNull() ?: return@mapNotNull null
            if (!normalizeTitle(rowTitle).startsWith(normalizedTitle)) return@mapNotNull null
            val number = episodeNumber(row.get("type").stringOrNull())
                ?: episodeNumber(rowTitle.substringAfterLast("episode", ""))
                ?: return@mapNotNull null
            val id = row.get("animeId").stringOrNull()
                ?.takeIf { it.matches(Regex("[a-zA-Z0-9-]{1,180}")) } ?: return@mapNotNull null
            number to id
        }.toMap()
    }

    private fun qualityValue(value: String?): Int =
        Regex("""(?i)(\d{3,4})\s*p""").find(value.orEmpty())
            ?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?.let { q ->
                when {
                    q >= 2160 -> Qualities.P2160.value
                    q >= 1440 -> Qualities.P1440.value
                    q >= 1080 -> Qualities.P1080.value
                    q >= 720 -> Qualities.P720.value
                    q >= 480 -> Qualities.P480.value
                    q >= 360 -> Qualities.P360.value
                    else -> Qualities.Unknown.value
                }
            } ?: Qualities.Unknown.value

    override suspend fun load(url: String): LoadResponse {
        val (source, animeId) = animeSourceAndIdFromUrl(url)
            ?: throw ErrorLoadingException("ID anime Sakunime tidak valid")
        val root = when (source) {
            "en" -> apiAt("sanka-en", "info/" + URLEncoder.encode(animeId, "UTF-8"))
            "id" -> apiAt("sanka-id", "detail/" + URLEncoder.encode(animeId, "UTF-8"))
            else -> api("anime/" + URLEncoder.encode(animeId, "UTF-8"))
        }
        val data = root.obj("data") ?: throw ErrorLoadingException("Detail anime Sakunime kosong")
        val title = data.get("title").stringOrNull()
            ?: data.get("japanese").stringOrNull()
            ?: throw ErrorLoadingException("Judul anime tidak ditemukan")
        val poster = data.get("poster").stringOrNull() ?: data.get("banner").stringOrNull()
        val plot = data.obj("synopsis")?.array("paragraphs")
            ?.mapNotNull { it.stringOrNull() }?.filter { it.isNotBlank() }?.joinToString("\n\n")
        val tvType = typeFrom(data.get("type").stringOrNull())
        // The three catalogs use different fields for Japanese/alternate titles.
        // Include all of them so cross-catalog matching does not depend on the
        // exact title spelling used by the catalog that opened this page.
        val japaneseTitle = data.get("japanese").stringOrNull()
            ?: data.get("jtitle").stringOrNull()
        val alternatives = data.get("synonyms").stringOrNull()
            ?: data.get("english").stringOrNull()
            ?: data.get("alt").stringOrNull()

        val sankaEn = if (source == "en") data else resolveSankaEnAnime(title, japaneseTitle, alternatives)
        val enSlug = sankaEn?.get("id").stringOrNull()
            ?.takeIf { it.matches(Regex("[a-zA-Z0-9-]{1,180}")) }
        val enEpisodes = if (source == "en") {
            data.array("episodes") ?: JsonArray()
        } else if (enSlug != null) runCatching {
            apiAt("sanka-en", "info/" + URLEncoder.encode(enSlug, "UTF-8"))
                .obj("data")?.array("episodes") ?: JsonArray()
        }.getOrDefault(JsonArray()) else JsonArray()

        val sankaId = if (source == "id") data else resolveSankaIdAnime(title, japaneseTitle, alternatives)
        val idAnimeId = sankaId?.get("id").stringOrNull()
            ?.takeIf { it.matches(Regex("\\d{1,10}")) }
        val idEpisodes = if (source == "id") {
            data.array("episodes") ?: JsonArray()
        } else if (idAnimeId != null) runCatching {
            apiAt("sanka-id", "detail/" + URLEncoder.encode(idAnimeId, "UTF-8"))
                .obj("data")?.array("episodes") ?: JsonArray()
        }.getOrDefault(JsonArray()) else JsonArray()

        val samehadakuEpisodes = resolveSankaAnimeEpisodes(title, if (source == "sm") data else null)
        val enByNumber = enEpisodes.mapNotNull { item ->
            if (!item.isJsonObject) return@mapNotNull null
            val row = item.asJsonObject
            val number = row.get("n").intOrNull() ?: return@mapNotNull null
            val epId = row.get("ep").stringOrNull() ?: number.toString()
            if (!epId.matches(Regex("[a-zA-Z0-9._-]{1,40}"))) return@mapNotNull null
            number to epId
        }.toMap()
        val idByNumber = idEpisodes.mapNotNull { item ->
            if (!item.isJsonObject) return@mapNotNull null
            val row = item.asJsonObject
            val number = episodeNumber(row.get("n").stringOrNull()) ?: return@mapNotNull null
            val epId = row.get("id").stringOrNull()
                ?.takeIf { it.matches(Regex("\\d{1,10}")) } ?: return@mapNotNull null
            number to epId
        }.toMap()

        val numbers = (enByNumber.keys + idByNumber.keys + samehadakuEpisodes.keys).distinct().sortedDescending()
        val episodes = numbers.map { number ->
            val enId = enByNumber[number] ?: "-"
            val idId = idByNumber[number] ?: "-"
            val smId = samehadakuEpisodes[number] ?: "-"
            val encodedEnSlug = enSlug ?: "-"
            val encodedIdAnime = idAnimeId ?: "-"
            newEpisode("$mainUrl/watch/all~$encodedEnSlug~$enId~$encodedIdAnime~$idId~$smId~$number") {
                name = enEpisodes.firstOrNull { item ->
                    item.isJsonObject && item.asJsonObject.get("n").intOrNull() == number
                }?.asJsonObject?.get("title").stringOrNull() ?: "Episode $number"
                episode = number
            }
        }

        val pageUrl = "$mainUrl/anime/$source~$animeId"
        if (tvType == TvType.AnimeMovie && episodes.size == 1) {
            return newMovieLoadResponse(title, pageUrl, tvType, episodes.first().data) {
                posterUrl = poster
                this.plot = plot
            }
        }
        if (episodes.isEmpty()) throw ErrorLoadingException("Daftar episode tidak tersedia dari ketiga server Sakunime")
        return newTvSeriesLoadResponse(title, pageUrl, tvType, episodes) {
            posterUrl = poster
            this.plot = plot
        }
    }

    private fun isDirectMedia(url: String): Boolean =
        url.matches(Regex("""(?i)^https?://.+\.(m3u8|mp4|mpd)(\?.*)?$"""))

    private fun isMegaSource(vararg values: String?): Boolean =
        values.any { it?.contains("mega", ignoreCase = true) == true }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val episodePath = data.substringBefore("?").trimEnd('/').substringAfterLast("/")
        val parts = runCatching { URLDecoder.decode(episodePath, "UTF-8").split("~") }.getOrNull() ?: return false
        if (parts.size != 7 || parts[0] != "all") return false

        val enSlug = parts[1].takeIf { it != "-" && it.matches(Regex("[a-zA-Z0-9-]{1,180}")) }
        val enEpisodeId = parts[2].takeIf { it != "-" && it.matches(Regex("[a-zA-Z0-9._-]{1,40}")) }
        val idEpisodeId = parts[4].takeIf { it != "-" && it.matches(Regex("\\d{1,10}")) }
        val smEpisodeId = parts[5].takeIf { it != "-" && it.matches(Regex("[a-zA-Z0-9-]{1,180}")) }
        if (parts[3] != "-" && !parts[3].matches(Regex("\\d{1,10}"))) return false
        val episodeNumber = parts[6].toIntOrNull()?.takeIf { it > 0 } ?: return false

        var found = false
        val seenLinks = mutableSetOf<String>()
        suspend fun emitDirect(label: String, url: String, referer: String, quality: Int) {
            if (!seenLinks.add(url)) return
            callback(newExtractorLink(name, label, url, INFER_TYPE) {
                this.referer = referer
                this.quality = quality
            })
            found = true
        }

        // Server 1: Sanka EN — all hosts and both Sub/Dub variants.
        if (enSlug != null && enEpisodeId != null) {
            val serverRoot = runCatching {
                apiAt("sanka-en", "servers/" + URLEncoder.encode(enSlug, "UTF-8") + "?ep=" + URLEncoder.encode(enEpisodeId, "UTF-8"))
            }.getOrNull()
            val rows = serverRoot?.obj("data")?.array("list") ?: JsonArray()
            for (item in rows) {
                if (!item.isJsonObject) continue
                val server = item.asJsonObject
                val serverId = server.get("id").stringOrNull() ?: continue
                val type = server.get("type").stringOrNull()?.lowercase()?.takeIf { it == "sub" || it == "dub" } ?: continue
                val serverName = server.get("name").stringOrNull() ?: serverId
                if (isMegaSource(serverName, serverId)) continue
                val streamRoot = runCatching {
                    apiAt("sanka-en", "stream/" + URLEncoder.encode(enSlug, "UTF-8") +
                        "?ep=" + URLEncoder.encode(enEpisodeId, "UTF-8") +
                        "&server=" + URLEncoder.encode(serverId, "UTF-8") + "&type=" + type)
                }.getOrNull() ?: continue
                val stream = streamRoot.obj("data") ?: continue
                val streamUrl = stream.get("url").stringOrNull() ?: continue
                if (isMegaSource(streamUrl)) continue
                val tracks = stream.array("tracks") ?: JsonArray()
                for (track in tracks) {
                    if (!track.isJsonObject) continue
                    val subtitle = track.asJsonObject
                    val file = subtitle.get("file").stringOrNull() ?: continue
                    val language = subtitle.get("label").stringOrNull() ?: subtitle.get("lang").stringOrNull() ?: "Subtitle"
                    val subtitleUrl = if (file.startsWith("http", true)) file
                        else mainUrl + (if (file.startsWith("/")) "" else "/") + file
                    subtitleCallback(SubtitleFile(language, subtitleUrl))
                }
                val label = "Sakunime • Server 1 • " + serverName + " • " + type.uppercase()
                if (isDirectMedia(streamUrl)) {
                    emitDirect(label, streamUrl, stream.get("embed").stringOrNull() ?: "$mainUrl/", qualityValue(serverName))
                } else {
                    runCatching {
                        loadExtractor(streamUrl, "$mainUrl/", subtitleCallback) { link ->
                            if (seenLinks.add(link.url)) { callback(link); found = true }
                        }
                    }
                }
            }
        }

        // Server 2: Sanka ID — all direct qualities returned by the episode endpoint.
        if (idEpisodeId != null) {
            val streamRoot = runCatching {
                apiAt("sanka-id", "stream/" + URLEncoder.encode(idEpisodeId, "UTF-8"))
            }.getOrNull()
            val sources = streamRoot?.obj("data")?.array("sources") ?: JsonArray()
            for (item in sources) {
                if (!item.isJsonObject) continue
                val source = item.asJsonObject
                val streamUrl = source.get("url").stringOrNull() ?: continue
                if (!streamUrl.startsWith("http", true)) continue
                val quality = source.get("quality").stringOrNull() ?: "Unknown"
                val host = source.get("name").stringOrNull() ?: "Sanka ID"
                if (isMegaSource(host, streamUrl)) continue
                emitDirect("Sakunime • Server 2 • " + host + " • " + quality, streamUrl, "$mainUrl/", qualityValue(quality))
            }
        }

        // Server 3: Sanka Anime — resolve every listed quality/server pair.
        if (smEpisodeId != null) {
            val episodeRoot = runCatching {
                apiAt("sanka-anime", "episode/" + URLEncoder.encode(smEpisodeId, "UTF-8"))
            }.getOrNull()
            val episodeData = episodeRoot?.obj("data")
            val qualityRows = episodeData?.obj("server")?.array("qualities") ?: JsonArray()
            val seenServers = mutableSetOf<String>()
            for (qualityItem in qualityRows) {
                if (!qualityItem.isJsonObject) continue
                val qualityRow = qualityItem.asJsonObject
                val qualityName = qualityRow.get("title").stringOrNull() ?: "Auto"
                val servers = qualityRow.array("serverList") ?: JsonArray()
                for (serverItem in servers) {
                    if (!serverItem.isJsonObject) continue
                    val server = serverItem.asJsonObject
                    val serverId = server.get("serverId").stringOrNull()
                        ?.takeIf { it.matches(Regex("[a-zA-Z0-9-]{1,120}")) } ?: continue
                    if (!seenServers.add(serverId)) continue
                    val serverName = server.get("title").stringOrNull() ?: "Server"
                    if (isMegaSource(serverName, serverId)) continue
                    val resolved = runCatching {
                        apiAt("sanka-anime", "server/" + URLEncoder.encode(serverId, "UTF-8"))
                    }.getOrNull()?.obj("data")?.get("url").stringOrNull() ?: continue
                    if (isMegaSource(resolved)) continue
                    val label = "Sakunime • Server 3 • " + serverName + " • " + qualityName
                    if (isDirectMedia(resolved)) {
                        emitDirect(label, resolved, "$mainUrl/", qualityValue(qualityName))
                    } else {
                        runCatching {
                            loadExtractor(resolved, "$mainUrl/", subtitleCallback) { link ->
                                if (seenLinks.add(link.url)) { callback(link); found = true }
                            }
                        }
                    }
                }
            }
            val defaultUrl = episodeData?.get("defaultStreamingUrl").stringOrNull()
            if (!defaultUrl.isNullOrBlank() && !isMegaSource(defaultUrl)) {
                runCatching {
                    loadExtractor(defaultUrl, "$mainUrl/", subtitleCallback) { link ->
                        if (seenLinks.add(link.url)) { callback(link); found = true }
                    }
                }
            }
        }
        return found
    }
}
