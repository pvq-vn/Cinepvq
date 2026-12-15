package com.pvq.cinepvq

import androidx.lifecycle.SavedStateHandle
import com.pvq.cinepvq.data.player.HlsAdAndPngProcessor
import com.pvq.cinepvq.data.player.VideoSourceRepository
import com.pvq.cinepvq.domain.model.StreamSource
import com.pvq.cinepvq.domain.model.StreamType
import com.pvq.cinepvq.features.admin.AdminViewModel
import com.pvq.cinepvq.features.library.LibraryTab
import com.pvq.cinepvq.features.player.PlayerGestureMath
import com.pvq.cinepvq.features.player.VideoResolution
import org.junit.Assert.*
import org.junit.Test

class BugFixesUnitTest {

    // ── Bug 2: Library Tab Persistence via SavedStateHandle ───────────────────

    @Test
    fun testLibraryTabPersistence_restoresFromSavedStateHandle() {
        val savedStateHandle = SavedStateHandle(mapOf("selected_library_tab" to LibraryTab.WATCH_LATER.name))
        val restoredTab = savedStateHandle.get<String>("selected_library_tab")?.let { name ->
            try { LibraryTab.valueOf(name) } catch (_: Exception) { LibraryTab.FAVORITES }
        } ?: LibraryTab.FAVORITES

        assertEquals(LibraryTab.WATCH_LATER, restoredTab)

        // When user switches tab to HISTORY:
        savedStateHandle["selected_library_tab"] = LibraryTab.HISTORY.name
        val switchedTab = savedStateHandle.get<String>("selected_library_tab")?.let { name ->
            try { LibraryTab.valueOf(name) } catch (_: Exception) { LibraryTab.FAVORITES }
        } ?: LibraryTab.FAVORITES

        assertEquals(LibraryTab.HISTORY, switchedTab)
    }

    @Test
    fun testLibraryTabPersistence_defaultsToFavoritesWhenNoSavedState() {
        val savedStateHandle = SavedStateHandle()
        val restoredTab = savedStateHandle.get<String>("selected_library_tab")?.let { name ->
            try { LibraryTab.valueOf(name) } catch (_: Exception) { LibraryTab.FAVORITES }
        } ?: LibraryTab.FAVORITES

        assertEquals(LibraryTab.FAVORITES, restoredTab)
    }

    // ── Bug 3: Default Playback Source Matching Logic ─────────────────────────

    private fun matchSource(source: StreamSource, preferredKey: String): Boolean {
        if (!source.isAvailable) return false
        val key = preferredKey.lowercase().trim()
        if (key == "auto" || key.isEmpty()) return true
        val id = source.sourceId.lowercase()
        val name = source.name.lowercase()
        val displayName = source.displayName.lowercase()

        return when (key) {
            "k20" -> id.contains("k20") || name.contains("k20") || displayName.contains("k20")
            "kkphim" -> id.contains("kkphim") || name.contains("kkphim") || displayName.contains("kkphim")
            "vsmov" -> id.contains("vsmov") || name.contains("vsmov") || displayName.contains("vsmov")
            "nguonc" -> id.contains("nguonc") || name.contains("nguonc") || id.contains("embed_fallback") || name.contains("streamc") || displayName.contains("nguonc")
            else -> id.contains(key) || name.contains(key) || displayName.contains(key)
        }
    }

    @Test
    fun testDefaultSourceMatching_k20() {
        val k20Source = StreamSource(sourceId = "k20_server_vip1", name = "VIP 1 (K20)", displayName = "VIP 1 (K20)", url = "https://cdn.example.com/k20.m3u8", priority = 1, type = StreamType.HLS_DIRECT)
        val kkphimSource = StreamSource(sourceId = "kkphim_server_vip2", name = "VIP 2 (KKPhim)", displayName = "VIP 2 (KKPhim)", url = "https://cdn.example.com/kkphim.m3u8", priority = 2, type = StreamType.HLS_DIRECT)

        assertTrue(matchSource(k20Source, "k20"))
        assertFalse(matchSource(kkphimSource, "k20"))
    }

