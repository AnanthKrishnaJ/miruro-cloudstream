package dev.ananth.miruro

import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.runBlocking
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import org.junit.Assert.*
import org.junit.Test

class MiruroTest {
    private val base = "https://miruro.cx"
    private val id = "Test_1234567890-abcdef"
    private val mapper = ObjectMapper()
    private val search = """
        {"type":"data","nodes":[null,{"type":"data","data":[{"items":1},[2,2,11],{"id":3,"title":4,"episode_counts":6,"season_year":9,"format":10},"$id",{"english":5,"native":-1},"Quiet Coast",{"sub":7,"dub":8},12,3,2025,"TV",{"id":12,"title":4,"status":13},"NextSeason_ID_123456789","NOT_YET_RELEASED"]}]}
    """.trimIndent()
    private val watch = """
        {"type":"data","nodes":[{"type":"data","data":[{"branding":1},"demo"]},{"type":"data","data":[{"media":1,"sourcesData":4,"episodesData":6,"unknown":-1,"timestamp":8},{"title":2},{"romaji":3},"Shizuka",["Promise",5],14,["Promise",7],29,["Date","2026-01-01"]]}]}
        {"type":"chunk","id":29,"data":[{"episodes":1},[2,5,7,2],{"number":3,"title":4},2,"Rain",{"number":6,"title":4},1,{"number":8,"hasDub":9},1.5,false]}
        {"type":"chunk","id":14,"data":[{"tracks":1,"episodeNumber":16},[2],{"track":3,"providers":4},"sub",[5],{"provider":6,"servers":7},"Demo",[8],{"server":9,"streams":10,"headers":13},"West",[11],{"url":12,"format":15},"https://video.example/ab/index.m3u8",{"Origin":14},"https://watch.example","hls",1]}
    """.trimIndent()

    @Test fun searchAndHomeUseStableIds() = runBlocking {
        val client = MiruroClient(base) { url ->
            assertTrue(url == "$base/search/__data.json?q=Rock+%26+Roll" || url == "$base/__data.json")
            search
        }
        val show = client.search(" Rock & Roll ").single()
        assertEquals("Quiet Coast", show.name)
        assertEquals(12, show.sub)
        assertEquals(3, show.dub)
        assertEquals(2025, show.year)
        assertEquals(id, client.home().single().id)
        assertTrue(client.search(" ").isEmpty())
    }

    @Test fun delayedDataAndCanonicalWatchPath() = runBlocking {
        val calls = mutableListOf<String>()
        val client = MiruroClient(base) { url ->
            calls += url
            if (calls.size == 1) """{"type":"redirect","location":"/watch/$id/quiet-coast?ep=1"}""" else watch
        }
        val (actual, page) = client.watch(Watch.read("$base/info/$id", base)!!)
        assertEquals(listOf("$base/watch/$id/x/__data.json?ep=1", "$base/watch/$id/quiet-coast/__data.json?ep=1"), calls)
        assertEquals("quiet-coast", actual.slug)
        assertTrue(page.path("unknown").isNull)
        assertEquals("2026-01-01", page.text("timestamp"))
        val item = title(page.path("media"), id, title(PageData.parse(search)["items"][0]))!!
        assertEquals("Quiet Coast", item.name)
        val eps = episodes(page, item)
        assertEquals(listOf("1", "1.5", "2"), eps.map { it.number })
        assertEquals(listOf(true, false, true), eps.map { it.dub })
        val episode = actual.copy(number = "1.5", dub = true)
        assertEquals(episode, Watch.read(episode.link(base), base, true))
        assertEquals("https://watch.example", sources(page, false).single().headers["Origin"])
        assertTrue(sources(page, true).isEmpty())
    }

    @Test fun noLanguageMixingOrEmbedLinks() {
        val page = mapper.readTree("""
            {"sourcesData":{"providerOrder":["first","other"],"tracks":[
             {"track":"ssub","providers":[{"provider":"other",
               "subtitles":[{"language":"en","file":"https://captions.example/1.vtt"}],
               "servers":[{"server":"A","headers":{"referer":"https://watch.example/","Cookie":"secret"},
               "streams":[{"format":"hls","url":"https://v.example/h.m3u8"},
                 {"format":"hls","url":"https://v.example/h.m3u8"},{"format":"embed","url":"https://embed.example/1"}]}]},
               {"provider":"first","servers":[{"streams":[{"url":"https://v.example/a.mp4","quality":"720p","format":"mp4"}]}]}]},
             {"track":"dub","providers":[{"servers":[{"streams":[{"url":"https://v.example/dub.m3u8","format":"hls"}]}]}]}
            ]}}
        """)
        val sub = sources(page, false)
        assertEquals(2, sub.size)
        assertEquals(720, sub.first().quality)
        assertFalse(sub.first().hls)
        assertTrue(sub.first().subtitles.isEmpty())
        assertEquals(mapOf("Referer" to "https://watch.example/"), sub.last().headers)
        assertEquals("https://captions.example/1.vtt", sub.last().subtitles.single().url)
        assertEquals("https://v.example/dub.m3u8", sources(page, true).single().url)
    }

