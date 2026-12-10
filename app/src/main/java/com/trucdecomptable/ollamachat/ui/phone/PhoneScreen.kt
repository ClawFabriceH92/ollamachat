package com.trucdecomptable.ollamachat.ui.phone

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.HeadsetOff
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.TextButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.trucdecomptable.ollamachat.OllamaChatApp
import com.trucdecomptable.ollamachat.R
import com.trucdecomptable.ollamachat.ui.components.AppBottomBar

/**
 * Phone mode: talk to the agent instead of typing. Speech in, spoken answer
 * out, with the same conversation available as text on screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhoneScreen(
    onOpenConversations: () -> Unit,
    onOpenSettings: () -> Unit,
    vm: PhoneViewModel = viewModel(factory = PhoneViewModel.factory(app().container)),
) {
    val state by vm.state.collectAsState()
    val context = LocalContext.current
    val listState = rememberLazyListState()
    var typed by rememberSaveable { mutableStateOf("") }
    var menuModele by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) vm.startListening()
    }

    fun onMicClick() {
        if (state.listening) {
            vm.stopListening()
            return
        }
        // Speaking is interruptible: the only way out used to be to start
        // listening, which cut the voice by side effect.
        if (state.speaking) {
            vm.stopSpeaking()
            return
        }
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) vm.startListening() else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    LaunchedEffect(state.turns.size, state.streaming.length) {
        val target = state.turns.size + if (state.streaming.isNotEmpty() || state.thinking) 1 else 0
        if (target > 0) runCatching { listState.animateScrollToItem(target - 1) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.phone_title), fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = vm::clear) {
                        Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.phone_clear))
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Réglages")
                    }
                },
            )
        },
        bottomBar = { AppBottomBar(current = "phone", onOpenConversations = onOpenConversations, onOpenPhone = {}) },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (state.turns.isEmpty() && !state.thinking) {
                    item {
                        Text(
                            text = stringResource(R.string.phone_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(top = 48.dp, start = 16.dp, end = 16.dp),
                        )
                    }
                }
                items(state.turns) { turn -> Bubble(turn) }
                if (state.thinking || state.streaming.isNotEmpty()) {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (state.streaming.isEmpty()) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.size(8.dp))
                            }
                            Text(
                                text = state.streaming.ifEmpty { stringResource(R.string.phone_thinking_short) },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                state.error?.let { message ->
                    item {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    AssistChip(
                        onClick = {
                            vm.refreshModels()
                            menuModele = true
                        },
                        label = {
                            Text(
                                text = state.model.ifBlank { stringResource(R.string.phone_model_label) },
                                maxLines = 1,
                            )
                        },
                        trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null) },
                    )
                    DropdownMenu(expanded = menuModele, onDismissRequest = { menuModele = false }) {
                        if (state.models.isEmpty()) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.phone_model_empty)) },
                                onClick = { menuModele = false },
                            )
                        }
                        state.models.forEach { nom ->
                            DropdownMenuItem(
                                text = { Text(nom) },
                                onClick = {
                                    vm.setModel(nom)
                                    menuModele = false
                                },
                            )
                        }
                    }
                }
                FilterChip(
                    selected = state.handsFree,
                    onClick = { vm.toggleHandsFree() },
                    label = { Text(stringResource(R.string.phone_hands_free)) },
                    leadingIcon = {
                        Icon(
                            imageVector = if (state.handsFree) Icons.Filled.Headset else Icons.Filled.HeadsetOff,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                )
            }

            StatusLine(state)

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(stringResource(R.string.phone_type_hint)) },
                    maxLines = 3,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = {
                        vm.ask(typed)
                        typed = ""
                    }),
                )
                Spacer(Modifier.size(8.dp))
                FilledIconButton(
                    onClick = {
                        vm.ask(typed)
                        typed = ""
                    },
                    enabled = typed.isNotBlank() && !state.thinking,
                ) {
                    Icon(Icons.Filled.Send, contentDescription = stringResource(R.string.phone_send))
                }
            }

            Box(
                modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                val shape = CircleShape
                val color = when {
                    state.listening -> MaterialTheme.colorScheme.error
                    state.speaking -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.primary
                }
                Surface(
                    onClick = { onMicClick() },
                    shape = shape,
                    color = color,
                    modifier = Modifier.size(96.dp),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Icon(
                            imageVector = when {
                                state.listening -> Icons.Filled.Stop
                                state.speaking -> Icons.Filled.GraphicEq
                                else -> Icons.Filled.Mic
                            },
                            contentDescription = stringResource(R.string.phone_mic),
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(40.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusLine(state: PhoneViewModel.UiState) {
    val text = when {
        state.listening && state.partial.isNotBlank() -> state.partial
        state.listening -> stringResource(R.string.phone_listening)
        state.thinking -> stringResource(R.string.phone_thinking)
        state.speaking -> stringResource(R.string.phone_speaking)
        state.voice.isNotEmpty() -> stringResource(
            R.string.phone_status_voice,
            state.voice,
            state.engine.ifEmpty { "—" },
        )
        state.engine.isNotEmpty() -> stringResource(R.string.phone_status_engine, state.engine)
        else -> ""
    }
    if (text.isBlank()) return
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    )
}

@Composable
private fun Bubble(turn: PhoneViewModel.Turn) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (turn.fromUser) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            color = if (turn.fromUser) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (turn.fromUser) 16.dp else 4.dp,
                bottomEnd = if (turn.fromUser) 4.dp else 16.dp,
            ),
            modifier = Modifier.widthIn(max = 300.dp),
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = turn.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (turn.fromUser) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!turn.fromUser && turn.engine.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = turn.engine,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    )
                }
            }
        }
    }
}

@Composable
private fun app(): OllamaChatApp =
    (androidx.compose.ui.platform.LocalContext.current.applicationContext as OllamaChatApp)
