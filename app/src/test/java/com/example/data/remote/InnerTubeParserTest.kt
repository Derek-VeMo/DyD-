package com.example.data.remote

import com.example.data.model.Availability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InnerTubeParserTest {

    private val samplePlayerJson = """
        {
          "responseContext": { "visitorData": "Cgt123abc" },
          "playabilityStatus": { "status": "OK" },
          "videoDetails": {
            "title": "Demo 1080p",
            "author": "Canal Test",
            "lengthSeconds": "125",
            "isLiveContent": false,
            "isLive": false,
            "thumbnail": {
              "thumbnails": [
                { "url": "https://i.ytimg.com/vi/abc/default.jpg", "width": 120 },
                { "url": "https://i.ytimg.com/vi/abc/hqdefault.jpg", "width": 480 }
              ]
            }
          },
          "streamingData": {
            "formats": [
              {
                "itag": 18,
                "url": "https://rr1.googlevideo.com/prog360",
                "mimeType": "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"",
                "width": 640,
                "height": 360,
                "bitrate": 500000,
                "contentLength": "5000000"
              }
            ],
            "adaptiveFormats": [
              {
                "itag": 137,
                "url": "https://rr1.googlevideo.com/vid1080",
                "mimeType": "video/mp4; codecs=\"avc1.640028\"",
                "width": 1920,
                "height": 1080,
                "fps": 30,
                "bitrate": 3500000,
                "contentLength": "30000000"
              },
              {
                "itag": 248,
                "url": "https://rr1.googlevideo.com/vp9_1080",
                "mimeType": "video/webm; codecs=\"vp9\"",
                "width": 1920,
                "height": 1080,
                "bitrate": 2800000,
                "contentLength": "22000000"
              },
              {
                "itag": 140,
                "url": "https://rr1.googlevideo.com/aud128",
                "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                "bitrate": 130000,
                "contentLength": "2000000",
                "audioTrack": { "id": "es.4", "displayName": "Español (original)", "audioIsDefault": true }
              }
            ]
          }
        }
    """.trimIndent()

    @Test
    fun `parses direct streams and chooses native muxer plan for 1080p avc1 plus mp4a`() {
        val result = InnerTubeParser.parsePlayerResponse(
            videoId = "abc",
            clientName = "ANDROID_VR",
            userAgent = "VR-UA",
            rawJson = samplePlayerJson,
            latencyMs = 380L
        )

        assertEquals("Cgt123abc", result.visitorData)
        assertEquals("Demo 1080p", result.title)
        assertEquals("https://i.ytimg.com/vi/abc/hqdefault.jpg", result.thumbnailUrl)
        assertTrue(result.hasDirectStreams)

        val decision = InnerTubeParser.chooseNativePlan(
            result = result,
            isAudio = false,
            isM4aFast = false,
            targetHeight = 1080,
            audioTrackLabel = "Audio original",
            includeSubtitles = false,
            isLiveTask = false
        )

        assertTrue(decision is NativeRouteDecision.NativeDirect)
        val plan = (decision as NativeRouteDecision.NativeDirect).plan
        assertTrue(plan.needsMux)
        assertEquals(137, plan.videoStream?.itag)
        assertEquals(140, plan.audioStream?.itag)
        assertEquals(32_000_000L, plan.expectedTotalBytes)
    }

    @Test
    fun `routes m4a fast audio directly and falls back for mp3 subtitles live and cipher`() {
        val result = InnerTubeParser.parsePlayerResponse("abc", "IOS", "iOS-UA", samplePlayerJson)

        val m4a = InnerTubeParser.chooseNativePlan(
            result = result, isAudio = true, isM4aFast = true, targetHeight = 720,
            audioTrackLabel = "Audio original", includeSubtitles = false, isLiveTask = false
        )
        assertTrue(m4a is NativeRouteDecision.NativeDirect)
        assertFalse((m4a as NativeRouteDecision.NativeDirect).plan.needsMux)
        assertEquals(140, m4a.plan.audioStream?.itag)

        val mp3 = InnerTubeParser.chooseNativePlan(
            result = result, isAudio = true, isM4aFast = false, targetHeight = 720,
            audioTrackLabel = "Audio original", includeSubtitles = false, isLiveTask = false
        )
        assertTrue(mp3 is NativeRouteDecision.FallbackYtDlp)

        val subs = InnerTubeParser.chooseNativePlan(
            result = result, isAudio = false, isM4aFast = false, targetHeight = 1080,
            audioTrackLabel = "Audio original", includeSubtitles = true, isLiveTask = false
        )
        assertTrue(subs is NativeRouteDecision.FallbackYtDlp)

        val live = InnerTubeParser.chooseNativePlan(
            result = result, isAudio = false, isM4aFast = false, targetHeight = 1080,
            audioTrackLabel = "Audio original", includeSubtitles = false, isLiveTask = true
        )
        assertTrue(live is NativeRouteDecision.FallbackYtDlp)

        val cipherJson = """
            {
              "playabilityStatus": { "status": "OK" },
              "videoDetails": { "title": "Cipher", "author": "X", "lengthSeconds": "60" },
              "streamingData": {
                "adaptiveFormats": [
                  { "itag": 137, "signatureCipher": "s=abc", "mimeType": "video/mp4; codecs=\"avc1.640028\"", "height": 1080 }
                ]
              }
            }
        """.trimIndent()
        val cipherResult = InnerTubeParser.parsePlayerResponse("c1", "WEB", "UA", cipherJson)
        assertFalse(cipherResult.hasDirectStreams)
        val cipherDecision = InnerTubeParser.chooseNativePlan(
            result = cipherResult, isAudio = false, isM4aFast = false, targetHeight = 1080,
            audioTrackLabel = null, includeSubtitles = false, isLiveTask = false
        )
        assertTrue(cipherDecision is NativeRouteDecision.FallbackYtDlp)
    }

    @Test
    fun `parses playlist browse entries continuation token and members badge`() {
        val browseJson = """
            {
              "metadata": { "playlistMetadataRenderer": { "title": "Favoritos" } },
              "header": { "playlistHeaderRenderer": { "ownerText": { "simpleText": "Canal Lista" } } },
              "contents": {
                "items": [
                  {
                    "playlistVideoRenderer": {
                      "videoId": "vid1",
                      "title": { "runs": [ { "text": "Primero" } ] },
                      "shortBylineText": { "simpleText": "Autor 1" },
                      "lengthText": { "simpleText": "3:15" }
                    }
                  },
                  {
                    "playlistVideoRenderer": {
                      "videoId": "vid2",
                      "title": { "simpleText": "Solo miembros" },
                      "badges": [
                        { "metadataBadgeRenderer": { "label": "Members only" } }
                      ]
                    }
                  },
                  {
                    "continuationCommand": { "token": "CONT_TOKEN_123" }
                  }
                ]
              }
            }
        """.trimIndent()

        val page = InnerTubeParser.parsePlaylistBrowseResponse("PL123", browseJson)
        assertEquals("Favoritos", page.title)
        assertEquals("Canal Lista", page.author)
        assertEquals(2, page.entries.size)
        assertEquals(Availability.PUBLIC, page.entries[0].availability)
        assertEquals("3:15", page.entries[0].durationLabel)
        assertEquals(Availability.MEMBERS_ONLY, page.entries[1].availability)
        assertEquals("CONT_TOKEN_123", page.continuationToken)
    }

    @Test
    fun `cache respects ttl expiration and invalidation`() {
        var now = 1_000L
        val cache = InnerTubeCache(ttlMs = 60_000L, clock = { now })
        val result = InnerTubeParser.parsePlayerResponse(
            videoId = "v1",
            clientName = "ANDROID_VR",
            userAgent = "UA",
            rawJson = samplePlayerJson,
            fetchedAtMs = now
        )

        cache.putPlayer(result)
        assertNotNull(cache.getValidPlayer("v1"))
        assertEquals("Cgt123abc", cache.getVisitorData())

        now += 30_000L
        assertNotNull(cache.getValidPlayer("v1"))

        now += 40_000L
        assertNull(cache.getValidPlayer("v1"))
        assertNull(cache.getVisitorData())
    }
}
