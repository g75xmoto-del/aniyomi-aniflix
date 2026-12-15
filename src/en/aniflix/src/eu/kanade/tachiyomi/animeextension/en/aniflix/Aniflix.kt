package eu.kanade.tachiyomi.animeextension.en.aniflix

import android.content.SharedPreferences
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.await
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit

class Aniflix : AnimeHttpSource(), ConfigurableAnimeSource {

    override val name = "Aniflix"

    override val lang = "en"

    override val baseUrl = "https://aniflix.uno"

    override val supportsLatest = true

    private val apiUrl = "https://api.aniflix.uno"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val videoHeaders: Headers by lazy {
        Headers.Builder()
            .add("Origin", SITE_URL)
            .add("Referer", "$SITE_URL/")
            .build()
    }

    override val client: OkHttpClient = network.cloudflareClient.newBuilder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    override fun headersBuilder(): Headers.Builder = Headers.Builder()
        .add("User-Agent", USER_AGENT)
        .add("Accept", "application/json, text/plain, */*")
        .add("Accept-Language", "en-US,en;q=0.9,ar;q=0.8")
        .add("Origin", SITE_URL)
        .add("Referer", "$SITE_URL/")

    // ============================== Popular ==============================

    override fun popularAnimeRequest(page: Int): Request {
        val offset = (page - 1) * PAGE_SIZE
        return GET("$apiUrl/api/home/spotlights?limit=$PAGE_SIZE&offset=$offset", headers)
    }

    override suspend fun getPopularAnime(page: Int): AnimesPage {
        val offset = (page - 1) * PAGE_SIZE
        return firstPage(
            listOf(
                "$apiUrl/api/home/spotlights?limit=$PAGE_SIZE&offset=$offset",
                "$apiUrl/api/aniflix/latest?page=$page&limit=$PAGE_SIZE",
            ),
        ) { root -> if (root.containsKey("items")) parseLatest(root) else parseSpotlights(root) }
    }

    override fun popularAnimeParse(response: Response): AnimesPage =
        parseSpotlights(json.parseToJsonElement(response.body!!.string()).jsonObject)

