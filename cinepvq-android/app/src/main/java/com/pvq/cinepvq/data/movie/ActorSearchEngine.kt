package com.pvq.cinepvq.data.movie

import com.pvq.cinepvq.core.database.CinepvqDatabase
import com.pvq.cinepvq.core.network.NetworkModule
import com.pvq.cinepvq.domain.model.Movie
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

data class ActorMatchInfo(
    val name: String,
    val subtitle: String = "",
    val filmographyCount: Int = 0
)

data class ActorSearchResult(
    val matchedActor: ActorMatchInfo? = null,
    val movies: List<Movie> = emptyList()
)

/**
 * Multi-tier Actor Search Engine for Cinepvq Android:
 * 1. Instant local Room DB `movie_cache` actor/director index (0ms, works offline, accented & unaccented).
 * 2. Keyless Wikidata + Wikipedia entity resolution -> Wikidata SPARQL filmography (wdt:P161 / wdt:P57)
 *    -> parallel cross-match against Cinepvq playable movie catalog (KKPhim + Unified Catalog).
 * 3. Bounded concurrency + 15-minute TTL cache so search UI remains completely lag-free.
 */
class ActorSearchEngine(
    private val networkModule: NetworkModule,
    private val database: CinepvqDatabase,
    private val catalogSearcher: suspend (String) -> List<Movie>
) {
    private data class WikidataPerson(
        val qid: String,
        val label: String,
        val description: String
    )

    private data class FilmographyEntry(
        val viTitle: String,
        val enTitle: String,
        val year: String
    )

    private data class CachedActorResult(
        val result: ActorSearchResult,
        val expiresAtMs: Long
    )

    private val actorCache = ConcurrentHashMap<String, CachedActorResult>()

    companion object {
        private const val CACHE_TTL_MS = 15 * 60 * 1000L
        private const val WIKI_UA = "CinepvqAndroidApp/1.2 (https://cinepvq.vercel.app)"
        private val PERSON_ROLE_RE = Regex(
            """(?i)(actor|actress|diễn viên|dien vien|nghệ sĩ|nghe si|đạo diễn|dao dien|ca sĩ|ca si|comedian|filmmaker|entertainer|performer|martial artist|singer|voice actor|model|presenter|film producer|television presenter)"""
        )
        private val WIKI_PAREN_SUFFIX_RE = Regex(
            """\s*\((?:phim|film|tv series|television series|series|movie|miniseries|\d{4}[^)]*)\)\s*$""",
            RegexOption.IGNORE_CASE
        )

        /**
         * Cleans disambiguation suffixes from Wikipedia/Wikidata titles before catalog search.
         */
        fun cleanFilmTitle(raw: String): String {
            return WIKI_PAREN_SUFFIX_RE.replace(raw.trim(), "").trim()
        }

        /**
         * Checks whether a comma-separated actor/director list contains the query
         * (supports Vietnamese accented, unaccented, and international/romanized names).
         */
        fun matchesPersonInCredits(query: String, actorField: String?, directorField: String?): Boolean {
            val normQ = MovieSearchMerger.normalizeVietnamese(query)
            if (normQ.length < 2) return false
            val combined = listOfNotNull(actorField, directorField).joinToString(",")
            if (combined.isBlank()) return false

            val tokens = combined.split(',', ';', '/', '|', '\n')
                .map { MovieSearchMerger.normalizeVietnamese(it) }
                .filter { it.isNotBlank() }

            if (tokens.any { it == normQ || it.contains(normQ) || (it.length >= 4 && normQ.contains(it)) }) {
                return true
            }
            // Also check all query words appearing in order or together in a single credit name
            val qWords = normQ.split(' ').filter { it.length >= 2 }
            if (qWords.size >= 2) {
                return tokens.any { credit -> qWords.all { w -> credit.contains(w) } }
            }
            return false
        }

        /**
         * Verifies that a catalog movie returned when searching a filmography title genuinely
         * matches that filmography title (prevents unrelated noisy results).
         */
        fun isMovieMatchingFilmography(
            candidate: Movie,
            viTitle: String,
            enTitle: String,
            expectedYear: String
        ): Boolean {
            val cleanVi = cleanFilmTitle(viTitle)
            val cleanEn = cleanFilmTitle(enTitle)
            val normVi = MovieSearchMerger.normalizeVietnamese(cleanVi)
            val normEn = MovieSearchMerger.normalizeVietnamese(cleanEn)

            val (candName, _) = MovieSearchMerger.extractTitleAndSeason(candidate.name)
            val (candOrig, _) = MovieSearchMerger.extractTitleAndSeason(candidate.originalName)
            val candNameFull = MovieSearchMerger.normalizeVietnamese(candidate.name)
            val candOrigFull = MovieSearchMerger.normalizeVietnamese(candidate.originalName)

            val expY = MovieSearchMerger.parseYear(expectedYear)
            val candY = MovieSearchMerger.parseYear(candidate.year)
            if (expY != null && candY != null && kotlin.math.abs(expY - candY) > 2) {
                return false
            }

            fun titlesMatch(target: String, actual: String): Boolean {
                if (target.isBlank() || actual.isBlank()) return false
                if (actual == target) return true
                val tWords = target.split(' ').filter { it.length >= 2 }
                val aWords = actual.split(' ').filter { it.length >= 2 }
                val lengthRatio = minOf(target.length, actual.length).toDouble() / maxOf(target.length, actual.length)
                if (target.length >= 8 && lengthRatio >= 0.65 && (actual.startsWith(target) || target.startsWith(actual))) {
                    return true
                }
                if (tWords.size >= 2 && aWords.isNotEmpty()) {
                    val overlap = tWords.count { it in aWords }
                    val ratio = overlap.toDouble() / maxOf(tWords.size, aWords.size)
                    if (ratio >= 0.72) return true
                }
                return false
            }

            return titlesMatch(normVi, candName) ||
                titlesMatch(normVi, candNameFull) ||
                titlesMatch(normVi, candOrig) ||
                titlesMatch(normVi, candOrigFull) ||
                titlesMatch(normEn, candName) ||
                titlesMatch(normEn, candNameFull) ||
                titlesMatch(normEn, candOrig) ||
                titlesMatch(normEn, candOrigFull)
        }
    }

    suspend fun searchByActor(rawQuery: String): ActorSearchResult = withContext(Dispatchers.IO) {
        val trimmed = rawQuery.trim()
        val normKey = MovieSearchMerger.normalizeVietnamese(trimmed)
        if (normKey.length < 2) return@withContext ActorSearchResult()

        actorCache[normKey]?.takeIf { it.expiresAtMs > System.currentTimeMillis() }?.let {
            return@withContext it.result
        }

        // 1. Instant local Room DB actor/director index lookup
        val localMatches = searchLocalRoomCache(trimmed)

        // 2. Keyless Wikidata / Wikipedia person & filmography resolution
        val person = withTimeoutOrNull(4500L) { resolveWikidataPerson(trimmed) }

        val remoteMatches = mutableListOf<Movie>()
        var filmCount = 0

        if (person != null) {
            val filmography = withTimeoutOrNull(5500L) { fetchWikidataFilmography(person.qid) } ?: emptyList()
            filmCount = filmography.size

            if (filmography.isNotEmpty()) {
                // Cross-match top 10 filmography entries against Cinepvq catalog with bounded concurrency
                val semaphore = Semaphore(4)
                val matchedLists = coroutineScope {
                    filmography.take(10).map { entry ->
                        async {
                            semaphore.withPermit {
                                matchFilmEntryToCatalog(entry)
                            }
                        }
                    }.awaitAll()
                }
                matchedLists.forEach { remoteMatches.addAll(it) }
            }
        }

        val combined = MovieSearchMerger.mergeMovies(localMatches + remoteMatches)
        val matchedInfo = when {
            person != null && combined.isNotEmpty() -> ActorMatchInfo(
                name = person.label,
                subtitle = person.description,
                filmographyCount = maxOf(filmCount, combined.size)
            )
            combined.isNotEmpty() -> ActorMatchInfo(
                name = trimmed,
                subtitle = "Diễn viên / Đạo diễn",
                filmographyCount = combined.size
            )
            else -> null
        }

        val result = ActorSearchResult(
            matchedActor = matchedInfo,
            movies = combined
        )

        if (combined.isNotEmpty() || person != null) {
            if (actorCache.size > 150) actorCache.clear()
            actorCache[normKey] = CachedActorResult(
                result = result,
                expiresAtMs = System.currentTimeMillis() + CACHE_TTL_MS
            )
        }
        result
    }

    private suspend fun searchLocalRoomCache(query: String): List<Movie> {
        return try {
            val cached = database.movieCacheDao().getAllCachedMovies()
            cached.filter { entity ->
                matchesPersonInCredits(query, entity.actor, entity.director)
            }.map { entity ->
                Movie(
                    slug = entity.slug,
                    name = entity.name,
                    originalName = entity.originalName,
                    thumbUrl = entity.thumbUrl,
                    posterUrl = entity.posterUrl ?: entity.thumbUrl,
                    year = entity.year ?: "",
                    quality = entity.quality ?: "FHD",
                    time = entity.time ?: ""
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun matchFilmEntryToCatalog(entry: FilmographyEntry): List<Movie> {
        val primaryQuery = cleanFilmTitle(entry.viTitle.ifBlank { entry.enTitle })
        val fallbackQuery = cleanFilmTitle(entry.enTitle)
        if (primaryQuery.length < 2) return emptyList()

        val firstHits = withTimeoutOrNull(3200L) { catalogSearcher(primaryQuery) } ?: emptyList()
        val verifiedFirst = firstHits.filter {
            isMovieMatchingFilmography(it, entry.viTitle, entry.enTitle, entry.year)
        }
        if (verifiedFirst.isNotEmpty()) return verifiedFirst.take(2)

        if (fallbackQuery.length >= 2 && !fallbackQuery.equals(primaryQuery, ignoreCase = true)) {
            val secondHits = withTimeoutOrNull(3000L) { catalogSearcher(fallbackQuery) } ?: emptyList()
            return secondHits.filter {
                isMovieMatchingFilmography(it, entry.viTitle, entry.enTitle, entry.year)
            }.take(2)
        }
        return emptyList()
    }

    private fun fetchJsonSync(url: String, accept: String = "application/json"): String? {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", WIKI_UA)
                .header("Accept", accept)
                .build()
            networkModule.mediaOkHttpClient.newCall(req).execute().use { res ->
                if (res.isSuccessful) res.body?.string() else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveWikidataPerson(query: String): WikidataPerson? {
        val encoded = URLEncoder.encode(query, "UTF-8")

        // 1. Direct Wikidata entity search (vi then en)
        for (lang in listOf("vi", "en")) {
            val body = fetchJsonSync(
                "https://www.wikidata.org/w/api.php?action=wbsearchentities&search=$encoded&language=$lang&format=json&limit=6"
            ) ?: continue
            val root = try {
                networkModule.json.parseToJsonElement(body).jsonObject
            } catch (_: Exception) {
                continue
            }
            val searchArr = root["search"] as? JsonArray ?: continue
            for (el in searchArr) {
                val obj = el as? JsonObject ?: continue
                val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: continue
                val label = obj["label"]?.jsonPrimitive?.contentOrNull ?: continue
                val desc = obj["description"]?.jsonPrimitive?.contentOrNull ?: ""
                if (PERSON_ROLE_RE.containsMatchIn(desc)) {
                    return WikidataPerson(qid = id, label = label, description = desc)
                }
            }
        }

        // 2. Fuzzy Wikipedia search fallback (handles unaccented Vietnamese like "Trieu Lo Tu", "Tran Thanh", "Duong Tu"!)
        for (lang in listOf("vi", "en")) {
            val searchBody = fetchJsonSync(
                "https://$lang.wikipedia.org/w/api.php?action=query&list=search&srsearch=$encoded&format=json&srlimit=3"
            ) ?: continue
            val sRoot = try {
                networkModule.json.parseToJsonElement(searchBody).jsonObject
            } catch (_: Exception) {
                continue
            }
            val results = sRoot["query"]?.jsonObject?.get("search") as? JsonArray ?: continue
            val candidateTitles = results.mapNotNull {
                (it as? JsonObject)?.get("title")?.jsonPrimitive?.contentOrNull
            }.take(2)

            for (wikiTitle in candidateTitles) {
                val encTitle = URLEncoder.encode(wikiTitle, "UTF-8")
                val propBody = fetchJsonSync(
                    "https://$lang.wikipedia.org/w/api.php?action=query&titles=$encTitle&prop=pageprops&ppprop=wikibase_item&format=json"
                ) ?: continue
                val pRoot = try {
                    networkModule.json.parseToJsonElement(propBody).jsonObject
                } catch (_: Exception) {
                    continue
                }
                val pagesObj = pRoot["query"]?.jsonObject?.get("pages") as? JsonObject ?: continue
                val qid = pagesObj.values.firstNotNullOfOrNull { pageEl ->
                    (pageEl as? JsonObject)?.get("pageprops")?.jsonObject?.get("wikibase_item")?.jsonPrimitive?.contentOrNull
                } ?: continue

                val entBody = fetchJsonSync(
                    "https://www.wikidata.org/w/api.php?action=wbgetentities&ids=$qid&props=labels|descriptions&languages=vi|en&format=json"
                ) ?: continue
                val entRoot = try {
                    networkModule.json.parseToJsonElement(entBody).jsonObject
                } catch (_: Exception) {
                    continue
                }
                val entity = entRoot["entities"]?.jsonObject?.get(qid)?.jsonObject ?: continue
                val descVi = entity["descriptions"]?.jsonObject?.get("vi")?.jsonObject?.get("value")?.jsonPrimitive?.contentOrNull ?: ""
                val descEn = entity["descriptions"]?.jsonObject?.get("en")?.jsonObject?.get("value")?.jsonPrimitive?.contentOrNull ?: ""
                val desc = descVi.ifBlank { descEn }
                val labelVi = entity["labels"]?.jsonObject?.get("vi")?.jsonObject?.get("value")?.jsonPrimitive?.contentOrNull ?: ""
                val labelEn = entity["labels"]?.jsonObject?.get("en")?.jsonObject?.get("value")?.jsonPrimitive?.contentOrNull ?: ""
                val label = labelVi.ifBlank { labelEn }.ifBlank { wikiTitle }

                if (PERSON_ROLE_RE.containsMatchIn(desc) || PERSON_ROLE_RE.containsMatchIn(descEn)) {
                    return WikidataPerson(qid = qid, label = label, description = desc)
                }
            }
        }
        return null
    }

    private fun fetchWikidataFilmography(qid: String): List<FilmographyEntry> {
        val sparql = """
            SELECT ?film ?viLabel ?enLabel (YEAR(?date) AS ?yr) WHERE {
              { ?film wdt:P161 wd:$qid. } UNION { ?film wdt:P57 wd:$qid. }
              OPTIONAL { ?film rdfs:label ?viLabel FILTER(LANG(?viLabel)="vi") }
              OPTIONAL { ?film rdfs:label ?enLabel FILTER(LANG(?enLabel)="en") }
              OPTIONAL { ?film wdt:P577 ?date }
            } ORDER BY DESC(?yr) LIMIT 30
        """.trimIndent()

        val encoded = URLEncoder.encode(sparql, "UTF-8")
        val body = fetchJsonSync(
            url = "https://query.wikidata.org/sparql?format=json&query=$encoded",
            accept = "application/sparql-results+json"
        ) ?: return emptyList()

        return try {
            val root = networkModule.json.parseToJsonElement(body).jsonObject
            val bindings = root["results"]?.jsonObject?.get("bindings")?.jsonArray ?: return emptyList()
            val seen = LinkedHashSet<String>()
            val entries = mutableListOf<FilmographyEntry>()

            for (el in bindings) {
                val obj = el.jsonObject
                val vi = obj["viLabel"]?.jsonObject?.get("value")?.jsonPrimitive?.contentOrNull?.trim() ?: ""
                val en = obj["enLabel"]?.jsonObject?.get("value")?.jsonPrimitive?.contentOrNull?.trim() ?: ""
                val yr = obj["yr"]?.jsonObject?.get("value")?.jsonPrimitive?.contentOrNull?.trim() ?: ""
                val key = MovieSearchMerger.normalizeVietnamese(vi.ifBlank { en })
                if (key.length >= 2 && seen.add(key)) {
                    entries.add(FilmographyEntry(viTitle = vi, enTitle = en, year = yr))
                }
            }
            // Prefer entries that have a Vietnamese title first (highest hit rate in Cinepvq catalog!)
            entries.sortedWith(
                compareByDescending<FilmographyEntry> { if (it.viTitle.isNotBlank()) 1 else 0 }
                    .thenByDescending { it.year.toIntOrNull() ?: 0 }
            )
        } catch (_: Exception) {
            emptyList()
        }
    }
}
