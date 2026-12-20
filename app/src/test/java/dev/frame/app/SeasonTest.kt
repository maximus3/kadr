package dev.frame.app

import org.junit.Assert.*
import org.junit.Test

class SeasonTest {
    private val voice = Voice("7", "Оригинал")
    private val page = Details("Сериал", null, "", "", "55", "https://example.org/series/55-orbit.html",
        "session-specific", listOf(voice), voice.id, true, emptyList(), null, emptyList())
    private val episodes = listOf(Episode("1","1"), Episode("2","10"), Episode("2","3"), Episode("2","1"), Episode("2","3"))
    private fun plan(vararg selected: String) = seasonPlan(page, voice, "1080p", "2", episodes, selected.toSet())

    @Test fun wholeSeasonInNumericOrder() {
        val all = plan("1", "3", "10")
        assertEquals(listOf("S02E01", "S02E03", "S02E10"), all.map { it.episode.code() })
        assertTrue(all.all { it.quality == "1080p" && it.voiceId == "7" })
        assertEquals("Сериал · S02E03 · 1080p · Оригинал", all[1].name)
    }

    @Test fun subsetAndMissing() {
        assertEquals(listOf("3","10"),plan("3","10","4").map { it.episode.number })
        assertTrue(plan().isEmpty())
    }

    @Test fun skipExistingAndDifferentiateVariants() {
        val list = plan("1","3","10")
        assertEquals(listOf(list[2]), (list+list).excludingKnown(setOf(list[0].descriptor()), setOf(list[1].name)))
        val episode = list.first()
        assertNotEquals(episode.descriptor(), episode.copy(quality="720p").descriptor())
        assertNotEquals(episode.descriptor(), episode.copy(voiceId="8").descriptor())
        assertFalse(episode.descriptor().contains(page.favs))
    }

    @Test fun neverSilentlyDowngrade() {
        val options = listOf(Source("1080p Ultra","ultra"),Source("720P","default"))
        assertNull(options.exactQuality("1080p"))
        assertEquals("default",options.exactQuality("720p")?.url)
    }
}
