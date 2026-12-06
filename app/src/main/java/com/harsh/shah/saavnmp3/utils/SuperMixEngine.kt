package com.harsh.shah.saavnmp3.utils

import com.harsh.shah.saavnmp3.records.sharedpref.SavedLibraries
import java.security.MessageDigest
import java.util.Random
import kotlin.math.abs
import kotlin.math.roundToInt

enum class SeedSource(val weight: Double) {
    LIKED(3.0),
    LIBRARY(2.0),
    RECENT(1.5)
}

data class TasteSeed(
    val song: SavedLibraries.Library.Songs,
    val source: SeedSource,
    val primaryArtist: String
)

data class SuperMixTrack(
    val id: String,
    val title: String,
    val artist: String,
    val artworkUrl: String?,
    val isFamiliar: Boolean,
    val language: String? = null,
    val explicit: Boolean = false
)

data class SuperMixResult(
    val id: String = SuperMixEngine.SUPER_MIX_ID,
    val title: String = "My Super Mix",
    val subtitle: String,
    val coverUrls: List<String>,
    val tracks: List<SuperMixTrack>,
    val generatedAtMillis: Long,
    val tasteFingerprint: String
)

object SuperMixEngine {
    const val SUPER_MIX_ID = "melotune_super_mix"
    const val DEFAULT_TTL_MS = 4 * 60 * 60 * 1000L // 4 hours
    const val DEFAULT_TARGET_SIZE = 30

    private val ignoredArtists = setOf("", "melotune", "unknown", "unknown artist", "downloaded track")

    fun extractPrimaryArtist(raw: String?): String {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return ""
        val pipeSegment = if ("|" in text) text.substringBefore("|").trim() else text
        if (pipeSegment.endsWith("plays", ignoreCase = true)) return ""
        val firstArtist = pipeSegment.substringBefore(",").trim()
        return if (firstArtist.lowercase() in ignoredArtists) "" else firstArtist
    }

    fun selectDiverseSeeds(
        liked: List<SavedLibraries.Library.Songs>,
        librarySongs: List<SavedLibraries.Library.Songs>,
        recent: List<SavedLibraries.Library.Songs>,
        dislikedIds: Set<String>,
        maxSeeds: Int = 5,
        rotationSeed: Long = 0L
    ): List<TasteSeed> {
        if (maxSeeds <= 0) return emptyList()

        val seenIds = HashSet<String>(dislikedIds)
        val seenTitles = HashSet<String>()
        val usedArtists = HashSet<String>()
        val result = ArrayList<TasteSeed>(maxSeeds)

        fun rotated(list: List<SavedLibraries.Library.Songs>): List<SavedLibraries.Library.Songs> {
            val valid = list.filter { !it.id.isNullOrBlank() && it.id !in dislikedIds }
            if (valid.size <= 1) return valid
            val offset = (abs(rotationSeed) % valid.size).toInt()
            return valid.drop(offset) + valid.take(offset)
        }

        val pools = listOf(
            SeedSource.LIKED to rotated(liked) to 2,
            SeedSource.LIBRARY to rotated(librarySongs) to 2,
            SeedSource.RECENT to rotated(recent) to 1
        )

        fun tryAddFromPool(
            source: SeedSource,
            candidates: List<SavedLibraries.Library.Songs>,
            quota: Int,
            requireFreshArtist: Boolean
        ) {
            var added = 0
            for (song in candidates) {
                if (result.size >= maxSeeds || added >= quota) break
                val id = song.id?.takeIf(String::isNotBlank) ?: continue
                val titleKey = recommendationTitleKey(song.title.orEmpty())
                if (id in seenIds || (titleKey.isNotEmpty() && titleKey in seenTitles)) continue
                val artist = extractPrimaryArtist(song.description)
                val artistKey = artist.lowercase()
                if (requireFreshArtist && artistKey.isNotEmpty() && artistKey in usedArtists) continue

                seenIds.add(id)
                if (titleKey.isNotEmpty()) seenTitles.add(titleKey)
                if (artistKey.isNotEmpty()) usedArtists.add(artistKey)
                result.add(TasteSeed(song, source, artist))
                added++
            }
        }

        // Pass 1: quota per source with distinct artists
        for ((pair, quota) in pools) {
            tryAddFromPool(pair.first, pair.second, quota, requireFreshArtist = true)
        }
        // Pass 2: fill quota allowing repeat artists if distinct artists are exhausted
        for ((pair, quota) in pools) {
            val currentSourceCount = result.count { it.source == pair.first }
            val remainingQuota = (quota - currentSourceCount).coerceAtLeast(0)
            if (remainingQuota > 0) {
                tryAddFromPool(pair.first, pair.second, remainingQuota, requireFreshArtist = false)
            }
        }
        // Pass 3: fill up to maxSeeds across all pools preferring fresh artists, then any unique song
        if (result.size < maxSeeds) {
            for ((pair, _) in pools) {
                tryAddFromPool(pair.first, pair.second, maxSeeds - result.size, requireFreshArtist = true)
            }
        }
        if (result.size < maxSeeds) {
            for ((pair, _) in pools) {
                tryAddFromPool(pair.first, pair.second, maxSeeds - result.size, requireFreshArtist = false)
            }
        }

        return result
    }

