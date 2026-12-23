package dev.ananth.miruro

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addAniListId
import com.lagradost.cloudstream3.LoadResponse.Companion.addMalId
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.io.IOException
import java.util.Collections

internal open class MiruroProvider : MainAPI() {
    override var name = "Miruro"
    override var mainUrl = "https://miruro.cx"
    override var lang = "en"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie, TvType.OVA)
    override val mainPage = mainPageOf("/" to "Miruro")

    // Keep catalogue details for the next screen, never the expiring media addresses.
    private val metadata = Collections.synchronizedMap(object : LinkedHashMap<String, Title>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Title>?) = size > 256
    })

    private val client get() = MiruroClient(mainUrl, ::fetchPage)

    protected open suspend fun fetchPage(url: String): String {
        val result = app.get(
            url, referer = "$mainUrl/", timeout = 20L, cacheTime = 0,
            headers = mapOf("Accept" to "application/json, text/sveltekit-data, */*"),
        )
        when (result.code) {
            403 -> throw ErrorLoadingException("Miruro declined this request (403). Try again later.")
            429 -> throw ErrorLoadingException("Miruro is rate limiting requests. Wait a few minutes.")
        }
        if (!result.isSuccessful) throw ErrorLoadingException("Miruro returned HTTP ${result.code}.")
        val body = result.text
        if (body.trimStart().startsWith("<")) {
            throw ErrorLoadingException("Miruro returned a web page instead of episode data.")
        }
        return body
    }

    private suspend fun <T> loadPage(fetch: suspend () -> T): T = try {
        fetch()
    } catch (e: IOException) {
        throw ErrorLoadingException("Could not read Miruro's response. Try again later.")
    } catch (e: IllegalArgumentException) {
        throw ErrorLoadingException(e.message ?: "Unexpected Miruro response.")
    }

    private val Title.type get() = when (format) {
        "MOVIE" -> TvType.AnimeMovie
        "OVA", "SPECIAL" -> TvType.OVA
        else -> TvType.Anime
    }

    private fun result(item: Title): SearchResponse {
        metadata[item.id] = item
        return newAnimeSearchResponse(item.name, "$mainUrl/info/${item.id}", item.type) {
            posterUrl = mediaUrl(item.poster, mainUrl)
            year = item.year
            otherName = item.romaji?.takeUnless { it == item.name }
            addSub(item.sub)
            addDub(item.dub)
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) return newHomePageResponse(request, emptyList(), false)
        val shows = loadPage { client.home() }
        if (shows.isEmpty()) throw ErrorLoadingException("No homepage items from Miruro. Try Search.")
        val rows = listOf(
            "On Miruro" to shows,
            "Airing now" to shows.filter { it.status == "RELEASING" },
            "English dub" to shows.filter { (it.dub ?: 0) > 0 },
            "Films" to shows.filter { it.type == TvType.AnimeMovie },
        ).filter { it.second.isNotEmpty() }
        return newHomePageResponse(rows.map { (label, list) ->
            HomePageList(label, list.map(::result))
        }, false)
    }

    override suspend fun search(query: String): List<SearchResponse> =
        loadPage { client.search(query) }.map(::result)

    override suspend fun load(url: String): LoadResponse {
        val start = Watch.read(url, mainUrl) ?: throw ErrorLoadingException("Invalid Miruro title.")
        val (watch, page) = loadPage { client.watch(start.copy(number = "1"), forList = true) }
        val media = page.path("media")
        val show = title(media, watch.id, metadata[watch.id])
            ?: throw ErrorLoadingException("Miruro did not return a title.")
        val items = loadPage { episodes(page, show) }
        val cover = mediaUrl(show.poster, mainUrl)
        fun episode(item: EpisodeItem, dub: Boolean) = newEpisode(
            url = watch.copy(number = item.number, dub = dub).link(mainUrl),
            fix = false,
            initializer = {
                name = item.name
                episode = item.number.toIntOrNull()
                posterUrl = mediaUrl(item.image, mainUrl) ?: cover
                description = item.description
            }
        )
        return newAnimeLoadResponse(show.name, "$mainUrl/info/${watch.id}", show.type) {
            posterUrl = cover
            backgroundPosterUrl = mediaUrl(media.text("bannerImage", "banner_url") ?: page.text("tvdbBackground"), mainUrl)
            year = show.year
            plot = show.plot
            tags = media.array("genres").mapNotNull { it.stringValue() ?: it.text("name") }
            showStatus = when (show.status) {
                "FINISHED" -> ShowStatus.Completed
                "RELEASING" -> ShowStatus.Ongoing
                else -> null
            }
            addAniListId(page.text("anilistId")?.toIntOrNull() ?: show.anilist)
            addMalId(show.mal)
            addEpisodes(DubStatus.Subbed, items.filter { it.sub }.map { episode(it, false) })
            addEpisodes(DubStatus.Dubbed, items.filter { it.dub }.map { episode(it, true) })
        }
    }

    protected open suspend fun playlist(source: MediaSource): Pair<String, String>? {
        val response = app.get(source.url, headers = source.headers, timeout = 6L, cacheTime = 0)
        if (!response.isSuccessful) return null
        return response.text to response.url
    }

    private suspend fun expand(source: MediaSource): List<MediaSource> {
        if (!source.hls) return listOf(source)
        return try {
            val (body, finalUrl) = playlist(source) ?: return emptyList()
            variants(source, body, finalUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A failed mirror must not take the other streams with it.
            emptyList()
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val address = Watch.read(data, mainUrl, needEpisode = true) ?: return false
        val (_, content) = loadPage { client.watch(address) }
        val options = sources(content, address.dub)
        val videos = hashSetOf<String>()
        val captions = hashSetOf<String>()
        // Interleave subtitle types so the first batch can contain both hard and soft subs.
        val groups = options.groupBy { it.name.substringBefore(" · ") }.values
        val ordered = (0 until (groups.maxOfOrNull { it.size } ?: 0))
            .flatMap { index -> groups.mapNotNull { it.getOrNull(index) } }
        for (batch in ordered.take(12).chunked(4)) {
            val streams = coroutineScope { batch.map { async { expand(it) } }.awaitAll().flatten() }
            for (stream in streams) {
                if (!videos.add(stream.url)) continue
                for (subtitle in stream.subtitles) {
                    if (captions.add(subtitle.url)) {
                        subtitleCallback(newSubtitleFile(subtitle.label, subtitle.url) {
                            headers = stream.headers
                        })
                    }
                }
                val type = if (stream.hls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                callback(newExtractorLink(name, "Miruro · ${stream.name}", stream.url, type) {
                    referer = stream.headers["Referer"].orEmpty()
                    headers = stream.headers
                    quality = stream.quality ?: Qualities.Unknown.value
                })
            }
            if (videos.isNotEmpty()) break
        }
        return videos.isNotEmpty()
    }
}
