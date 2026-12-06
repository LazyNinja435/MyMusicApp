package com.harsh.shah.saavnmp3.utils

import com.harsh.shah.saavnmp3.records.sharedpref.SavedLibraries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SuperMixEngineTest {

    private fun libSong(id: String, title: String, artist: String) =
        SavedLibraries.Library.Songs(id, title, artist, "https://img/$id.jpg")

    private fun mixTrack(
        id: String,
        title: String,
        artist: String,
        familiar: Boolean,
        explicit: Boolean = false
    ) = SuperMixTrack(
        id = id,
        title = title,
        artist = artist,
        artworkUrl = "https://img/$id.jpg",
        isFamiliar = familiar,
        language = "hindi",
        explicit = explicit
    )

    @Test
    fun `selectDiverseSeeds draws from liked, library playlists, and recent history while excluding disliked and duplicates`() {
        val liked = listOf(
            libSong("l1", "Liked 1", "Arijit Singh"),
            libSong("d1", "Disliked In Liked", "Artist Bad"),
            libSong("l2", "Liked 2", "Pritam")
        )
        val library = listOf(
            libSong("l1", "Liked 1", "Arijit Singh"), // duplicate ID of liked
            libSong("p1", "Playlist 1", "A.R. Rahman"),
            libSong("p2", "Playlist 2", "Shreya Ghoshal")
        )
        val recent = listOf(
            libSong("r1", "Recent 1", "Anirudh Ravichander"),
            libSong("r2", "Recent 2", "Devi Sri Prasad")
        )

        val seeds = SuperMixEngine.selectDiverseSeeds(
            liked = liked,
            librarySongs = library,
            recent = recent,
            dislikedIds = setOf("d1"),
            maxSeeds = 5,
            rotationSeed = 1L
        )

        assertEquals(5, seeds.size)
        val seedIds = seeds.map { it.song.id }.toSet()
        assertFalse("d1" in seedIds)
        assertEquals(5, seedIds.size)
        assertTrue(seeds.any { it.source == SeedSource.LIKED })
        assertTrue(seeds.any { it.source == SeedSource.LIBRARY })
        assertTrue(seeds.any { it.source == SeedSource.RECENT })
    }

    @Test
    fun `buildSuperMix blends familiar favorites and discovery tracks around 40-60 split and respects exclusions`() {
        val artists = listOf("Artist A", "Artist B", "Artist C", "Artist D", "Artist E", "Artist F")
        val familiar = (1..15).map { i ->
            mixTrack("f$i", "Familiar Song $i", artists[i % artists.size], familiar = true)
        } + listOf(
            mixTrack("disliked_f", "Bad Familiar", "Artist X", familiar = true),
            mixTrack("explicit_f", "Explicit Familiar", "Artist Y", familiar = true, explicit = true)
        )
        val discovery = (1..25).map { i ->
            mixTrack("d$i", "Discovery Song $i", artists[(i + 2) % artists.size], familiar = false)
        } + listOf(
            mixTrack("f1_dup", "Familiar Song 1 (From Movie)", "Artist B", familiar = false),
            mixTrack("disliked_d", "Bad Discovery", "Artist Z", familiar = false),
            mixTrack("explicit_d", "Explicit Discovery", "Artist W", familiar = false, explicit = true)
        )

        val result = SuperMixEngine.buildSuperMix(
            familiarCandidates = familiar,
            discoveryCandidates = discovery,
            dislikedIds = setOf("disliked_f", "disliked_d"),
            allowExplicit = false,
            targetSize = 25,
            familiarRatio = 0.4f,
            rotationSeed = 42L
        )

        assertEquals(25, result.size)
        val familiarCount = result.count { it.isFamiliar }
        val discoveryCount = result.count { !it.isFamiliar }
        assertEquals(10, familiarCount)
        assertEquals(15, discoveryCount)

        val ids = result.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertFalse("disliked_f" in ids)
        assertFalse("disliked_d" in ids)
        assertFalse("explicit_f" in ids)
        assertFalse("explicit_d" in ids)
        assertFalse("f1_dup" in ids)
    }

    @Test
    fun `buildSuperMix spaces out same-artist tracks so an artist does not appear back-to-back`() {
        val familiar = (1..6).map { i ->
            mixTrack("a_$i", "Same Artist Song $i", "Arijit Singh", familiar = true)
        } + listOf(
            mixTrack("b_1", "Other B1", "Pritam", familiar = true),
            mixTrack("c_1", "Other C1", "Shreya Ghoshal", familiar = true)
        )
        val discovery = listOf(
            mixTrack("d_1", "Disc 1", "A.R. Rahman", familiar = false),
            mixTrack("d_2", "Disc 2", "Anirudh", familiar = false),
            mixTrack("d_3", "Disc 3", "Vishal-Shekhar", familiar = false),
            mixTrack("d_4", "Disc 4", "Amit Trivedi", familiar = false),
            mixTrack("d_5", "Disc 5", "Sunidhi Chauhan", familiar = false),
            mixTrack("d_6", "Disc 6", "Sonu Nigam", familiar = false)
        )

        val mix = SuperMixEngine.buildSuperMix(
            familiarCandidates = familiar,
            discoveryCandidates = discovery,
            dislikedIds = emptySet(),
            allowExplicit = true,
            targetSize = 14,
            familiarRatio = 0.5f,
            rotationSeed = 7L
        )

        for (i in 0 until mix.lastIndex) {
            val a1 = SuperMixEngine.extractPrimaryArtist(mix[i].artist)
            val a2 = SuperMixEngine.extractPrimaryArtist(mix[i + 1].artist)
            assertNotEquals("Adjacent tracks at $i and ${i + 1} repeated artist $a1", a1, a2)
        }
    }

    @Test
    fun `buildSubtitle names up to three distinct featured artists followed by and more`() {
        val tracks = listOf(
            mixTrack("1", "S1", "Arijit Singh, Pritam", true),
            mixTrack("2", "S2", "A.R. Rahman", false),
            mixTrack("3", "S3", "Shreya Ghoshal", false),
            mixTrack("4", "S4", "Anirudh", false),
            mixTrack("5", "S5", "Arijit Singh", true)
        )
        assertEquals("Arijit Singh, A.R. Rahman, Shreya Ghoshal and more", SuperMixEngine.buildSubtitle(tracks))
        assertEquals(
            "Personalized mix based on your listening",
            SuperMixEngine.buildSubtitle(emptyList())
        )
    }

    @Test
    fun `isCacheValid checks TTL expiration and taste fingerprint match`() {
        val now = 1_000_000_000L
        val fp1 = SuperMixEngine.computeTasteFingerprint(listOf("l1"), listOf("p1"), emptyList(), "All")
        val fp2 = SuperMixEngine.computeTasteFingerprint(listOf("l1", "l2"), listOf("p1"), emptyList(), "All")
        val cached = SuperMixResult(
            subtitle = "Artist and more",
            coverUrls = listOf("https://img/1.jpg"),
            tracks = listOf(mixTrack("t1", "T1", "Artist", true)),
            generatedAtMillis = now - 60_000L,
            tasteFingerprint = fp1
        )

        assertTrue(SuperMixEngine.isCacheValid(cached, fp1, now))
        assertFalse(SuperMixEngine.isCacheValid(cached, fp2, now))
        assertFalse(SuperMixEngine.isCacheValid(cached, fp1, now + SuperMixEngine.DEFAULT_TTL_MS))
        assertFalse(
            SuperMixEngine.isCacheValid(
                cached.copy(tracks = emptyList()),
                fp1,
                now
            )
        )
    }

    @Test
    fun `buildSuperMix handles cold start with only discovery tracks cleanly`() {
        val discovery = (1..12).map { i ->
            mixTrack("t$i", "Trending $i", "Artist $i", familiar = false)
        }
        val mix = SuperMixEngine.buildSuperMix(
            familiarCandidates = emptyList(),
            discoveryCandidates = discovery,
            dislikedIds = setOf("t3"),
            allowExplicit = true,
            targetSize = 15,
            rotationSeed = 3L
        )
        assertEquals(11, mix.size)
        assertTrue(mix.none { it.id == "t3" })
    }
}