    fun buildSuperMix(
        familiarCandidates: List<SuperMixTrack>,
        discoveryCandidates: List<SuperMixTrack>,
        dislikedIds: Set<String>,
        allowExplicit: Boolean,
        targetSize: Int = DEFAULT_TARGET_SIZE,
        familiarRatio: Float = 0.4f,
        rotationSeed: Long = 0L
    ): List<SuperMixTrack> {
        if (targetSize <= 0) return emptyList()

        val seenIds = HashSet<String>(dislikedIds)
        val seenTitles = HashSet<String>()

        fun sanitize(input: List<SuperMixTrack>): List<SuperMixTrack> {
            val clean = ArrayList<SuperMixTrack>()
            for (track in input) {
                val id = track.id.trim()
                if (id.isEmpty() || id in seenIds) continue
                if (!allowExplicit && track.explicit) continue
                val titleKey = recommendationTitleKey(track.title)
                if (titleKey.isNotEmpty() && titleKey in seenTitles) continue
                seenIds.add(id)
                if (titleKey.isNotEmpty()) seenTitles.add(titleKey)
                clean.add(track)
            }
            return clean
        }

        val rng = Random(rotationSeed)
        val cleanFamiliar = sanitize(familiarCandidates).shuffled(rng)
        // Softly rotate discovery within small relevance windows so top suggestions stay early
        val cleanDiscovery = sanitize(discoveryCandidates).chunked(5)
            .flatMap { chunk -> chunk.shuffled(rng) }

        val targetFamiliar = (targetSize * familiarRatio).roundToInt()
            .coerceIn(0, cleanFamiliar.size)
        val selectedFamiliar = cleanFamiliar.take(targetFamiliar).toMutableList()
        val remainingNeeded = (targetSize - selectedFamiliar.size).coerceAtLeast(0)
        val selectedDiscovery = cleanDiscovery.take(remainingNeeded).toMutableList()

        val selected = ArrayList<SuperMixTrack>(targetSize)
        selected.addAll(selectedFamiliar)
        selected.addAll(selectedDiscovery)

        // Backfill if one pool was smaller than its target allocation
        if (selected.size < targetSize) {
            val extraFamiliar = cleanFamiliar.drop(selectedFamiliar.size)
            val extraDiscovery = cleanDiscovery.drop(selectedDiscovery.size)
            val extras = extraDiscovery + extraFamiliar
            for (extra in extras) {
                if (selected.size >= targetSize) break
                selected.add(extra)
            }
        }

        return interleaveWithArtistSpacing(selected)
    }

