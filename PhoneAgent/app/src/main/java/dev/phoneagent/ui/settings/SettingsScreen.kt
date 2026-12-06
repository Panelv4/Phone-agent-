package dev.phoneagent.ui.settings

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.phoneagent.PhoneAgentApp
import dev.phoneagent.data.AppSettings
import dev.phoneagent.data.ObservationMode
import dev.phoneagent.data.ProviderForm
import dev.phoneagent.data.ProviderMigration
import dev.phoneagent.data.ProviderProfile
import dev.phoneagent.data.ProfileStore
import dev.phoneagent.data.ProviderTemplates
import dev.phoneagent.llm.EndpointVerdict
import dev.phoneagent.llm.LocalOnlyPolicy
import dev.phoneagent.llm.ProviderProtocol
import dev.phoneagent.profile.ProfileSetup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen() {
    val app = PhoneAgentApp.instance
    val settings by app.settings.settings.collectAsState(initial = AppSettings())
    val activeProfile by app.settings.activeProvider.collectAsState(
        initial = ProviderMigration.initialProfile(AppSettings.DEFAULT_BASE_URL, AppSettings.DEFAULT_MODEL)
    )
    val scope = rememberCoroutineScope()

    // Local edit buffers so typing doesn't fight the DataStore flow.
    var baseUrl by remember(settings.baseUrl) { mutableStateOf(settings.baseUrl) }
    var modelName by remember(settings.modelName) { mutableStateOf(settings.modelName) }
    var apiKey by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var hasKey by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var loadedKeyMask by remember { mutableStateOf<String?>(null) }

    // Phase 2 (P2-3): provider registry UI state.
    val profiles by app.settings.providers.collectAsState(initial = emptyList())
    val activeId by app.settings.activeProviderId.collectAsState(initial = ProviderProfile.DEFAULT_ID)
    var formOpen by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var formLabel by remember { mutableStateOf("") }
    var formUrl by remember { mutableStateOf("") }
    var formModel by remember { mutableStateOf("") }
    var formKind by remember { mutableStateOf(ProviderProfile.Kind.LOCAL) }
    var formError by remember { mutableStateOf<String?>(null) }
    var providerStatus by remember { mutableStateOf<String?>(null) }

    fun openForm(profile: ProviderProfile?) {
        editingId = profile?.id
        formLabel = profile?.label ?: ""
        formUrl = profile?.baseUrl ?: ""
        formModel = profile?.modelName ?: ""
        formKind = profile?.kind ?: ProviderProfile.Kind.LOCAL
        formError = null
        formOpen = true
    }

    androidx.compose.runtime.LaunchedEffect(activeProfile.id) {
        hasKey = app.keys.hasApiKey(activeProfile.id)
        loadedKeyMask = app.keys.maskedApiKey(activeProfile.id)
    }

    val verdict = LocalOnlyPolicy.check(baseUrl, settings.localOnly)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)

        // ---------------------------------------------------------------- providers (P2-3)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Providers", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Shortlist templates (D3) — kind is preselected, you confirm it (D17a):",
                    style = MaterialTheme.typography.labelLarge,
                )
                // Horizontally scrollable: the shortlist grows with new providers
                // (Google Gemini added) and must not overflow narrow phones.
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ProviderTemplates.ALL.forEach { template ->
                        FilterChip(
                            selected = false,
                            onClick = {
                                openForm(null)
                                formLabel = template.label
                                formUrl = template.baseUrl
                                formModel = template.modelName
                                formKind = template.kind
                            },
                            label = { Text(template.label) },
                        )
                    }
                }

                if (profiles.isEmpty()) {
                    Text("Loading…", style = MaterialTheme.typography.bodySmall)
                }
                profiles.forEach { profile ->
                    val isActive = profile.id == activeId
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            (if (isActive) "● " else "") + profile.label +
                                if (isActive) " (active)" else "",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            "${profile.baseUrl} · ${profile.modelName} · ${profile.kind} · " +
                                ProviderProtocol.fromBaseUrl(profile.baseUrl).display,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                enabled = !isActive,
                                onClick = {
                                    scope.launch {
                                        val blocked = ProviderForm.canActivate(profile, settings.localOnly)
                                        if (blocked != null) {
                                            providerStatus = blocked
                                        } else {
                                            app.settings.setActiveProvider(profile.id)
                                            providerStatus = null
                                        }
                                    }
                                },
                            ) { Text(if (isActive) "Active" else "Activate") }
                            TextButton(onClick = { openForm(profile) }) { Text("Edit") }
                            TextButton(
                                enabled = profiles.size > 1,
                                onClick = {
                                    scope.launch { app.settings.removeProvider(profile.id) }
                                },
                            ) { Text("Delete") }
                        }
                        if (profile.kind == ProviderProfile.Kind.CLOUD) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Switch(
                                    checked = profile.screenshotsConsented,
                                    onCheckedChange = { on ->
                                        scope.launch {
                                            app.settings.upsertProvider(
                                                profile.copy(screenshotsConsented = on)
                                            )
                                        }
                                    },
                                )
                                Text(
                                    " Send image screenshots to ${profile.label} (off by default)",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        } else {
                            Text(
                                "On-device endpoint — screenshots never leave the phone.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                providerStatus?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }

                if (formOpen) {
                    HorizontalDivider()
                    OutlinedTextField(
                        value = formLabel,
                        onValueChange = { formLabel = it },
                        label = { Text("Label") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = formUrl,
                        onValueChange = { formUrl = it },
                        label = { Text("Base URL") },
                        placeholder = { Text("http://127.0.0.1:8080/v1") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = formModel,
                        onValueChange = { formModel = it },
                        label = { Text("Model name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ProviderProfile.Kind.entries.forEach { kind ->
                            FilterChip(
                                selected = formKind == kind,
                                onClick = { formKind = kind },
                                label = { Text(kind.name) },
                            )
                        }
                    }
                    ProviderForm.kindWarning(formKind, formUrl)?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                    }
                    formError?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val error = ProviderForm.validate(formLabel, formUrl, formModel)
                                if (error != null) {
                                    formError = error
                                    return@Button
                                }
                                scope.launch {
                                    app.settings.ensureProviders()
                                    val id = editingId ?: ProviderForm.newId(profiles)
                                    val previous = profiles.firstOrNull { it.id == id }
                                    app.settings.upsertProvider(
                                        ProviderProfile(
                                            id = id,
                                            label = formLabel.trim(),
                                            baseUrl = formUrl.trim().trimEnd('/'),
                                            modelName = formModel.trim(),
                                            kind = formKind,
                                            screenshotsConsented =
                                                ProviderForm.consentAfterEdit(previous, formKind),
                                        )
                                    )
                                    formOpen = false
                                    editingId = null
                                    formError = null
                                    providerStatus = null
                                }
                            },
                        ) { Text(if (editingId == null) "Add provider" else "Save provider") }
                        OutlinedButton(
                            onClick = {
                                formOpen = false
                                editingId = null
                                formError = null
                            },
                        ) { Text("Cancel") }
                    }
                } else {
                    OutlinedButton(onClick = { openForm(null) }) { Text("Add provider") }
                }
            }
        }

        // ---------------------------------------------------------------- endpoint
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Model endpoint", style = MaterialTheme.typography.titleMedium)

                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Base URL") },
                    singleLine = true,
                    supportingText = {
                        Text("llama.cpp in Termux: http://127.0.0.1:8080/v1")
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                when (val v = verdict) {
                    is EndpointVerdict.Blocked -> Text(
                        v.reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    is EndpointVerdict.Allowed -> Text(
                        if ((v as EndpointVerdict.Allowed).isLocal) {
                            "Loopback — local only."
                        } else {
                            "Remote host ${(v as EndpointVerdict.Allowed).info.host}."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                OutlinedTextField(
                    value = modelName,
                    onValueChange = { modelName = it },
                    label = { Text("Model name") },
                    singleLine = true,
                    supportingText = { Text("Ask llama.cpp / your provider for the exact id") },
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API key (optional for local)") },
                    singleLine = true,
                    visualTransformation = if (showKey) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    supportingText = {
                        Text(
                            when {
                                apiKey.isNotBlank() -> "Will be encrypted with the Android Keystore on save."
                                loadedKeyMask != null -> "Stored: $loadedKeyMask"
                                else -> "Not set."
                            }
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { showKey = !showKey }) {
                        Text(if (showKey) "Hide" else "Show")
                    }
                    if (hasKey) {
                        OutlinedButton(onClick = {
                            scope.launch {
                                app.keys.clear()
                                hasKey = false
                                loadedKeyMask = null
                                apiKey = ""
                                status = "Stored key cleared."
                            }
                        }) { Text("Clear stored key") }
                    }
                }

                ToggleRow(
                    title = "Local-only models",
                    description = "Blocks any endpoint that isn't this device. Keep on with Termux.",
                    checked = settings.localOnly,
                    onCheckedChange = { on ->
                        scope.launch { app.settings.update { it.copy(localOnly = on) } }
                    }
                )

                Button(
                    onClick = {
                        scope.launch {
                            app.settings.update {
                                it.copy(baseUrl = baseUrl, modelName = modelName).sanitized()
                            }
                            // Keep the registry consistent with the legacy slot (P2-2):
                            // runs execute against the ACTIVE PROFILE, so an endpoint edit
                            // must land there too. A changed URL re-derives the LOCAL/CLOUD
                            // kind and drops consent — consent never carries over to a
                            // different destination (D7/D17a).
                            app.settings.ensureProviders()
                            val trimmedUrl = baseUrl.trim().trimEnd('/')
                            val trimmedModel = modelName.trim()
                            val urlChanged = trimmedUrl != activeProfile.baseUrl
                            app.settings.upsertProvider(
                                activeProfile.copy(
                                    baseUrl = trimmedUrl,
                                    modelName = trimmedModel,
                                    kind = ProviderMigration.kindFor(trimmedUrl),
                                    screenshotsConsented = if (urlChanged) {
                                        false
                                    } else {
                                        activeProfile.screenshotsConsented
                                    },
                                )
                            )
                            if (apiKey.isNotBlank()) {
                                app.keys.saveApiKey(activeProfile.id, apiKey)
                                apiKey = ""
                                hasKey = true
                                loadedKeyMask = app.keys.maskedApiKey(activeProfile.id)
                            }
                            status = "Saved."
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Save settings") }
            }
        }

        // ---------------------------------------------------------------- behaviour
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Observation", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ObservationMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.observationMode == mode,
                            onClick = {
                                scope.launch {
                                    app.settings.update { it.copy(observationMode = mode) }
                                }
                            },
                            label = {
                                Text(
                                    when (mode) {
                                        ObservationMode.TEXT_ONLY -> "Text only"
                                        ObservationMode.VISION -> "Vision"
                                        ObservationMode.ADAPTIVE -> "Adaptive"
                                    }
                                )
                            }
                        )
                    }
                }
                Text(
                    "Text only is the default: cheaper, faster, and works with small local models. " +
                        "Vision adds an annotated, downscaled screenshot per step — it needs a " +
                        "vision-capable model and costs far more tokens. Adaptive starts from the " +
                        "text tree and captures a screenshot only when the tree is too thin — " +
                        "never on password screens.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (settings.observationMode == ObservationMode.VISION ||
                    settings.observationMode == ObservationMode.ADAPTIVE
                ) {
                    Text("Image quality: ${settings.imageMaxDimension}px longest edge")
                    Slider(
                        value = settings.imageMaxDimension.toFloat(),
                        onValueChange = { v ->
                            scope.launch {
                                app.settings.update { it.copy(imageMaxDimension = v.toInt()) }
                            }
                        },
                        valueRange = AppSettings.IMAGE_DIMENSION_RANGE.first.toFloat()..
                            AppSettings.IMAGE_DIMENSION_RANGE.last.toFloat(),
                        steps = 14
                    )
                    Text("JPEG quality: ${settings.jpegQuality} (lower = smaller, faster)")
                    Slider(
                        value = settings.jpegQuality.toFloat(),
                        onValueChange = { v ->
                            scope.launch {
                                app.settings.update { it.copy(jpegQuality = v.toInt()) }
                            }
                        },
                        valueRange = AppSettings.JPEG_QUALITY_RANGE.first.toFloat()..
                            AppSettings.JPEG_QUALITY_RANGE.last.toFloat(),
                        steps = 12
                    )
                    ToggleRow(
                        title = "Set-of-marks numbering",
                        description = "Draw numbered circles on interactive elements so the model " +
                            "can pick a node id instead of guessing coordinates.",
                        checked = settings.setOfMarks,
                        onCheckedChange = { on ->
                            scope.launch { app.settings.update { it.copy(setOfMarks = on) } }
                        }
                    )
                }
            }
        }

        // ---------------------------------------------------------------- inference
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Inference", style = MaterialTheme.typography.titleMedium)

                Text("Model profile", style = MaterialTheme.typography.labelLarge)
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = settings.modelProfile == "auto",
                        onClick = {
                            scope.launch {
                                app.settings.update { it.copy(modelProfile = "auto") }
                            }
                        },
                        label = { Text("Auto") }
                    )
                    dev.phoneagent.llm.ModelProfiles.ALL.forEach { profile ->
                        FilterChip(
                            selected = settings.modelProfile == profile.id,
                            onClick = {
                                scope.launch {
                                    app.settings.update { it.copy(modelProfile = profile.id) }
                                }
                            },
                            label = { Text(profile.label) }
                        )
                    }
                }
                Text(
                    "Profiles size the prompt, output tokens, temperature and timeout for the " +
                        "model class. Auto picks hosted for remote endpoints and the small/medium " +
                        "preset by model name on loopback. Step and runtime limits still apply.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Text(
                    if (settings.modelTimeoutSeconds == 0) {
                        "Model timeout: profile default"
                    } else {
                        "Model timeout: ${settings.modelTimeoutSeconds}s"
                    }
                )
                Slider(
                    value = settings.modelTimeoutSeconds.toFloat(),
                    onValueChange = { v ->
                        scope.launch {
                            app.settings.update { it.copy(modelTimeoutSeconds = v.toInt()) }
                        }
                    },
                    valueRange = 0f..900f,
                    steps = 59
                )

                ToggleRow(
                    title = "Constrain JSON output (llama.cpp grammar)",
                    description = "Sends a GBNF grammar so every reply is one valid action " +
                        "object. Needs the server WITHOUT --jinja (the Termux command adapts); " +
                        "if the server rejects it, the constraint is dropped automatically.",
                    checked = settings.grammarConstrained,
                    onCheckedChange = { on ->
                        scope.launch {
                            app.settings.update { it.copy(grammarConstrained = on) }
                        }
                    }
                )

                ToggleRow(
                    title = "Constrain JSON output (json_schema)",
                    description = "Sends response_format json_schema on every request — the " +
                        "fix for the missing-action incident. Keep this on. Turning it off " +
                        "is for constraint experiments (grammar-only vs schema-only) and " +
                        "reintroduces unconstrained replies.",
                    checked = settings.schemaConstrained,
                    onCheckedChange = { on ->
                        scope.launch {
                            app.settings.update { it.copy(schemaConstrained = on) }
                        }
                    }
                )

                ToggleRow(
                    title = "Native tool-calls rung (experiment)",
                    description = "P2-5, default off: attach tools[] and read tool_calls " +
                        "instead of content-JSON. Benchmark-gated — see docs/BENCHMARKS.md " +
                        "before enabling; enablement is a separate decision.",
                    checked = settings.toolCallsExperiment,
                    onCheckedChange = { on ->
                        scope.launch {
                            app.settings.update { it.copy(toolCallsExperiment = on) }
                        }
                    }
                )
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Limits", style = MaterialTheme.typography.titleMedium)

                Text("Max steps per task: ${settings.maxSteps}")
                Slider(
                    value = settings.maxSteps.toFloat(),
                    onValueChange = { v ->
                        scope.launch { app.settings.update { it.copy(maxSteps = v.toInt()) } }
                    },
                    valueRange = AppSettings.MAX_STEPS_RANGE.first.toFloat()..
                        AppSettings.MAX_STEPS_RANGE.last.toFloat(),
                    steps = 18
                )

                Text("Max runtime: ${settings.maxRuntimeMinutes} min")
                Slider(
                    value = settings.maxRuntimeMinutes.toFloat(),
                    onValueChange = { v ->
                        scope.launch {
                            app.settings.update { it.copy(maxRuntimeMinutes = v.toInt()) }
                        }
                    },
                    valueRange = AppSettings.MAX_RUNTIME_MINUTES_RANGE.first.toFloat()..
                        AppSettings.MAX_RUNTIME_MINUTES_RANGE.last.toFloat(),
                    steps = 58
                )

                Text("Context window: ${settings.contextWindow} tokens")
                Slider(
                    value = settings.contextWindow.toFloat(),
                    onValueChange = { v ->
                        scope.launch {
                            app.settings.update { it.copy(contextWindow = v.toInt()) }
                        }
                    },
                    valueRange = AppSettings.CONTEXT_WINDOW_RANGE.first.toFloat()..
                        AppSettings.CONTEXT_WINDOW_RANGE.last.toFloat(),
                    steps = 14
                )
                Text(
                    "Must match the server's -c flag (the Termux command below uses the same " +
                        "value). Requests that would overflow are refused instead of silently " +
                        "truncating.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider()

                ToggleRow(
                    title = "Confirm risky actions",
                    description = "Approval before medium-risk actions (messages, deletes, " +
                        "installs). High-risk actions — payments, logins, credentials, " +
                        "security settings — always require approval, even when this is off.",
                    checked = settings.confirmRiskyActions,
                    onCheckedChange = { on ->
                        scope.launch { app.settings.update { it.copy(confirmRiskyActions = on) } }
                    }
                )
                ToggleRow(
                    title = "Step-by-step mode",
                    description = "Also confirm routine actions (opening apps, navigating, " +
                        "scrolling) inside an authorized task. Off by default: routine " +
                        "actions run without repeated prompts.",
                    checked = settings.stepByStep,
                    onCheckedChange = { on ->
                        scope.launch { app.settings.update { it.copy(stepByStep = on) } }
                    }
                )
                ToggleRow(
                    title = "Dry run",
                    description = "Plan and log actions without performing them.",
                    checked = settings.dryRun,
                    onCheckedChange = { on ->
                        scope.launch { app.settings.update { it.copy(dryRun = on) } }
                    }
                )
            }
        }

        // ---------------------------------------------------------------- local model
        LocalModelSettings(settings)

        // ---------------------------------------------------------------- profile memory (B)
        ProfileMemoryCard()

        // ---------------------------------------------------------------- safety
        PolicySettings(settings)
        RiskSummaryCard()

        status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

        Text(
            "PhoneAgent 0.1.0 · Phase 1 · no telemetry, no analytics",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// ---------------------------------------------------------------- profile memory (B)

private enum class ProfileStep { CONTACTS, CALENDAR, NOTIFICATIONS }

/**
 * Built-in profile setup: collects basic facts in app code (no model call), then asks
 * for each optional permission ONE AT A TIME through the normal Android dialog with a
 * reason. Saves short key=value lines the user can view and delete here. Never reads
 * messages, passwords or photos; can never grant itself anything.
 */
@Composable
private fun ProfileMemoryCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf(ProfileStore.load(context)) }
    var step by remember { mutableStateOf<ProfileStep?>(null) }
    var handled by remember { mutableStateOf(setOf<ProfileStep>()) }
    var showSaved by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    fun nextStep(): ProfileStep? = when {
        ProfileStep.CONTACTS !in handled &&
            !ProfileSetup.isGranted(context, ProfileSetup.PERMISSION_CONTACTS) ->
            ProfileStep.CONTACTS
        ProfileStep.CALENDAR !in handled &&
            !ProfileSetup.isGranted(context, ProfileSetup.PERMISSION_CALENDAR) ->
            ProfileStep.CALENDAR
        ProfileStep.NOTIFICATIONS !in handled &&
            !ProfileSetup.isGranted(context, ProfileSetup.PERMISSION_NOTIFICATIONS) ->
            ProfileStep.NOTIFICATIONS
        else -> null
    }

    fun finishStep(current: ProfileStep, fact: (() -> Pair<String, String>)?) {
        handled = handled + current
        scope.launch {
            if (fact != null) {
                withContext(Dispatchers.IO) {
                    val (key, value) = fact()
                    ProfileStore.put(context, key, value)
                }
                saved = ProfileStore.load(context)
            }
            step = nextStep()
        }
    }

    fun startSetup() {
        busy = true
        handled = setOf()
        scope.launch {
            withContext(Dispatchers.IO) {
                ProfileSetup.basicFacts(context).forEach { (key, value) ->
                    ProfileStore.put(context, key, value)
                }
            }
            saved = ProfileStore.load(context)
            busy = false
            step = nextStep()
        }
    }

    val contactsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        finishStep(
            ProfileStep.CONTACTS,
            if (granted) {
                {
                    "contacts" to
                        "accessible (${ProfileSetup.contactCount(context)} contacts)"
                }
            } else null,
        )
    }
    val calendarLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        finishStep(
            ProfileStep.CALENDAR,
            if (granted) {
                {
                    "calendar" to
                        "accessible (${ProfileSetup.calendarEventCount(context)} events)"
                }
            } else null,
        )
    }
    val notificationsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        finishStep(
            ProfileStep.NOTIFICATIONS,
            if (granted) { { "notifications" to "granted (notification text is never read)" } } else null,
        )
    }

    step?.let { current ->
        val (title, reason) = when (current) {
            ProfileStep.CONTACTS -> "Contacts" to
                "Allow PhoneAgent to see your contacts? Only a count is saved " +
                "(for example contacts=accessible (142)) — never names, never messages. " +
                "Optional: you can skip this."
            ProfileStep.CALENDAR -> "Calendar" to
                "Allow PhoneAgent to see your calendar? Only an event count is saved " +
                "(for example calendar=accessible (38)) — never event titles or details. " +
                "Optional: you can skip this."
            ProfileStep.NOTIFICATIONS -> "Notifications" to
                "Allow notification access? Only the fact that access is granted is saved " +
                "— notification text is never read or stored. Optional: you can skip this."
        }
        AlertDialog(
            onDismissRequest = { finishStep(current, null) },
            title = { Text(title) },
            text = { Text(reason, style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(onClick = {
                    // Close our rationale first; the system dialog takes over, and the
                    // permission result resumes the sequence (one at a time).
                    step = null
                    when (current) {
                        ProfileStep.CONTACTS ->
                            contactsLauncher.launch(ProfileSetup.PERMISSION_CONTACTS)
                        ProfileStep.CALENDAR ->
                            calendarLauncher.launch(ProfileSetup.PERMISSION_CALENDAR)
                        ProfileStep.NOTIFICATIONS ->
                            notificationsLauncher.launch(ProfileSetup.PERMISSION_NOTIFICATIONS)
                    }
                }) { Text("Allow") }
            },
            dismissButton = {
                TextButton(onClick = { finishStep(current, null) }) { Text("Skip") }
            },
        )
    }

    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Profile & memory", style = MaterialTheme.typography.titleMedium)
            Text(
                "Basic facts only: device model, Android version, language, time zone, " +
                    "and installed app names. Each optional permission (contacts, calendar, " +
                    "notifications) is asked one at a time with a reason — only counts or " +
                    "status are saved. Messages, passwords and photos are never read, and " +
                    "the app can never grant itself anything.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { startSetup() }, enabled = !busy) {
                    Text(if (busy) "Setting up…" else "Set up profile")
                }
                OutlinedButton(onClick = { showSaved = !showSaved }) {
                    Text(if (showSaved) "Hide" else "View saved memory")
                }
                TextButton(
                    onClick = {
                        ProfileStore.deleteAll(context)
                        saved = ""
                        showSaved = false
                    },
                    enabled = saved.isNotBlank(),
                ) { Text("Delete all") }
            }
            if (showSaved) {
                Text(
                    saved.ifBlank { "(nothing saved yet)" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
