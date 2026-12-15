package com.pvq.cinepvq.data.player

import android.util.Base64
import com.pvq.cinepvq.core.network.NetworkModule
import com.pvq.cinepvq.domain.model.StreamSource
import com.pvq.cinepvq.domain.model.StreamType
import com.pvq.cinepvq.domain.model.SubtitleTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

class VideoSourceRepository(private val networkModule: NetworkModule) {

    private data class CachedEntry(
        val sources: List<StreamSource>,
        val expiresAtMs: Long
    )

    private val streamCache = ConcurrentHashMap<String, CachedEntry>()
    private val phimHdcssDetailCache = ConcurrentHashMap<String, Pair<String, Long>>()
    private val phimHdcssEpLinksCache = ConcurrentHashMap<String, Pair<List<String>, Long>>()
    private val vsmovApiCache = ConcurrentHashMap<String, Pair<String, Long>>()

    companion object {
        private const val CACHE_TTL_MS = 15 * 60 * 1000L
        private const val DETAIL_CACHE_TTL_MS = 30 * 60 * 1000L
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

        fun cleanSourceName(
            sourceId: String,
            rawName: String,
            rawDisplayName: String,
            serverName: String?,
            url: String? = null
        ): Pair<String, String> {
            val sid = sourceId.lowercase()
            val rName = rawName.lowercase()
            val rDisp = rawDisplayName.lowercase()
            val sName = serverName?.lowercase() ?: ""
            val u = url?.lowercase() ?: ""

            val audioLabel = when {
                rDisp.contains("thuyết minh") || rName.contains("thuyết minh") || sName.contains("thuyết minh") ||
                    rDisp.contains("tm") || rName.contains("tm") || sName.contains("tm") -> "Thuyết Minh"
                rDisp.contains("lồng tiếng") || rName.contains("lồng tiếng") || sName.contains("lồng tiếng") ||
                    rDisp.contains("lt") || rName.contains("lt") || sName.contains("lt") -> "Lồng Tiếng"
                rDisp.contains("vietsub") || rName.contains("vietsub") || sName.contains("vietsub") -> "Vietsub"
                else -> null
            }

            val baseName = when {
                sid.contains("k20") || rName.contains("k20") || rDisp.contains("k20") -> "K20"
                sid.contains("vsmov") || rName.contains("vsmov") || rDisp.contains("vsmov") -> "VSMOV"
                sid.contains("phimhdcss") || rName.contains("phimhdcss") || rDisp.contains("phimhdcss") -> "PhimHDCSS"
                sid.contains("chophim") || rName.contains("chophim") || rDisp.contains("chophim") -> "ChoPhim"
                sid.contains("nguonc") || rName.contains("nguonc") || rDisp.contains("nguonc") || rName.contains("streamc") || rDisp.contains("streamc") -> "NguonC"
                sid.contains("kkphim") || rName.contains("kkphim") || rDisp.contains("kkphim") -> "KKphim1"
                u.contains("k20") -> "K20"
                u.contains("vsmov") || u.contains("streamvsmov") -> "VSMOV"
                u.contains("phimhdc") -> "PhimHDCSS"
                u.contains("chophim") -> "ChoPhim"
                u.contains("nguonc") || u.contains("streamc") -> "NguonC"
                u.contains("kkphim") || u.contains("phimapi") || u.contains("phim1280") -> "KKphim1"
                else -> {
                    val cleaned = rawDisplayName
                        .replace("Server Dự Phòng", "", ignoreCase = true)
                        .replace("Server Trực Tiếp", "", ignoreCase = true)
                        .replace("Direct HLS", "", ignoreCase = true)
                        .replace("Direct", "", ignoreCase = true)
                        .replace("Embed", "", ignoreCase = true)
                        .replace("()", "")
                        .trim()
                    if (cleaned.isBlank()) {
                        when {
                            u.contains("vsmov") || u.contains("streamvsmov") -> "VSMOV"
                            u.contains("phimhdc") -> "PhimHDCSS"
                            u.contains("chophim") -> "ChoPhim"
                            u.contains("nguonc") || u.contains("streamc") -> "NguonC"
                            else -> "KKphim1"
                        }
                    } else cleaned
                }
            }

            val finalDisplay = when (baseName) {
                "K20" -> if (audioLabel != null) "K20 Direct ($audioLabel)" else "K20 Direct"
                "VSMOV" -> if (audioLabel != null) "VSMOV Native ($audioLabel)" else "VSMOV Native"
                "PhimHDCSS" -> when {
                    rDisp.contains("embed", ignoreCase = true) || sName.contains("embed", ignoreCase = true) -> "PhimHDCSS (Embed)"
                    rDisp.contains("fhd", ignoreCase = true) || sName.contains("vsm", ignoreCase = true) -> "PhimHDCSS (FHD)"
                    rDisp.contains("hd", ignoreCase = true) || sName.contains("hd", ignoreCase = true) -> "PhimHDCSS (HD)"
                    else -> "PhimHDCSS"
                }
                "ChoPhim" -> if (audioLabel != null) "ChoPhim ($audioLabel)" else "ChoPhim"
                "NguonC" -> if (audioLabel != null) "NguonC ($audioLabel)" else "NguonC"
                "KKphim1" -> {
                    val isEmbed = (u.contains("/player/") || sid.contains("embed")) && !u.contains(".m3u8")
                    if (isEmbed) {
                        if (audioLabel != null) "KKphim1 (Embed $audioLabel)" else "KKphim1 (Embed)"
                    } else {
                        if (audioLabel != null) "KKphim1 ($audioLabel • Cắt QC)" else "KKphim1 (Cắt QC)"
                    }
                }
                else -> if (audioLabel != null && !baseName.contains(audioLabel, ignoreCase = true)) {
                    "$baseName ($audioLabel)"
                } else baseName
            }

            return Pair(baseName, finalDisplay)
        }

        fun isPhimHdcssWatchPageUrl(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            return Regex(
                """^https?://(?:www\.)?phimhdcss\.com/[a-z0-9-]+/(?:tap-[^"'\s?#]+|full[^"'\s?#]*)""",
                RegexOption.IGNORE_CASE
            ).containsMatchIn(url.trim())
        }

        fun isFullWebpageUrl(url: String?): Boolean {
            if (url.isNullOrBlank()) return true
            val lower = url.trim().lowercase()
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) return true
            if (lower.contains("phimhdcss.com/")) return true
            if (lower.contains("chophim.wtf/")) return true
            if (lower.contains("vsmov.com/phim/")) return true
            if (Regex("""^https?://(?:www\.)?phimhdc\.com/?(?:\?.*)?$""", RegexOption.IGNORE_CASE).matches(lower)) {
                return true
            }
            return false
        }

        fun extractDirectM3u8(url: String?): String? {
            if (url.isNullOrBlank()) return null
            val trimmed = url.trim()
            val pathBeforeQuery = trimmed.substringBefore("?").lowercase()
            if (pathBeforeQuery.contains(".m3u8") &&
                !pathBeforeQuery.contains("/player") &&
                !pathBeforeQuery.contains("/embed")
            ) {
                return trimmed
            }
            for (paramKey in listOf("url=", "link=")) {
                if (trimmed.contains(paramKey, ignoreCase = true)) {
                    val idx = trimmed.indexOf(paramKey, ignoreCase = true)
                    val extracted = trimmed.substring(idx + paramKey.length).substringBefore("&")
                    val decoded = try {
                        URLDecoder.decode(extracted, "UTF-8")
                    } catch (_: Exception) {
                        extracted
                    }.trim()
                    val decPath = decoded.substringBefore("?").lowercase()
                    if (decPath.contains(".m3u8") && !decPath.contains("/player") && !decPath.contains("/embed")) {
                        return decoded
                    }
                }
            }
            return null
        }

