package dev.phoneagent.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** B — the pure core of the local profile memory (no Android, no I/O). */
class ProfileStoreTest {

    @Test
    fun `upsert adds a fact and replaces it on the next run instead of duplicating`() {
        val once = ProfileStore.upsert("", "device", "Google Pixel 7")
        assertEquals("device=Google Pixel 7", once)
        val twice = ProfileStore.upsert(once, "device", "Google Pixel 8")
        assertEquals("device=Google Pixel 8", twice)
        val both = ProfileStore.upsert(twice, "timezone", "Asia/Kolkata")
        assertTrue(both.contains("device=Google Pixel 8"))
        assertTrue(both.contains("timezone=Asia/Kolkata"))
        assertEquals(2, both.lines().size)
    }

    @Test
    fun `upsert matches keys case-insensitively and ignores blank lines`() {
        val existing = "Device=Pixel 7\n\nandroid=14\n"
        val updated = ProfileStore.upsert(existing, "device", "Pixel 9")
        assertEquals(2, updated.lines().size)
        // The new key is written as given; the OLD differently-cased line was replaced.
        assertTrue(updated.startsWith("device=Pixel 9"))
        assertTrue(!updated.contains("Device=Pixel 7"))
    }

    @Test
    fun `summary is a few capped lines not a raw dump`() {
        val raw = (1..20).joinToString("\n") { "fact$it=value$it" }
        val summary = ProfileStore.renderSummary(raw)
        assertTrue(summary.length <= 300, "summary must stay tiny, was ${summary.length}")
        assertTrue(summary.contains("fact1="))
        assertTrue(!summary.contains("fact20="), "only the first lines survive")
        assertTrue(summary.contains("; "), "lines are flattened for the prompt")
    }

    @Test
    fun `empty memory renders an empty summary`() {
        assertEquals("", ProfileStore.renderSummary(""))
        assertEquals("", ProfileStore.renderSummary("\n  \n"))
    }
}
