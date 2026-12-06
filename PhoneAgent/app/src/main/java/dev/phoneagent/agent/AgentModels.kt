package dev.phoneagent.agent

import dev.phoneagent.actions.Action

/**
 * One observation of the screen, reduced to what the loop and the prompt need.
 * Android-free on purpose: the loop is unit tested with fakes, no emulator required.
 */
data class Observation(
    val packageName: String?,
    val activityName: String?,
    val treeText: String,
    val hash: String,
    val nodeCount: Int,
    val truncated: Boolean,
    val passwordFieldPresent: Boolean = false,
    /** JPEG of the downscaled screenshot, base64, vision mode only. */
    val screenshotBase64: String? = null,
    val imageWidth: Int = 0,
    val imageHeight: Int = 0,
    val marksText: String? = null,
    /** Why a screenshot could not be taken (secure window etc.), shown to the user. */
    val screenshotError: String? = null,
    /** True only when the platform reports a protected/secure-window capture refusal. */
    val secureCaptureFailed: Boolean = false,
    /** Wall time of the system screenshot grab for this observation (ms, 0 = none). */
    val captureGrabMs: Long = 0,
    /** Wall time of resize + marks + JPEG + base64 for this observation (ms). */
    val captureEncodeMs: Long = 0,
    /** Visible UI labels keyed by snapshot node id; used for target-grounded safety checks. */
    val nodeLabels: Map<String, String> = emptyMap(),
    /** P-audit: resource ids by node id — target identity when a node has no label. */
    val nodeResources: Map<String, String> = emptyMap(),
    /** P-audit: editable node ids — their text is content, never a control label. */
    val editableNodes: Set<String> = emptySet()
) {
    val isEmpty: Boolean get() = nodeCount == 0
    val hasImage: Boolean get() = !screenshotBase64.isNullOrBlank()
}

/** Supplies the current screen. Implemented by the accessibility service in the app. */
fun interface ScreenObserver {
    suspend fun observe(): Observation?
}

/** Performs an action and returns a human-readable result line. */
fun interface ActionRunner {
    suspend fun run(action: Action): String

    /**
     * Audit label of the most recent policy decision this runner made
     * ("allow" / "deny" / "approval:granted" / "approval:denied" / "dry-run" / …).
     * Default null so plain test doubles stay one-method fakes.
     */
    fun lastPolicyDecision(): String? = null

    /**
     * P1 (PART 4): audit evidence for Entry.approval — "granted:id=…,fp=…",
     * "denied:id=…", or null when no approval step occurred. Default null so
     * plain test doubles stay one-method fakes.
     */
    fun lastApproval(): String? = null
}

/** Everything the loop needs from settings, snapshotted at run start. */
data class LoopConfig(
    val task: String,
    val maxSteps: Int = 30,
    val maxRuntimeMs: Long = 10 * 60 * 1000,
    val maxRetriesPerStep: Int = 2,
    val dryRun: Boolean = false,
    val historyKeepVerbatim: Int = 3,
    val maxPromptChars: Int = 7000,
    val loopAbortThreshold: Int = 3,
    /**
     * P3: consecutive post-verify steps with no screen change (different actions
     * allowed) before the run ends and asks the human. Skipped in dry-run, where
     * nothing is executed so "unchanged" carries no signal.
     */
    val unchangedAbortStreak: Int = 8,
    /** Sampling temperature; profiles lower it for small models. */
    val temperature: Double = 0.2,
    /** Output token budget for one JSON action (thought + action + params). */
    val maxOutputTokens: Int = 400,
    /**
     * Server context window the requests must fit into (llama.cpp `-c`, kept in sync by
     * [dev.phoneagent.data.AppSettings.contextWindow]). Requests that would overflow it are
     * refused with INSUFFICIENT_CONTEXT before they are sent.
     */
    val contextWindow: Int = 8192
)

/**
 * Run state machine (master prompt §6, mapped onto the states this app can actually enter):
 * IDLE = NOT_STARTED, RUNNING/AWAITING_MODEL/ACTING/PAUSED = running phases,
 * DONE = SUCCEEDED, FAILED, STOPPED = user cancel, plus the P1-6 taxonomy additions:
 * RECOVERING (an active recovery-ladder remedy), TIMED_OUT (model or run budget),
 * UNVERIFIED (success claimed without a confirmed final screen change),
 * INTERRUPTED (cancelled without a user STOP, e.g. service teardown).
 */
enum class RunStatus {
    IDLE, RUNNING, AWAITING_MODEL, ACTING, PAUSED,
    DONE, FAILED, STOPPED, RECOVERING, TIMED_OUT, UNVERIFIED, INTERRUPTED,
    /** D: the agent asked a question — the run waits for the human, it did not fail. */
    AWAITING_INPUT
}

