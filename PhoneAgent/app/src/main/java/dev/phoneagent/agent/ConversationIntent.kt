package dev.phoneagent.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Parsed response from the assistant's chat-or-device-task intent turn. */
data class ConversationIntent(
    val kind: Kind,
    val reply: String,
    val task: String? = null
) {
    /**
     * P1: the explicit interaction modes.
     *  - [CONVERSATION] — ordinary chat; never starts device execution.
     *  - [DEVICE_TASK] — an explicit instruction for the PhoneAgent task pipeline.
     *  - [CLARIFICATION_REQUIRED] — ambiguous or open-ended personal-info requests;
     *    nothing runs and nothing is silently interpreted as authorization.
     */
    enum class Kind { CONVERSATION, DEVICE_TASK, CLARIFICATION_REQUIRED, PROFILE_SETUP }
}

/**
 * The pure routing decision for one classified message (P1). The UI executes
 * [ChatRoute.StartTask] only after its own permission gates; a CONVERSATION route
 * can never reach the task pipeline, and a task never falls back to a chat reply.
 */
sealed interface ChatRoute {
    data class Reply(val text: String) : ChatRoute
    data class StartTask(val task: String, val ack: String) : ChatRoute
    data class AskClarification(val question: String) : ChatRoute
    /** B: point at the built-in profile flow — no model call, no device scraping. */
    data class ProfileSetup(val message: String) : ChatRoute
}

object ChatRouter {
    fun route(intent: ConversationIntent): ChatRoute = when (intent.kind) {
        ConversationIntent.Kind.DEVICE_TASK ->
            ChatRoute.StartTask(intent.task.orEmpty().ifBlank { intent.reply }, intent.reply)
        ConversationIntent.Kind.CLARIFICATION_REQUIRED ->
            ChatRoute.AskClarification(intent.reply)
        ConversationIntent.Kind.PROFILE_SETUP ->
            ChatRoute.ProfileSetup(intent.reply)
        ConversationIntent.Kind.CONVERSATION ->
            ChatRoute.Reply(intent.reply)
    }
}

/**
 * Models are not always strict JSON emitters. Parse the intended envelope when present,
 * and use conservative action-verb detection only as a fallback for obvious commands.
 *
 * P1: a deterministic ambiguity guard runs before the model envelope — requests that
 * would explore personal information without a specific goal ("explore my phone",
 * "learn about me", "do whatever you want") ALWAYS become [Kind.CLARIFICATION_REQUIRED],
 * never a task (silent authorization) and never a plain conversational answer.
 */
object ConversationIntentParser {
    private val json = Json { isLenient = true; ignoreUnknownKeys = true }
    private val actionStart = Regex(
        "(?i)^\\s*(?:(?:please|can you|could you|would you|will you|help me|I want you to)\\s+)*" +
            "(?:open|launch|start|tap|click|press|swipe|scroll|type|enter|search|find|look up|" +
            "set|turn|switch|enable|disable|connect|disconnect|create|delete|remove|install|" +
            "uninstall|send|call|message|go to|navigate to)\\b"
    )

    /**
     * Narrow on purpose: general questions about personal topics ("what do you think
     * about my productivity?") must stay conversation. These patterns only catch
     * requests whose SCOPE is the whole device or the person, which no task text may
     * ever authorize implicitly.
     */
    /**
     * A: an explicit "task:" prefix is the USER's own marker — deterministic, local,
     * and independent of what the model classified. The remainder of the message is
     * the task verbatim. (Profile/memory goals are claimed even earlier, by
     * [profileGoal] — they never reach the device loop.)
     */
    private val TASK_PREFIX = Regex(
        """(?i)^\s*task\s*:\s*(.+)""",
        setOf(RegexOption.DOT_MATCHES_ALL),
    )

    /** B: profile/memory goals are answered by the built-in in-app flow, never scraped. */
    private val profileGoal = Regex(
        "(?i)\\b(?:" +
            "learn\\s+(?:stuff\\s+|things\\s+)?about\\s+me\\b" +
            "|what\\s+do\\s+you\\s+know\\s+about\\s+me\\b" +
            "|know\\s+(?:more\\s+)?about\\s+me\\b" +
            "|(?:set\\s*up|setup|create|build)\\s+(?:my\\s+)?profile\\b" +
            "|profile\\s+(?:setup|wizard)\\b" +
            "|remember\\s+(?:things\\s+|stuff\\s+)?about\\s+me\\b" +
            "|tell\\s+me\\s+about\\s+myself\\b" +
            ")"
    )

    private val ambiguousExploration = Regex(
        "(?i)\\b(?:" +
            "(?:explore|look through|go through|browse|search through|snoop through|dig through|check out)\\s+" +
            "(?:my|the|all)\\s+(?:phone|device|devices|apps|applications|files|photos|pictures|messages|data|stuff|everything)" +
            "|learn\\s+(?:about\\s+)?me\\b" +
            "|do\\s+whatever\\s+you\\s+want\\b" +
            "|do\\s+anything\\s+(?:you\\s+)?want\\b" +
            "|know\\s+everything\\s+about\\s+me\\b" +
            "|see\\s+what(?:'s|\\s+is)\\s+on\\s+my\\s+phone\\b" +
            "|tell\\s+me\\s+everything\\s+about\\s+me\\b" +
            ")"
    )

