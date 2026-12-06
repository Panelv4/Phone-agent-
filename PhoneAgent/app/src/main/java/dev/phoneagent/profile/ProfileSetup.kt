package dev.phoneagent.profile

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.CalendarContract
import android.provider.ContactsContract
import java.util.Locale
import java.util.TimeZone

/**
 * B — the built-in profile setup collector. Runs entirely in app code: no model call,
 * no accessibility, no scraping.
 *
 * Collects ONLY non-sensitive facts:
 *  - no-permission basics: device model, Android version, language, time zone,
 *    launchable app NAMES (labels only — never usage, never data inside apps);
 *  - after the user grants each optional permission through the normal Android
 *    dialog: a COUNT/status line for contacts or calendar, or a plain "granted"
 *    for notifications. Never contact names, never event titles, never
 *    notification text, never messages, passwords or photos.
 *
 * This object never requests a permission itself — the UI does that, one at a
 * time, with a reason (the app can only prompt; it can never grant itself).
 */
object ProfileSetup {

    /** Facts readable with zero permissions. */
    fun basicFacts(context: Context): List<Pair<String, String>> = listOf(
        "device" to "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
        "android" to (Build.VERSION.RELEASE ?: "?"),
        "language" to Locale.getDefault().toLanguageTag(),
        "timezone" to TimeZone.getDefault().id,
        "apps" to launchableAppLabels(context),
    )

    private fun launchableAppLabels(context: Context): String {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val labels = runCatching {
            pm.queryIntentActivities(intent, 0).map { it.loadLabel(pm).toString() }
        }.getOrDefault(emptyList())
            .distinct()
            .sorted()
        val shown = labels.take(60)
        val suffix = if (labels.size > shown.size) " (+${labels.size - shown.size} more)" else ""
        return shown.joinToString(", ") + suffix
    }

    fun isGranted(context: Context, permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** COUNT only — the query reads no columns beyond an id, and we store just `.count`. */
    fun contactCount(context: Context): Int = runCatching {
        context.contentResolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts._ID),
            null, null, null,
        )?.use { cursor -> cursor.count } ?: 0
    }.getOrDefault(0)

    fun calendarEventCount(context: Context): Int = runCatching {
        context.contentResolver.query(
            CalendarContract.Events.CONTENT_URI,
            arrayOf(CalendarContract.Events._ID),
            null, null, null,
        )?.use { cursor -> cursor.count } ?: 0
    }.getOrDefault(0)

    /** The three optional permissions, asked one at a time by the Settings UI. */
    const val PERMISSION_CONTACTS = Manifest.permission.READ_CONTACTS
    const val PERMISSION_CALENDAR = Manifest.permission.READ_CALENDAR
    const val PERMISSION_NOTIFICATIONS = Manifest.permission.POST_NOTIFICATIONS
}