    private fun interleaveWithArtistSpacing(tracks: List<SuperMixTrack>): List<SuperMixTrack> {
        if (tracks.size <= 2) return tracks
        val remaining = tracks.toMutableList()
        val ordered = ArrayList<SuperMixTrack>(tracks.size)
        var lastArtist = ""
        var secondLastArtist = ""
        var expectFamiliarNext = tracks.any { !it.isFamiliar }.not() // start with discovery or familiar smoothly

        while (remaining.isNotEmpty()) {
            val artistCounts = HashMap<String, Int>()
            for (t in remaining) {
                val key = extractPrimaryArtist(t.artist).lowercase()
                if (key.isNotEmpty()) {
                    artistCounts[key] = (artistCounts[key] ?: 0) + 1
                }
            }
            val topArtistCount = artistCounts.values.maxOrNull() ?: 0
            val mustPreventClumping = topArtistCount * 2 >= remaining.size

            val nonRepeating = remaining.filter {
                val a = extractPrimaryArtist(it.artist).lowercase()
                a.isEmpty() || a != lastArtist
            }
            val pool = if (nonRepeating.isNotEmpty()) nonRepeating else remaining

            val chosen = if (mustPreventClumping) {
                pool.maxByOrNull {
                    val a = extractPrimaryArtist(it.artist).lowercase()
                    artistCounts[a] ?: 0
                } ?: pool.first()
            } else {
                val noTwoBack = pool.filter {
                    val a = extractPrimaryArtist(it.artist).lowercase()
                    a.isEmpty() || (a != lastArtist && a != secondLastArtist)
                }
                val diversePool = if (noTwoBack.isNotEmpty()) noTwoBack else pool
                diversePool.firstOrNull { it.isFamiliar == expectFamiliarNext } ?: diversePool.first()
            }

            remaining.remove(chosen)
            ordered.add(chosen)
            secondLastArtist = lastArtist
            lastArtist = extractPrimaryArtist(chosen.artist).lowercase()
            expectFamiliarNext = !chosen.isFamiliar
        }
        return ordered
    }

    fun buildSubtitle(tracks: List<SuperMixTrack>): String {
        val counts = LinkedHashMap<String, Int>()
        for (track in tracks) {
            val artist = extractPrimaryArtist(track.artist)
            if (artist.isNotEmpty()) {
                counts[artist] = (counts[artist] ?: 0) + 1
            }
        }
        val topArtists = counts.entries
            .sortedByDescending { it.value }
            .map { it.key }
            .take(3)
        return when (topArtists.size) {
            0 -> "Personalized mix based on your listening"
            1 -> "Featuring ${topArtists[0]} and more"
            2 -> "${topArtists[0]}, ${topArtists[1]} and more"
            else -> "${topArtists[0]}, ${topArtists[1]}, ${topArtists[2]} and more"
        }
    }

    fun computeTasteFingerprint(
        likedIds: Collection<String>,
        librarySongIds: Collection<String>,
        dislikedIds: Collection<String>,
        languageFilter: String
    ): String {
        val raw = buildString {
            append("lang=").append(languageFilter.lowercase())
            append("|liked=").append(likedIds.distinct().sorted().joinToString(","))
            append("|lib=").append(librarySongIds.distinct().sorted().take(40).joinToString(","))
            append("|dislike=").append(dislikedIds.distinct().sorted().joinToString(","))
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }

    fun isCacheValid(
        cached: SuperMixResult?,
        currentFingerprint: String,
        nowMillis: Long,
        ttlMillis: Long = DEFAULT_TTL_MS
    ): Boolean {
        if (cached == null) return false
        if (cached.tracks.isEmpty()) return false
        if (cached.tasteFingerprint != currentFingerprint) return false
        return (nowMillis - cached.generatedAtMillis) in 0 until ttlMillis
    }
}
