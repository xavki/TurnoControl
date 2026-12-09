package com.turnocontrol.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import com.turnocontrol.data.accounts.RemovalOutcome
import com.turnocontrol.data.accounts.SwitchOutcome
import com.turnocontrol.data.auth.AuthCoordinatorOutcome
import com.turnocontrol.data.remote.SyncRun
import com.turnocontrol.domain.auth.AccountActionResult
import com.turnocontrol.domain.auth.AuthError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 0.4.0 phases 4–6: the account flows' logic and screen with a fake backend (JVM/Robolectric, not a device check). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class) @Config(sdk = [35])
class AccountFlowsTest {
    @get:Rule val compose = createComposeRule()
    private val store = ViewModelStore()
    private var now = 1_000_000L

    private class Fake : AccountActions {
        val passwordsSeen = mutableListOf<CharArray>()
        var codeOk = true
        var removal: RemovalOutcome = RemovalOutcome.Done
        var deletion: RemovalOutcome = RemovalOutcome.Done
        var codesRequested = 0
        var syncs = 0
        override suspend fun signIn(email: String, password: CharArray): AuthCoordinatorOutcome { passwordsSeen += password; return AuthCoordinatorOutcome.Success }
        override suspend fun requestCode(email: String): AccountActionResult { codesRequested++; return AccountActionResult.Done }
        override suspend fun signInWithCode(email: String, code: String) =
            if (codeOk && code == "123456") AuthCoordinatorOutcome.Success else AuthCoordinatorOutcome.Failed(AuthError.InvalidCredentials)
        override suspend fun setPassword(password: CharArray, nonce: String?): AccountActionResult =
            if (password.size >= 10) AccountActionResult.Done else AccountActionResult.Failed(AuthError.WeakPassword)
        override suspend fun requestReauthentication() = AccountActionResult.Done
        override suspend fun syncNow(): SyncRun { syncs++; return SyncRun.NotAuthorized }
        override suspend fun removeFromDevice(confirmLoss: Boolean) = if (confirmLoss) RemovalOutcome.Done else removal
        override suspend fun deleteAccount(email: String, password: CharArray) = deletion
        override suspend fun restoreReviewRequired() = false
    }
    private val fake = Fake()
    private fun model(state: AccountUiState = AccountUiState.Guest) =
        AccountViewModel(state, true, { SwitchOutcome.Busy("x") }, fake) { now }.also { store.put("m${System.nanoTime()}", it) }

    @Before fun setup() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @After fun cleanup() { store.clear(); Dispatchers.resetMain() }

    @Test fun passwordSignInRestartsTheTaskOnTheAccountData() {
        val m = model()
        m.signIn("ana@example.invalid", "clave".toCharArray())
        assertTrue(m.state.value.restartRequired) // A3: every screen is rebuilt on the account's storage.
    }

    @Test fun firstPasswordByCodeThenRestart() {
        val m = model()
        m.requestCode("ana@example.invalid")
        assertEquals("ana@example.invalid", m.state.value.codeSentTo)
        assertTrue(m.state.value.message!!.startsWith("Si ese correo tiene cuenta")) // Never says whether it exists.
        m.requestCode("ana@example.invalid") // Within 60 s: ignored.
        assertEquals(1, fake.codesRequested)
        now += RESEND_MILLIS; m.requestCode("ana@example.invalid")
        assertEquals(2, fake.codesRequested)
        m.signInWithCode("000000")
        assertEquals("Correo, contraseña o código incorrectos.", m.state.value.message)
        m.signInWithCode("123456")
        assertTrue(m.state.value.choosePassword); assertFalse(m.state.value.restartRequired)
        m.setPassword("corta".toCharArray())
        assertTrue(m.state.value.choosePassword)
        m.setPassword("nueva-clave-segura".toCharArray())
        assertFalse(m.state.value.choosePassword); assertTrue(m.state.value.restartRequired)
    }

