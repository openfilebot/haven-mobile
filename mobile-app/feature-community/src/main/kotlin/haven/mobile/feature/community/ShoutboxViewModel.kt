package haven.mobile.feature.community

import androidx.lifecycle.SavedStateHandle
import haven.mobile.core.xmtp.ShoutboxStatus
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import haven.mobile.core.xmtp.ShoutboxRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ShoutboxViewModel @Inject constructor(
    private val repository: ShoutboxRepository,
    private val saved: SavedStateHandle,
) : ViewModel() {

    val state: StateFlow<haven.mobile.core.xmtp.ShoutboxUiState> = repository.state

    // Disconnect must outlive the ViewModel: viewModelScope is already
    // cancelled by the time onCleared runs, so teardown goes on its own scope.
    private val stopScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // No auto-connect on tab entry: the first-ever join needs a wallet
    // signature to create the XMTP identity, and that signature is always
    // explained in the UI (onboarding step, or this screen's join gate)
    // before it is requested. Returning users (identityReady) connect
    // silently via joinRoom() from the gate's button -- Client.build never
    // touches the signer.

    fun joinRoom() {
        viewModelScope.launch { repository.connect() }
    }

    init {
        // Returning user: inbox already exists on-device, so reconnecting is
        // signature-free (Client.build) — do it silently. First-ever users
        // get the explained join gate in the UI instead of a cold popup.
        viewModelScope.launch {
            if (repository.hasStoredIdentity()) repository.connect()
        }
    }

    // Persist only editable content, never a send command. Restoration must not post to the room.
    private val mutableComposer = MutableStateFlow(
        RoomComposer(draft = saved.get<String>("roomDraft").orEmpty(), envelope = saved.get<String>("roomEnvelope")),
    )
    internal val composer: StateFlow<RoomComposer> = mutableComposer

    private fun update(next: RoomComposer) {
        saved["roomDraft"] = next.draft
        saved["roomEnvelope"] = next.envelope
        mutableComposer.value = next
    }

    fun editDraft(text: String) = update(composer.value.edit(text))
    fun stageEnvelope(text: String?) = update(composer.value.stage(text))
    fun sendDraft() = submit(RoomSend.Draft, composer.value.draft)
    fun sendPrompt(prompt: String) = submit(RoomSend.Prompt, prompt)
    fun confirmEnvelope(raw: String) = submit(RoomSend.Envelope, raw)

    private fun submit(kind: RoomSend, text: String) {
        val next = composer.value.begin(kind, text, state.value.status is ShoutboxStatus.Joined) ?: return
        update(next)
        viewModelScope.launch {
            var sent = false
            try {
                sent = repository.send(text)
            } finally {
                update(composer.value.finish(sent))
            }
        }
    }

    fun retry() {
        viewModelScope.launch {
            repository.disconnect()
            repository.connect()
        }
    }

    override fun onCleared() {
        stopScope.launch { repository.disconnect() }
    }
}
