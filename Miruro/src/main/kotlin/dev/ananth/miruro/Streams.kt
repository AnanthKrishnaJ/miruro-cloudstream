package dev.ananth.miruro

import com.fasterxml.jackson.databind.JsonNode
import java.net.URI
import java.util.Locale

internal data class Caption(val label: String, val url: String)
internal data class MediaSource(
    val name: String,
    val url: String,
    val hls: Boolean,
    val quality: Int?,
    val headers: Map<String, String>,
    val subtitles: List<Caption>,
)

internal fun mediaUrl(raw: String?, base: String? = null): String? {
    if (raw.isNullOrBlank() || raw.any { it.code < 32 } || '\\' in raw) return null
    val uri = runCatching {
        if (raw.startsWith("//")) URI("https:$raw")
        else if (base != null) URI(base).resolve(raw) else URI(raw)
    }.getOrNull() ?: return null
    val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
    if (uri.scheme != "https" || uri.userInfo != null || host == "localhost" ||
        host.endsWith(".local") || host.endsWith(".localhost") || host.contains(':') ||
        host.all { it.isDigit() || it == '.' }) return null
    return uri.toString()
}

private fun JsonNode.playbackHeaders(): Map<String, String> {
    val result = mutableMapOf<String, String>()
    fields().forEach { (field, value) ->
        val name = when (field.lowercase()) {
            "referer", "referrer" -> "Referer"
            "origin" -> "Origin"
            else -> return@forEach
        }
        mediaUrl(value.stringValue())?.let { result[name] = it }
    }
    return result
}

private fun caption(node: JsonNode): Caption? {
    val url = mediaUrl(node.text("file", "url", "src")) ?: return null
    val code = node.text("language", "lang")
    val label = node.text("label") ?: code?.let {
        if (it.length in 2..3) Locale(it).getDisplayLanguage(Locale.ENGLISH) else it
    } ?: "Subtitles"
    return Caption(label, url)
}

internal fun sources(page: JsonNode, dub: Boolean): List<MediaSource> {
    val data = page.path("sourcesData")
    val priority = data.array("providerOrder").mapNotNull { it.stringValue() }
    val tracks = if (dub) listOf("dub") else listOf("sub", "ssub")
    val results = linkedMapOf<String, MediaSource>()
    val qualityHeight = Regex("""\b(\d{3,4})p?\b""")
    for (kind in tracks) {
        val groups = data.array("tracks").filter { it.text("track") == kind }
        val providers = groups.flatMap { it.array("providers") }.sortedBy {
            priority.indexOf(it.text("provider")).takeIf { index -> index >= 0 } ?: Int.MAX_VALUE
        }
        for (provider in providers) {
            val label = when (kind) { "dub" -> "Dub"; "ssub" -> "Soft sub"; else -> "Sub" }
            val subs = provider.array("subtitles").mapNotNull(::caption)
            for (server in provider.array("servers")) {
                val headers = server.path("headers").playbackHeaders()
                val displayName = listOfNotNull(
                    label, provider.text("provider")?.replaceFirstChar { it.uppercase() }, server.text("server")
                ).joinToString(" · ")
                for (stream in server.array("streams")) {
                    val url = mediaUrl(stream.text("url", "file")) ?: continue
                    if (url in results || stream.path("drm").asBoolean(false)) continue
                    val format = stream.text("format", "type")?.lowercase()
                    val ext = URI(url).path.substringAfterLast('.').lowercase()
                    val hls = when (format ?: ext) {
                        "hls", "m3u8", "application/vnd.apple.mpegurl", "application/x-mpegurl" -> true
                        "mp4", "video/mp4" -> false
                        else -> continue
                    }
                    val quality = qualityHeight.find(stream.text("quality", "label").orEmpty())
                        ?.groupValues?.get(1)?.toIntOrNull()
                    val more = server.array("subtitles").mapNotNull(::caption)
                    results[url] = MediaSource(displayName, url, hls, quality, headers, subs + more)
                }
            }
        }
    }
    return results.values.toList()
}

/**
 * Offer concrete quality choices to CloudStream's downloader. A master with separate
 * audio must stay intact or the player would receive only the video rendition.
 */
internal fun variants(source: MediaSource, playlist: String, finalUrl: String): List<MediaSource> {
    val body = playlist.trimStart('\uFEFF', ' ', '\t', '\n', '\r')
    if (!body.startsWith("#EXTM3U")) return emptyList()
    if (Regex("""(?im)^#EXT-X-MEDIA:.*TYPE=AUDIO.*URI=""").containsMatchIn(body) ||
        Regex("""(?im)^#EXT-X-STREAM-INF:.*\bAUDIO=""").containsMatchIn(body)
    ) return listOf(source)
    val height = Regex("""(?i)\bRESOLUTION=\d+x(\d{2,4})""")
    val links = mutableListOf<MediaSource>()
    var pending: Int? = null
    for (raw in body.lineSequence()) {
        val line = raw.trim()
        if (line.startsWith("#EXT-X-STREAM-INF:")) {
            pending = height.find(line)?.groupValues?.get(1)?.toIntOrNull()
        } else if (line.isNotEmpty() && !line.startsWith("#") && pending != null) {
            val uri = mediaUrl(line, finalUrl)
            if (uri != null) links.add(source.copy(url = uri, quality = pending))
            pending = null
        }
    }
    return links.distinctBy { it.url }.sortedByDescending { it.quality }.ifEmpty { listOf(source) }
}