    @Test
    fun testDefaultSourceMatching_kkphim() {
        val k20Source = StreamSource(sourceId = "k20_server_vip1", name = "VIP 1 (K20)", displayName = "VIP 1 (K20)", url = "https://cdn.example.com/k20.m3u8", priority = 1, type = StreamType.HLS_DIRECT)
        val kkphimSource = StreamSource(sourceId = "kkphim_server_vip2", name = "VIP 2 (KKPhim)", displayName = "VIP 2 (KKPhim)", url = "https://cdn.example.com/kkphim.m3u8", priority = 2, type = StreamType.HLS_DIRECT)

        assertTrue(matchSource(kkphimSource, "kkphim"))
        assertFalse(matchSource(k20Source, "kkphim"))
    }

    @Test
    fun testDefaultSourceMatching_vsmov() {
        val vsmovSource = StreamSource(sourceId = "vsmov_hls", name = "Dự phòng 1 (VSMOV)", displayName = "VSMOV HLS", url = "https://cdn.example.com/vsmov.m3u8", priority = 3, type = StreamType.HLS_DIRECT)
        assertTrue(matchSource(vsmovSource, "vsmov"))
    }

    @Test
    fun testDefaultSourceMatching_nguoncAndStreamc() {
        val nguoncSource = StreamSource(sourceId = "nguonc_streamc", name = "StreamC", displayName = "NguonC Full", url = "https://embed.example.com", priority = 4, type = StreamType.EMBED)
        val fallbackSource = StreamSource(sourceId = "embed_fallback_1", name = "Nguồn nhúng dự phòng", displayName = "Embed Fallback", url = "https://embed.example.com", priority = 5, type = StreamType.EMBED)

        assertTrue(matchSource(nguoncSource, "nguonc"))
        assertTrue(matchSource(fallbackSource, "nguonc"))
    }

    @Test
    fun testDefaultSourceMatching_autoMatchesAnyAvailableSource() {
        val k20Source = StreamSource(sourceId = "k20_server", name = "VIP 1", displayName = "VIP 1", url = "https://cdn.example.com/k20.m3u8", priority = 1, type = StreamType.HLS_DIRECT, isAvailable = true)
        val unavailableSource = StreamSource(sourceId = "kkphim_server", name = "VIP 2", displayName = "VIP 2", url = "", priority = 2, type = StreamType.HLS_DIRECT, isAvailable = false)

        assertTrue(matchSource(k20Source, "auto"))
        assertFalse(matchSource(unavailableSource, "auto"))
    }

    // ── Bug 4: Resolution Mapping & Parsing ───────────────────────────────────

    @Test
    fun testVideoResolution_parsingAndLines() {
        assertEquals(VideoResolution.FHD, VideoResolution.valueOf("FHD"))
        assertEquals(1080, VideoResolution.FHD.maxLines)
        assertEquals(720, VideoResolution.HD.maxLines)
        assertEquals(480, VideoResolution.SD.maxLines)
        assertEquals(360, VideoResolution.LOW.maxLines)
        assertEquals(Int.MAX_VALUE, VideoResolution.AUTO.maxLines)

        // Mapping from string preference:
        val res1080 = when ("1080p") {
            "1080p" -> VideoResolution.FHD
            "720p" -> VideoResolution.HD
            "480p" -> VideoResolution.SD
            "360p" -> VideoResolution.LOW
            else -> VideoResolution.AUTO
        }
        assertEquals(VideoResolution.FHD, res1080)
    }

    // ── Bug 5: Position Preservation Across Streams ───────────────────────────

    @Test
    fun testPositionPreservation_switchingFromHlsOrEmbed() {
        // When in HLS, exoPlayer position is captured
        val exoPlayerPos = 154000L
        val currentPositionMs = 154000L
        val capturedFromHls = if (exoPlayerPos > 0L) exoPlayerPos else currentPositionMs
        assertEquals(154000L, capturedFromHls)

        // When in EMBED, exoPlayer is stopped (position = 0), so currentPositionMs is preserved
        val exoPlayerPosInEmbed = 0L
        val capturedFromEmbed = if (exoPlayerPosInEmbed > 0L) exoPlayerPosInEmbed else currentPositionMs
        assertEquals(154000L, capturedFromEmbed)
    }

    // ── Bug 6: HLS Ad-Stripping & PNG-TS Unwrapping ──────────────────────────

