package com.pvq.cinepvq.data.movie

import com.pvq.cinepvq.domain.model.EpisodeItem
import com.pvq.cinepvq.domain.model.EpisodeServer
import com.pvq.cinepvq.domain.model.Movie
import com.pvq.cinepvq.domain.model.MovieDetail
import java.text.Normalizer
import kotlin.math.abs

/**
 * Deduplicates and merges duplicate movie records coming from multiple catalog datasets
 * (KKPhim1, NguonC, VSMOV, PhimHDCSS, ChoPhim) into a single canonical entry:
 * - Recognizes Vietnamese accented/unaccented titles, original names, years, and normalized slugs.
 * - Preserves distinct seasons (e.g. Phần 1 vs Phần 2) and distinct remake years (e.g. 1986 vs 2011).
 * - Retains richest metadata, highest/latest episode count, and merges all alternate slugs so
 *   detail & player screens expose the full union of episodes and video sources.
 */
object MovieSearchMerger {

    private val DIACRITICS_RE = Regex("[\\u0300-\\u036f]")
    private val NON_ALNUM_SPACE_RE = Regex("[^a-z0-9\\u4e00-\\u9fff\\u3040-\\u30ff\\uac00-\\ud7af]+")
    private val MULTI_SPACE_RE = Regex("\\s+")
    private val EXPLICIT_SEASON_RE = Regex(
        """(?i)(?:\b(?:phan|season|mua|part)\s*(\d+|[ivx]+)\b|\b[ps](\d{1,2})\b)"""
    )
    private val TRAILING_ROMAN_RE = Regex("""\s+(ii|iii|iv|v|vi|vii|viii|ix|x)$""", RegexOption.IGNORE_CASE)
    private val TRAILING_SEASON_NUM_RE = Regex("""\s+([2-9]|1[0-9])$""")
    private val YEAR_4_RE = Regex("""\b(19\d{2}|20\d{2})\b""")
    private val EP_PAIR_RE = Regex("""(\d+)\s*/\s*(\d+)""")
    private val ANY_DIGITS_RE = Regex("""(\d+)""")

    fun normalizeVietnamese(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val lowered = raw.lowercase()
            .replace('đ', 'd')
            .replace('Đ', 'd')
        val decomposed = Normalizer.normalize(lowered, Normalizer.Form.NFD)
        return DIACRITICS_RE.replace(decomposed, "")
            .replace(NON_ALNUM_SPACE_RE, " ")
            .replace(MULTI_SPACE_RE, " ")
            .trim()
    }

    fun normalizeSlugAsText(slug: String?): String {
        if (slug.isNullOrBlank()) return ""
        return normalizeVietnamese(slug.replace('-', ' ').replace('_', ' '))
    }

    private fun romanToInt(roman: String): Int? = when (roman.lowercase()) {
        "i" -> 1
        "ii" -> 2
        "iii" -> 3
        "iv" -> 4
        "v" -> 5
        "vi" -> 6
        "vii" -> 7
        "viii" -> 8
        "ix" -> 9
        "x" -> 10
        else -> null
    }

    /**
     * Extracts a normalized (baseTitle, seasonNumber) pair so Season 1 and Season 2 are never merged,
     * while "Cổ Nhạc Phong Hoa Lục" and "Co Nhac Phong Hoa Luc" produce the exact same key.
     */
    fun extractTitleAndSeason(raw: String?): Pair<String, Int?> {
        val norm = normalizeVietnamese(raw)
        if (norm.isEmpty()) return "" to null

        var season: Int? = null
        var cleaned = norm

        val explicitMatch = EXPLICIT_SEASON_RE.find(cleaned)
        if (explicitMatch != null) {
            val g1 = explicitMatch.groupValues[1]
            val g2 = explicitMatch.groupValues[2]
            val numStr = g1.ifBlank { g2 }
            season = numStr.toIntOrNull() ?: romanToInt(numStr)
            cleaned = cleaned.removeRange(explicitMatch.range).replace(MULTI_SPACE_RE, " ").trim()
        } else {
            val romanMatch = TRAILING_ROMAN_RE.find(cleaned)
            if (romanMatch != null) {
                season = romanToInt(romanMatch.groupValues[1])
                cleaned = cleaned.removeRange(romanMatch.range).trim()
            } else {
                val trailNumMatch = TRAILING_SEASON_NUM_RE.find(cleaned)
                if (trailNumMatch != null) {
                    val candidateBase = cleaned.removeRange(trailNumMatch.range).trim()
                    // Only treat trailing number as a season if the remaining title has >= 2 words
                    if (candidateBase.contains(' ') && candidateBase.length >= 6) {
                        season = trailNumMatch.groupValues[1].toIntOrNull()
                        cleaned = candidateBase
                    }
                }
            }
        }
        return cleaned to season
    }

