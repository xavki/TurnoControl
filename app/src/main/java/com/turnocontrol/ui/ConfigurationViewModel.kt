package com.turnocontrol.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.turnocontrol.data.ConfigurationRepository
import com.turnocontrol.data.SyncConflictPendingException
import com.turnocontrol.domain.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import java.io.IOException
import javax.inject.Inject

/** [storedName] / [storedAlias]: values currently saved, so an unchanged legacy name longer than the limit stays valid.
 *  [saved]: the draft as last loaded or saved (null until a read succeeds), to drop edits left without saving. */
data class ConfigurationState(val draft: ConfigurationDraft = ConfigurationDraft(), val loading: Boolean = true, val saving: Boolean = false, val message: String? = null, val configured: Boolean = false,
    val storedName: String? = null, val storedAlias: String? = null, val saved: ConfigurationDraft? = null)
data class ThemeState(val dark: Boolean = false, val loading: Boolean = true, val error: String? = null)
@HiltViewModel
class ConfigurationViewModel @Inject constructor(private val repository: ConfigurationRepository) : ViewModel() {
    private val mutable = MutableStateFlow(ConfigurationState())
    val state = mutable.asStateFlow()
    private val mutableTheme = MutableStateFlow(ThemeState())
    val theme = mutableTheme.asStateFlow()
    private var themeJob: Job? = null
    init { retryThemeRead() }
    fun retryThemeRead() {
        if (themeJob?.isActive == true) return
        mutableTheme.update { it.copy(loading = true, error = null) }
        themeJob = viewModelScope.launch {
            try {
                repository.darkTheme.collect { dark -> mutableTheme.value = ThemeState(dark = dark, loading = false) }
            } catch (e: IOException) {
                // Retain the last value. Never replace unreadable preferences or retry a write.
                mutableTheme.update { it.copy(loading = false, error = "No se pudo leer la apariencia guardada. Puedes volver a intentarlo.") }
            }
        }
    }
    fun setDarkTheme(enabled: Boolean) {
        if (theme.value.loading || theme.value.error != null) return
        viewModelScope.launch {
        try { repository.setDarkTheme(enabled) }
        catch (e: IOException) { mutable.update { it.copy(message = "No se pudo guardar la preferencia.") } }
    } }
    init { reload() }
    /** Also called after a restore: a stale draft saved later would overwrite the restored configuration. */
    fun reload() { viewModelScope.launch {
        mutable.update { it.copy(loading = true) }
        try {
            val profile = repository.profile.first()
            val draft = profile?.let { repository.load(it) } ?: ConfigurationDraft()
            mutable.value = ConfigurationState(draft = draft, loading = false, configured = profile != null,
                storedName = profile?.displayName, storedAlias = profile?.alias, saved = draft)
        } catch (e: Exception) { if (e is CancellationException) throw e; mutable.update { it.copy(loading = false, message = "No se pudo leer la configuración local.") } }
    } }
    /** Opening Ajustes again starts from what is stored: an edit left without saving must not look saved. A saved draft
     *  is kept as typed (decimal comma included). */
    fun discardUnsavedDraft() = mutable.update { s ->
        if (s.saving || s.saved == null || s.draft == s.saved) s else s.copy(draft = s.saved, message = null)
    }
    fun update(draft: ConfigurationDraft) { mutable.update { it.copy(draft = draft, message = null) } }
    /** Every failure keeps the draft, so the user's edits are never lost and can be saved again. */
    fun save() {
        val current = state.value
        if (current.saving) return
        val draft = current.draft
        draft.validate(current.storedName, current.storedAlias)?.let { error -> mutable.update { it.copy(message = error) }; return }
        viewModelScope.launch {
            mutable.update { it.copy(saving = true) }
            try {
                repository.save(draft)
                mutable.update { it.copy(saving = false, configured = true, storedName = draft.name.trim(), storedAlias = draft.alias.trim(), saved = draft, message = "Configuración guardada en este dispositivo.") }
            } catch (e: Exception) {
                // A cancellation while this coroutine is still active comes from a closed storage session (Room cancels
                // calls on a database closed by an account switch): report it as a failed save instead of hanging.
                if (e is CancellationException && !isActive) throw e
                // Validation and pending-conflict errors carry a specific Spanish message; storage errors keep the generic one.
                val message = if (e is ConfigurationValidationException || e is SyncConflictPendingException) e.message!! else "No se pudo guardar. Reintenta."
                mutable.update { it.copy(saving = false, message = message) }
            }
        }
    }
}