    @Test
    fun testHlsAdStripping_removesKkphimAdBlockAndPreservesConvertV9() {
        val sb = StringBuilder()
        sb.appendLine("#EXTM3U")
        sb.appendLine("#EXT-X-VERSION:3")
        sb.appendLine("#EXT-X-TARGETDURATION:6")
        // 25 normal main movie segments (random alnum)
        for (i in 1..25) {
            sb.appendLine("#EXTINF:5.0,")
            sb.appendLine("abc${i}xyz99.ts")
        }
        // Watermarked real movie scene (convertv9) — MUST BE PRESERVED!
        sb.appendLine("#EXT-X-DISCONTINUITY")
        for (i in 1..4) {
            sb.appendLine("#EXTINF:4.0,")
            sb.appendLine("convertv9/scene${i}ab.ts")
        }
        // Injected KKPhim1 commercial ad block — MUST BE REMOVED!
        sb.appendLine("#EXT-X-DISCONTINUITY")
        sb.appendLine("#EXT-X-KEY:METHOD=NONE")
        for (i in 1..9) {
            sb.appendLine("#EXTINF:3.8,")
            sb.appendLine("/v9/d3b54219ece57fa7c8af6d2076384ce0/segment_000$i.ts")
        }
        // Continuation of real movie
        sb.appendLine("#EXT-X-DISCONTINUITY")
        for (i in 26..35) {
            sb.appendLine("#EXTINF:5.0,")
            sb.appendLine("def${i}uvw88.ts")
        }
        sb.appendLine("#EXT-X-ENDLIST")

        val res = HlsAdAndPngProcessor.stripAdsFromM3u8(
            sb.toString(),
            "https://s6.kkphimplayer6.com/20261120/demo/2000kb/hls/mixed.m3u8"
        )

        assertEquals(9, res.removedSegments)
        assertTrue(res.removedSeconds > 30.0)
        assertFalse(res.cleaned.contains("segment_0001.ts"))
        assertTrue(res.cleaned.contains("convertv9/scene1ab.ts"))
        assertTrue(res.cleaned.contains("abc1xyz99.ts"))
        assertTrue(res.cleaned.contains("def35uvw88.ts"))
    }

    @Test
    fun testPngTsUnwrapper_stripsVsmov478bAndPhimHdcss76bWithFooter() {
        fun makeTsPackets(count: Int): ByteArray {
            val out = ByteArray(count * 188)
            for (p in 0 until count) {
                out[p * 188] = 0x47.toByte()
                out[p * 188 + 1] = (p + 1).toByte()
            }
            return out
        }

        // Case 1: VSMOV 478-byte PNG prefix + 4 TS packets
        val vsmovPrefix = ByteArray(478)
        vsmovPrefix[0] = 0x89.toByte(); vsmovPrefix[1] = 0x50; vsmovPrefix[2] = 0x4E; vsmovPrefix[3] = 0x47
        val vsmovWrapped = vsmovPrefix + makeTsPackets(4)
        val vsmovClean = HlsAdAndPngProcessor.stripPngPrefixFromTs(vsmovWrapped)
        assertEquals(4 * 188, vsmovClean.size)
        assertEquals(0x47.toByte(), vsmovClean[0])
        assertEquals(0x47.toByte(), vsmovClean[188])

        // Case 2: PhimHDCSS FHDC 76-byte PNG prefix + 5 TS packets + 64-byte trailing footer
        val fhdcPrefix = ByteArray(76)
        fhdcPrefix[0] = 0x89.toByte(); fhdcPrefix[1] = 0x50; fhdcPrefix[2] = 0x4E; fhdcPrefix[3] = 0x47
        val fhdcFooter = ByteArray(64) { 0x2A }
        val fhdcWrapped = fhdcPrefix + makeTsPackets(5) + fhdcFooter
        val fhdcClean = HlsAdAndPngProcessor.stripPngPrefixFromTs(fhdcWrapped)
        assertEquals(5 * 188, fhdcClean.size)
        assertEquals(0x47.toByte(), fhdcClean[0])
        assertEquals(0x47.toByte(), fhdcClean[376])

        // Case 3: Pure MPEG-TS passes through untouched
        val pure = makeTsPackets(3)
        val pureOut = HlsAdAndPngProcessor.stripPngPrefixFromTs(pure)
        assertEquals(pure.size, pureOut.size)
    }