    fun parseYear(year: String?): Int? {
        if (year.isNullOrBlank()) return null
        return YEAR_4_RE.find(year)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    fun parseEpisodeCount(episodeCurrent: String?): Int {
        if (episodeCurrent.isNullOrBlank()) return 0
        val lower = normalizeVietnamese(episodeCurrent)
        if (lower.contains("trailer") || lower.contains("sap chieu")) return 0
        // Handle "Hoàn Tất (30/30)" or "Tập 28/30" -> first number is released episode count
        val pairMatch = EP_PAIR_RE.find(lower)
        if (pairMatch != null) {
            return pairMatch.groupValues[1].toIntOrNull() ?: 0
        }
        val digitMatch = ANY_DIGITS_RE.find(lower)
        if (digitMatch != null) {
            return digitMatch.groupValues[1].toIntOrNull() ?: 0
        }
        if (lower.contains("full") || lower.contains("hoan tat")) return 1
        return 0
    }

    fun isCompletedEpisodeLabel(episodeCurrent: String?): Boolean {
        if (episodeCurrent.isNullOrBlank()) return false
        val lower = normalizeVietnamese(episodeCurrent)
        if (lower.contains("hoan tat") || lower.contains("full")) return true
        val pair = EP_PAIR_RE.find(lower)
        if (pair != null) {
            val cur = pair.groupValues[1].toIntOrNull() ?: 0
            val tot = pair.groupValues[2].toIntOrNull() ?: 0
            if (cur > 0 && cur >= tot) return true
        }
        return false
    }

    private fun qualityRank(quality: String?): Int {
        val q = quality?.uppercase()?.trim() ?: ""
        return when {
            q.contains("4K") || q.contains("2160") -> 5
            q.contains("FHD") || q.contains("1080") -> 4
            q.contains("HD") || q.contains("720") -> 3
            q.contains("SD") || q.contains("480") -> 2
            q.contains("CAM") || q.contains("TS") -> 1
            else -> 0
        }
    }

    private fun hasVietnameseDiacritics(s: String): Boolean {
        return s.any { ch -> ch.code > 127 }
    }

    private fun seasonsCompatible(s1: Int?, s2: Int?): Boolean {
        if (s1 == null && s2 == null) return true
        if (s1 == s2) return true
        if ((s1 == null && s2 == 1) || (s2 == null && s1 == 1)) return true
        return false
    }

    private fun yearsCompatible(y1: Int?, y2: Int?): Boolean {
        if (y1 == null || y2 == null) return true
        return abs(y1 - y2) <= 1
    }

    fun areSameMovie(a: Movie, b: Movie): Boolean {
        if (a.slug.equals(b.slug, ignoreCase = true)) return true
        if (b.slug.lowercase() in a.alternateSlugs.map { it.lowercase() }) return true
        if (a.slug.lowercase() in b.alternateSlugs.map { it.lowercase() }) return true

        val (baseNameA, seasonNameA) = extractTitleAndSeason(a.name)
        val (baseNameB, seasonNameB) = extractTitleAndSeason(b.name)
        val (baseOrigA, seasonOrigA) = extractTitleAndSeason(a.originalName)
        val (baseOrigB, seasonOrigB) = extractTitleAndSeason(b.originalName)
        val (baseSlugA, seasonSlugA) = extractTitleAndSeason(a.slug.replace('-', ' '))
        val (baseSlugB, seasonSlugB) = extractTitleAndSeason(b.slug.replace('-', ' '))

        val seasonA = seasonNameA ?: seasonOrigA ?: seasonSlugA
        val seasonB = seasonNameB ?: seasonOrigB ?: seasonSlugB
        if (!seasonsCompatible(seasonA, seasonB)) return false

        val yearA = parseYear(a.year)
        val yearB = parseYear(b.year)
        if (!yearsCompatible(yearA, yearB)) return false

        // 1. Normalized Vietnamese/display title match
        if (baseNameA.isNotEmpty() && baseNameA == baseNameB) return true

        // 2. Normalized original name match (length >= 4 prevents false positives on short tokens)
        if (baseOrigA.length >= 4 && baseOrigA == baseOrigB) return true

        // 3. Cross-match between one entry's slug text and the other's display/original title
        if (baseSlugA.length >= 5 && (baseSlugA == baseNameB || (baseOrigB.length >= 4 && baseSlugA == baseOrigB))) {
            return true
        }
        if (baseSlugB.length >= 5 && (baseSlugB == baseNameA || (baseOrigA.length >= 4 && baseSlugB == baseOrigA))) {
            return true
        }

        return false
    }

    private fun metadataScore(m: Movie): Int {
        var score = 0
        if (m.thumbUrl.startsWith("http")) score += 4
        if (m.thumbUrl.contains("phimimg.com", ignoreCase = true)) score += 2
        if (m.posterUrl.startsWith("http")) score += 2
        if (!m.originalName.isNullOrBlank()) score += 3
        if (parseYear(m.year) != null) score += 3
        score += qualityRank(m.quality)
        if (hasVietnameseDiacritics(m.name)) score += 2
        if (m.time.isNotBlank()) score += 1
        return score
    }

    /**
     * Deduplicates a list of movies from multiple sources into 1 unified entry per distinct film,
     * preserving display order, picking the highest episode count, richest metadata, and tracking
     * all alternate slugs so Detail & Player load all episodes and all video sources.
     */
    fun mergeMovies(movies: List<Movie>): List<Movie> {
        if (movies.size <= 1) return movies

        val clusters = mutableListOf<MutableList<Movie>>()
        for (movie in movies) {
            val matchCluster = clusters.firstOrNull { cluster ->
                cluster.any { existing -> areSameMovie(existing, movie) }
            }
            if (matchCluster != null) {
                matchCluster.add(movie)
            } else {
                clusters.add(mutableListOf(movie))
            }
        }

        return clusters.map { cluster ->
            if (cluster.size == 1) {
                cluster[0]
            } else {
                mergeCluster(cluster)
            }
        }
    }

    private fun mergeCluster(cluster: List<Movie>): Movie {
        // Choose the entry with highest episode count (and completed status / richest metadata on tie)
        val bestEpMovie = cluster.maxWith(
            compareBy<Movie> { parseEpisodeCount(it.episodeCurrent) }
                .thenBy { if (isCompletedEpisodeLabel(it.episodeCurrent)) 1 else 0 }
                .thenBy { metadataScore(it) }
        )

        val richestMeta = cluster.maxBy { metadataScore(it) }

        val bestName = cluster
            .map { it.name.trim() }
            .filter { it.isNotBlank() }
            .maxWithOrNull(
                compareBy<String> { if (hasVietnameseDiacritics(it)) 1 else 0 }
                    .thenBy { it.length }
            ) ?: bestEpMovie.name

        val bestOrigName = cluster
            .mapNotNull { it.originalName?.trim()?.takeIf { s -> s.isNotBlank() } }
            .firstOrNull()

        val bestYear = cluster
            .mapNotNull { parseYear(it.year)?.toString() }
            .firstOrNull() ?: richestMeta.year

        val bestQuality = cluster
            .map { it.quality.trim() }
            .filter { it.isNotBlank() }
            .maxByOrNull { qualityRank(it) } ?: "FHD"

        val bestThumb = cluster
            .map { it.thumbUrl.trim() }
            .filter { it.startsWith("http") }
            .maxByOrNull { if (it.contains("phimimg.com", ignoreCase = true)) 2 else 1 }
            ?: bestEpMovie.thumbUrl

        val bestPoster = cluster
            .map { it.posterUrl.trim() }
            .filter { it.startsWith("http") }
            .maxByOrNull { if (it.contains("phimimg.com", ignoreCase = true)) 2 else 1 }
            ?: bestThumb

        val bestTime = cluster.firstOrNull { it.time.isNotBlank() }?.time ?: ""

        // Primary slug: prefer the entry with the highest episode count so navigating directly also yields max episodes
        val primarySlug = bestEpMovie.slug
        val allAltSlugs = LinkedHashSet<String>()
        cluster.forEach { m ->
            if (m.slug.isNotBlank() && !m.slug.equals(primarySlug, ignoreCase = true)) {
                allAltSlugs.add(m.slug)
            }
            m.alternateSlugs.forEach { alt ->
                if (alt.isNotBlank() && !alt.equals(primarySlug, ignoreCase = true)) {
                    allAltSlugs.add(alt)
                }
            }
        }

        return Movie(
            slug = primarySlug,
            name = bestName,
            originalName = bestOrigName,
            thumbUrl = bestThumb,
            posterUrl = bestPoster,
            year = bestYear,
            episodeCurrent = bestEpMovie.episodeCurrent.ifBlank { richestMeta.episodeCurrent },
            quality = bestQuality,
            time = bestTime,
            alternateSlugs = allAltSlugs.toList()
        )
    }

    private fun serverLanguageBucket(serverName: String): String {
        val lower = normalizeVietnamese(serverName)
        return when {
            lower.contains("thuyet minh") || Regex("""\btm\b""").containsMatchIn(lower) -> "Thuyết Minh"
            lower.contains("long tieng") || Regex("""\blt\b""").containsMatchIn(lower) -> "Lồng Tiếng"
            else -> "Vietsub"
        }
    }

    private fun episodeKey(ep: EpisodeItem): String {
        val numFromName = ANY_DIGITS_RE.find(ep.name)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (numFromName != null) return "num:$numFromName"
        val numFromSlug = ANY_DIGITS_RE.find(ep.slug)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (numFromSlug != null) return "num:$numFromSlug"
        val norm = normalizeVietnamese(ep.name.ifBlank { ep.slug })
        if (norm.contains("full")) return "full"
        return "raw:$norm"
    }

    private fun episodeSortOrder(key: String): Int {
        if (key.startsWith("num:")) return key.removePrefix("num:").toIntOrNull() ?: Int.MAX_VALUE
        if (key == "full") return 0
        return Int.MAX_VALUE
    }

    /**
     * Merges a primary MovieDetail with one or more alternate-slug MovieDetails into one unified
     * MovieDetail containing the richest metadata and the complete union of episodes across datasets.
     */
    fun mergeMovieDetails(primary: MovieDetail, alternates: List<MovieDetail>): MovieDetail {
        if (alternates.isEmpty()) return primary
        val all = listOf(primary) + alternates

        // Merge episode servers grouped by audio/subtitle bucket (Vietsub / Thuyết Minh / Lồng Tiếng)
        val bucketServers = LinkedHashMap<String, MutableMap<String, EpisodeItem>>()
        val bucketDisplayNames = LinkedHashMap<String, String>()

        for (detail in all) {
            for (srv in detail.episodes) {
                val bucket = serverLanguageBucket(srv.serverName)
                if (!bucketDisplayNames.containsKey(bucket)) {
                    bucketDisplayNames[bucket] = srv.serverName.ifBlank { bucket }
                }
                val epMap = bucketServers.getOrPut(bucket) { LinkedHashMap() }
                for (ep in srv.items) {
                    val key = episodeKey(ep)
                    val existing = epMap[key]
                    if (existing == null) {
                        epMap[key] = ep
                    } else {
                        // Prefer having direct m3u8Url (for instant KKPhim start) while preserving valid embed fallback!
                        val mergedM3u8 = existing.m3u8Url?.takeIf { it.contains(".m3u8", ignoreCase = true) }
                            ?: ep.m3u8Url?.takeIf { it.contains(".m3u8", ignoreCase = true) }
                        val mergedEmbed = existing.embed.takeIf { it.startsWith("http") }
                            ?: ep.embed.takeIf { it.startsWith("http") }
                            ?: existing.embed.ifBlank { ep.embed }
                        epMap[key] = existing.copy(
                            m3u8Url = mergedM3u8,
                            embed = mergedEmbed
                        )
                    }
                }
            }
        }

        val mergedServers = bucketServers.entries.map { (bucket, epMap) ->
            val sortedItems = epMap.entries
                .sortedBy { episodeSortOrder(it.key) }
                .map { it.value }
            EpisodeServer(
                serverName = bucketDisplayNames[bucket] ?: bucket,
                items = sortedItems
            )
        }.filter { it.items.isNotEmpty() }

        val maxEpCount = mergedServers.maxOfOrNull { it.items.size } ?: 0
        val bestEpCurrent = all
            .map { it.episodeCurrent.trim() }
            .filter { it.isNotBlank() }
            .maxWithOrNull(
                compareBy<String> { parseEpisodeCount(it) }
                    .thenBy { if (isCompletedEpisodeLabel(it)) 1 else 0 }
            ) ?: if (maxEpCount > 0) "Tập $maxEpCount" else ""
        val effectiveEpCurrent = if (maxEpCount > parseEpisodeCount(bestEpCurrent)) {
            "Tập $maxEpCount"
        } else {
            bestEpCurrent
        }

        val bestEpTotal = all
            .map { it.episodeTotal.trim() }
            .filter { it.isNotBlank() }
            .maxByOrNull { parseEpisodeCount(it) }
            ?: if (maxEpCount > 0) maxEpCount.toString() else ""

        val allAltSlugs = LinkedHashSet<String>()
        all.forEach { d ->
            if (d.slug.isNotBlank() && !d.slug.equals(primary.slug, ignoreCase = true)) {
                allAltSlugs.add(d.slug)
            }
            d.alternateSlugs.forEach { alt ->
                if (alt.isNotBlank() && !alt.equals(primary.slug, ignoreCase = true)) {
                    allAltSlugs.add(alt)
                }
            }
        }

        return MovieDetail(
            slug = primary.slug,
            name = all.map { it.name.trim() }.filter { it.isNotBlank() }
                .maxWithOrNull(compareBy<String> { if (hasVietnameseDiacritics(it)) 1 else 0 }.thenBy { it.length })
                ?: primary.name,
            originalName = all.firstNotNullOfOrNull { it.originalName?.trim()?.takeIf { s -> s.isNotBlank() } },
            thumbUrl = all.map { it.thumbUrl.trim() }.filter { it.startsWith("http") }
                .maxByOrNull { if (it.contains("phimimg.com", ignoreCase = true)) 2 else 1 }
                ?: primary.thumbUrl,
            posterUrl = all.map { it.posterUrl.trim() }.filter { it.startsWith("http") }
                .maxByOrNull { if (it.contains("phimimg.com", ignoreCase = true)) 2 else 1 }
                ?: primary.posterUrl,
            description = all.map { it.description.trim() }.maxByOrNull { it.length } ?: primary.description,
            year = all.firstNotNullOfOrNull { parseYear(it.year)?.toString() } ?: primary.year,
            episodeCurrent = effectiveEpCurrent,
            episodeTotal = bestEpTotal,
            quality = all.map { it.quality.trim() }.filter { it.isNotBlank() }.maxByOrNull { qualityRank(it) } ?: primary.quality,
            lang = all.firstOrNull { it.lang.isNotBlank() }?.lang ?: primary.lang,
            time = all.firstOrNull { it.time.isNotBlank() }?.time ?: primary.time,
            director = all.map { it.director.trim() }.maxByOrNull { it.length } ?: primary.director,
            actor = all.map { it.actor.trim() }.maxByOrNull { it.length } ?: primary.actor,
            categories = all.flatMap { it.categories }.filter { it.isNotBlank() }.distinct(),
            countries = all.flatMap { it.countries }.filter { it.isNotBlank() }.distinct(),
            episodes = mergedServers.ifEmpty { primary.episodes },
            alternateSlugs = allAltSlugs.toList()
        )
    }
}
