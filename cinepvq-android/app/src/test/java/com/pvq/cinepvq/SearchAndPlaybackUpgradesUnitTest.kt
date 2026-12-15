package com.pvq.cinepvq

import com.pvq.cinepvq.data.movie.ActorSearchEngine
import com.pvq.cinepvq.data.movie.MovieSearchMerger
import com.pvq.cinepvq.data.player.HlsAdAndPngProcessor
import com.pvq.cinepvq.domain.model.EpisodeItem
import com.pvq.cinepvq.domain.model.EpisodeServer
import com.pvq.cinepvq.domain.model.Movie
import com.pvq.cinepvq.domain.model.MovieDetail
import org.junit.Assert.*
import org.junit.Test

class SearchAndPlaybackUpgradesUnitTest {

    // ── Req 4.1: Duplicate Movie Merging ("Cổ Nhạc Phong Hoa Lục") ────────────

    @Test
    fun testMergeMovies_coNhacPhongHoaLuc_merges28And30EpisodesIntoSingleCard() {
        val kkphimVersion = Movie(
            slug = "the-melody-of-love",
            name = "Cổ Nhạc Phong Hoa Lục",
            originalName = "The Melody of Love",
            thumbUrl = "https://phimimg.com/upload/vod/2026-co-nhac-thumb.jpg",
            posterUrl = "https://phimimg.com/upload/vod/2026-co-nhac-poster.jpg",
            year = "2026",
            episodeCurrent = "Tập 28",
            quality = "FHD",
            time = "45 phút/tập"
        )
        val nguoncVersion = Movie(
            slug = "co-nhac-phong-hoa-luc",
            name = "Cổ Nhạc Phong Hoa Lục",
            originalName = null,
            thumbUrl = "https://phim.nguonc.com/public/images/Film/co-nhac.jpg",
            posterUrl = "",
            year = "",
            episodeCurrent = "Tập 30",
            quality = "HD",
            time = ""
        )

        val merged = MovieSearchMerger.mergeMovies(listOf(kkphimVersion, nguoncVersion))

        assertEquals("Duplicate entries for Cổ Nhạc Phong Hoa Lục must merge into 1 item", 1, merged.size)
        val single = merged[0]
        assertEquals("Cổ Nhạc Phong Hoa Lục", single.name)
        assertEquals("Tập 30", single.episodeCurrent)
        assertEquals("2026", single.year)
        assertEquals("FHD", single.quality)
        assertEquals("The Melody of Love", single.originalName)
        assertTrue(single.thumbUrl.contains("phimimg.com"))
        // Must pick highest-episode slug as primary and retain the other slug as alternate
        assertEquals("co-nhac-phong-hoa-luc", single.slug)
        assertTrue(single.alternateSlugs.contains("the-melody-of-love"))
    }

    @Test
    fun testMergeMovies_handlesAccentedVsUnaccentedAndPreservesDistinctSeasonsAndYears() {
        val accentTitle = Movie(slug = "dau-pha-thuong-khung", name = "Đấu Phá Thương Khung", year = "2023", episodeCurrent = "Tập 40", quality = "FHD")
        val noAccentTitle = Movie(slug = "dau-pha-thuong-khung-hd", name = "Dau Pha Thuong Khung", year = "", episodeCurrent = "Hoàn Tất (45/45)", quality = "HD")
        val season1 = Movie(slug = "tro-choi-con-muc", name = "Trò Chơi Con Mực", year = "2021", episodeCurrent = "Hoàn Tất (9/9)")
        val season2 = Movie(slug = "tro-choi-con-muc-phan-2", name = "Trò Chơi Con Mực Phần 2", year = "2024", episodeCurrent = "Hoàn Tất (7/7)")
        val remake1986 = Movie(slug = "tay-du-ky-1986", name = "Tây Du Ký", year = "1986", episodeCurrent = "Hoàn Tất (25/25)")
        val remake2011 = Movie(slug = "tay-du-ky-2011", name = "Tây Du Ký", year = "2011", episodeCurrent = "Hoàn Tất (60/60)")

        val merged = MovieSearchMerger.mergeMovies(
            listOf(accentTitle, noAccentTitle, season1, season2, remake1986, remake2011)
        )

        // dau-pha merges (2->1); season1 & season2 stay separate (2); remake1986 & remake2011 stay separate (2) => 5 total
        assertEquals(5, merged.size)
        val mergedDauPha = merged.first { it.name.contains("Đấu Phá") }
        assertEquals("Hoàn Tất (45/45)", mergedDauPha.episodeCurrent)
        assertEquals("2023", mergedDauPha.year)
        assertTrue(mergedDauPha.alternateSlugs.contains("dau-pha-thuong-khung"))
    }

