package dev.ananth.miruro

import com.fasterxml.jackson.databind.JsonNode
import java.net.URI
import java.net.URLEncoder

/** Only stable Miruro identities go into bookmarks and playback history. */
internal data class Watch(val id: String, val slug: String, val number: String, val dub: Boolean) {
    val path get() = "/watch/$id/$slug"
    fun link(base: String) = "$base$path?ep=$number#" + if (dub) "dub" else "sub"

    companion object {
        val idPattern = Regex("[A-Za-z0-9_-]{1,96}")
        private val route = Regex("""/(?:info|watch)/([A-Za-z0-9_-]{1,96})(?:/([^/?#]+))?/?""")
        private val episode = Regex("""(?:^|&)ep=([0-9]+(?:\.[0-9]+)?)(?:&|$)""")

        fun read(url: String, base: String, needEpisode: Boolean = false): Watch? {
            val uri = runCatching { URI(base).resolve(url) }.getOrNull() ?: return null
            if (uri.scheme != "https" || uri.host !in setOf("miruro.cx", "www.miruro.cx") ||
                uri.userInfo != null || uri.port !in setOf(-1, 443)
            ) return null
            val match = route.matchEntire(uri.rawPath.orEmpty()) ?: return null
            val slug = match.groupValues[2].ifEmpty { "x" }
            if (slug == "." || slug == ".." || '/' in URI("/$slug").path.drop(1)) return null
            val ep = episode.find(uri.rawQuery.orEmpty())?.groupValues?.get(1)
            if (needEpisode && ep == null) return null
            return Watch(match.groupValues[1], slug, ep ?: "1", uri.fragment == "dub")
        }
    }
}

internal class MiruroClient(
    private val base: String,
    private val request: suspend (String) -> String,
) {
    private suspend fun page(path: String, query: String = "") =
        PageData.parse(request("$base$path/__data.json$query"))

    suspend fun search(query: String): List<Title> {
        if (query.isBlank()) return emptyList()
        val results = page("/search", "?q=" + URLEncoder.encode(query.trim(), "UTF-8"))
        require(results.path("items").isArray) { "Miruro did not return search results" }
        return results.array("items").mapNotNull { title(it) }.distinctBy { it.id }
    }

    suspend fun home(): List<Title> {
        // Home rails can be wrapped in a feature, a season, or an episode update.
        val titles = linkedMapOf<String, Title>()
        var remaining = 8000
        fun collect(n: JsonNode, depth: Int) {
            if (--remaining < 0 || depth > 8 || !n.isContainerNode || titles.size >= 120) return
            if (n.isObject && n.has("title")) {
                title(n)?.let {
                    if (it.id !in titles) titles[it.id] = it
                    return
                }
            }
            for (child in n) {
                if (remaining <= 0) break
                collect(child, depth + 1)
            }
        }
        collect(page(""), 0)
        if (titles.isEmpty()) collect(page("/search").path("items"), 0)
        return titles.values.toList()
    }

    suspend fun watch(start: Watch, forList: Boolean = false): Pair<Watch, JsonNode> {
        var address = start
        repeat(3) {
            val content = page(address.path, "?ep=" + address.number)
            if (content.text("type") != "redirect") {
                val current = content.path("sourcesData").text("episodeNumber")
                    ?: content.text("episodeNumber")
                // The first listed episode can have a number other than 1.
                if (!forList && current != null && current.toDoubleOrNull() != start.number.toDoubleOrNull()) {
                    throw IllegalArgumentException("Unexpected episode number")
                }
                return address to content
            }
            val next = Watch.read(content.text("location").orEmpty(), base)
            require(next != null && next.id == start.id && next.slug != address.slug) {
                "Unexpected Miruro redirect"
            }
            address = address.copy(slug = next.slug)
        }
        throw IllegalArgumentException("Too many Miruro redirects")
    }
}

internal data class Title(
    val id: String,
    val name: String,
    val romaji: String?,
    val format: String?,
    val year: Int?,
    val poster: String?,
    val sub: Int?,
    val dub: Int?,
    val anilist: Int?,
    val mal: Int?,
    val status: String?,
    val plot: String?,
)

