package app.nexsend.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.NexSendAppHolder
import kotlinx.coroutines.flow.StateFlow

enum class FiveScreenTab(val label: String) {
    HOME("Home"),
    FILES("Files"),
    TRANSFER("Transfer"),
    CONNECT("Connect"),
    SETTINGS("Settings")
}

class NexSendViewModel(
    application: Application,
    private val savedStateHandle: SavedStateHandle
) : AndroidViewModel(application) {

    val bridge: NexSendAndroidBridge = NexSendAppHolder.getOrCreate(application.applicationContext)
    val uiState: StateFlow<AndroidUiState> = bridge.uiState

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
