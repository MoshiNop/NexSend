package app.nexsend.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.NexSendAppHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

enum class FiveScreenTab(val label: String) {
    HOME("Home"),
    FILES("Files"),
    TRANSFER("Transfer"),
    CONNECT("Connect"),
    SETTINGS("Settings"),
    NETWORK("Network")
}

class NexSendViewModel(
    application: Application,
    private val savedStateHandle: SavedStateHandle
) : AndroidViewModel(application) {

    val bridgeFlow: StateFlow<NexSendAndroidBridge?> = NexSendAppHolder.bridgeFlow

    /**
     * Always returns a live, non-closed [NexSendAndroidBridge] instance, automatically
     * recreating the core bridge if `ACTION_STOP` previously shut down the background service.
     */
    fun ensureLiveBridge(): NexSendAndroidBridge =
        NexSendAppHolder.getOrCreate(getApplication<Application>().applicationContext)

    val bridge: NexSendAndroidBridge
        get() = ensureLiveBridge()

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<AndroidUiState> = NexSendAppHolder.bridgeFlow
        .flatMapLatest { activeBridge ->
            activeBridge?.uiState ?: flowOf(AndroidUiState())
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = ensureLiveBridge().uiState.value
        )

    val currentTabName: StateFlow<String> = savedStateHandle.getStateFlow(KEY_TAB, FiveScreenTab.HOME.name)
    val searchQuery: StateFlow<String> = savedStateHandle.getStateFlow(KEY_QUERY, "")

    fun selectTab(tab: FiveScreenTab) {
        savedStateHandle[KEY_TAB] = tab.name
    }

    fun selectTabByName(tabName: String?) {
        if (tabName.isNullOrBlank()) return
        FiveScreenTab.entries.firstOrNull { it.name.equals(tabName, ignoreCase = true) }?.let {
            selectTab(it)
        }
    }

    fun setSearchQuery(query: String) {
        savedStateHandle[KEY_QUERY] = query
    }

    companion object {
        private const val KEY_TAB = "nexsend_tab"
        private const val KEY_QUERY = "nexsend_search_query"
    }
}
