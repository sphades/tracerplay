package com.tracerplay

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhoneIphone
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.TwoWheeler
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

/** One page of first-run setup. The list is built per phone: needs that do not apply are left out. */
sealed interface SetupStep {
    data object Welcome : SetupStep
    data object Iphone : SetupStep
    data object Password : SetupStep
    data class Allow(val need: Need) : SetupStep
    data object AutoLaunch : SetupStep
    data object Done : SetupStep

    companion object {
        fun all(): List<SetupStep> = buildList {
            add(Welcome); add(Iphone); add(Password)
            Need.entries.filter { it.applies }.forEach { add(Allow(it)) }
            if (Need.autoLaunchSetting) add(AutoLaunch)
            add(Done)
        }
    }
}

/** What the setup pages can read and do; the activity provides it. */
interface SetupActions {
    fun iphoneName(): String?
    fun chooseIphone()
    var password: String
    fun granted(need: Need): Boolean
    fun allow(need: Need)
    fun openAppSettings()
    /** Setup is over; [start] also starts the ride. */
    fun finish(start: Boolean)
}

/**
 * First-run setup, one thing per page. [checks] changes whenever Android may have answered (a dialog
 * closed, the rider came back from a settings page), so each page re-reads what is allowed.
 */
@Composable
fun SetupScreen(actions: SetupActions, checks: Int) {
    val steps = remember { SetupStep.all() }
    var index by rememberSaveable { mutableStateOf(0) }
    val step = steps[index]
    val next = { if (index < steps.lastIndex) index++ }
    Scaffold { inner ->
        Column(Modifier.fillMaxSize().padding(inner).safeDrawingPadding().padding(24.dp)) {
            LinearProgressIndicator(progress = { (index + 1f) / steps.size }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(32.dp))
            AnimatedContent(step, label = "setup", modifier = Modifier.weight(1f)) { s ->
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Page(s, actions, checks)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (index > 0) TextButton(onClick = { index-- }) { Text("Back") }
                Spacer(Modifier.weight(1f))
                when (step) {
                    SetupStep.Done -> {
                        TextButton(onClick = { actions.finish(start = false) }) { Text("Not now") }
                        Button(onClick = { actions.finish(start = true) }) { Text("Start") }
                    }
                    is SetupStep.Allow -> {
                        // Re-read on every answer; a granted need moves on with Next.
                        val ok = remember(checks, step) { actions.granted(step.need) }
                        if (ok) Button(onClick = next) { Text("Next") }
                        else {
                            TextButton(onClick = next) { Text("Skip") }
                            Button(onClick = { actions.allow(step.need) }) { Text("Allow") }
                        }
                    }
                    SetupStep.AutoLaunch -> {
                        TextButton(onClick = next) { Text("Done it") }
                        Button(onClick = actions::openAppSettings) { Text("Open settings") }
                    }
                    else -> Button(onClick = next) { Text(if (step == SetupStep.Welcome) "Set up" else "Next") }
                }
            }
        }
    }
}