    @Test fun qualityChoicesRetainHeadersAndResolveRelativeUrls() {
        val item = sources(PageData.parse(watch), false).single()
        val qualityList = variants(item, """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=640x360
            small/index.m3u8?x=42
            #EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1280x720
            /hd/playlist.m3u8
        """.trimIndent(), item.url)
        assertEquals(listOf(720, 360), qualityList.map { it.quality })
        assertEquals("https://video.example/hd/playlist.m3u8", qualityList.first().url)
        assertEquals("https://video.example/ab/small/index.m3u8?x=42", qualityList.last().url)
        assertEquals(item.headers, qualityList.last().headers)
        assertTrue(variants(item, "<html>Unavailable</html>", item.url).isEmpty())
        assertEquals(item, variants(item, "#EXTM3U\n#EXTINF:5,\nseg.ts", item.url).single())
    }

    @Test fun preserveSeparateAudio() {
        val item = sources(PageData.parse(watch), false).single()
        val media = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="main",DEFAULT=YES,URI="sound.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=1600000,RESOLUTION=1280x720,AUDIO="main"
            muted.m3u8
        """.trimIndent()
        assertEquals(item, variants(item, media, item.url).single())
    }

    @Test fun invalidAndCrossSiteLinksAreRejected() {
        assertNull(Watch.read("https://example.org/watch/$id/x?ep=4", base))
        assertNull(Watch.read("/watch/$id/x?ep=-2", base, true))
        assertNull(Watch.read("/watch/$id/%2Fother?ep=1", base, true))
        assertNull(mediaUrl("file:///data/private"))
        assertNull(mediaUrl("https://127.0.0.1/internal"))
        assertNull(mediaUrl("https://site.example@localhost/file"))
        assertNull(mediaUrl("javascript:alert(1)"))
        val cyclic = PageData.parse("""{"nodes":[{"data":[{"parent":0,"bad":72,"ok":1},34]}]}""")
        assertTrue(cyclic["parent"].isNull && cyclic["bad"].isNull)
        assertEquals(34, cyclic["ok"].intValue())
    }

    @Test fun mismatchedEpisodeAndRedirectFailClosed() = runBlocking {
        val ep = Watch(id, "coast", "2", false)
        val wrong = MiruroClient(base) { watch }
        assertTrue(runCatching { wrong.watch(ep) }.isFailure)
        val redirect = MiruroClient(base) { """{"type":"redirect","location":"https://evil.example/watch/$id/z"}""" }
        assertTrue(runCatching { redirect.watch(ep) }.isFailure)
    }

    @Test fun cloudStreamProviderEmitsPlayableDownloadLinks() = runBlocking {
        var episodeRequests = 0
        val provider = object : MiruroProvider() {
            override suspend fun fetchPage(url: String): String {
                if ("/watch/" !in url) return search
                episodeRequests++
                return watch
            }
            override suspend fun playlist(source: MediaSource) =
                "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=1280x720\nhd.m3u8" to source.url
        }
        assertTrue(provider.hasDownloadSupport)
        val home = provider.getMainPage(1, MainPageRequest("Miruro", "/", false))
        assertEquals("Quiet Coast", home.items.first().list.first().name)
        val result = provider.search("Quiet Coast").single()
        val loaded = provider.load(result.url) as AnimeLoadResponse
        val first = loaded.episodes.getValue(DubStatus.Subbed).first()
        val emitted = mutableListOf<ExtractorLink>()
        assertTrue(provider.loadLinks(first.data, false, {}, { emitted.add(it) }))
        assertEquals(2, episodeRequests)
        val link = emitted.single()
        assertEquals(ExtractorLinkType.M3U8, link.type)
        assertEquals("https://video.example/ab/hd.m3u8", link.url)
        assertEquals("https://watch.example", link.headers["Origin"])
        assertEquals(720, link.quality)
        assertFalse(provider.loadLinks(first.data.replace("#sub", "#dub"), false, {}, { fail() }))
        assertEquals(3, episodeRequests)
    }

    @Test fun invalidMirrorDoesNotBreakTheNextOne() = runBlocking {
        val twoMirrors = watch.replace("[11],{", "[11,17],{")
            .replace("\"hls\",1]}", "\"hls\",1,{\"url\":18,\"format\":15},\"https://second.example/ok.m3u8\"]}")
        val provider = object : MiruroProvider() {
            override suspend fun fetchPage(url: String) = twoMirrors
            override suspend fun playlist(source: MediaSource): Pair<String, String> {
                if ("video.example" in source.url) throw java.io.IOException("Offline")
                return "#EXTM3U\n#EXTINF:10,\nsegment.ts\n#EXT-X-ENDLIST" to source.url
            }
        }
        val emitted = mutableListOf<ExtractorLink>()
        val ep = Watch(id, "quiet-coast", "1", false)
        assertTrue(provider.loadLinks(ep.link(base), false, {}, { emitted.add(it) }))
        assertEquals("https://second.example/ok.m3u8", emitted.single().url)
    }
}