/** Why a run ended, in terms a user can act on. */
sealed interface RunOutcome {
    data class Success(val summary: String) : RunOutcome
    data class Failed(val reason: String) : RunOutcome
    /** D: the agent used ask_user — display as "Waiting for you", never as a failure. */
    data class NeedsInput(val question: String) : RunOutcome
    data object StoppedByUser : RunOutcome
    data class Aborted(val reason: String) : RunOutcome
    /** The model request or the run budget ran out of time. */
    data class TimedOut(val reason: String) : RunOutcome
}

/**
 * Terminal status for an outcome — pure so the taxonomy is exhaustively unit-tested
 * (no error path may return an unmapped status). [lastStepVerified] is the `verified`
 * flag of the last executed step; null means nothing was ever executed.
 */
fun statusForOutcome(outcome: RunOutcome, lastStepVerified: Boolean?): RunStatus =
    when (outcome) {
        is RunOutcome.Success ->
            if (lastStepVerified == false) RunStatus.UNVERIFIED else RunStatus.DONE
        is RunOutcome.Failed -> RunStatus.FAILED
        is RunOutcome.NeedsInput -> RunStatus.AWAITING_INPUT
        is RunOutcome.TimedOut -> RunStatus.TIMED_OUT
        is RunOutcome.Aborted -> RunStatus.FAILED
        RunOutcome.StoppedByUser -> RunStatus.STOPPED
    }

/** Mid-run status: RECOVERING while a recovery-ladder remedy is in effect. */
fun stepStatus(recoveryActive: Boolean): RunStatus =
    if (recoveryActive) RunStatus.RECOVERING else RunStatus.RUNNING

/**
 * P6 — the execution-verification stage contract, enforced on every recorded step:
 *  executed ⊇ settled ⊇ verified (a step can only have proven an effect if the
 *  screen was observed after execution, and only if execution happened at all).
 * [stageViolation] names the breach; [enforceStages] deterministically pulls the
 * flags back to the truthful lesser stage — the audit may never claim more than
 * was proven. Dry-run steps are (false, false, false) by construction.
 */
fun StepRecord.stageViolation(): String? = when {
    verified && !settled -> "verified without settled observation"
    settled && !executionStarted -> "settled without execution"
    else -> null
}

fun StepRecord.enforceStages(): StepRecord {
    val settledOk = settled && executionStarted
    val verifiedOk = verified && settledOk
    return if (settled == settledOk && verified == verifiedOk) {
        this
    } else {
        copy(settled = settledOk, verified = verifiedOk)
    }
}

/** One completed step, kept for the live view, the audit log and history compaction. */
data class StepRecord(
    val index: Int,
    val atMillis: Long,
    val screenHash: String,
    val packageName: String?,
    val thought: String?,
    val actionName: String,
    val actionDetail: String,
    val result: String,
    val screenChanged: Boolean,
    val modelError: String? = null,
    /** Exact model reply for this step, before any parsing (capped at 4000 chars). */
    val rawModelOutput: String? = null,
    /** The JSON object the parser extracted from [rawModelOutput], when one existed. */
    val parsedJson: String? = null,
    /** finish_reason reported by the server for this step's reply (stop/length/…). */
    val finishReason: String? = null,
    /** Which constraint rung actually went on the wire for this step (§19.1). */
    val rung: String? = null,
    /** Policy decision label for the executed action (allow/deny/approval:granted/…). */
    val policyDecision: String? = null,
    /** Action-relevance label vs task anchors (on_task/off_task/neutral; null = no signal). */
    val relevance: String? = null,
    /** Estimated total request tokens from the context pre-flight (text+image+reply). */
    val contextContractTokens: Int? = null,
    /** True when this step reached execution (false = dry-run). */
    val executionStarted: Boolean = false,
    /** True when a post-action observation was obtained (the screen settled enough to read). */
    val settled: Boolean = false,
    /** True when the post-action observation proved an effect (screen/package changed). */
    val verified: Boolean = false,
    /** Index of an earlier step that did the same action on the same screen, if any. */
    val retryOf: Int? = null,
    /** Malformed-reply retries this step consumed before a valid action appeared. */
    val attemptRetries: Int = 0,
    /** Model-request wall-clock budget for this step (ms). */
    val budgetMs: Long? = null,
    /** Per-stage latencies for this step's request (ms): capture/encode/serialize/model/…. */
    val latenciesMs: Map<String, Long>? = null,
    /** sha-256 prefix of the exact request body sent for this step (never the body itself). */
    val requestHash: String? = null,
    /** Size in characters of the exact request body sent for this step. */
    val requestChars: Int? = null,
    /**
     * Exact request body with image data-URLs redacted and a size cap — messages, params
     * and constraints verbatim; no credentials (they travel in the Authorization header).
     */
    val requestBodyRedacted: String? = null,
    /** Whether grammar/response_format constraints were actually attached to this request. */
    val constraintsSent: Boolean? = null
)