    @Test
    fun testMergeMovieDetails_unifiesEpisodesUpTo30AndPreservesDirectM3u8AndEmbeds() {
        val kkEps = (1..28).map { i ->
            EpisodeItem(
                name = "Tập ${i.toString().padStart(2, '0')}",
                slug = "tap-${i.toString().padStart(2, '0')}",
                embed = "https://player.phimapi.com/player/?url=https://a.kvp1202.com/ep$i/index.m3u8",
                m3u8Url = "https://a.kvp1202.com/ep$i/index.m3u8"
            )
        }
        val nguoncEps = (1..30).map { i ->
            EpisodeItem(
                name = "$i",
                slug = "tap-$i",
                embed = "https://embed12.streamc.xyz/embed.php?hash=ep$i",
                m3u8Url = null
            )
        }

        val detail30 = MovieDetail(
            slug = "co-nhac-phong-hoa-luc",
            name = "Cổ Nhạc Phong Hoa Lục",
            episodeCurrent = "Tập 30",
            quality = "HD",
            episodes = listOf(EpisodeServer("Vietsub #1", nguoncEps))
        )
        val detail28 = MovieDetail(
            slug = "the-melody-of-love",
            name = "Cổ Nhạc Phong Hoa Lục",
            originalName = "The Melody of Love",
            description = "Bộ phim cổ trang âm nhạc hấp dẫn.",
            year = "2026",
            episodeCurrent = "Tập 28",
            quality = "FHD",
            actor = "Trần Hâm Hải, Lý Lan Địch",
            episodes = listOf(EpisodeServer("Vietsub", kkEps))
        )

        val unified = MovieSearchMerger.mergeMovieDetails(detail30, listOf(detail28))

        assertEquals(1, unified.episodes.size)
        val unifiedEps = unified.episodes[0].items
        assertEquals("Merged episode list must contain all 30 episodes", 30, unifiedEps.size)
        // Ep 1 keeps direct KKPhim m3u8 for instant playback
        assertEquals("https://a.kvp1202.com/ep1/index.m3u8", unifiedEps[0].m3u8Url)
        // Ep 29 & 30 are present from the 30-episode dataset
        assertEquals("https://embed12.streamc.xyz/embed.php?hash=ep29", unifiedEps[28].embed)
        assertEquals("https://embed12.streamc.xyz/embed.php?hash=ep30", unifiedEps[29].embed)
        // Metadata enriched from richest source
        assertEquals("2026", unified.year)
        assertEquals("FHD", unified.quality)
        assertEquals("Trần Hâm Hải, Lý Lan Địch", unified.actor)
        assertTrue(unified.alternateSlugs.contains("the-melody-of-love"))
    }

    // ── Req 4.2: Actor Search Normalization & Filmography Matching ────────────

    @Test
    fun testActorSearch_matchesVietnameseAccentedUnaccentedAndInternationalNames() {
        val credits = "Triệu Lộ Tư, Ngô Lỗi, Quách Đào"
        assertTrue(ActorSearchEngine.matchesPersonInCredits("Triệu Lộ Tư", credits, ""))
        assertTrue(ActorSearchEngine.matchesPersonInCredits("Trieu Lo Tu", credits, ""))
        assertTrue(ActorSearchEngine.matchesPersonInCredits("trieu lo tu", credits, ""))
        assertTrue(ActorSearchEngine.matchesPersonInCredits("Ngo Loi", credits, ""))
        assertFalse(ActorSearchEngine.matchesPersonInCredits("Dương Tử", credits, ""))

        assertTrue(ActorSearchEngine.matchesPersonInCredits("Tom Cruise", "Tom Cruise, Rebecca Ferguson", ""))
        assertTrue(ActorSearchEngine.matchesPersonInCredits("Trấn Thành", "", "Trấn Thành"))
    }

    @Test
    fun testActorSearch_cleanFilmTitleAndFilmographyMatching() {
        assertEquals("Rampant", ActorSearchEngine.cleanFilmTitle("Rampant (phim)"))
        assertEquals("Born to Be Alive", ActorSearchEngine.cleanFilmTitle("Born to Be Alive (TV series)"))
        assertEquals("Tinh hán xán lạn", ActorSearchEngine.cleanFilmTitle("Tinh hán xán lạn (2022)"))

        val matchedMovie = Movie(
            slug = "tha-thi-thien-ha",
            name = "Thả Thí Thiên Hạ",
            originalName = "Who Rules The World",
            year = "2022"
        )
        val matchedByEn = Movie(
            slug = "vo-tinh-nhat-duoc-tong-tai",
            name = "Vô Tình Nhặt Được Tổng Tài",
            originalName = "Please Feel At Ease Mr. Ling",
            year = "2021"
        )
        val unrelatedMovie = Movie(
            slug = "hoa-thieu-hong-lien-tu",
            name = "Hỏa Thiêu Hồng Liên Tự",
            originalName = "Burning Paradise",
            year = "1994"
        )

        val falsePrefixMovie = Movie(
            slug = "bo-gia-vung-harlem-phan-3",
            name = "Bố Già Vùng Harlem (Phần 3)",
            originalName = "Godfather of Harlem",
            year = "2023"
        )

        assertTrue(ActorSearchEngine.isMovieMatchingFilmography(matchedMovie, "Thả thí thiên hạ", "Who Rules the World", "2022"))
        assertTrue(ActorSearchEngine.isMovieMatchingFilmography(matchedByEn, "", "Please Feel at Ease Mr. Ling", "2021"))
        assertFalse(ActorSearchEngine.isMovieMatchingFilmography(unrelatedMovie, "Tinh hán xán lạn", "Love Like the Galaxy", "2022"))
        assertFalse(ActorSearchEngine.isMovieMatchingFilmography(falsePrefixMovie, "Bố già", "Dad, I'm Sorry", "2021"))
    }

