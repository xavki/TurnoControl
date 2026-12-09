package com.turnocontrol.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/*
 * 0.4.0 account flows (phases 4–6). Passwords are only held in the text field while typed and handed over as a
 * CharArray that the domain clears after use; they are never saved in rememberSaveable state.
 */

@Composable
internal fun AccountFlowsContent(state: AccountScreenState, flows: AccountFlows) {
    val model = flows.model
    when {
        state.choosePassword -> ChoosePassword(state, model, skippable = true)
        state.account is AccountUiState.Authenticated -> SignedIn(state, flows)
        state.codeSentTo != null -> EnterCode(state, model)
        else -> SignInForm(state, model)
    }
}

@Composable
private fun field(label: String, value: String, onChange: (String) -> Unit, tag: String, password: Boolean = false, keyboard: KeyboardType = KeyboardType.Text) =
    OutlinedTextField(value, onChange, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag(tag),
        visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboard))

@Composable
private fun SignInForm(state: AccountScreenState, model: AccountViewModel) {
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var forgot by rememberSaveable { mutableStateOf(false) }
    Text("Las cuentas las da de alta el responsable de TurnoControl. Si ya tienes una, entra con tu correo.", style = MaterialTheme.typography.bodyMedium)
    field("Correo electrónico", email, { email = it }, "account-email", keyboard = KeyboardType.Email)
    if (!forgot) {
        field("Contraseña", password, { password = it }, "account-password", password = true)
        Button(onClick = { model.signIn(email, password.toCharArray()); password = "" }, enabled = !state.busy && email.isNotBlank() && password.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-signin")) { Text(if (state.account is AccountUiState.Expired) "Iniciar sesión de nuevo" else "Iniciar sesión") }
        TextButton(onClick = { forgot = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-forgot")) { Text("¿Primera vez o has olvidado la contraseña?") }
    } else {
        Text("Te enviaremos un código por correo para crear o cambiar tu contraseña.", style = MaterialTheme.typography.bodyMedium)
        Button(onClick = { model.requestCode(email) }, enabled = !state.busy && email.isNotBlank(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-send-code")) { Text("Enviarme un código") }
        TextButton(onClick = { forgot = false }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Volver") }
    }
}

@Composable
private fun EnterCode(state: AccountScreenState, model: AccountViewModel) {
    var code by rememberSaveable { mutableStateOf("") }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.resendAt) { while (now < state.resendAt) { delay(1_000); now = System.currentTimeMillis() } }
    Text("Escribe el código que te hemos enviado a ${state.codeSentTo}.", style = MaterialTheme.typography.bodyMedium)
    field("Código", code, { code = it.filter(Char::isDigit).take(6) }, "account-code", keyboard = KeyboardType.NumberPassword)
    Button(onClick = { model.signInWithCode(code) }, enabled = !state.busy && code.length == 6,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-check-code")) { Text("Comprobar código") }
    val wait = ((state.resendAt - now) / 1000).coerceAtLeast(0)
    TextButton(onClick = { model.requestCode(state.codeSentTo!!) }, enabled = !state.busy && wait == 0L,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-resend")) { Text(if (wait > 0) "Reenviar código (en $wait s)" else "Reenviar código") }
    TextButton(onClick = model::cancelCode, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Cancelar") }
}

@Composable
private fun ChoosePassword(state: AccountScreenState, model: AccountViewModel, skippable: Boolean) {
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var nonce by rememberSaveable { mutableStateOf("") }
    Text("Contraseña nueva (al menos 10 caracteres)", style = MaterialTheme.typography.titleMedium)
    field("Contraseña nueva", password, { password = it }, "account-new-password", password = true)
    field("Repite la contraseña", repeat, { repeat = it }, "account-new-password-repeat", password = true)
    if (!skippable) field("Código de confirmación (si te lo pedimos)", nonce, { nonce = it.filter(Char::isDigit).take(6) }, "account-nonce", keyboard = KeyboardType.NumberPassword)
    if (repeat.isNotEmpty() && repeat != password) Text("Las contraseñas no coinciden.", color = MaterialTheme.colorScheme.error)
    Button(onClick = { model.setPassword(password.toCharArray(), nonce); password = ""; repeat = "" },
        enabled = !state.busy && password.length >= 10 && password == repeat,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-save-password")) { Text("Guardar contraseña") }
    if (skippable) TextButton(onClick = model::skipPassword, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Ahora no") }
}

@Composable
private fun SignedIn(state: AccountScreenState, flows: AccountFlows) {
    val model = flows.model
    val account = state.account as AccountUiState.Authenticated
    var changePassword by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    Button(onClick = model::syncNow, enabled = !state.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-sync")) {
        Text(if (state.busy) "Trabajando…" else "Sincronizar ahora")
    }
    if ((account.conflicts ?: 0) > 0) OutlinedButton(onClick = flows.onConflicts, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-conflicts")) {
        Text("Resolver conflictos (${account.conflicts})")
    }
    if (state.reviewRequired) OutlinedButton(onClick = flows.onReview, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-review")) {
        Text("Revisar la copia restaurada")
    }
    OutlinedButton(onClick = flows.onLink, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-link")) { Text("Añadir a la cuenta los datos sin cuenta") }
    Text("Las bajas médicas se quedan solo en este dispositivo y no se envían a tu cuenta.", style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("account-sick-note"))
    HorizontalDivider()
    if (changePassword) ChoosePassword(state, model, skippable = false)
    else TextButton(onClick = { changePassword = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-change-password")) { Text("Cambiar la contraseña") }

    val pending = state.confirmRemoval
    if (pending != null) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Hay ${pending.pendingChanges} cambio(s) sin enviar y ${pending.conflicts} conflicto(s) sin resolver. Si continúas, se perderán. " +
                    "Antes puedes exportar una copia en Ajustes › Copia de seguridad.", modifier = Modifier.announced())
                Button(onClick = { model.removeFromDevice(confirmLoss = true) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-remove-confirm")) { Text("Quitar los datos igualmente") }
                TextButton(onClick = model::cancelRemoval, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Cancelar") }
            }
        }
    } else OutlinedButton(onClick = { model.removeFromDevice() }, enabled = !state.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-remove")) {
        Text("Cerrar sesión y quitar los datos de este dispositivo")
    }

    if (!deleting) TextButton(onClick = { deleting = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-delete-start")) {
        Text("Eliminar la cuenta", color = MaterialTheme.colorScheme.error)
    } else {
        var email by rememberSaveable { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        var phrase by rememberSaveable { mutableStateOf("") }
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Se borrarán la cuenta y todos sus datos del servidor y de este dispositivo. No se puede deshacer. Tus datos sin cuenta se conservan.")
                field("Correo electrónico", email, { email = it }, "account-delete-email", keyboard = KeyboardType.Email)
                field("Contraseña", password, { password = it }, "account-delete-password", password = true)
                field("Escribe ELIMINAR MI CUENTA", phrase, { phrase = it }, "account-delete-phrase")
                Button(onClick = { model.deleteAccount(email, password.toCharArray()); password = "" },
                    enabled = !state.busy && email.isNotBlank() && password.isNotEmpty() && phrase.trim() == "ELIMINAR MI CUENTA",
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-delete-confirm")) { Text("Eliminar la cuenta definitivamente") }
                TextButton(onClick = { deleting = false }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Cancelar") }
            }
        }
    }
}