/**
 * Measured request metrics for one run (spec: inference performance).
 *
 * Everything here is measured, never estimated from thin air: prompt sizes come from the
 * built prompt, durations from the transport, tokens from the API `usage` block when the
 * server provides it. Fields the server does not report stay 0 and are omitted from
 * [summary] rather than being invented.
 */
data class RunMetrics(
    val requests: Int = 0,
    val promptCharsTotal: Long = 0,
    val modelMsTotal: Long = 0,
    /** Time-to-first-byte of the response (≈ prompt processing + generation for non-streaming). */
    val ttfbMsTotal: Long = 0,
    val completionTokens: Int = 0,
    /** Prompt tokens as reported by the server's usage block (0 when not reported). */
    val promptTokens: Int = 0,
    /** Requests that carried an image, and the approximate base64-decoded payload bytes. */
    val imageRequests: Int = 0,
    val imageBytesTotal: Long = 0,
    /** Screenshot grab time across requests' observations (ms). */
    val captureMsTotal: Long = 0,
    /** Resize + JPEG + base64 time (ms). */
    val encodeMsTotal: Long = 0,
    /** Request JSON serialization time in the client (ms). */
    val serializeMsTotal: Long = 0,
    /** Server-reported prompt prefill time (ms, llama.cpp `timings.prompt_ms`). */
    val prefillMsTotal: Long = 0,
    /** Server-reported token generation time (ms, llama.cpp `timings.predicted_ms`). */
    val generationMsTotal: Long = 0,
    /** P4: server-reported KV-cache reuse time (llama.cpp `timings.cached_ms`). */
    val kvCacheMsTotal: Long = 0,
    /** P4: tokens served from the KV cache (llama.cpp `timings.cached_n`). */
    val kvCacheTokens: Long = 0,
    val invalidResponses: Int = 0,
    val timeouts: Int = 0
) {
    val avgPromptChars: Int
        get() = if (requests == 0) 0 else (promptCharsTotal / requests).toInt()
    val avgModelMs: Long
        get() = if (requests == 0) 0 else modelMsTotal / requests

    fun plus(
        promptChars: Int,
        modelMs: Long,
        ttfbMs: Long?,
        completionTokens: Int,
        invalid: Boolean = false,
        timeout: Boolean = false,
        promptTokens: Int = 0,
        imageBytes: Long = 0,
        captureMs: Long = 0,
        encodeMs: Long = 0,
        serializeMs: Long = 0,
        prefillMs: Long = 0,
        generationMs: Long = 0,
        kvCacheMs: Long = 0,
        kvCacheTokens: Long = 0
    ): RunMetrics = RunMetrics(
        requests = requests + 1,
        promptCharsTotal = promptCharsTotal + promptChars,
        modelMsTotal = modelMsTotal + modelMs,
        ttfbMsTotal = ttfbMsTotal + (ttfbMs ?: 0).coerceAtLeast(0),
        completionTokens = this.completionTokens + completionTokens,
        promptTokens = this.promptTokens + promptTokens,
        imageRequests = imageRequests + if (imageBytes > 0) 1 else 0,
        imageBytesTotal = imageBytesTotal + imageBytes,
        captureMsTotal = captureMsTotal + captureMs,
        encodeMsTotal = encodeMsTotal + encodeMs,
        serializeMsTotal = serializeMsTotal + serializeMs,
        prefillMsTotal = prefillMsTotal + prefillMs,
        generationMsTotal = generationMsTotal + generationMs,
        kvCacheMsTotal = kvCacheMsTotal + kvCacheMs,
        kvCacheTokens = this.kvCacheTokens + kvCacheTokens,
        invalidResponses = invalidResponses + if (invalid) 1 else 0,
        timeouts = timeouts + if (timeout) 1 else 0
    )

    fun summary(): String = buildString {
        append("requests=").append(requests)
        append(", avg prompt ").append(avgPromptChars).append(" chars")
        append(", avg model ").append(avgModelMs).append(" ms")
        if (requests > 0 && ttfbMsTotal > 0) {
            append(", avg ttfb ").append(ttfbMsTotal / requests).append(" ms")
        }
        if (promptTokens > 0) append(", prompt tokens=").append(promptTokens)
        if (completionTokens > 0) append(", completion tokens=").append(completionTokens)
        if (imageRequests > 0) {
            append(", images=").append(imageRequests)
                .append(" (").append(imageBytesTotal / 1024).append(" KB)")
        }
        if (captureMsTotal > 0 || encodeMsTotal > 0 || serializeMsTotal > 0) {
            append(", capture=").append(captureMsTotal).append("ms")
            append(" encode=").append(encodeMsTotal).append("ms")
            append(" serialize=").append(serializeMsTotal).append("ms")
        }
        if (prefillMsTotal > 0 || generationMsTotal > 0) {
            append(", server prefill=").append(prefillMsTotal).append("ms")
            append(" gen=").append(generationMsTotal).append("ms")
        }
        if (kvCacheTokens > 0) {
            append(", kv cache=").append(kvCacheTokens)
                .append(" tokens in ").append(kvCacheMsTotal).append("ms")
        }
        append(", invalid=").append(invalidResponses)
        if (timeouts > 0) append(", timeouts=").append(timeouts)
    }
}

