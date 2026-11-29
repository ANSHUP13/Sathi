package com.saathi.app.feature.conversations

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.saathi.app.core.datastore.SessionStore
import com.saathi.app.core.network.ConversationDto
import com.saathi.app.core.network.SaathiApiService
import com.saathi.app.ui.theme.SaathiMetrics
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import retrofit2.HttpException
import javax.inject.Inject

data class PastConversationsUiState(
    val conversations: List<ConversationDto> = emptyList(),
    val selectedConversation: ConversationDto? = null,
    val isLoading: Boolean = true,
    val isLoadingDetail: Boolean = false,
    val errorMessage: String? = null,
    val detailErrorMessage: String? = null,
)

@HiltViewModel
class PastConversationsViewModel @Inject constructor(
    private val sessionStore: SessionStore,
    private val apiService: SaathiApiService,
) : ViewModel() {

    private val _uiState = MutableStateFlow(PastConversationsUiState())
    val uiState: StateFlow<PastConversationsUiState> = _uiState

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _uiState.value = PastConversationsUiState(isLoading = true)
            val elderId = sessionStore.sessionFlow.first().activeElderId
            if (elderId == null) {
                _uiState.value = PastConversationsUiState(
                    isLoading = false,
                    errorMessage = "No elder profile linked.",
                )
                return@launch
            }
            runCatching { apiService.listConversations(elderId) }
                .onSuccess { page ->
                    _uiState.value = PastConversationsUiState(
                        conversations = page.items,
                        isLoading = false,
                    )
                }
                .onFailure { e ->
                    val friendly = if (e is HttpException && e.code() == 403) {
                        "Past conversations are locked. Ask your elder to enable 'Family wellness sharing' in Settings → Privacy & Consents."
                    } else {
                        "Could not load conversations: ${e.message}"
                    }
                    _uiState.value = PastConversationsUiState(
                        isLoading = false,
                        errorMessage = friendly,
                    )
                }
        }
    }

    fun openConversation(conv: ConversationDto) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                selectedConversation = conv,
                isLoadingDetail = true,
                detailErrorMessage = null,
            )
            val elderId = sessionStore.sessionFlow.first().activeElderId ?: return@launch
            runCatching { apiService.getConversation(elderId, conv.id) }
                .onSuccess { detail ->
                    _uiState.value = _uiState.value.copy(
                        selectedConversation = detail,
                        isLoadingDetail = false,
                    )
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(
                        isLoadingDetail = false,
                        detailErrorMessage = "Could not load chat messages: ${e.message}",
                    )
                }
        }
    }

    fun closeConversation() {
        _uiState.value = _uiState.value.copy(
            selectedConversation = null,
            isLoadingDetail = false,
            detailErrorMessage = null,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PastConversationsScreen(
    onBack: () -> Unit,
    viewModel: PastConversationsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val selected = state.selectedConversation

    if (selected != null) {
        BackHandler { viewModel.closeConversation() }
        ConversationDetailView(
            conversation = selected,
            isLoading = state.isLoadingDetail,
            errorMessage = state.detailErrorMessage,
            onBack = { viewModel.closeConversation() },
        )
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Past Conversations", style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.load() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(SaathiMetrics.ScreenPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when {
                state.isLoading -> item {
                    Text("Loading...", style = MaterialTheme.typography.bodyLarge)
                }
                state.errorMessage != null -> item {
                    Text(
                        state.errorMessage!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                state.conversations.isEmpty() -> item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    ) {
                        Column(modifier = Modifier.padding(SaathiMetrics.CardPadding)) {
                            Text(
                                "No conversations yet.",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Your Saathi conversations will appear here.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                else -> items(state.conversations, key = { it.id }) { conv ->
                    Card(
                        onClick = { viewModel.openConversation(conv) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    ) {
                        Column(modifier = Modifier.padding(SaathiMetrics.CardPadding)) {
                            val displayDate = runCatching {
                                conv.startedAt.take(16).replace("T", " at ")
                            }.getOrDefault(conv.startedAt)
                            Text(displayDate, style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(4.dp))
                            if (!conv.summary.isNullOrBlank()) {
                                Text(
                                    conv.summary,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                Text(
                                    "Tap to view conversation",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversationDetailView(
    conversation: ConversationDto,
    isLoading: Boolean,
    errorMessage: String?,
    onBack: () -> Unit,
) {
    val displayDate = runCatching {
        conversation.startedAt.take(16).replace("T", " at ")
    }.getOrDefault(conversation.startedAt)

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Chat Transcript", style = MaterialTheme.typography.titleLarge)
                        Text(
                            displayDate,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(SaathiMetrics.ScreenPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!conversation.summary.isNullOrBlank()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text("Summary", style = MaterialTheme.typography.labelLarge)
                            Spacer(Modifier.height(4.dp))
                            Text(conversation.summary, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }

            when {
                isLoading -> item {
                    Text("Loading chat...", style = MaterialTheme.typography.bodyLarge)
                }
                errorMessage != null -> item {
                    Text(
                        errorMessage,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                conversation.messages.isEmpty() -> item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    ) {
                        Column(modifier = Modifier.padding(SaathiMetrics.CardPadding)) {
                            Text(
                                "No chat messages recorded for this conversation.",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                }
                else -> items(conversation.messages) { msg ->
                    val isSaathi = msg.role == "assistant"
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = if (isSaathi) Arrangement.Start else Arrangement.End,
                    ) {
                        Card(
                            modifier = Modifier.widthIn(max = 300.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSaathi) {
                                    MaterialTheme.colorScheme.surface
                                } else {
                                    MaterialTheme.colorScheme.primaryContainer
                                },
                            ),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    if (isSaathi) "Saathi" else "You",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (isSaathi) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    },
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(msg.text, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
            }
        }
    }
}