    // ── Req 1: Video Playback — WebVTT Normalizer, Domain Headers & Large PNG ─

    @Test
    fun testNormalizeWebVtt_fixesVsmovCommaTimestampsAndBom() {
        val brokenVsmovSub = "\uFEFFWEBVTT\r\n\r\n1\r\n00:01:41,140 --> 00:01:43,470\r\nĐẤU PHÁ THƯƠNG KHUNG\r\n"
        val fixed = HlsAdAndPngProcessor.normalizeWebVtt(brokenVsmovSub)

        assertTrue(fixed.startsWith("WEBVTT"))
        assertTrue(fixed.contains("00:01:41.140 --> 00:01:43.470"))
        assertFalse(fixed.contains("00:01:41,140"))
        assertFalse(fixed.contains("\uFEFF"))

        val rawSrt = "1\n00:00:05,200 --> 00:00:08,500\nXin chào"
        val converted = HlsAdAndPngProcessor.normalizeWebVtt(rawSrt)
        assertTrue(converted.startsWith("WEBVTT\n\n"))
        assertTrue(converted.contains("00:00:05.200 --> 00:00:08.500"))
    }

    @Test
    fun testResolveHeadersForUrl_injectsVsmovPhimHdcssK20AndStripsByteImgReferer() {
        // 1. VSMOV subtitle shared onto PhimHDCSS (empty defaultHeaders) must auto-inject Origin + Referer
        val vsmovHeaders = HlsAdAndPngProcessor.resolveHeadersForUrl(
            "https://v8.streamvsmov.com/video/abc/subtitle/vie.vtt",
            emptyMap()
        )
        assertEquals("https://v8.streamvsmov.com", vsmovHeaders["Origin"])
        assertEquals("https://v8.streamvsmov.com/", vsmovHeaders["Referer"])

        // 2. ByteImg/TikTok CDN must strip foreign Referer/Origin to avoid 403 hotlink errors
        val byteImgHeaders = HlsAdAndPngProcessor.resolveHeadersForUrl(
            "https://p16-oec-sg.ibyteimg.com/tos-alisg-i-aphluv4xwc-sg/seg1.png",
            mapOf("Referer" to "https://phimhdcss.com/", "Origin" to "https://phimhdcss.com")
        )
        assertNull(byteImgHeaders["Referer"])
        assertNull(byteImgHeaders["Origin"])

        // 3. PhimHDCSS embed/manifest gets phimhdcss Referer
        val phimHdcHeaders = HlsAdAndPngProcessor.resolveHeadersForUrl(
            "https://tiktok.phimhdc.com/embed/123?et=999",
            emptyMap()
        )
        assertEquals("https://phimhdcss.com/", phimHdcHeaders["Referer"])

        // 4. K20 proxy gets Origin + Referer
        val k20Headers = HlsAdAndPngProcessor.resolveHeadersForUrl(
            "https://sc.k-20.xyz/proxy-playlist.m3u8?url=abc",
            emptyMap()
        )
        assertEquals("https://cinepvq.vercel.app", k20Headers["Origin"])
    }

    @Test
    fun testLargePngPrefixUnwrap_detectsTsOffsetBeyond2048Bytes() {
        val pngHeader = ByteArray(3200)
        pngHeader[0] = 0x89.toByte()
        pngHeader[1] = 0x50
        pngHeader[2] = 0x4E
        pngHeader[3] = 0x47
        val tsPayload = ByteArray(4 * 188)
        for (p in 0 until 4) {
            tsPayload[p * 188] = 0x47.toByte()
            tsPayload[p * 188 + 1] = p.toByte()
        }
        val combined = pngHeader + tsPayload
        assertTrue(HlsAdAndPngProcessor.isDisguisedImageMagic(combined, combined.size))
        assertEquals(3200, HlsAdAndPngProcessor.findTsSyncOffsetInHeader(combined, combined.size))
    }
}