    private const val PROFILE_SETUP_REPLY =
        "Profile setup lives in Settings → Profile & memory. I collect only basic facts " +
            "(device model, Android version, language, time zone, installed app names) " +
            "and ask before every permission — contacts, calendar, notifications — one at a " +
            "time. I never read messages, passwords or photos, and you can view or delete " +
            "everything that is saved."

    private const val DEFAULT_CLARIFICATION =
        "I need a bit more detail before I touch anything: what exactly should I look at or " +
            "change? I won't explore your phone or personal information without a specific, " +
            "scoped request."

    fun parse(modelText: String, userText: String): ConversationIntent {
        val candidate = modelText.trim()
            .removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val objectText = candidate.substringAfter('{', "").let { body ->
            if (body.isEmpty()) "" else "{$body".substringBeforeLast('}') + "}"
        }
        val envelope = runCatching { json.parseToJsonElement(objectText).jsonObject }.getOrNull()
        fun stringField(name: String): String? = runCatching {
            envelope?.get(name)?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        val mode = stringField("intent") ?: stringField("mode")
        val reply = stringField("reply") ?: stringField("response")
        val task = stringField("task")
        val ambiguous = ambiguousExploration.containsMatchIn(userText)

        // B first: profile/memory goals go to the built-in flow, whatever the model said
        // and even behind a "task:" prefix — they are never scraped by the agent loop.
        if (profileGoal.containsMatchIn(userText)) {
            return ConversationIntent(
                ConversationIntent.Kind.PROFILE_SETUP,
                PROFILE_SETUP_REPLY,
            )
        }

        // A: "task:" is the user's explicit marker — route deterministically to the
        // agent loop even when the model classified the message as ordinary chat.
        val prefixed = TASK_PREFIX.find(userText)?.groupValues?.getOrNull(1)?.trim()
        if (!prefixed.isNullOrEmpty()) {
            val taskLike = mode.equals("task", ignoreCase = true) ||
                mode.equals("device_task", ignoreCase = true)
            val ack = (if (taskLike) reply?.takeIf { it.isNotBlank() && !it.startsWith("{") } else null)
                ?: "I understand. I'll start that as a device task."
            return ConversationIntent(ConversationIntent.Kind.DEVICE_TASK, ack, prefixed)
        }

        if (mode.equals("clarification", ignoreCase = true) ||
            mode.equals("clarify", ignoreCase = true) ||
            mode.equals("ambiguous", ignoreCase = true) ||
            mode.equals("needs_clarification", ignoreCase = true)
        ) {
            return ConversationIntent(
                ConversationIntent.Kind.CLARIFICATION_REQUIRED,
                reply?.takeIf(String::isNotBlank) ?: DEFAULT_CLARIFICATION,
            )
        }

        // Fail-safe downgrade: even if the model called it a task or a chat, an
        // ambiguous exploration request must ask for an explicit scope first.
        if (ambiguous) {
            return ConversationIntent(
                ConversationIntent.Kind.CLARIFICATION_REQUIRED,
                DEFAULT_CLARIFICATION,
            )
        }

        if (mode.equals("task", ignoreCase = true) || mode.equals("device_task", ignoreCase = true)) {
            return ConversationIntent(
                ConversationIntent.Kind.DEVICE_TASK,
                reply?.takeIf(String::isNotBlank) ?: "On it. I'll work through that now.",
                task?.takeIf(String::isNotBlank) ?: userText.trim()
            )
        }
        if (mode.equals("conversation", ignoreCase = true) || mode.equals("chat", ignoreCase = true)) {
            return ConversationIntent(
                ConversationIntent.Kind.CONVERSATION,
                reply?.takeIf(String::isNotBlank) ?: "I'm here. What would you like to talk about?"
            )
        }

        // If a model ignored the response envelope, do not turn ordinary chat into a device
        // action. Only clear, imperative device-control requests use the safe fallback.
        return if (actionStart.containsMatchIn(userText)) {
            ConversationIntent(
                ConversationIntent.Kind.DEVICE_TASK,
                "I understand. I'll start that as a device task.",
                userText.trim()
            )
        } else {
            ConversationIntent(
                ConversationIntent.Kind.CONVERSATION,
                candidate.takeIf { it.isNotBlank() && !it.startsWith("{") }
                    // C: say WHY there is no normal reply instead of a generic filler —
                    // the model's answer had no usable intent and no action matched.
                    ?: "I couldn't read the assistant's reply as a chat or a task, so I'm " +
                        "not guessing. If you meant a phone task, start your message with " +
                        "\"task:\" — for example \"task: open Clock\"."
            )
        }
    }
}