/** Live state the UI renders. One immutable snapshot, replaced on every change. */
data class RunSnapshot(
    val status: RunStatus = RunStatus.IDLE,
    val task: String = "",
    val steps: List<StepRecord> = emptyList(),
    val lastThought: String? = null,
    val lastError: String? = null,
    val currentPackage: String? = null,
    val outcome: RunOutcome? = null,
    val dryRun: Boolean = false,
    val startedAtMillis: Long = 0,
    val metrics: RunMetrics = RunMetrics(),
    /** Most recent raw model reply (pre-parse), exposed for diagnosis in the run view. */
    val lastRawModelOutput: String? = null,
    /** P5-1 (G8): step budget for this run, filled from LoopConfig — drives the ETA projection. */
    val maxSteps: Int = 0,
    /** Most recent JSON object extracted from the reply, when one existed. */
    val lastParsedJson: String? = null,
    /** finish_reason of the most recent reply — "stop" proves the model ended on its own. */
    val lastFinishReason: String? = null,
    /** Whether the most recent request actually carried schema/grammar constraints. */
    val lastConstraintsSent: Boolean? = null
) {
    val stepCount: Int get() = steps.size
    /** Set when the loop has run long enough to shorten its retained history. */
    val summarizedSteps: Int = 0

    val isActive: Boolean
        get() = status == RunStatus.RUNNING || status == RunStatus.AWAITING_MODEL ||
            status == RunStatus.ACTING || status == RunStatus.PAUSED ||
            status == RunStatus.RECOVERING
}

/** A stable signature of an action, used for loop detection. */
fun Action.signature(): String = when (this) {
    is Action.Tap -> "tap:$x,$y"
    is Action.TapNode -> "tap_node:$nodeId"
    is Action.Swipe -> "swipe:$x1,$y1,$x2,$y2"
    is Action.Scroll -> "scroll:${nodeId ?: "screen"}:$direction:$amount"
    is Action.TypeText -> "type_text:${nodeId ?: "focused"}:${text.take(40)}"
    is Action.Press -> "press:$button"
    is Action.OpenApp -> "open_app:$packageOrName"
    is Action.OpenUrl -> "open_url:$url"
    is Action.Wait -> "wait:$ms"
    is Action.AskUser -> "ask_user"
    is Action.Done -> "done"
    is Action.Fail -> "fail"
    is Action.RequestScreenshot -> "request_screenshot"
    is Action.ReadFile -> "read_file:$path${query?.let { ":$it" } ?: ""}"
}

/** Short human description of an action, for logs and the run view. */
fun Action.describe(): String = when (this) {
    is Action.Tap -> "tap ($x,$y)"
    is Action.TapNode -> "tap_node $nodeId"
    is Action.Swipe -> "swipe ($x1,$y1)->($x2,$y2)"
    is Action.Scroll -> "scroll $direction ${nodeId ?: "screen"}"
    is Action.TypeText -> "type_text \"${text.take(40)}\""
    is Action.Press -> "press $button"
    is Action.OpenApp -> "open_app $packageOrName"
    is Action.OpenUrl -> "open_url $url"
    is Action.Wait -> "wait ${ms}ms"
    is Action.AskUser -> "ask_user"
    is Action.Done -> "done"
    is Action.Fail -> "fail"
    is Action.RequestScreenshot -> "request screenshot"
    is Action.ReadFile -> "read_file $path" + (query?.let { " ?$it" } ?: "")
}