internal fun title(n: JsonNode, id: String? = null, previous: Title? = null): Title? {
    val key = id ?: n.text("miruro_id", "miruroId", "id") ?: return null
    if (!Watch.idPattern.matches(key) || n.text("status") == "NOT_YET_RELEASED") return null
    val t = n.path("title")
    val romaji = t.text("romaji") ?: previous?.romaji
    val name = t.text("english") ?: previous?.name ?: romaji ?: t.text("native") ?: n.text("title") ?: return null
    val counts = n.path("episode_counts").takeIf { it.isObject } ?: n.path("episodeCounts")
    fun external(site: String) = n.path("external_ids").array(site)
        .firstNotNullOfOrNull { it.stringValue()?.toIntOrNull()?.takeIf { num -> num > 0 } }
    return Title(
        key, name, romaji, n.text("format") ?: previous?.format,
        n.text("season_year", "seasonYear", "year")?.toIntOrNull()
            ?: n.path("startDate").text("year")?.toIntOrNull() ?: previous?.year,
        n.text("cover_url", "coverUrl") ?: n.path("coverImage").text("extraLarge", "large", "medium")
            ?: previous?.poster,
        counts.text("sub")?.toIntOrNull() ?: previous?.sub,
        counts.text("dub")?.toIntOrNull() ?: previous?.dub,
        n.text("anilistId")?.toIntOrNull() ?: external("anilist") ?: previous?.anilist,
        n.text("idMal", "malId")?.toIntOrNull() ?: external("mal") ?: previous?.mal,
        n.text("status") ?: previous?.status,
        n.text("description", "synopsis")?.cleanText() ?: previous?.plot,
    )
}

internal fun String.cleanText(): String = replace(Regex("(?i)<br\\s*/?>"), "\n")
    .replace(Regex("<[^>]{1,200}>"), "").replace("&amp;", "&").replace("&#39;", "'")
    .replace("&quot;", "\"").replace("&nbsp;", " ").trim()

internal data class EpisodeItem(
    val number: String,
    val name: String?,
    val image: String?,
    val description: String?,
    val sub: Boolean,
    val dub: Boolean,
)

internal fun episodes(page: JsonNode, show: Title): List<EpisodeItem> {
    val data = page.path("episodesData")
    val available = page.path("sourcesData").array("tracks").mapNotNull { it.text("track") }
    val counts = data.path("episodeCounts").takeIf { it.isObject } ?: data.path("episode_counts")
    val dubbed = counts.text("dub")?.toIntOrNull() ?: show.dub
    val subbed = counts.text("sub")?.toIntOrNull() ?: show.sub
    val current = page.path("sourcesData").path("episodeNumber").asDouble(1.0)
    val list = data.array("episodes")
    val numberPattern = Regex("""\d{1,6}(?:\.\d{1,6})?""")
    require(data.path("episodes").isArray) { "Miruro did not supply an episode list" }
    return list.mapNotNull { ep ->
        val raw = ep.text("number") ?: return@mapNotNull null
        if (!raw.matches(numberPattern)) return@mapNotNull null
        val number = raw.toBigDecimal().stripTrailingZeros().toPlainString()
        val n = number.toDouble()
        val langs = ep.array("tracks").mapNotNull { it.stringValue() ?: it.text("track") }
        fun flag(vararg names: String) = names.firstNotNullOfOrNull { field ->
            ep.path(field).takeIf { it.isBoolean }?.booleanValue()
        }
        val hasDub = flag("hasDub", "dubbed", "dub") ?: when {
            langs.isNotEmpty() -> "dub" in langs
            n == current && "dub" in available -> true
            dubbed != null -> dubbed > 0 && (n <= dubbed || dubbed >= list.size)
            else -> "dub" in available
        }
        val hasSub = flag("hasSub", "subbed", "sub") ?: when {
            langs.isNotEmpty() -> "sub" in langs || "ssub" in langs
            n == current && available.any { it == "sub" || it == "ssub" } -> true
            subbed != null -> subbed > 0 && (n <= subbed || subbed >= list.size)
            else -> !hasDub || available.isEmpty() || available.any { it != "dub" }
        }
        val label = ep.text("title") ?: ep.path("title").text("english", "romaji")
        val special = number.contains('.')
        val name = listOfNotNull(
            "Episode $number".takeIf { special },
            label?.cleanText(),
            "Filler".takeIf { ep.path("filler").asBoolean(false) },
        ).joinToString(" · ").ifEmpty { null }
        EpisodeItem(number, name, ep.text("image", "thumbnail"), ep.text("description")?.cleanText(), hasSub, hasDub)
    }.distinctBy { it.number }.sortedBy { it.number.toDouble() }
}