@Composable
private fun Page(step: SetupStep, actions: SetupActions, checks: Int) {
    when (step) {
        SetupStep.Welcome -> {
            Title(Icons.Rounded.TwoWheeler, "CarPlay on your Yamaha dash")
            Body("TracerPlay shows your iPhone's CarPlay on the dash of a Yamaha with the smartphone link (Tracer 9 GT and others that work with Garmin Motorize). This phone sits on the bike between the iPhone and the dash.")
            Body("Setup takes about two minutes: choose the iPhone, enter the bike's Wi-Fi password, and allow what Android asks. After that the bike starts and stops everything.")
        }
        SetupStep.Iphone -> {
            val name = remember(checks) { actions.iphoneName() }
            Title(Icons.Rounded.PhoneIphone, "Choose your iPhone")
            Body("Pair the iPhone with this phone in Android's Bluetooth settings first. On the iPhone, keep Wi-Fi and Bluetooth on and allow CarPlay when it asks the first time.")
            Status(name?.let { "Chosen: $it" }, "No iPhone chosen yet")
            Button(onClick = actions::chooseIphone) {
                Icon(Icons.Rounded.Bluetooth, null); Spacer(Modifier.size(8.dp)); Text(if (name == null) "Choose iPhone" else "Change")
            }
        }
        SetupStep.Password -> PasswordPage(actions)
        is SetupStep.Allow -> {
            val ok = remember(checks, step) { actions.granted(step.need) }
            Title(icon(step.need), step.need.title)
            Body(step.need.why)
            Body(detail(step.need))
            Status(if (ok) "Allowed" else null, if (step.need.required) "Not allowed yet" else "Not allowed (optional)")
        }
        SetupStep.AutoLaunch -> {
            Title(Icons.Rounded.RestartAlt, "Allow auto launch")
            Body("${android.os.Build.MANUFACTURER} phones stop apps from restarting in the background. Without this the ride may not start when you switch the bike on.")
            Body("In TracerPlay's settings, open Battery (or Battery usage) and turn on Allow auto launch and Allow background activity. Android cannot tell TracerPlay whether you did, so this page cannot check it.")
        }
        SetupStep.Done -> {
            Title(Icons.Rounded.CheckCircle, "Ready to ride")
            Body("Tap Start once. From then on, switching the bike on starts CarPlay on the dash, and switching it off stops it. You don't need to open the app again.")
            Body("Put this phone on the bike's USB power. The ride only waits for the bike with the CPU awake while the phone is charging.")
        }
    }
}

@Composable
private fun PasswordPage(actions: SetupActions) {
    var password by remember { mutableStateOf(actions.password) }
    var shown by remember { mutableStateOf(false) }
    Title(Icons.Rounded.Router, "The bike's Wi-Fi password")
    Body("The dash makes its own Wi-Fi network, named LB# followed by numbers. TracerPlay joins it by itself whenever the bike is on, so it needs the password once.")
    Body("To find it: switch the bike on and open the dash's menu for the smartphone connection (where Garmin Motorize is paired). The dash shows the network name and its password there. Your owner's manual has the exact menu for your model.")
    OutlinedTextField(
        value = password,
        onValueChange = { password = it; actions.password = it },
        label = { Text("Password") },
        leadingIcon = { Icon(Icons.Rounded.Key, null) },
        trailingIcon = {
            IconButton(onClick = { shown = !shown }) {
                Icon(if (shown) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (shown) "Hide password" else "Show password")
            }
        },
        visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Body("The first time the phone joins, Android may ask to allow the connection. Tap Allow (or Connect) so later joins need no tap.")
}

private fun icon(need: Need): ImageVector = when (need) {
    Need.Location, Need.BackgroundLocation -> Icons.Rounded.LocationOn
    Need.Nearby -> Icons.Rounded.Bluetooth
    Need.LocalNetwork -> Icons.Rounded.Router
    Need.Notifications -> Icons.Rounded.Notifications
    Need.Overlay -> Icons.Rounded.Layers
    Need.Battery -> Icons.Rounded.BatteryChargingFull
}

/** What the rider will see after tapping Allow, and what to pick. */
private fun detail(need: Need): String = when (need) {
    Need.Location -> "Android asks next. Choose \"While using the app\" and keep Precise location on."
    Need.Nearby -> "Android asks next. Choose Allow."
    Need.LocalNetwork -> "Android asks next. Choose Allow."
    Need.Notifications -> "Android asks next. The notification is how you can tell the ride is waiting for the bike."
    Need.BackgroundLocation -> "Android opens the location settings for TracerPlay. Choose \"Allow all the time\", then come back."
    Need.Overlay -> "Android opens \"Display over other apps\". Turn it on for TracerPlay, then come back."
    Need.Battery -> "Android asks to let TracerPlay always run in the background. Choose Allow. This turns battery optimisation off for TracerPlay only, so the phone doesn't pause it while it waits for the bike."
}

@Composable
private fun Title(icon: ImageVector, text: String) {
    Icon(icon, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
    Text(text, style = MaterialTheme.typography.headlineSmall)
}

@Composable
private fun Body(text: String) = Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Status(ok: String?, missing: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(if (ok != null) Icons.Rounded.CheckCircle else Icons.Rounded.Lock, null,
            tint = if (ok != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.size(8.dp))
        Text(ok ?: missing, style = MaterialTheme.typography.titleMedium)
    }
}
