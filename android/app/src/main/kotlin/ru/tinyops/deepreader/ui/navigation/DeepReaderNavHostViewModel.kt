package ru.tinyops.deepreader.ui.navigation

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** Exposes the navigation guard state to the navigation host. */
@HiltViewModel
class DeepReaderNavHostViewModel @Inject constructor(gate: AuthGate) : ViewModel() {
    val state: StateFlow<AuthGateState> = gate.state

    init {
        gate.start()
    }
}