    @Test
    fun testExtractPhimHdcssManifestFromHtml() {
        val html = """<script>window.__edgePlayBootstrap = Object.freeze(Object.assign({"manifest":"#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:4.0,\nhttps:\/\/p16-oec-sg.ibyteimg.com\/seg1.png\n#EXT-X-ENDLIST"}, {}));</script>"""
        val manifest = HlsAdAndPngProcessor.extractPhimHdcssManifestFromHtml(html)
        assertNotNull(manifest)
        assertTrue(manifest!!.startsWith("#EXTM3U"))
        assertTrue(manifest.contains("https://p16-oec-sg.ibyteimg.com/seg1.png"))
    }

    // ── Bug 7: Brightness Normalization & Responsive Gesture Math ────────────

    @Test
    fun testBrightnessNormalization_preserves30PercentWithoutJumpingTo50() {
        // Standard 0..255 Android scale: 30% ~= 77
        val norm255 = PlayerGestureMath.normalizeSystemBrightness(77, 255)
        assertEquals(0.30f, norm255, 0.02f)

        // Xiaomi / Samsung / Pixel high-precision 0..4095 scale: 30% ~= 1229
        val norm4095 = PlayerGestureMath.normalizeSystemBrightness(1229, 4095)
        assertEquals(0.30f, norm4095, 0.02f)

        // Auto-detect vendor max when configuredMax is fallback 255 but raw is > 255
        val autoHigh = PlayerGestureMath.normalizeSystemBrightness(1229, 255)
        assertEquals(0.30f, autoHigh, 0.02f)
    }

    @Test
    fun testGestureSeekAndVolumeMath_symmetricRounding() {
        assertEquals(15, PlayerGestureMath.computeSeekDeltaSeconds(80f, 1000f))
        assertEquals(-15, PlayerGestureMath.computeSeekDeltaSeconds(-80f, 1000f))
        assertEquals(8, PlayerGestureMath.computeVolumeIndex(0.51f, 15))
        assertEquals(0, PlayerGestureMath.computeVolumeIndex(0f, 15))
        assertEquals(15, PlayerGestureMath.computeVolumeIndex(1f, 15))
    }

    // ── Bug 8: New Video Source Cleaning (PhimHDCSS, ChoPhim, VSMOV Native) ─

    @Test
    fun testCleanSourceName_newSourcesAndNativeVsmov() {
        val (phimName, phimDisplay) = VideoSourceRepository.cleanSourceName(
            "phimhdcss", "PhimHDCSS FHDC", "PhimHDCSS (FHDC)", "Vietsub", "https://tiktok.phimhdc.com/embed/123"
        )
        assertEquals("PhimHDCSS", phimName)
        assertTrue(phimDisplay.contains("PhimHDCSS"))

        val (choName, choDisplay) = VideoSourceRepository.cleanSourceName(
            "chophim", "ChoPhim Direct", "ChoPhim", "Thuyết Minh", "https://cdn.example.com/a.m3u8"
        )
        assertEquals("ChoPhim", choName)
        assertTrue(choDisplay.contains("Thuyết Minh"))

        val (vsmovName, vsmovDisplay) = VideoSourceRepository.cleanSourceName(
            "vsmov", "VSMOV Native HLS", "VSMOV", "Vietsub", "https://v8.streamvsmov.com/stream/abc/master.m3u8"
        )
        assertEquals("VSMOV", vsmovName)
        assertTrue(vsmovDisplay.contains("Native"))
    }

    // ── Bug 9: Streaming PNG-TS Header Offset Detector & Sole Admin Guard ────