        fun buildInstantKkphimSource(
            m3u8Url: String,
            serverName: String?
        ): StreamSource {
            val serverKey = serverName?.replace(" ", "_") ?: "default"
            val sourceId = "kkphim_direct_$serverKey"
            val (cleanName, cleanDisplay) = cleanSourceName(sourceId, "KKphim1", "KKphim1", serverName, m3u8Url)
            return StreamSource(
                sourceId = sourceId,
                name = cleanName,
                displayName = cleanDisplay,
                type = StreamType.HLS_DIRECT,
                url = m3u8Url,
                rawUrl = m3u8Url,
                priority = 1,
                quality = "FHD",
                serverName = serverName ?: "KKphim1",
                isAvailable = true,
                adFree = true
            )
        }
    }

    private fun cacheKey(
        slug: String,
        episode: Int,
        episodeSlug: String?,
        serverName: String?,
        alternateSlugs: List<String> = emptyList()
    ): String {
        val altPart = if (alternateSlugs.isEmpty()) "" else "|" + alternateSlugs.map { it.lowercase() }.sorted().joinToString(",")
        return "${slug.lowercase()}|$episode|${episodeSlug?.lowercase() ?: ""}|${serverName?.lowercase() ?: ""}$altPart"
    }

    fun getCachedStreams(
        slug: String,
        episode: Int = 1,
        episodeSlug: String? = null,
        serverName: String? = null,
        alternateSlugs: List<String> = emptyList()
    ): List<StreamSource>? {
        val entry = streamCache[cacheKey(slug, episode, episodeSlug, serverName, alternateSlugs)]
            ?: streamCache[cacheKey(slug, episode, episodeSlug, serverName)]
            ?: return null
        return if (entry.expiresAtMs > System.currentTimeMillis()) entry.sources else null
    }

    suspend fun prefetchStreams(
        slug: String,
        title: String? = null,
        episode: Int = 1,
        season: Int = 1,
        type: String = "series",
        serverName: String? = null,
        episodeSlug: String? = null,
        fallbackM3u8: String? = null,
        fallbackEmbed: String? = null,
        alternateSlugs: List<String> = emptyList()
    ) {
        if (getCachedStreams(slug, episode, episodeSlug, serverName, alternateSlugs) != null) return
        try {
            resolveStreams(
                slug = slug,
                title = title,
                episode = episode,
                season = season,
                type = type,
                serverName = serverName,
                episodeSlug = episodeSlug,
                fallbackM3u8 = fallbackM3u8,
                fallbackEmbed = fallbackEmbed,
                alternateSlugs = alternateSlugs
            )
        } catch (_: Exception) {}
    }

    suspend fun resolveStreams(
        slug: String,
        title: String? = null,
        episode: Int = 1,
        season: Int = 1,
        type: String = "series",
        serverName: String? = null,
        episodeSlug: String? = null,
        fallbackM3u8: String? = null,
        fallbackEmbed: String? = null,
        alternateSlugs: List<String> = emptyList(),
        forceRefresh: Boolean = false
    ): List<StreamSource> = coroutineScope {
        val allCandidateSlugs = (listOf(slug) + alternateSlugs)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase() }
        val key = cacheKey(slug, episode, episodeSlug, serverName, allCandidateSlugs.drop(1))
        if (!forceRefresh) {
            getCachedStreams(slug, episode, episodeSlug, serverName, allCandidateSlugs.drop(1))?.let {
                return@coroutineScope it
            }
        }

        val cleanM3u8 = extractDirectM3u8(fallbackM3u8) ?: extractDirectM3u8(fallbackEmbed)
        val directPhimHdcssWatchUrl = fallbackEmbed?.takeIf { isPhimHdcssWatchPageUrl(it) }
        val initialNguoncEmbed = if (fallbackEmbed?.contains("nguonc") == true || fallbackEmbed?.contains("streamc") == true) {
            fallbackEmbed
        } else null
        val backendHintEmbed = initialNguoncEmbed ?: directPhimHdcssWatchUrl

        val streamList = mutableListOf<StreamSource>()

        // 1. Primary: Query backend resolver for primary slug (and up to 1 alternate slug in parallel when merged!)
        val backendDeferreds = allCandidateSlugs.take(2).mapIndexed { idx, candidateSlug ->
            async {
                withTimeoutOrNull(5000L) {
                    fetchFromBackendResolver(
                        slug = candidateSlug,
                        title = title,
                        episode = episode,
                        season = season,
                        type = type,
                        serverName = serverName,
                        episodeSlug = episodeSlug,
                        knownHlsUrl = if (idx == 0) cleanM3u8 else null,
                        nguoncEmbedUrl = if (idx == 0) backendHintEmbed else null
                    )
                } ?: emptyList()
            }
        }
        backendDeferreds.forEach { deferred ->
            streamList.addAll(deferred.await())
        }

        // 2. On-device fallback extractors: ONLY run for sources NOT already provided by backend
        //    (cuts mobile background HTTP traffic by ~85% while keeping full offline/direct resilience!)
        val needVsmov = streamList.none { it.name == "VSMOV" && it.type == StreamType.HLS_DIRECT }
        val needPhimHdcss = streamList.none { it.name == "PhimHDCSS" && it.type == StreamType.HLS_DIRECT }
        val needChoPhim = streamList.none { it.name == "ChoPhim" }
        val needNguonc = streamList.none { it.name == "NguonC" }

        val vsmovDeferred = if (needVsmov) {
            async {
                withTimeoutOrNull(4500L) {
                    fetchVsmovDirectHls(slug, title, episode, episodeSlug, serverName, allCandidateSlugs.drop(1))
                }
            }
        } else null
        val choPhimDeferred = if (needChoPhim) {
            async {
                withTimeoutOrNull(4000L) {
                    fetchChoPhimDirectHls(slug, title, episode, episodeSlug, serverName, cleanM3u8)
                }
            }
        } else null
        val phimHdcssDeferred = if (needPhimHdcss) {
            async {
                withTimeoutOrNull(4500L) {
                    fetchPhimHdcssDirectHls(slug, title, episode, serverName, directPhimHdcssWatchUrl)
                }
            }
        } else null
        val nguoncDeferred = if (needNguonc) {
            async {
                withTimeoutOrNull(3800L) {
                    if (initialNguoncEmbed != null) initialNguoncEmbed
                    else fetchNguonCEmbed(slug, title, episode, episodeSlug, allCandidateSlugs.drop(1))
                }
            }
        } else null

        // Merge fallback results
        vsmovDeferred?.await()?.let { vsmovDirect ->
            streamList.removeAll { it.name == "VSMOV" && it.type == StreamType.EMBED }
            streamList.add(vsmovDirect)
        }

        phimHdcssDeferred?.await()?.let { phimHdcssDirect ->
            if (phimHdcssDirect.type == StreamType.HLS_DIRECT) {
                streamList.removeAll { it.name == "PhimHDCSS" && it.type == StreamType.EMBED }
            }
            if (streamList.none { it.name == "PhimHDCSS" && it.type == phimHdcssDirect.type }) {
                streamList.add(phimHdcssDirect)
            }
        }

        choPhimDeferred?.await()?.let { choPhimDirect ->
            streamList.add(choPhimDirect)
        }

        // 5. Direct KKPhim1 M3U8 (on-device SmartHlsDataSource strips embedded ads!)
        val alreadyHasDirectKkphim = streamList.any {
            it.name == "KKphim1" && it.type == StreamType.HLS_DIRECT
        }
        if (!alreadyHasDirectKkphim && !cleanM3u8.isNullOrBlank()) {
            streamList.add(buildInstantKkphimSource(cleanM3u8, serverName))
        }

        // 6. Genuine NguonC iframe backup (Cloudflare Turnstile gated — WebView fallback)
        val effectiveNguoncEmbed = nguoncDeferred?.await()
        val hasNguonc = streamList.any { it.name == "NguonC" }
        if (!hasNguonc && !effectiveNguoncEmbed.isNullOrBlank() &&
            !isFullWebpageUrl(effectiveNguoncEmbed) &&
            (effectiveNguoncEmbed.contains("streamc") || effectiveNguoncEmbed.contains("nguonc"))
        ) {
            val (cleanName, cleanDisplay) = cleanSourceName("nguonc", "NguonC", "NguonC", serverName, effectiveNguoncEmbed)
            streamList.add(
                StreamSource(
                    sourceId = "nguonc",
                    name = cleanName,
                    displayName = cleanDisplay,
                    type = StreamType.EMBED,
                    url = effectiveNguoncEmbed,
                    rawUrl = effectiveNguoncEmbed,
                    priority = 6,
                    quality = "FHD",
                    serverName = serverName ?: "NguonC",
                    isAvailable = true
                )
            )
        }

        // 7. Embed backup ONLY if NO direct HLS stream exists at all (NEVER render full movie website pages!)
        val hasAnyDirect = streamList.any { it.type == StreamType.HLS_DIRECT }
        val alreadyHasEmbedUrl = streamList.any { it.url == fallbackEmbed }
        if (!hasAnyDirect && !alreadyHasEmbedUrl && !fallbackEmbed.isNullOrBlank() &&
            fallbackEmbed != cleanM3u8 && !isFullWebpageUrl(fallbackEmbed)
        ) {
            val serverKey = serverName?.replace(" ", "_") ?: "default"
            val fallbackSourceId = "kkphim_embed_$serverKey"
            val (cleanName, cleanDisplay) = cleanSourceName(fallbackSourceId, "KKphim1", "KKphim1 (Embed)", serverName, fallbackEmbed)
            streamList.add(
                StreamSource(
                    sourceId = fallbackSourceId,
                    name = cleanName,
                    displayName = cleanDisplay,
                    type = StreamType.EMBED,
                    url = fallbackEmbed,
                    priority = 7,
                    quality = "HD",
                    serverName = serverName ?: "KKphim",
                    isAvailable = true
                )
            )
        }

        // Share VSMOV WebVTT subtitles with PhimHDCSS when PhimHDCSS lacks softsubs
        val vsmovSubs = streamList.firstOrNull { it.name == "VSMOV" && it.subtitles.isNotEmpty() }?.subtitles
        if (!vsmovSubs.isNullOrEmpty()) {
            for (i in streamList.indices) {
                if (streamList[i].name == "PhimHDCSS" && streamList[i].subtitles.isEmpty()) {
                    streamList[i] = streamList[i].copy(subtitles = vsmovSubs)
                }
            }
        }

        // Deduplicate by provider + type (never drop distinct providers like ChoPhim even if CDN mirrors KKPhim1)
        val sortedCandidates = streamList.sortedWith(
            compareBy<StreamSource> { if (it.type == StreamType.HLS_DIRECT) 0 else 1 }
                .thenBy { it.priority }
        )

        val distinctSources = mutableListOf<StreamSource>()
        val seenKeys = mutableSetOf<String>()

        for (s in sortedCandidates) {
            val dedupKey = "${s.name}_${s.type}"
            if (!seenKeys.contains(dedupKey)) {
                seenKeys.add(dedupKey)
                distinctSources.add(s)
            }
        }

        if (distinctSources.isNotEmpty()) {
            streamCache[key] = CachedEntry(
                sources = distinctSources,
                expiresAtMs = System.currentTimeMillis() + CACHE_TTL_MS
            )
        }
        distinctSources
    }

    private suspend fun fetchFromBackendResolver(
        slug: String,
        title: String?,
        episode: Int,
        season: Int,
        type: String,
        serverName: String?,
        episodeSlug: String?,
        knownHlsUrl: String?,
        nguoncEmbedUrl: String?
    ): List<StreamSource> = withContext(Dispatchers.IO) {
        val list = mutableListOf<StreamSource>()
        try {
            val res = networkModule.cinepvqApi.resolveVideoSources(
                slug = slug,
                title = title,
                episode = episode,
                season = season,
                type = type,
                serverName = serverName,
                episodeSlug = episodeSlug,
                knownHlsUrl = knownHlsUrl,
                nguoncEmbedUrl = nguoncEmbedUrl
            )
            val baseOrigin = networkModule.cinepvqBaseUrl.trimEnd('/')
            if (res.isSuccessful && res.body()?.sources?.isNotEmpty() == true) {
                res.body()!!.sources.forEach { s ->
                    if (s.isAvailable && s.url.isNotBlank()) {
                        val isHlsDeclared = s.type.equals("hls", ignoreCase = true)
                        val isIframeDeclared = s.type.equals("iframe", ignoreCase = true) ||
                            s.type.equals("embed", ignoreCase = true)

                        val isUrlDirectM3u8 = !s.url.contains("/player/", ignoreCase = true) &&
                            !s.url.contains("/embed/", ignoreCase = true) &&
                            s.url.substringBefore("?").contains(".m3u8", ignoreCase = true)

                        val streamType = when {
                            !s.isAvailable -> StreamType.UNAVAILABLE
                            isHlsDeclared -> StreamType.HLS_DIRECT
                            isIframeDeclared -> StreamType.EMBED
                            isUrlDirectM3u8 -> StreamType.HLS_DIRECT
                            else -> StreamType.EMBED
                        }

                        // Resolve relative web proxy URLs; prefer rawUrl for direct zero-hop ExoPlayer playback!
                        val resolvedProxyUrl = if (s.url.startsWith("/")) "$baseOrigin${s.url}" else s.url
                        val effectiveRawUrl = s.rawUrl?.takeIf { it.startsWith("http") }
                        val finalUrl = effectiveRawUrl ?: resolvedProxyUrl

                        // Never load full website pages (e.g. phimhdcss.com watch page) into WebView,
                        // and skip unsigned tiktok.phimhdc.com/embed/ URLs which return HTTP 403.
                        if (streamType == StreamType.EMBED && isFullWebpageUrl(finalUrl)) {
                            return@forEach
                        }
                        if (finalUrl.contains("tiktok.phimhdc.com/embed/", ignoreCase = true) && !finalUrl.contains("et=")) {
                            return@forEach
                        }

                        val resolvedSubtitles = s.subtitles.orEmpty().mapNotNull { sub ->
                            val subRaw = sub.rawUrl?.takeIf { it.startsWith("http") }
                            val subUrl = if (sub.url.startsWith("/")) "$baseOrigin${sub.url}" else sub.url
                            val finalUrl = subRaw ?: subUrl
                            if (finalUrl.isBlank()) null
                            else SubtitleTrack(
                                label = sub.label,
                                lang = sub.lang,
                                url = finalUrl,
                                rawUrl = subRaw
                            )
                        }

                        val (cleanName, cleanDisplay) = cleanSourceName(
                            s.sourceId,
                            s.name,
                            s.displayName,
                            s.serverName ?: serverName,
                            effectiveRawUrl ?: resolvedProxyUrl
                        )

                        val p = when (cleanName) {
                            "KKphim1" -> 1
                            "PhimHDCSS" -> 2
                            "K20" -> 3
                            "ChoPhim" -> 4
                            "VSMOV" -> if (streamType == StreamType.HLS_DIRECT) 5 else 6
                            "NguonC" -> 6
                            else -> s.priority
                        }

                        val mergedHeaders = (s.headers ?: emptyMap()).toMutableMap()
                        if ((finalUrl.contains("streamvsmov.com", ignoreCase = true) ||
                                finalUrl.contains("vsmov.com", ignoreCase = true)) &&
                            !mergedHeaders.keys.any { it.equals("Origin", ignoreCase = true) }
                        ) {
                            try {
                                val u = URI(finalUrl)
                                val origin = "${u.scheme}://${u.host}"
                                mergedHeaders["Origin"] = origin
                                if (!mergedHeaders.keys.any { it.equals("Referer", ignoreCase = true) }) {
                                    mergedHeaders["Referer"] = "$origin/"
                                }
                            } catch (_: Exception) {}
                        }
                        if (finalUrl.contains("phimhdc.com", ignoreCase = true) &&
                            !mergedHeaders.keys.any { it.equals("Referer", ignoreCase = true) }
                        ) {
                            mergedHeaders["Referer"] = "https://phimhdcss.com/"
                            mergedHeaders["Origin"] = "https://phimhdcss.com"
                        }

                        val needsPngUnwrap = s.stripPng == true ||
                            cleanName == "VSMOV" ||
                            finalUrl.contains("streamvsmov.com", ignoreCase = true) ||
                            finalUrl.contains("phimhdc.com/embed/", ignoreCase = true)

                        list.add(
                            StreamSource(
                                sourceId = s.sourceId,
                                name = cleanName,
                                displayName = cleanDisplay,
                                type = streamType,
                                url = effectiveRawUrl ?: resolvedProxyUrl,
                                rawUrl = effectiveRawUrl,
                                priority = p,
                                quality = s.quality,
                                serverName = s.serverName,
                                isAvailable = s.isAvailable,
                                headers = mergedHeaders,
                                subtitles = resolvedSubtitles,
                                stripPng = needsPngUnwrap,
                                adFree = s.adFree == true
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {}
        list
    }

    // ── On-Device Native VSMOV HLS + WebVTT Extractor ────────────────────────

    private suspend fun fetchVsmovDirectHls(
        slug: String,
        title: String?,
        episodeNumber: Int,
        episodeSlug: String?,
        serverName: String?,
        alternateSlugs: List<String> = emptyList()
    ): StreamSource? = withContext(Dispatchers.IO) {
        try {
            val slugsToTry = (listOf(slug) + alternateSlugs)
                .map { it.trim().lowercase() }
                .filter { it.isNotBlank() }
                .distinct()

            var body: String? = null
            for (candSlug in slugsToTry) {
                val cached = vsmovApiCache[candSlug]?.takeIf { it.second > System.currentTimeMillis() }?.first
                if (cached != null) {
                    body = cached
                    break
                }
                val apiReq = Request.Builder()
                    .url("https://vsmov.com/api/phim/$candSlug")
                    .header("User-Agent", DESKTOP_UA)
                    .build()
                val fetched = try {
                    networkModule.mediaOkHttpClient.newCall(apiReq).execute().use { res ->
                        if (res.isSuccessful) res.body?.string()?.takeIf { it.contains("\"episodes\"") } else null
                    }
                } catch (_: Exception) {
                    null
                }
                if (fetched != null) {
                    vsmovApiCache[candSlug] = fetched to (System.currentTimeMillis() + CACHE_TTL_MS)
                    body = fetched
                    break
                }
            }

            // Fallback: search VSMOV by title when slug differs (e.g. English KKPhim slug vs Vietnamese VSMOV slug)
            if (body == null && !title.isNullOrBlank()) {
                try {
                    val searchReq = Request.Builder()
                        .url("https://vsmov.com/api/tim-kiem?keyword=${URLEncoder.encode(title.trim(), "UTF-8")}")
                        .header("User-Agent", DESKTOP_UA)
                        .build()
                    val searchJson = networkModule.mediaOkHttpClient.newCall(searchReq).execute().use { res ->
                        if (res.isSuccessful) res.body?.string() else null
                    }
                    if (!searchJson.isNullOrBlank()) {
                        val sObj = networkModule.json.parseToJsonElement(searchJson).jsonObject
                        val sItems = sObj["items"]?.jsonArray ?: sObj["data"]?.jsonObject?.get("items")?.jsonArray
                        val normTitle = normalizeAsciiSlug(title)
                        val matchedSlug = sItems?.firstOrNull { el ->
                            val o = el.jsonObject
                            val itemName = o["name"]?.jsonPrimitive?.contentOrNull ?: ""
                            val itemSlug = o["slug"]?.jsonPrimitive?.contentOrNull ?: ""
                            normalizeAsciiSlug(itemName) == normTitle || normalizeAsciiSlug(itemSlug) == normTitle
                        }?.jsonObject?.get("slug")?.jsonPrimitive?.contentOrNull
                        if (!matchedSlug.isNullOrBlank()) {
                            val dReq = Request.Builder()
                                .url("https://vsmov.com/api/phim/$matchedSlug")
                                .header("User-Agent", DESKTOP_UA)
                                .build()
                            val fetched = networkModule.mediaOkHttpClient.newCall(dReq).execute().use { res ->
                                if (res.isSuccessful) res.body?.string()?.takeIf { it.contains("\"episodes\"") } else null
                            }
                            if (fetched != null) {
                                vsmovApiCache[slug.lowercase()] = fetched to (System.currentTimeMillis() + CACHE_TTL_MS)
                                body = fetched
                            }
                        }
                    }
                } catch (_: Exception) {}
            }

            if (body.isNullOrBlank()) return@withContext null

            val root = networkModule.json.parseToJsonElement(body).jsonObject
            val episodesArray = root["episodes"]?.jsonArray ?: return@withContext null

            val reqServer = serverName?.lowercase() ?: ""
            val wantTm = Regex("thuy[eế]t\\s*minh|\\btm\\b").containsMatchIn(reqServer)
            val wantLt = Regex("l[oồ]ng\\s*ti[eế]ng|\\blt\\b").containsMatchIn(reqServer)

            var matchedEmbed: String? = null
            var matchedM3u8: String? = null
            var matchedGroupName = "VSMOV"

            for (groupElem in episodesArray) {
                val groupObj = groupElem.jsonObject
                val gName = groupObj["server_name"]?.jsonPrimitive?.contentOrNull ?: ""
                val gLower = gName.lowercase()
                val gIsTm = Regex("thuy[eế]t\\s*minh|\\btm\\b").containsMatchIn(gLower)
                val gIsLt = Regex("l[oồ]ng\\s*ti[eế]ng|\\blt\\b").containsMatchIn(gLower)
                if (wantTm && !gIsTm) continue
                if (wantLt && !gIsLt) continue
                if (!wantTm && !wantLt && (gIsTm || gIsLt)) continue

                val serverData = groupObj["server_data"]?.jsonArray ?: continue
                for (itemElem in serverData) {
                    val itemObj = itemElem.jsonObject
                    val name = itemObj["name"]?.jsonPrimitive?.contentOrNull ?: ""
                    val itemSlug = itemObj["slug"]?.jsonPrimitive?.contentOrNull ?: ""
                    val digits = name.filter { it.isDigit() }.toIntOrNull()
                        ?: itemSlug.filter { it.isDigit() }.toIntOrNull()

                    val matchesEp = (episodeSlug != null && itemSlug.equals(episodeSlug, ignoreCase = true)) ||
                        digits == episodeNumber ||
                        ((name.lowercase().contains("full") || serverData.size == 1) && episodeNumber == 1)

                    if (matchesEp) {
                        matchedM3u8 = itemObj["link_m3u8"]?.jsonPrimitive?.contentOrNull?.takeIf { it.contains(".m3u8") }
                        matchedEmbed = itemObj["link_embed"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("http") }
                        matchedGroupName = gName.ifBlank { "VSMOV" }
                        break
                    }
                }
                if (matchedM3u8 != null || matchedEmbed != null) break
            }

            if (matchedM3u8 != null) {
                val (cleanName, cleanDisplay) = cleanSourceName("vsmov", "VSMOV", "VSMOV", matchedGroupName, matchedM3u8)
                return@withContext StreamSource(
                    sourceId = "vsmov",
                    name = cleanName,
                    displayName = cleanDisplay,
                    type = StreamType.HLS_DIRECT,
                    url = matchedM3u8,
                    rawUrl = matchedM3u8,
                    priority = 5,
                    quality = "FHD",
                    serverName = matchedGroupName,
                    isAvailable = true,
                    stripPng = true,
                    adFree = true
                )
            }

            val embedUrl = matchedEmbed ?: return@withContext null
            val embedReq = Request.Builder()
                .url(embedUrl)
                .header("User-Agent", DESKTOP_UA)
                .header("Referer", "https://vsmov.com/")
                .build()
            val html = networkModule.mediaOkHttpClient.newCall(embedReq).execute().use { res ->
                if (!res.isSuccessful) return@withContext null
                res.body?.string() ?: return@withContext null
            }

            val embedOrigin = try {
                val u = URI(embedUrl)
                "${u.scheme}://${u.host}"
            } catch (_: Exception) {
                "https://v8.streamvsmov.com"
            }

            var masterUrl = ""
            val enableSigned = Regex("""enableSignedUrl\s*:\s*true""", RegexOption.IGNORE_CASE).containsMatchIn(html)
            if (enableSigned) {
                val signedM = Regex("""signedMasterUrl\s*:\s*["']([^"']+)["']""").find(html)
                val rawSigned = signedM?.groupValues?.getOrNull(1)
                if (!rawSigned.isNullOrBlank()) {
                    masterUrl = HlsAdAndPngProcessor.resolveUrlSafe(rawSigned, embedOrigin)
                }
            }
            if (masterUrl.isBlank()) {
                val baseM = Regex("""const\s+baseUrl\s*=\s*["']([^"']+)["']""").find(html)
                val hashM = Regex("""const\s+videoHash\s*=\s*["']([^"']+)["']""").find(html)
                val hash = hashM?.groupValues?.getOrNull(1)
                if (!hash.isNullOrBlank()) {
                    val base = (baseM?.groupValues?.getOrNull(1) ?: embedOrigin).trimEnd('/')
                    masterUrl = "$base/stream/$hash/master.m3u8"
                }
            }
            if (masterUrl.isBlank()) {
                masterUrl = Regex("""https?://[^"'\s<>]+\.m3u8[^"'\s<>]*""").find(html)?.value ?: ""
            }
            if (masterUrl.isBlank()) {
                // Graceful fallback to VSMOV embed iframe when direct master extraction fails
                val (cleanName, cleanDisplay) = cleanSourceName("vsmov_embed", "VSMOV", "VSMOV", matchedGroupName, embedUrl)
                return@withContext StreamSource(
                    sourceId = "vsmov_embed",
                    name = cleanName,
                    displayName = cleanDisplay,
                    type = StreamType.EMBED,
                    url = embedUrl,
                    rawUrl = embedUrl,
                    priority = 6,
                    quality = "FHD",
                    serverName = matchedGroupName,
                    isAvailable = true
                )
            }

            val subtitles = mutableListOf<SubtitleTrack>()
            val subArrayMatch = Regex("""subtitles\s*:\s*(\[[\s\S]*?\])\s*,""").find(html)
            if (subArrayMatch != null) {
                try {
                    val arr = networkModule.json.parseToJsonElement(subArrayMatch.groupValues[1]).jsonArray
                    for (subEl in arr) {
                        val obj = subEl.jsonObject
                        val rawSubUrl = obj["url"]?.jsonPrimitive?.contentOrNull ?: continue
                        val code = obj["code"]?.jsonPrimitive?.contentOrNull ?: "vi"
                        val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: code
                        val absSub = HlsAdAndPngProcessor.resolveUrlSafe(rawSubUrl, embedOrigin)
                        val lang = if (code.lowercase().startsWith("vie") || code.lowercase() == "vi") "vi"
                        else code.lowercase().take(2)
                        val label = when (lang) {
                            "vi" -> "Tiếng Việt"
                            "en" -> "English"
                            "zh" -> "中文"
                            else -> name
                        }
                        subtitles.add(SubtitleTrack(label = label, lang = lang, url = absSub, rawUrl = absSub))
                    }
                } catch (_: Exception) {}
            }

            val (cleanName, cleanDisplay) = cleanSourceName("vsmov", "VSMOV", "VSMOV", matchedGroupName, masterUrl)
            StreamSource(
                sourceId = "vsmov",
                name = cleanName,
                displayName = cleanDisplay,
                type = StreamType.HLS_DIRECT,
                url = masterUrl,
                rawUrl = masterUrl,
                priority = 5,
                quality = "FHD",
                serverName = matchedGroupName,
                isAvailable = true,
                headers = mapOf("Referer" to embedUrl, "Origin" to embedOrigin),
                subtitles = subtitles,
                stripPng = true,
                adFree = true
            )
        } catch (_: Exception) {
            null
        }
    }

    // ── On-Device ChoPhim Direct HLS Extractor (Balanced RSC Parser + Search Fallback) ──

    private fun extractBalancedJsonArray(str: String, startBracketIdx: Int): String? {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in startBracketIdx until str.length) {
            val ch = str[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (ch == '\\') {
                escaped = true
                continue
            }
            if (ch == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (ch == '[') depth++
                else if (ch == ']') {
                    depth--
                    if (depth == 0) return str.substring(startBracketIdx, i + 1)
                }
            }
        }
        return null
    }

    private fun fetchChoPhimHtmlSync(targetSlug: String): String? {
        return try {
            val req = Request.Builder()
                .url("https://chophim.wtf/xem/${targetSlug.trim().lowercase()}")
                .header("User-Agent", DESKTOP_UA)
                .header("Referer", "https://chophim.wtf/")
                .build()
            networkModule.mediaOkHttpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) null else res.body?.string()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun searchChoPhimSlugSync(slug: String, title: String?): String? {
        return try {
            val query = (title?.takeIf { it.isNotBlank() } ?: slug.replace("-", " ")).trim()
            val req = Request.Builder()
                .url("https://chophim.wtf/tim-kiem?keyword=${URLEncoder.encode(query, "UTF-8")}")
                .header("User-Agent", DESKTOP_UA)
                .header("Referer", "https://chophim.wtf/")
                .build()
            val html = networkModule.mediaOkHttpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return null
                res.body?.string() ?: return null
            }
            val foundSlugs = Regex("""href="/phim/([a-z0-9-]+)"""", RegexOption.IGNORE_CASE)
                .findAll(html)
                .map { it.groupValues[1].lowercase() }
                .distinct()
                .toList()
            val normTarget = normalizeAsciiSlug(slug)
            val normTitle = title?.let { normalizeAsciiSlug(it) } ?: ""
            foundSlugs.firstOrNull { it == normTarget }
                ?: foundSlugs.firstOrNull { normTitle.isNotEmpty() && it == normTitle }
                ?: foundSlugs.firstOrNull {
                    it.startsWith(normTarget) || normTarget.startsWith(it) ||
                        (normTitle.isNotEmpty() && (it.startsWith(normTitle) || normTitle.startsWith(it)))
                }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun fetchChoPhimDirectHls(
        slug: String,
        title: String?,
        episodeNumber: Int,
        episodeSlug: String?,
        serverName: String?,
        knownKkUrl: String?
    ): StreamSource? = withContext(Dispatchers.IO) {
        try {
            var html = fetchChoPhimHtmlSync(slug)
            if (html == null || !html.contains("server_data")) {
                val altSlug = searchChoPhimSlugSync(slug, title)
                if (!altSlug.isNullOrBlank() && altSlug != slug.lowercase()) {
                    html = fetchChoPhimHtmlSync(altSlug)
                }
            }
            if (html.isNullOrBlank()) return@withContext null

            val unescaped = html
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .replace("\\/", "/")
                .replace("\\u0026", "&")

            val reqServer = serverName?.lowercase() ?: ""
            val wantTm = Regex("thuy[eế]t\\s*minh|\\btm\\b").containsMatchIn(reqServer)
            val wantLt = Regex("l[oồ]ng\\s*ti[eế]ng|\\blt\\b").containsMatchIn(reqServer)

            val parsedGroups = mutableListOf<Pair<String, kotlinx.serialization.json.JsonArray>>()
            val seenGroups = mutableSetOf<String>()
            val srvNameRe = Regex(""""server_name"\s*:\s*"([^"]+)"""")

            for (sm in srvNameRe.findAll(unescaped)) {
                val gName = sm.groupValues[1].trim()
                if (gName.isBlank() || !seenGroups.add(gName)) continue
                val endWin = (sm.range.first + 80000).coerceAtMost(unescaped.length)
                val win = unescaped.substring(sm.range.first, endWin)
                val dataKeyIdx = win.indexOf("\"server_data\":[")
                if (dataKeyIdx == -1 || dataKeyIdx > 600) continue
                val arrStart = sm.range.first + dataKeyIdx + "\"server_data\":".length
                val arrStr = extractBalancedJsonArray(unescaped, arrStart) ?: continue
                try {
                    val arr = networkModule.json.parseToJsonElement(arrStr).jsonArray
                    if (arr.isNotEmpty()) {
                        parsedGroups.add(gName to arr)
                    }
                } catch (_: Exception) {}
            }

            if (parsedGroups.isEmpty()) return@withContext null

            // Prefer independent non-(KK) servers first!
            val sortedGroups = parsedGroups.sortedBy { (gName, _) ->
                if (gName.contains("(KK)", ignoreCase = true)) 1 else 0
            }

            var fallbackSource: StreamSource? = null
            for ((gName, arr) in sortedGroups) {
                val gLower = gName.lowercase()
                val gIsTm = Regex("thuy[eế]t\\s*minh|\\btm\\b").containsMatchIn(gLower)
                val gIsLt = Regex("l[oồ]ng\\s*ti[eế]ng|\\blt\\b").containsMatchIn(gLower)
                if (wantTm && !gIsTm) continue
                if (wantLt && !gIsLt) continue
                if (!wantTm && !wantLt && (gIsTm || gIsLt)) continue

                for (el in arr) {
                    val obj = el.jsonObject
                    val epName = obj["name"]?.jsonPrimitive?.contentOrNull ?: ""
                    val epSlug = obj["slug"]?.jsonPrimitive?.contentOrNull ?: ""
                    val digits = epName.filter { it.isDigit() }.toIntOrNull()
                        ?: epSlug.filter { it.isDigit() }.toIntOrNull()

                    val matchesEp = (episodeSlug != null && epSlug.equals(episodeSlug, ignoreCase = true)) ||
                        digits == episodeNumber ||
                        ((epName.lowercase().contains("full") || arr.size == 1) && episodeNumber == 1)

                    if (matchesEp) {
                        val rawM3u8 = obj["link_m3u8"]?.jsonPrimitive?.contentOrNull
                        val rawEmbed = obj["link_embed"]?.jsonPrimitive?.contentOrNull
                        val m3u8 = extractDirectM3u8(rawM3u8) ?: extractDirectM3u8(rawEmbed)
                        if (!m3u8.isNullOrBlank()) {
                            val (cleanName, cleanDisplay) = cleanSourceName("chophim", "ChoPhim", "ChoPhim", gName, m3u8)
                            val candidate = StreamSource(
                                sourceId = "chophim",
                                name = cleanName,
                                displayName = cleanDisplay,
                                type = StreamType.HLS_DIRECT,
                                url = m3u8,
                                rawUrl = m3u8,
                                priority = 4,
                                quality = "FHD",
                                serverName = gName,
                                isAvailable = true,
                                adFree = true
                            )
                            if (knownKkUrl.isNullOrBlank() || m3u8 != knownKkUrl) {
                                return@withContext candidate
                            }
                            if (fallbackSource == null) fallbackSource = candidate
                        }
                    }
                }
            }
            fallbackSource
        } catch (_: Exception) {
            null
        }
    }

    // ── On-Device PhimHDCSS (FHDC ByteImg CDN) Native HLS Extractor ──────────

    private fun normalizeAsciiSlug(s: String): String {
        val decomposed = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("[\\u0300-\\u036f]"), "")
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
    }

    private suspend fun fetchPhimHdcssDirectHls(
        slug: String,
        title: String?,
        episodeNumber: Int,
        serverName: String?,
        directWatchUrl: String? = null
    ): StreamSource? = withContext(Dispatchers.IO) {
        try {
            val reqServer = serverName?.lowercase() ?: ""
            if (Regex("thuy[eế]t\\s*minh|\\btm\\b|l[oồ]ng\\s*ti[eế]ng").containsMatchIn(reqServer)) {
                return@withContext null
            }

            var refererUrl = "https://phimhdcss.com/"
            val matchedEpUrl: String? = if (!directWatchUrl.isNullOrBlank() && isPhimHdcssWatchPageUrl(directWatchUrl)) {
                directWatchUrl.trim()
            } else {
                val detailCacheKey = slug.lowercase()
                var detailUrl = phimHdcssDetailCache[detailCacheKey]?.takeIf {
                    it.second > System.currentTimeMillis()
                }?.first

                if (detailUrl == null) {
                    val query = (title?.takeIf { it.isNotBlank() } ?: slug.replace("-", " ")).trim()
                    val searchUrl = "https://phimhdcss.com/?search=${URLEncoder.encode(query, "UTF-8")}"
                    val searchHtml = networkModule.mediaOkHttpClient.newCall(
                        Request.Builder().url(searchUrl).header("User-Agent", DESKTOP_UA).build()
                    ).execute().use { res ->
                        if (!res.isSuccessful) return@withContext null
                        res.body?.string() ?: return@withContext null
                    }

                    val matches = Regex("""href="(https://phimhdcss\.com/([a-z0-9-]+)-(\d+))"""", RegexOption.IGNORE_CASE)
                        .findAll(searchHtml)
                        .map { it.groupValues[1] to it.groupValues[2].lowercase() }
                        .distinctBy { it.first }
                        .toList()

                    val targetSlug = normalizeAsciiSlug(slug)
                    val titleSlug = title?.let { normalizeAsciiSlug(it) } ?: ""

                    detailUrl = (
                        matches.firstOrNull { it.second == targetSlug }
                            ?: matches.firstOrNull { titleSlug.isNotEmpty() && it.second == titleSlug }
                            ?: matches.firstOrNull {
                                it.second.startsWith(targetSlug) || targetSlug.startsWith(it.second) ||
                                    (titleSlug.isNotEmpty() && (it.second.startsWith(titleSlug) || titleSlug.startsWith(it.second)))
                            }
                        )?.first ?: return@withContext null

                    phimHdcssDetailCache[detailCacheKey] = detailUrl to (System.currentTimeMillis() + DETAIL_CACHE_TTL_MS)
                }

                refererUrl = detailUrl
                val epLinks = phimHdcssEpLinksCache[detailUrl]?.takeIf { it.second > System.currentTimeMillis() }?.first ?: run {
                    val detailHtml = networkModule.mediaOkHttpClient.newCall(
                        Request.Builder()
                            .url(detailUrl)
                            .header("User-Agent", DESKTOP_UA)
                            .header("Referer", "https://phimhdcss.com/")
                            .build()
                    ).execute().use { res ->
                        if (!res.isSuccessful) return@withContext null
                        res.body?.string() ?: return@withContext null
                    }
                    val parsed = Regex("""href="(https://phimhdcss\.com/[a-z0-9-]+/(?:tap-[^"'\s]+|full[^"'\s]*))"""", RegexOption.IGNORE_CASE)
                        .findAll(detailHtml)
                        .map { it.groupValues[1] }
                        .distinct()
                        .toList()
                    if (parsed.isNotEmpty()) {
                        phimHdcssEpLinksCache[detailUrl] = parsed to (System.currentTimeMillis() + DETAIL_CACHE_TTL_MS)
                    }
                    parsed
                }
                if (epLinks.isEmpty()) return@withContext null

                val epRe = Regex("""/tap-0*$episodeNumber-\d+$""", RegexOption.IGNORE_CASE)
                epLinks.firstOrNull { epRe.containsMatchIn(it) }
                    ?: if (episodeNumber == 1) {
                        epLinks.firstOrNull { Regex("""/(?:full|tap-full|tap-0*1)(?:-\d+)?$""", RegexOption.IGNORE_CASE).containsMatchIn(it) }
                            ?: epLinks.firstOrNull()
                    } else null
            }

            if (matchedEpUrl == null) return@withContext null

            val watchHtml = networkModule.mediaOkHttpClient.newCall(
                Request.Builder()
                    .url(matchedEpUrl)
                    .header("User-Agent", DESKTOP_UA)
                    .header("Referer", refererUrl)
                    .build()
            ).execute().use { res ->
                if (!res.isSuccessful) return@withContext null
                res.body?.string() ?: return@withContext null
            }

            val salt = Regex("""const\s+_0xS\s*=\s*"([^"]+)"""").find(watchHtml)?.groupValues?.getOrNull(1)
                ?: return@withContext null
            val realB64 = Regex("""var\s+realObj\s*=\s*JSON\.parse\(atob\("([^"]+)"\)\)""").find(watchHtml)?.groupValues?.getOrNull(1)
                ?: return@withContext null

            val realJson = String(Base64.decode(realB64, Base64.DEFAULT), Charsets.UTF_8)
            val realObj = networkModule.json.parseToJsonElement(realJson).jsonObject

            val decodedServers = mutableListOf<Pair<String, String>>()
            for ((id, elem) in realObj) {
                val arr = try { elem.jsonArray } catch (_: Exception) { continue }
                val joined = arr.joinToString("") { it.jsonPrimitive.contentOrNull ?: "" }
                val reversed = joined.reversed().replace(salt, "")
                val decodedUrl = try {
                    String(Base64.decode(reversed, Base64.DEFAULT), Charsets.UTF_8).trim()
                } catch (_: Exception) {
                    continue
                }
                if (decodedUrl.startsWith("http")) {
                    decodedServers.add(id to decodedUrl)
                }
            }

            // Priority 1: HD direct .m3u8 (unwraps `phimhdc.com/player.php?link=...m3u8`)
            val hd = decodedServers.firstOrNull {
                it.second.contains(".m3u8", ignoreCase = true) && !it.second.contains("streamxemphimhd", ignoreCase = true)
            }
            if (hd != null) {
                val m3u8 = extractDirectM3u8(hd.second)
                if (!m3u8.isNullOrBlank()) {
                    return@withContext StreamSource(
                        sourceId = "phimhdcss",
                        name = "PhimHDCSS",
                        displayName = "PhimHDCSS (HD)",
                        type = StreamType.HLS_DIRECT,
                        url = m3u8,
                        rawUrl = m3u8,
                        priority = 2,
                        quality = "FHD",
                        serverName = "PhimHDCSS • HD",
                        isAvailable = true,
                        adFree = true
                    )
                }
            }

            // Priority 2: VSM server (`streamvsmov.com/video/<hash>`) -> extract direct HLS master.m3u8 + WebVTT
            val vsm = decodedServers.firstOrNull {
                it.second.contains("streamvsmov.com/video/", ignoreCase = true) ||
                    it.second.contains("vsmov.com/video/", ignoreCase = true)
            }
            if (vsm != null) {
                val embedUrl = vsm.second
                val embedOrigin = try {
                    val u = URI(embedUrl)
                    "${u.scheme}://${u.host}"
                } catch (_: Exception) {
                    "https://v8.streamvsmov.com"
                }
                val hashFromUrl = Regex("""/video/([a-f0-9-]{8,})""", RegexOption.IGNORE_CASE)
                    .find(embedUrl)?.groupValues?.getOrNull(1)
                var masterUrl = ""
                val subtitles = mutableListOf<SubtitleTrack>()

                try {
                    val vsmHtml = networkModule.mediaOkHttpClient.newCall(
                        Request.Builder()
                            .url(embedUrl)
                            .header("User-Agent", DESKTOP_UA)
                            .header("Referer", "https://phimhdcss.com/")
                            .build()
                    ).execute().use { res ->
                        if (res.isSuccessful) res.body?.string() else null
                    }
                    if (!vsmHtml.isNullOrBlank()) {
                        val enableSigned = Regex("""enableSignedUrl\s*:\s*true""", RegexOption.IGNORE_CASE).containsMatchIn(vsmHtml)
                        if (enableSigned) {
                            val rawSigned = Regex("""signedMasterUrl\s*:\s*["']([^"']+)["']""").find(vsmHtml)?.groupValues?.getOrNull(1)
                            if (!rawSigned.isNullOrBlank()) {
                                masterUrl = HlsAdAndPngProcessor.resolveUrlSafe(rawSigned, embedOrigin)
                            }
                        }
                        if (masterUrl.isBlank()) {
                            val baseM = Regex("""const\s+baseUrl\s*=\s*["']([^"']+)["']""").find(vsmHtml)
                            val hashM = Regex("""const\s+videoHash\s*=\s*["']([^"']+)["']""").find(vsmHtml)
                            val hash = hashM?.groupValues?.getOrNull(1) ?: hashFromUrl
                            if (!hash.isNullOrBlank()) {
                                val base = (baseM?.groupValues?.getOrNull(1) ?: embedOrigin).trimEnd('/')
                                masterUrl = "$base/stream/$hash/master.m3u8"
                            }
                        }
                        if (masterUrl.isBlank()) {
                            masterUrl = Regex("""https?://[^"'\s<>]+\.m3u8[^"'\s<>]*""").find(vsmHtml)?.value ?: ""
                        }
                        val subArrayMatch = Regex("""subtitles\s*:\s*(\[[\s\S]*?\])\s*,""").find(vsmHtml)
                        if (subArrayMatch != null) {
                            try {
                                val arr = networkModule.json.parseToJsonElement(subArrayMatch.groupValues[1]).jsonArray
                                for (subEl in arr) {
                                    val obj = subEl.jsonObject
                                    val rawSubUrl = obj["url"]?.jsonPrimitive?.contentOrNull ?: continue
                                    val code = obj["code"]?.jsonPrimitive?.contentOrNull ?: "vi"
                                    val subName = obj["name"]?.jsonPrimitive?.contentOrNull ?: code
                                    val absSub = HlsAdAndPngProcessor.resolveUrlSafe(rawSubUrl, embedOrigin)
                                    val lang = if (code.lowercase().startsWith("vie") || code.lowercase() == "vi") "vi"
                                    else code.lowercase().take(2)
                                    val label = when (lang) {
                                        "vi" -> "Tiếng Việt"
                                        "en" -> "English"
                                        "zh" -> "中文"
                                        else -> subName
                                    }
                                    subtitles.add(SubtitleTrack(label = label, lang = lang, url = absSub, rawUrl = absSub))
                                }
                            } catch (_: Exception) {}
                        }
                    }
                } catch (_: Exception) {}

                if (masterUrl.isBlank() && !hashFromUrl.isNullOrBlank()) {
                    masterUrl = "$embedOrigin/stream/$hashFromUrl/master.m3u8"
                }
                if (masterUrl.isNotBlank() && masterUrl.contains(".m3u8", ignoreCase = true)) {
                    return@withContext StreamSource(
                        sourceId = "phimhdcss",
                        name = "PhimHDCSS",
                        displayName = "PhimHDCSS (FHD)",
                        type = StreamType.HLS_DIRECT,
                        url = masterUrl,
                        rawUrl = masterUrl,
                        priority = 2,
                        quality = "FHD",
                        serverName = "PhimHDCSS • VSM",
                        isAvailable = true,
                        headers = mapOf("Referer" to embedUrl, "Origin" to embedOrigin),
                        subtitles = subtitles,
                        stripPng = true,
                        adFree = true
                    )
                }
            }

            // Priority 3: Pure dedicated video player iframe (StreamC / AbyssPlayer) — NEVER the full phimhdcss.com webpage!
            val pureEmbed = decodedServers.firstOrNull {
                Regex("""embed\d*\.streamc\.xyz/embed\.php""", RegexOption.IGNORE_CASE).containsMatchIn(it.second)
            } ?: decodedServers.firstOrNull {
                Regex("""player\.abyssplayer\.com/""", RegexOption.IGNORE_CASE).containsMatchIn(it.second)
            }
            if (pureEmbed != null) {
                return@withContext StreamSource(
                    sourceId = "phimhdcss",
                    name = "PhimHDCSS",
                    displayName = "PhimHDCSS (Embed)",
                    type = StreamType.EMBED,
                    url = pureEmbed.second,
                    rawUrl = pureEmbed.second,
                    priority = 2,
                    quality = "FHD",
                    serverName = "PhimHDCSS • Embed",
                    isAvailable = true
                )
            }

            null
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun fetchNguonCEmbed(
        slug: String,
        title: String?,
        episodeNumber: Int,
        episodeSlug: String?,
        alternateSlugs: List<String> = emptyList()
    ): String? = withContext(Dispatchers.IO) {
        try {
            val slugsToTry = LinkedHashSet<String>()
            slugsToTry.add(slug.trim().lowercase())
            alternateSlugs.forEach { s -> if (s.isNotBlank()) slugsToTry.add(s.trim().lowercase()) }
            if (!title.isNullOrBlank()) {
                val titleSlug = normalizeAsciiSlug(title)
                if (titleSlug.isNotBlank()) slugsToTry.add(titleSlug)
            }

            fun parseNguoncMovieEmbed(body: String): String? {
                val root = networkModule.json.parseToJsonElement(body).jsonObject
                val movieObj = root["movie"]?.jsonObject ?: return null
                val episodesArray = movieObj["episodes"]?.jsonArray ?: return null

                for (serverElem in episodesArray) {
                    val serverObj = serverElem.jsonObject
                    val itemsArray = serverObj["items"]?.jsonArray ?: continue
                    for (itemElem in itemsArray) {
                        val itemObj = itemElem.jsonObject
                        val name = itemObj["name"]?.jsonPrimitive?.contentOrNull ?: ""
                        val itemSlug = itemObj["slug"]?.jsonPrimitive?.contentOrNull ?: ""
                        val embed = itemObj["embed"]?.jsonPrimitive?.contentOrNull ?: ""
                        val digits = name.filter { it.isDigit() }.toIntOrNull()
                            ?: itemSlug.filter { it.isDigit() }.toIntOrNull()

                        val matchesEp = digits == episodeNumber ||
                            name == episodeNumber.toString() ||
                            (episodeSlug != null && itemSlug.equals(episodeSlug, ignoreCase = true)) ||
                            itemSlug.equals("tap-$episodeNumber", ignoreCase = true) ||
                            itemSlug.equals("tap-${episodeNumber.toString().padStart(2, '0')}", ignoreCase = true) ||
                            ((name.contains("full", ignoreCase = true) || itemsArray.size == 1) && episodeNumber == 1)
                        if (matchesEp && embed.isNotBlank()) {
                            return embed
                        }
                    }
                }
                return null
            }

            for (candSlug in slugsToTry) {
                val req = Request.Builder()
                    .url("https://phim.nguonc.com/api/film/$candSlug")
                    .header("User-Agent", DESKTOP_UA)
                    .build()
                val body = try {
                    networkModule.mediaOkHttpClient.newCall(req).execute().use { res ->
                        if (res.isSuccessful) res.body?.string() else null
                    }
                } catch (_: Exception) {
                    null
                }
                if (!body.isNullOrBlank()) {
                    parseNguoncMovieEmbed(body)?.let { return@withContext it }
                }
            }

            // Search NguonC by title if none of the slugs matched directly
            if (!title.isNullOrBlank()) {
                val searchReq = Request.Builder()
                    .url("https://phim.nguonc.com/api/films/search?keyword=${URLEncoder.encode(title.trim(), "UTF-8")}")
                    .header("User-Agent", DESKTOP_UA)
                    .build()
                val searchBody = try {
                    networkModule.mediaOkHttpClient.newCall(searchReq).execute().use { res ->
                        if (res.isSuccessful) res.body?.string() else null
                    }
                } catch (_: Exception) {
                    null
                }
                if (!searchBody.isNullOrBlank()) {
                    val sRoot = networkModule.json.parseToJsonElement(searchBody).jsonObject
                    val items = sRoot["items"]?.jsonArray
                    val normTitle = normalizeAsciiSlug(title)
                    val matchedSlug = items?.firstOrNull { el ->
                        val o = el.jsonObject
                        val n = o["name"]?.jsonPrimitive?.contentOrNull ?: ""
                        val sl = o["slug"]?.jsonPrimitive?.contentOrNull ?: ""
                        normalizeAsciiSlug(n) == normTitle || normalizeAsciiSlug(sl) == normTitle
                    }?.jsonObject?.get("slug")?.jsonPrimitive?.contentOrNull

                    if (!matchedSlug.isNullOrBlank() && matchedSlug.lowercase() !in slugsToTry) {
                        val dReq = Request.Builder()
                            .url("https://phim.nguonc.com/api/film/$matchedSlug")
                            .header("User-Agent", DESKTOP_UA)
                            .build()
                        val dBody = networkModule.mediaOkHttpClient.newCall(dReq).execute().use { res ->
                            if (res.isSuccessful) res.body?.string() else null
                        }
                        if (!dBody.isNullOrBlank()) {
                            parseNguoncMovieEmbed(dBody)?.let { return@withContext it }
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        null
    }
}
