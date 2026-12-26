package com.inventory.app.ui.ask

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.inventory.app.ai.AiPrompt
import com.inventory.app.ai.Availability
import com.inventory.app.ai.MAX_QUESTION_CHARS
import com.inventory.app.ai.OnDeviceProvider
import com.inventory.app.ai.ProviderStatus
import com.inventory.app.ui.common.AssetTag
import com.inventory.app.ui.common.HeaderButton
import com.inventory.app.ui.common.OutlinedButton
import com.inventory.app.ui.common.PageBar
import com.inventory.app.ui.common.Panel
import com.inventory.app.ui.common.keepTouchesInside
import com.inventory.app.ui.theme.MonoFont

private val EXAMPLES = listOf("What is my inventory worth?", "Which warranties end soon?", "What is my most expensive item?")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AskScreen(
    viewModel: AskViewModel,
    onItemClick: (String) -> Unit,
    onLocationClick: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val state by viewModel.uiState.collectAsState()
    var input by rememberSaveable { mutableStateOf("") }
    var inspected by remember { mutableStateOf<AiPrompt?>(null) }
    var showThreads by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(state.message) { state.message?.let { snackbar.showSnackbar(it); viewModel.clearMessage() } }

    LaunchedEffect(Unit) { viewModel.refresh() }
    // Every change can make the last entry taller: more text, an error, or the links under the answer.
    LaunchedEffect(state.exchanges.size, state.exchanges.lastOrNull(), state.busy) {
        if (state.exchanges.isNotEmpty()) list.scrollToItem(state.exchanges.lastIndex, Int.MAX_VALUE)
    }

    fun send(question: String) {
        if (state.busy || question.isBlank()) return
        viewModel.ask(question)
        input = ""
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            PageBar(state.threads.find { it.id == state.threadId }?.title ?: "Ask") {
                HeaderButton("History", { showThreads = true }, enabled = !state.busy && state.threads.isNotEmpty())
                if (state.exchanges.isNotEmpty()) {
                    Spacer(Modifier.width(8.dp))
                    HeaderButton("New", viewModel::newChat, enabled = !state.busy)
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            ProviderPicker(state.providers, enabled = !state.busy, onSelect = viewModel::selectProvider, onOpenSettings = onOpenSettings)
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = list,
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                if (state.exchanges.isEmpty()) {
                    item { Examples(enabled = state.providers.any { it.selected && it.availability == Availability.Ready }, onPick = ::send) }
                }
                itemsIndexed(state.exchanges) { index, exchange ->
                    ExchangeView(
                        exchange, state.missing, running = state.busy && index == state.exchanges.lastIndex,
                        onItemClick = onItemClick, onLocationClick = onLocationClick, onInspect = { inspected = it },
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.take(MAX_QUESTION_CHARS) },
                    modifier = Modifier.weight(1f).keepTouchesInside(),
                    placeholder = { Text("Ask about your inventory") },
                    shape = MaterialTheme.shapes.medium,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        unfocusedBorderColor = MaterialTheme.colorScheme.onSurface,
                    ),
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send(input) }),
                )
                if (state.busy) {
                    FilledIconButton(onClick = viewModel::stop, Modifier.size(52.dp), shape = MaterialTheme.shapes.medium) { Icon(Icons.Rounded.Stop, contentDescription = "Stop") }
                } else {
                    FilledIconButton(onClick = { send(input) }, Modifier.size(52.dp), enabled = input.isNotBlank(), shape = MaterialTheme.shapes.medium) {
                        Icon(Icons.Rounded.ArrowUpward, contentDescription = "Send")
                    }
                }
            }
        }
    }

    if (showThreads) {
        ThreadsSheet(
            state.threads, state.threadId,
            onOpen = { viewModel.openThread(it); showThreads = false },
            onRename = viewModel::renameThread,
            onDelete = viewModel::deleteThread,
            onDeleteAll = { viewModel.deleteAllThreads(); showThreads = false },
            onDismiss = { showThreads = false },
        )
    }
    inspected?.let { prompt ->
        AlertDialog(
            onDismissRequest = { inspected = null },
            title = { Text("Text the model received") },
            text = { PromptText(prompt) },
            confirmButton = { TextButton(onClick = { inspected = null }) { Text("Close") } },
        )
    }
    state.confirm?.let { query ->
        AlertDialog(
            onDismissRequest = { input = query.question; viewModel.cancelSend() },
            title = { Text("Send this to ${query.provider.displayName}?") },
            text = { PromptText(query.prompt) },
            confirmButton = { TextButton(onClick = viewModel::confirmSend) { Text("Send") } },
            dismissButton = { TextButton(onClick = { input = query.question; viewModel.cancelSend() }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ProviderPicker(providers: List<ProviderStatus>, enabled: Boolean, onSelect: (String) -> Unit, onOpenSettings: () -> Unit) {
    if (providers.isEmpty()) return
    val selected = providers.firstOrNull { it.selected }
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box {
            Surface(
                onClick = { open = true },
                modifier = Modifier.fillMaxWidth().semantics { role = Role.DropdownList },
                enabled = enabled,
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Row(
                    Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ProviderIcon(selected)
                    Text(selected?.provider?.displayName ?: "Choose a model", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                    Icon(Icons.Rounded.ArrowDropDown, contentDescription = null)
                }
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                providers.forEach { status ->
                    val problem = status.problem()
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(status.provider.displayName)
                                Text(problem ?: status.provider.privacy, style = MaterialTheme.typography.bodySmall)
                            }
                        },
                        leadingIcon = { ProviderIcon(status) },
                        enabled = problem == null,
                        onClick = { open = false; onSelect(status.provider.id) },
                    )
                }
                DropdownMenuItem(text = { Text("AI settings") }, onClick = { open = false; onOpenSettings() })
            }
        }
        val problem = selected?.problem()
        when {
            selected == null || problem != null -> {
                Text(problem ?: "No on-device model is ready.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = onOpenSettings) { Text("Set up a model") }
            }
            else -> Text(selected.provider.privacy, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun ProviderStatus.problem(): String? = when (val a = availability) {
    Availability.Ready -> null
    Availability.Downloadable -> "Not downloaded yet"
    is Availability.Unavailable -> a.reason
}

@Composable
private fun ProviderIcon(status: ProviderStatus?) = Icon(
    if (status == null || status.provider is OnDeviceProvider) Icons.Rounded.PhoneAndroid else Icons.Rounded.Cloud,
    contentDescription = null,
    Modifier.size(18.dp),
)

@Composable
private fun Examples(enabled: Boolean, onPick: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        EXAMPLES.forEach { example -> HeaderButton(example, { onPick(example) }, Modifier.fillMaxWidth(), enabled) }
    }
}

@Composable
private fun ExchangeView(
    exchange: Exchange,
    missing: Set<String>,
    running: Boolean,
    onItemClick: (String) -> Unit,
    onLocationClick: (String) -> Unit,
    onInspect: (AiPrompt) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            Modifier.align(Alignment.End).widthIn(max = 280.dp),
            color = MaterialTheme.colorScheme.inverseSurface,
            shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp),
        ) { Text(exchange.question, Modifier.padding(horizontal = 14.dp, vertical = 12.dp), style = MaterialTheme.typography.bodyLarge) }

        Panel {
            if (exchange.answer.isNotEmpty()) {
                // Announced once at the end, not for every streamed word.
                val announce = if (exchange.done) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier
                SelectionContainer { Text(exchange.answer, announce, style = MaterialTheme.typography.bodyLarge) }
            } else if (running) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("Thinking…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            exchange.error?.let {
                Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Assertive }, color = MaterialTheme.colorScheme.error)
            }
            if (!running && exchange.interrupted) {
                Text("Stopped before the end", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            if (exchange.notSaved) {
                Text("This answer was not saved.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            exchange.links.forEach { link ->
                AnswerLink(enabled = link.itemId !in missing, onClick = { onItemClick(link.itemId) }) {
                    AssetTag("#${link.ref}")
                    Text(link.name)
                }
            }
            exchange.links.filter { it.locationId != null }.distinctBy { it.locationId }.forEach { link ->
                AnswerLink(enabled = link.locationId !in missing, onClick = { onLocationClick(link.locationId!!) }) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = "Location", Modifier.size(18.dp))
                    Text(link.location.orEmpty(), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                }
            }
            exchange.prompt?.let { prompt ->
                if (!running) AnswerLink(enabled = true, onClick = { onInspect(prompt) }) { Text("Inspect prompt", color = MaterialTheme.colorScheme.primary) }
            }
        }
    }
}

@Composable
private fun AnswerLink(enabled: Boolean, onClick: () -> Unit, content: @Composable RowScope.() -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .alpha(if (enabled) 1f else 0.5f)
        .heightIn(min = 44.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
    content = content,
)

@Composable
private fun PromptText(prompt: AiPrompt) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (prompt.redactions.isNotEmpty()) {
            Text("Hidden: " + prompt.redactions.entries.joinToString { "${it.key} (${it.value})" }, style = MaterialTheme.typography.bodyMedium)
        }
        SelectionContainer(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
            Text(prompt.fullText, style = MaterialTheme.typography.bodySmall, fontFamily = MonoFont)
        }
    }
}
