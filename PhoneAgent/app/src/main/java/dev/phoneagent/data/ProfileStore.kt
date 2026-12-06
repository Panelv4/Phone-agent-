package dev.phoneagent.data

import android.content.Context
import java.io.File

/**
 * B — local-only profile memory: short plain-text facts the user can view and
 * delete in Settings → Profile & memory.
 *
 * Privacy posture:
 *  - One small text file in app-private storage; nothing leaves the device here.
 *  - Facts are `key=value` lines written only by [dev.phoneagent.profile.ProfileSetup]
 *    (device model, Android version, language, time zone, app names, permission
 *    counts/status). No message text, no passwords, no photos — ever.
 *  - Re-running setup refreshes a key instead of duplicating it; delete wipes everything.
 *  - [renderSummary] is the only shape the prompts see: a few capped lines, never a dump.
 */
object ProfileStore {

    private const val FILE_NAME = "profile-facts.txt"
    const val MAX_VALUE_CHARS = 300
    private const val MAX_SUMMARY_LINES = 8
    private const val MAX_SUMMARY_CHARS = 300

    @Volatile
    private var cached: String? = null

    fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    fun load(context: Context): String {
        cached?.let { return it }
        val text = runCatching {
            file(context).takeIf { it.exists() }?.readText().orEmpty()
        }.getOrDefault("")
        cached = text
        return text
    }

    /** Upsert one fact (`key=value`); running setup again refreshes instead of appending. */
    fun put(context: Context, key: String, value: String) {
        val updated = upsert(load(context), key, value.take(MAX_VALUE_CHARS))
        runCatching { file(context).writeText(updated) }
        cached = updated
    }

    /** View-and-delete guarantee: one tap removes everything saved. */
    fun deleteAll(context: Context) {
        runCatching { file(context).delete() }
        cached = ""
    }

    /** Few capped lines for the system prompt — data, not a raw dump. */
    fun summary(context: Context): String = renderSummary(load(context))

    // ------------------------------------------------------------ pure helpers (tested)

    fun upsert(existing: String, key: String, value: String): String {
        val normalizedKey = key.trim()
        val lines = existing.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toMutableList()
        val index = lines.indexOfFirst {
            it.substringBefore('=').trim().equals(normalizedKey, ignoreCase = true)
        }
        val line = "$normalizedKey=$value"
        if (index >= 0) lines[index] = line else lines.add(line)
        return lines.joinToString("\n")
    }

    fun renderSummary(raw: String): String {
        val lines = raw.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .take(MAX_SUMMARY_LINES)
        if (lines.isEmpty()) return ""
        return lines.joinToString("; ").take(MAX_SUMMARY_CHARS)
    }
}