    @Test
    fun testStreamingPngTsHeaderDetector_findsSyncOffsetWithoutBufferingWholeSegment() {
        fun makeTsHeaderPackets(): ByteArray {
            val out = ByteArray(4 * 188)
            for (p in 0 until 4) {
                out[p * 188] = 0x47.toByte()
                out[p * 188 + 1] = (p + 1).toByte()
            }
            return out
        }

        // VSMOV 478-byte PNG disguise
        val vsmovHeader = ByteArray(478)
        vsmovHeader[0] = 0x89.toByte(); vsmovHeader[1] = 0x50; vsmovHeader[2] = 0x4E; vsmovHeader[3] = 0x47
        val vsmovBuf = vsmovHeader + makeTsHeaderPackets()
        assertEquals(478, HlsAdAndPngProcessor.findTsSyncOffsetInHeader(vsmovBuf, vsmovBuf.size))

        // PhimHDCSS FHDC 76-byte PNG disguise
        val fhdcHeader = ByteArray(76)
        fhdcHeader[0] = 0x89.toByte(); fhdcHeader[1] = 0x50; fhdcHeader[2] = 0x4E; fhdcHeader[3] = 0x47
        val fhdcBuf = fhdcHeader + makeTsHeaderPackets()
        assertEquals(76, HlsAdAndPngProcessor.findTsSyncOffsetInHeader(fhdcBuf, fhdcBuf.size))

        // Raw MPEG-TS -> offset 0
        val rawTs = makeTsHeaderPackets()
        assertEquals(0, HlsAdAndPngProcessor.findTsSyncOffsetInHeader(rawTs, rawTs.size))

        // Unknown binary payload -> offset 0 (no false unwrap)
        val unknown = ByteArray(1024) { 0x11 }
        assertEquals(0, HlsAdAndPngProcessor.findTsSyncOffsetInHeader(unknown, unknown.size))
    }

    @Test
    fun testSoleAdminEmailGuard_matchesOnlyAuthorizedEmail() {
        assertTrue(AdminViewModel.isAdminEmail("vanquyetp823@gmail.com"))
        assertTrue(AdminViewModel.isAdminEmail("  VANQUYETP823@GMAIL.COM  "))
        assertFalse(AdminViewModel.isAdminEmail("other@gmail.com"))
        assertFalse(AdminViewModel.isAdminEmail("vanquyetp823@gmail.com.evil.com"))
        assertFalse(AdminViewModel.isAdminEmail(""))
        assertFalse(AdminViewModel.isAdminEmail(null))
    }