    @Test fun removingDataAsksBeforeLosingUnsentChanges() {
        fake.removal = RemovalOutcome.NeedsConfirmation(3, 1)
        val m = model(AccountUiState.Authenticated("a***@e***.invalid", "correo electrónico", 3, 1))
        m.removeFromDevice()
        assertEquals(RemovalOutcome.NeedsConfirmation(3, 1), m.state.value.confirmRemoval)
        assertFalse(m.state.value.restartRequired)
        m.removeFromDevice(confirmLoss = true)
        assertTrue(m.state.value.restartRequired)
        assertEquals(AccountUiState.Guest, m.state.value.account)
    }

    @Test fun aFailedDeletionSaysNothingWasDeleted() {
        fake.deletion = RemovalOutcome.Failed(AuthError.Network)
        val m = model(AccountUiState.Authenticated("a***@e***.invalid", "correo electrónico", 0))
        m.deleteAccount("ana@example.invalid", "clave".toCharArray())
        assertTrue(m.state.value.message!!.startsWith("No se ha eliminado nada."))
        assertFalse(m.state.value.restartRequired)
        fake.deletion = RemovalOutcome.Done
        m.deleteAccount("ana@example.invalid", "clave".toCharArray())
        assertTrue(m.state.value.restartRequired)
    }

    @Test fun theScreenOffersSignInAndTheCodeFlowButNeverCreatingAnAccount() {
        val m = model()
        compose.setContent { TurnoTheme(false) { AccountScreen(m, onBack = {}) } }
        compose.onNodeWithTag("account-create").assertDoesNotExist() // D4-6: closed sign-up.
        compose.onNodeWithTag("account-signin").assertIsNotEnabled()
        compose.onNodeWithTag("account-email").performScrollTo().performTextInput("ana@example.invalid")
        compose.onNodeWithTag("account-password").performScrollTo().performTextInput("clave")
        compose.onNodeWithTag("account-signin").assertIsEnabled()
        compose.onNodeWithTag("account-forgot").performScrollTo().performClick()
        compose.onNodeWithTag("account-send-code").performScrollTo().performClick()
        compose.onNodeWithTag("account-code").performScrollTo().performTextInput("123456")
        compose.onNodeWithTag("account-check-code").performScrollTo().performClick()
        compose.onNodeWithTag("account-save-password").assertIsNotEnabled()
        // Storage already belongs to the account: no way back until the password is saved or skipped.
        compose.onNode(androidx.compose.ui.test.hasContentDescription("Volver")).assertDoesNotExist()
        compose.onNodeWithTag("account-new-password").performScrollTo().performTextInput("nueva-clave-segura")
        compose.onNodeWithTag("account-new-password-repeat").performScrollTo().performTextInput("nueva-clave-segura")
        compose.onNodeWithTag("account-save-password").performScrollTo().assertIsEnabled().performClick()
        assertTrue(m.state.value.restartRequired)
    }

    @Test fun signedInShowsSyncTheSickLeaveNoteAndAGuardedDeletion() {
        val m = model(AccountUiState.Authenticated("a***@e***.invalid", "correo electrónico", 0, conflicts = 2))
        compose.setContent { TurnoTheme(false) { AccountScreen(m, onBack = {}) } }
        compose.onNodeWithTag("account-sync").performScrollTo().performClick()
        assertEquals(1, fake.syncs)
        compose.onNodeWithTag("account-conflicts").assertExists()
        compose.onNodeWithTag("account-sick-note").assertExists()
        compose.onNodeWithTag("account-delete-start").performScrollTo().performClick()
        compose.onNodeWithTag("account-delete-email").performScrollTo().performTextInput("ana@example.invalid")
        compose.onNodeWithTag("account-delete-password").performScrollTo().performTextInput("clave")
        compose.onNodeWithTag("account-delete-confirm").assertIsNotEnabled() // The phrase is still missing.
        compose.onNodeWithTag("account-delete-phrase").performScrollTo().performTextInput("ELIMINAR MI CUENTA")
        compose.onNodeWithTag("account-delete-confirm").assertIsEnabled()
    }
}