    private fun parseSpotlights(root: JsonObject): AnimesPage {
        val data = root["data"] as? JsonArray ?: return AnimesPage(emptyList(), false)
        val animes = data.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val anilistId = obj.long("anilist_id") ?: obj.long("id")
            val title = obj.obj("title")?.let { t ->
                t.string("english") ?: t.string("userPreferred") ?: t.string("romaji")
            } ?: obj.string("name") ?: return@mapNotNull null
            SAnime.create().apply {
                url = animeUrl(obj.long("aid"), anilistId)
                this.title = title
                thumbnail_url = obj.obj("coverImage")?.let { it.string("extraLarge") ?: it.string("large") }
                    ?: obj.string("poster")
                description = obj.string("description")?.cleanHtml()
                genre = obj.stringList("genres").joinToString(", ").ifBlank { null }
                status = obj.string("status").toStatus()
            }
        }
        return AnimesPage(animes, data.size >= PAGE_SIZE)
    }

    // ============================== Latest ==============================

    override fun latestUpdatesRequest(page: Int): Request =
        GET("$apiUrl/api/aniflix/latest?page=$page&limit=$PAGE_SIZE", headers)

    override suspend fun getLatestUpdates(page: Int): AnimesPage {
        val offset = (page - 1) * PAGE_SIZE
        return firstPage(
            listOf(
                "$apiUrl/api/aniflix/latest?page=$page&limit=$PAGE_SIZE",
                "$apiUrl/api/home/spotlights?limit=$PAGE_SIZE&offset=$offset",
            ),
        ) { root -> if (root.containsKey("items")) parseLatest(root) else parseSpotlights(root) }
    }

    override fun latestUpdatesParse(response: Response): AnimesPage =
        parseLatest(json.parseToJsonElement(response.body!!.string()).jsonObject)

    private fun parseLatest(root: JsonObject): AnimesPage {
        val items = root["items"] as? JsonArray ?: return AnimesPage(emptyList(), false)
        val animes = items.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val title = obj.string("name") ?: return@mapNotNull null
            SAnime.create().apply {
                url = animeUrl(obj.long("aid"), obj.long("anilist_id"))
                this.title = title
                thumbnail_url = obj.string("poster") ?: obj.string("banner")
                description = obj.string("synopsis")?.cleanHtml()
                genre = obj.stringList("genre").joinToString(", ").ifBlank { null }
                status = obj.string("status").toStatus()
            }
        }
        val hasNext = (root["hasNextPage"] as? JsonPrimitive)?.booleanOrNull ?: (items.size >= PAGE_SIZE)
        return AnimesPage(animes, hasNext)
    }

    // ============================== Search ==============================

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val encoded = URLEncoder.encode(query, "UTF-8")
        return GET("$apiUrl/api/aniflix/search?q=$encoded", headers)
    }

    override fun searchAnimeParse(response: Response): AnimesPage {
        val root = json.parseToJsonElement(response.body!!.string()).jsonObject
        val results = root["results"] as? JsonArray ?: return AnimesPage(emptyList(), false)
        val animes = results.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val title = obj.string("name") ?: return@mapNotNull null
            SAnime.create().apply {
                url = animeUrl(obj.long("aid"), obj.long("anilist_id"))
                this.title = title
                thumbnail_url = obj.string("poster")
                status = obj.string("status").toStatus()
            }
        }
        return AnimesPage(animes, false)
    }

    override fun getFilterList(): AnimeFilterList = AnimeFilterList()

    // ============================== Details ==============================

    override suspend fun getAnimeDetails(anime: SAnime): SAnime {
        val (aid, anilistId) = parseAnimeUrl(anime.url)
        val animeId = aid ?: anilistId?.let { lookupAid(it) } ?: return anime
        val root = fetchJson("$apiUrl/api/aniflix/info?aid=$animeId").jsonObject
        val details = root["anime"] as? JsonObject ?: return anime
        return details.toSAnime(animeId, anilistId ?: details.long("anilist_id"))
    }

    override fun animeDetailsParse(response: Response): SAnime {
        val root = json.parseToJsonElement(response.body!!.string()).jsonObject
        val details = root["anime"] as? JsonObject ?: return SAnime.create()
        return details.toSAnime(details.long("aid"), details.long("anilist_id"))
    }

    private fun JsonObject.toSAnime(aid: Long?, anilistId: Long?): SAnime = SAnime.create().apply {
        url = animeUrl(aid, anilistId)
        title = string("name") ?: ""
        description = string("synopsis")?.cleanHtml()
        genre = stringList("genre").joinToString(", ").ifBlank { null }
        status = string("status").toStatus()
        thumbnail_url = stringList("poster").firstOrNull() ?: stringList("banner").firstOrNull()
        author = string("studio")
        artist = stringList("producers").joinToString(", ").ifBlank { null }
    }

    override fun getAnimeUrl(anime: SAnime): String = anime.url

    // ============================== Episodes ==============================

    override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> {
        val (aid, anilistId) = parseAnimeUrl(anime.url)
        val id = anilistId ?: aid?.let { lookupAid(it) } ?: return emptyList()

        val episodes = mutableListOf<SEpisode>()
        var offset = 0
        var total = 0
        while (offset < MAX_EPISODES) {
            val url = "$apiUrl/api/anime/episodes?anilistId=$id&ep=1&offset=$offset&limit=$EPISODE_PAGE_SIZE&variant=info"
            val root = fetchJson(url).jsonObject
            val animeBlock = root["anime"] as? JsonObject ?: break
            if (total == 0) total = animeBlock.long("episode_count")?.toInt() ?: 0
            val batch = animeBlock["episodes"] as? JsonArray ?: break
            batch.forEach { element ->
                (element as? JsonObject)?.let { episodes.add(it.toSEpisode(id)) }
            }
            offset += EPISODE_PAGE_SIZE
            if (batch.size < EPISODE_PAGE_SIZE) break
            if (total > 0 && offset >= total) break
        }
        return episodes.distinctBy { it.url }
    }

    override fun episodeListParse(response: Response): List<SEpisode> {
        val root = json.parseToJsonElement(response.body!!.string()).jsonObject
        val animeBlock = root["anime"] as? JsonObject ?: return emptyList()
        val id = animeBlock.long("anilist_id") ?: 0L
        val batch = animeBlock["episodes"] as? JsonArray ?: return emptyList()
        return batch.mapNotNull { element -> (element as? JsonObject)?.toSEpisode(id) }
    }

    private fun JsonObject.toSEpisode(anilistId: Long): SEpisode {
        val number = long("ep_no") ?: 0L
        val title = string("ep_title")
        return SEpisode.create().apply {
            url = "$anilistId|${number.toInt()}"
            episode_number = number.toFloat()
            name = if (title.isNullOrBlank()) "Episode ${number.toInt()}" else title.trim()
            date_upload = string("aired_at").toEpochMillis()
        }
    }

    override fun getEpisodeUrl(episode: SEpisode): String {
        val anilistId = episode.url.substringBefore('|')
        val epNo = episode.url.substringAfter('|', "1")
        return "$baseUrl/anime/watch?id=$anilistId&ep=$epNo"
    }

    // ============================== Videos ==============================

    override suspend fun getVideoList(episode: SEpisode): List<Video> {
        val anilistId = episode.url.substringBefore('|')
        val epNo = episode.url.substringAfter('|', "1")
        val audio = pref(PREF_AUDIO_KEY, PREF_AUDIO_DEFAULT)
        val subtitlePref = pref(PREF_SUB_KEY, PREF_SUB_DEFAULT)

        val candidates = fetchCandidates(anilistId, epNo, audio)
        if (candidates.isEmpty()) throw Exception("No servers found for episode $epNo")

        val videos = LinkedHashMap<String, Video>()
        var attempts = 0
        for (candidate in candidates) {
            if (attempts >= MAX_RESOLVE_ATTEMPTS) break
            attempts++
            val source = resolveCandidate(candidate.raw) ?: continue
            val raw = source.string("streamUrl") ?: source.string("url") ?: continue
            val streamUrl = if (raw.startsWith("http")) raw else apiUrl + raw
            val serverName = candidate.alias ?: candidate.label ?: candidate.provider ?: "Server $attempts"
            val tracks = subtitleTracks(source, subtitlePref)
            val quality = buildString {
                append(serverName)
                append(" (")
                append(candidate.language ?: audio)
                append(")")
                if (tracks.isNotEmpty()) {
                    append(" · ")
                    append(subtitleSummary(tracks, subtitlePref))
                }
            }
            if (videos.containsKey(quality)) continue
            videos[quality] = Video(streamUrl, quality, streamUrl, videoHeaders, tracks)
        }

        if (videos.isEmpty()) {
            throw Exception("Every available server for episode $epNo is embed-only right now. Try another episode or the web player.")
        }
        return videos.values.toList()
    }

    private fun subtitleTracks(source: JsonObject, pref: String): List<Track> {
        if (pref == PREF_SUB_NONE) return emptyList()
        val array = source["subtitles"] as? JsonArray ?: return emptyList()
        val seen = mutableSetOf<String>()
        val all = array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val url = obj.string("src") ?: return@mapNotNull null
            if (!seen.add(url)) return@mapNotNull null
            Track(url, languageCode(obj.string("lang"), obj.string("label")))
        }
        if (all.isEmpty() || pref == PREF_SUB_AUTO) return all
        val preferred = all.filter { it.lang.equals(pref, true) }
        if (preferred.isEmpty()) return all
        return preferred + all.filterNot { it.lang.equals(pref, true) }
    }

    private fun languageCode(code: String?, label: String?): String {
        val text = (label ?: "").lowercase(Locale.US)
        val fromLabel = when {
            text.contains("arabic") || text.contains("\u0627\u0644\u0639\u0631\u0628\u064a\u0629") -> "ar"
            text.contains("english") -> "en"
            text.contains("french") -> "fr"
            text.contains("german") -> "de"
            text.contains("spanish") -> "es"
            text.contains("italian") -> "it"
            text.contains("portuguese") -> "pt"
            text.contains("russian") -> "ru"
            text.contains("hindi") -> "hi"
            text.contains("indonesian") -> "id"
            text.contains("malay") -> "ms"
            text.contains("thai") -> "th"
            text.contains("vietnamese") -> "vi"
            text.contains("chinese") -> "zh"
            text.contains("japanese") -> "ja"
            text.contains("polish") -> "pl"
            text.contains("turkish") -> "tr"
            else -> null
        }
        if (fromLabel != null) return fromLabel
        val trimmed = code?.trim()?.lowercase(Locale.US)
        return if (trimmed != null && trimmed.length in 2..3) trimmed else "und"
    }

    private fun subtitleSummary(tracks: List<Track>, pref: String): String {
        val labels = tracks.map { it.lang }.distinct()
        val head = if (pref != PREF_SUB_AUTO && labels.any { it.equals(pref, true) }) {
            pref.uppercase(Locale.US)
        } else {
            labels.first().uppercase(Locale.US)
        }
        return "$head subs (${labels.size})"
    }

    private data class Candidate(
        val provider: String?,
        val alias: String?,
        val label: String?,
        val language: String?,
        val mode: String?,
        val availability: String?,
        val rank: Int?,
        val raw: JsonObject,
    )

    private suspend fun fetchCandidates(anilistId: String, epNo: String, audio: String): List<Candidate> {
        val root = fetchJson("$apiUrl/api/playback/candidates?anilistId=$anilistId&ep=$epNo&lang=$audio").jsonObject
        val list = root["candidates"] as? JsonArray ?: return emptyList()
        return list.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            Candidate(
                provider = obj.string("provider"),
                alias = obj.string("uiAlias"),
                label = obj.string("label"),
                language = obj.string("language"),
                mode = obj.string("mode"),
                availability = obj.string("availability"),
                rank = obj.long("rank")?.toInt(),
                raw = obj,
            )
        }.sortedWith(
            compareByDescending<Candidate> { it.availability == "available" }
                .thenByDescending { it.mode == "direct" }
                .thenBy { it.rank ?: 99 },
        )
    }

    private suspend fun resolveCandidate(candidate: JsonObject): JsonObject? = try {
        val payload = buildJsonObject {
            put("candidate", candidate)
            put("sessionId", "watch-${UUID.randomUUID()}")
        }.toString()
        val request = POST("$apiUrl/api/playback/resolve", headers, payload.toRequestBody(JSON_MEDIA))
        val response = client.newCall(request).await()
        if (!response.isSuccessful) {
            null
        } else {
            val root = json.parseToJsonElement(response.body!!.string()).jsonObject
            val descriptor = root["descriptor"] as? JsonObject
            val source = descriptor?.get("source") as? JsonObject
            if (root.string("ok") != "true" || source?.string("type") != "direct") null else source
        }
    } catch (e: Exception) {
        null
    }

    // ============================== Utilities ==============================

    private suspend fun firstPage(urls: List<String>, parse: (JsonObject) -> AnimesPage): AnimesPage {
        var failure: Exception? = null
        for (url in urls) {
            try {
                val page = parse(fetchJson(url).jsonObject)
                if (page.animes.isNotEmpty()) return page
            } catch (e: Exception) {
                failure = e
            }
        }
        failure?.let { throw it }
        return AnimesPage(emptyList(), false)
    }

    private suspend fun fetchJson(url: String): JsonElement {
        val response = client.newCall(GET(url, headers)).await()
        val body = response.body!!.string()
        if (!response.isSuccessful) {
            throw Exception("HTTP ${response.code} from ${hostOf(url)}")
        }
        val trimmed = body.trimStart()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
            throw Exception(
                "The site returned a web page instead of data (${hostOf(url)}). " +
                    "Its bot protection is blocking the app: open aniflix.uno in Aniyomi's WebView once, then pull to refresh.",
            )
        }
        return json.parseToJsonElement(body)
    }

    private fun hostOf(url: String): String = runCatching { java.net.URI(url).host }.getOrNull() ?: url

    private var aidLookup: Map<Long, Long>? = null

    private suspend fun lookupAid(anilistId: Long): Long? {
        val map = aidLookup ?: runCatching {
            val root = fetchJson("$apiUrl/api/aniflix/lookup").jsonObject
            val items = root["items"] as? JsonArray ?: JsonArray(emptyList())
            items.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val aid = obj.long("aid") ?: return@mapNotNull null
                val al = obj.long("anilist_id") ?: return@mapNotNull null
                al to aid
            }.toMap()
        }.getOrNull() ?: return null
        aidLookup = map
        return map[anilistId]
    }

    private fun animeUrl(aid: Long?, anilistId: Long?): String {
        val params = buildList {
            if (aid != null) add("aid=$aid")
            if (anilistId != null) add("al=$anilistId")
        }
        return "$baseUrl/anime/info?${params.joinToString("&")}"
    }

    private fun parseAnimeUrl(url: String): Pair<Long?, Long?> {
        val query = url.substringAfter('?', "")
        var aid: Long? = null
        var anilistId: Long? = null
        query.split('&').forEach { pair ->
            val parts = pair.split('=')
            if (parts.size == 2) {
                when (parts[0]) {
                    "aid" -> aid = parts[1].toLongOrNull()
                    "al" -> anilistId = parts[1].toLongOrNull()
                }
            }
        }
        return aid to anilistId
    }

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

    private fun JsonObject.prim(key: String): JsonPrimitive? = this[key] as? JsonPrimitive

    private fun JsonObject.string(key: String): String? = prim(key)?.contentOrNull
        ?.takeIf { it.isNotBlank() && !it.equals("null", true) }

    private fun JsonObject.long(key: String): Long? = prim(key)?.contentOrNull?.toLongOrNull()

    private fun JsonObject.stringList(key: String): List<String> =
        (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.filter { it.isNotBlank() }
            ?: emptyList()

    private fun String.cleanHtml(): String = this
        .replace(BR_TAG, "\n")
        .replace(TAG, "")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#039;", "'")
        .replace("&nbsp;", " ")
        .trim()

    private fun String?.toStatus(): Int = when (this?.lowercase()) {
        "finished", "completed" -> SAnime.COMPLETED
        "releasing", "ongoing", "airing" -> SAnime.ONGOING
        "hiatus", "on_hiatus" -> SAnime.ON_HIATUS
        "cancelled", "canceled" -> SAnime.CANCELLED
        else -> SAnime.UNKNOWN
    }

    private fun String?.toEpochMillis(): Long {
        if (this.isNullOrBlank()) return 0L
        return runCatching {
            val format = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            format.timeZone = TimeZone.getTimeZone("UTC")
            format.parse(this)?.time ?: 0L
        }.getOrDefault(0L)
    }

    // ============================== Preferences ==============================

    private var screenContext: Any? = null

    private val appContext: Any?
        get() = screenContext ?: runCatching {
            val injekt = Class.forName("uy.kohesive.injekt.Injekt")
            val instance = injekt.getField("INSTANCE").get(null)
            val method = injekt.methods.firstOrNull {
                it.parameterCount == 1 && (it.name == "resolve" || it.name == "get")
            }
            method?.invoke(instance, android.app.Application::class)
        }.getOrNull()

    private val preferences: SharedPreferences?
        get() = runCatching {
            val context = appContext ?: return@runCatching null
            val method = context.javaClass.getMethod(
                "getSharedPreferences",
                String::class.java,
                Integer.TYPE,
            )
            method.invoke(context, "source_$id", 0) as? SharedPreferences
        }.getOrNull()

    private fun pref(key: String, defaultValue: String): String =
        runCatching { preferences?.getString(key, defaultValue) }.getOrNull() ?: defaultValue

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        screenContext = screen.context

        ListPreference(screen.context).apply {
            key = PREF_AUDIO_KEY
            title = "Preferred audio"
            entries = PREF_AUDIO_ENTRIES
            entryValues = PREF_AUDIO_VALUES
            setDefaultValue(PREF_AUDIO_DEFAULT)
            summary = "%s"

            setOnPreferenceChangeListener { _, newValue ->
                preferences?.edit()?.putString(PREF_AUDIO_KEY, newValue as String)?.apply()
                true
            }
        }.also(screen::addPreference)

        ListPreference(screen.context).apply {
            key = PREF_SUB_KEY
            title = "Preferred subtitles"
            entries = PREF_SUB_ENTRIES
            entryValues = PREF_SUB_VALUES
            setDefaultValue(PREF_SUB_DEFAULT)
            summary = "%s"

            setOnPreferenceChangeListener { _, newValue ->
                preferences?.edit()?.putString(PREF_SUB_KEY, newValue as String)?.apply()
                true
            }
        }.also(screen::addPreference)
    }

    companion object {
        private const val SITE_URL = "https://aniflix.uno"
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/131.0.0.0 Mobile Safari/537.36"
        private const val PAGE_SIZE = 24
        private const val EPISODE_PAGE_SIZE = 500
        private const val MAX_EPISODES = 6000
        private const val MAX_RESOLVE_ATTEMPTS = 6

        private const val PREF_AUDIO_KEY = "pref_audio_language"
        private const val PREF_AUDIO_DEFAULT = "sub"
        private val PREF_AUDIO_ENTRIES = arrayOf("Japanese (sub)", "English (dub)", "Hindi")
        private val PREF_AUDIO_VALUES = arrayOf("sub", "dub", "hindi")

        private const val PREF_SUB_KEY = "pref_subtitle_language"
        private const val PREF_SUB_DEFAULT = "ar"
        private const val PREF_SUB_AUTO = "auto"
        private const val PREF_SUB_NONE = "off"
        private val PREF_SUB_ENTRIES = arrayOf("Arabic", "English", "Site default", "None")
        private val PREF_SUB_VALUES = arrayOf("ar", "en", PREF_SUB_AUTO, PREF_SUB_NONE)

        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val BR_TAG = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
        private val TAG = Regex("<[^>]+>")
    }
}