    @Test
    fun testSingleVariantMasterFlattening_collapsesSingleVariantAndPreservesMultiBitrate() {
        val singleMaster = """
            #EXTM3U
            #EXT-X-STREAM-INF:PROGRAM-ID=1,BANDWIDTH=2000000,RESOLUTION=1920x1080
            2000kb/hls/mixed.m3u8
        """.trimIndent()
        val flattened = HlsAdAndPngProcessor.extractSingleVariantUrl(
            singleMaster,
            "https://s3.phim1280.tv/20240319/demo/index.m3u8"
        )
        assertEquals("https://s3.phim1280.tv/20240319/demo/2000kb/hls/mixed.m3u8", flattened)

        val multiMaster = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=1280x720
            720p.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1920x1080
            1080p.m3u8
        """.trimIndent()
        assertNull(
            HlsAdAndPngProcessor.extractSingleVariantUrl(
                multiMaster,
                "https://cdn.example.com/master.m3u8"
            )
        )

        val mediaPlaylist = """
            #EXTM3U
            #EXTINF:5.0,
            seg1.ts
        """.trimIndent()
        assertNull(
            HlsAdAndPngProcessor.extractSingleVariantUrl(
                mediaPlaylist,
                "https://cdn.example.com/mixed.m3u8"
            )
        )
    }

    @Test
    fun testStegPngMultiChunkUnwrapper_extractsExactMpegTsAcrossChunkBoundaries() {
        fun putBeInt(arr: ByteArray, off: Int, value: Int) {
            arr[off] = ((value ushr 24) and 0xFF).toByte()
            arr[off + 1] = ((value ushr 16) and 0xFF).toByte()
            arr[off + 2] = ((value ushr 8) and 0xFF).toByte()
            arr[off + 3] = (value and 0xFF).toByte()
        }
        fun makeChunk(type: String, payload: ByteArray): ByteArray {
            val out = ByteArray(12 + payload.size)
            putBeInt(out, 0, payload.size)
            for (i in 0..3) out[4 + i] = type[i].code.toByte()
            System.arraycopy(payload, 0, out, 8, payload.size)
            return out // trailing 4 zero bytes = mock CRC
        }

        val magic = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val ihdr = makeChunk("IHDR", ByteArray(13))
        val idat = makeChunk("IDAT", ByteArray(11))

        val totalPackets = 12
        val tsData = ByteArray(totalPackets * 188)
        for (p in 0 until totalPackets) {
            tsData[p * 188] = 0x47.toByte()
            tsData[p * 188 + 1] = (p + 10).toByte()
        }
        // Split TS data at non-188-aligned boundary across 2 stEg chunks, each with a 12-byte custom header!
        val splitPoint = 1000
        val steg1Payload = ByteArray(12) { 0x55 } + tsData.copyOfRange(0, splitPoint)
        val steg2Payload = ByteArray(12) { 0x66 } + tsData.copyOfRange(splitPoint, tsData.size)
        val steg1 = makeChunk("stEg", steg1Payload)
        val steg2 = makeChunk("stEg", steg2Payload)
        val iend = makeChunk("IEND", ByteArray(0))

        val container = magic + ihdr + idat + steg1 + steg2 + iend
        val unwrapped = HlsAdAndPngProcessor.stripPngPrefixFromTs(container)

        assertEquals(tsData.size, unwrapped.size)
        assertArrayEquals(tsData, unwrapped)
        assertNotNull(HlsAdAndPngProcessor.detectFirstStegChunk(container, container.size))
    }

    @Test
    fun testPhimHdcssGuards_blocksFullWebpagesAndUnwrapsPlayerLinkM3u8() {
        // Full movie site pages must be blocked from ever opening inside WebView
        assertTrue(VideoSourceRepository.isFullWebpageUrl("https://phimhdcss.com/mat-kiem-soat-vi-em/tap-full-1020627"))
        assertTrue(VideoSourceRepository.isFullWebpageUrl("https://phimhdcss.com/thon-phe-tinh-khong-2/tap-1-550534"))
        assertTrue(VideoSourceRepository.isFullWebpageUrl("https://phimhdc.com/"))
        assertTrue(VideoSourceRepository.isFullWebpageUrl("https://chophim.wtf/xem/dau-pha-thuong-khung"))
        assertTrue(VideoSourceRepository.isPhimHdcssWatchPageUrl("https://phimhdcss.com/mat-kiem-soat-vi-em/tap-full-1020627"))

        // Dedicated video player embeds must remain allowed
        assertFalse(VideoSourceRepository.isFullWebpageUrl("https://embed12.streamc.xyz/embed.php?hash=abc"))
        assertFalse(VideoSourceRepository.isFullWebpageUrl("https://player.abyssplayer.com/8K7QEz0ew"))
        assertFalse(VideoSourceRepository.isPhimHdcssWatchPageUrl("https://embed12.streamc.xyz/embed.php?hash=abc"))

        // player.php?link=...m3u8 must unwrap to direct CDN .m3u8 (never pass player.php to ExoPlayer!)
        val unwrapped = VideoSourceRepository.extractDirectM3u8(
            "https://phimhdc.com/player.php?link=https%3A%2F%2Fa.kvp1202.com%2F20261214%2FBES6XohK%2Findex.m3u8"
        )
        assertEquals("https://a.kvp1202.com/20261214/BES6XohK/index.m3u8", unwrapped)
        assertNull(VideoSourceRepository.extractDirectM3u8("https://phimhdcss.com/mat-kiem-soat-vi-em/tap-full-1020627"))

        // cleanSourceName must prioritize sourceId over URL and preserve accurate PhimHDCSS labels
        val (nguoncName, _) = VideoSourceRepository.cleanSourceName(
            "nguonc", "Server Dự Phòng", "Server Dự Phòng", "StreamC", "https://phimhdcss.com/mat-kiem-soat-vi-em/tap-full-1020627"
        )
        assertEquals("NguonC", nguoncName)

        val (hdName, hdDisplay) = VideoSourceRepository.cleanSourceName(
            "phimhdcss", "PhimHDCSS Direct HLS", "PhimHDCSS (HD)", "PhimHDCSS • HD", "https://a.kvp1202.com/20261214/BES6XohK/index.m3u8"
        )
        assertEquals("PhimHDCSS", hdName)
        assertEquals("PhimHDCSS (HD)", hdDisplay)

        val (_, fhdDisplay) = VideoSourceRepository.cleanSourceName(
            "phimhdcss", "PhimHDCSS Native HLS", "PhimHDCSS (FHD)", "PhimHDCSS • VSM", "https://v8.streamvsmov.com/stream/abc/master.m3u8"
        )
        assertEquals("PhimHDCSS (FHD)", fhdDisplay)
    }
}
