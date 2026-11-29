package ru.tinyops.deepreader.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore

/** Tracks the operation mode so the hub hides the server group when standalone. */
@HiltViewModel
class SettingsHubViewModel @Inject constructor(authStore: EncryptedAuthStore) : ViewModel() {
    val mode: StateFlow<AppMode> = authStore.mode.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AppMode.UNCONFIGURED
    )
}
