package com.tracerplay

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.PhoneIphone
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TwoWheeler
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.tracerplay.bike.Bike
import com.tracerplay.bike.BikeSettings
import com.tracerplay.bike.Phase
import com.tracerplay.bike.RideStatus
import com.tracerplay.dash.DashService
import com.tracerplay.dash.DashState
import kotlinx.coroutines.delay

/**
 * The one screen. Set up once (iPhone, the bike's Wi-Fi password, what Android must allow), then
 * Start; from then on the bike starts and stops everything. Stop is the rider's deliberate opt-out.
 */
class MainActivity : ComponentActivity() {
    private val settings by lazy { BikeSettings(this) }
    private val debuggable by lazy { applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 }

    private var ride by mutableStateOf(RideStatus())
    private var dash by mutableStateOf<DashState>(DashState.Idle)
    /** Bumped on every return to the screen and every permission answer, so the checklist re-reads Android. */
    private var checks by mutableIntStateOf(0)
    private var hint by mutableStateOf<String?>(null)
    private val ui by lazy { getSharedPreferences("ui", MODE_PRIVATE) }
    private var setupDone by mutableStateOf(false)

    private val setupActions = object : SetupActions {
        override fun iphoneName() = this@MainActivity.iphoneName()
        override fun chooseIphone() = this@MainActivity.chooseIphone()
        override var password: String
            get() = settings.wifiPassword
            set(value) { settings.wifiPassword = value }
        override fun granted(need: Need) = need.granted(this@MainActivity)
        override fun allow(need: Need) = fix(need)
        override fun openAppSettings() = startActivity(Need.appSettings(this@MainActivity))
        override fun finish(start: Boolean) {
            ui.edit().putBoolean(SETUP_DONE, true).apply()
            setupDone = true
            if (start) startRide()
        }
    }
    private var choosingIphone by mutableStateOf(false)
    private var benchHost by mutableStateOf("192.168.1.10:12345")

    private val rideListener: (RideStatus) -> Unit = { runOnUiThread { ride = it } }
    private var unobserve: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // A rider who already pressed Start (an update from before setup existed) skips it.
        setupDone = ui.getBoolean(SETUP_DONE, false) || settings.autoStart
        setContent { TracerPlayTheme { Screen() } }
        bench(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        bench(intent)
    }

    override fun onResume() {
        super.onResume()
        checks++
        // Back from a settings page Start opened: carry on with Start.
        if (startPending) continueStart()
        unobserve = DashService.observe { runOnUiThread { dash = it } }
    }

    override fun onPause() {
        Bike.removeListener(rideListener)
        unobserve?.invoke()
        super.onPause()
    }

    /** Needs already asked during this Start: each is asked once, so a refusal cannot loop. */
    private val asked = mutableSetOf<Need>()
    /** Start was tapped and waits on Android's answer or a settings page. */
    private var startPending = false

    private fun startRide() {
        // The ride starts once the permissions are settled: CarPlay's screen would cover Android's prompts.
        asked.clear()
        startPending = true
        continueStart()
    }

    /** Asks the next missing need, or starts the ride when nothing is left to ask. A refusal still starts it; the checklist says what is missing. */
    private fun continueStart() {
        val next = Need.missing(this).firstOrNull { it !in asked }
        if (next == null) {
            startPending = false
            hint = null
            Bike.start(this)
            return
        }
        asked += next
        ask(next)
    }

    private fun ask(need: Need) {
        hint = "${need.title}: ${need.why}"
        need.settingsPage(this)?.let { startActivity(it); return }
        requestPermissions(need.permissions.toTypedArray(), REQUEST_NEED)
    }

    /** A checklist row tapped: ask again, or open the app's settings once Android stops showing its dialog. */
    private fun fix(need: Need) {
        val blocked = need.permissions.isNotEmpty() && need in refused &&
            need.permissions.none { shouldShowRequestPermissionRationale(it) }
        if (blocked) startActivity(Need.appSettings(this)) else ask(need)
    }

    /** Needs whose dialog was answered "Don't allow" in this screen's life. */
    private val refused = mutableSetOf<Need>()

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        checks++
        Need.entries.filter { n -> n.permissions.any { it in permissions } && !n.granted(this) }.forEach { refused += it }
        if (requestCode == REQUEST_NEED && startPending) continueStart()
        if (requestCode == REQUEST_BLUETOOTH && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) choosingIphone = true
    }

    private fun stopRide() {
        startPending = false
        Bike.stop(this)
        CarPlay.stop()
    }

    private fun pairedPhones(): List<Pair<String, String>> =
        getSystemService(BluetoothManager::class.java).adapter?.bondedDevices.orEmpty()
            .map { (it.name ?: it.address) to it.address }.sortedBy { it.first }

    private fun chooseIphone() {
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQUEST_BLUETOOTH)
            return
        }
        choosingIphone = true
    }

    /** The chosen iPhone's Bluetooth name, or its address when the name cannot be read. */
    private fun iphoneName(): String? {
        val address = CarPlay.lastIphone(this) ?: return null
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return address
        return pairedPhones().firstOrNull { it.second == address }?.first ?: address
    }

    @Composable
    private fun Screen() {
        // The ride's listeners are a set: adding again is harmless, and catches a ride that started after the screen opened.
        LaunchedEffect(Unit) { while (true) { Bike.addListener(rideListener); delay(1_000) } }
        if (choosingIphone) IphoneDialog()
        if (!setupDone) { SetupScreen(setupActions, checks); return }
        Scaffold { inner ->
            Column(
                Modifier.fillMaxSize().padding(inner).safeDrawingPadding().verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Header()
                StatusCard()
                hint?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
                IphoneCard()
                WifiCard()
                PermissionsCard()
                if (debuggable) BenchCard()
                TextButton(onClick = { setupDone = false }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Run setup again") }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    @Composable
    private fun Header() {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
            Icon(Icons.Rounded.TwoWheeler, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column {
                Text("TracerPlay", style = MaterialTheme.typography.headlineMedium)
                Text("CarPlay on your Yamaha dash", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    @Composable
    private fun StatusCard() {
        val on = ride.phase != Phase.Off
        val (icon, headline) = when (ride.phase) {
            Phase.Off -> Icons.Rounded.PauseCircle to "Stopped"
            Phase.Joining -> Icons.Rounded.WifiFind to "Waiting for the bike"
            Phase.Dialling -> Icons.Rounded.Link to "Connecting to the dash"
            Phase.Registered -> Icons.Rounded.Cast to "Starting CarPlay"
            Phase.Streaming -> Icons.Rounded.Cast to "CarPlay is on the dash"
            Phase.Stopping -> Icons.Rounded.PauseCircle to "Stopping"
        }
        val detail = when {
            ride.phase == Phase.Off -> "Tap Start once. After that, switching the bike on starts CarPlay by itself."
            ride.detail.isNotEmpty() -> ride.detail
            else -> dashText()
        }
        Card(
            colors = CardDefaults.cardColors(
                containerColor = if (ride.phase == Phase.Streaming) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, null, Modifier.size(32.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(headline, style = MaterialTheme.typography.titleLarge)
                }
                Text(detail, style = MaterialTheme.typography.bodyMedium)
                if (on) {
                    OutlinedButton(onClick = ::stopRide, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Rounded.Stop, null, Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text("Stop")
                    }
                } else {
                    Button(onClick = ::startRide, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text("Start")
                    }
                }
            }
        }
    }

    private fun dashText(): String = when (val d = dash) {
        DashState.Idle -> "Dash not connected"
        is DashState.Connecting -> "Connecting to the dash"
        is DashState.Registered -> if (d.cable) "Dash connected by cable" else "Dash connected over Wi-Fi"
        is DashState.Streaming -> "Sending ${d.width}×${d.height} video to the dash"
        is DashState.Ended -> "Dash disconnected"
    }

    @Composable
    private fun IphoneCard() {
        val name = remember(checks, choosingIphone) { iphoneName() }
        Card {
            ListItem(
                leadingContent = { Icon(Icons.Rounded.PhoneIphone, null) },
                headlineContent = { Text(name ?: "Choose your iPhone") },
                supportingContent = { Text(if (name == null) "Pair it in Android's Bluetooth settings first" else "CarPlay connects to this iPhone") },
                trailingContent = { TextButton(onClick = ::chooseIphone) { Text(if (name == null) "Choose" else "Change") } },
                colors = ListItemDefaults.colors(containerColor = CardDefaults.cardColors().containerColor),
            )
        }
    }

    @Composable
    private fun IphoneDialog() {
        val phones = remember { pairedPhones() }
        AlertDialog(
            onDismissRequest = { choosingIphone = false },
            icon = { Icon(Icons.Rounded.PhoneIphone, null) },
            title = { Text("Which is your iPhone?") },
            text = {
                if (phones.isEmpty()) Text("No paired devices. Pair the iPhone in Android's Bluetooth settings, then come back.")
                else Column {
                    phones.forEach { (name, address) ->
                        ListItem(
                            headlineContent = { Text(name) },
                            modifier = Modifier.clickable {
                                CarPlay.chooseIphone(this@MainActivity, address, name)
                                choosingIphone = false
                                checks++
                            },
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosingIphone = false }) { Text("Cancel") } },
        )
    }

    @Composable
    private fun WifiCard() {
        var password by remember { mutableStateOf(settings.wifiPassword) }
        var ssid by remember { mutableStateOf(settings.wifiSsid) }
        var shown by remember { mutableStateOf(false) }
        var advanced by remember { mutableStateOf(settings.wifiSsid.isNotBlank()) }
        var editing by remember { mutableStateOf(settings.wifiPassword.isBlank()) }
        Card {
            ListItem(
                leadingContent = { Icon(Icons.Rounded.Wifi, null) },
                headlineContent = { Text("Bike Wi-Fi") },
                supportingContent = { Text(if (password.isBlank()) "Enter the password the dash shows" else "Password saved" + if (ssid.isNotBlank()) " for $ssid" else "") },
                trailingContent = { TextButton(onClick = { editing = !editing }) { Text(if (editing) "Done" else "Change") } },
                colors = ListItemDefaults.colors(containerColor = CardDefaults.cardColors().containerColor),
            )
            AnimatedVisibility(editing) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it; settings.wifiPassword = it },
                    label = { Text("Password") },
                    supportingText = { Text("The dash shows it on its Wi-Fi settings screen") },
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
                TextButton(onClick = { advanced = !advanced }) {
                    Text("Network name")
                    Icon(if (advanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                }
                AnimatedVisibility(advanced) {
                    OutlinedTextField(
                        value = ssid,
                        onValueChange = { ssid = it; settings.wifiSsid = it },
                        label = { Text("Network name (optional)") },
                        supportingText = { Text("Leave blank to join any Yamaha network (LB#…)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            }
        }
    }

    @Composable
    private fun PermissionsCard() {
        val missing = remember(checks) { Need.missing(this@MainActivity) }
        var open by remember { mutableStateOf(false) }
        val showAll = open || missing.any { it.required }
        Card {
            ListItem(
                leadingContent = {
                    Icon(
                        if (missing.none { it.required }) Icons.Rounded.CheckCircle else Icons.Rounded.Security, null,
                        tint = if (missing.none { it.required }) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                },
                headlineContent = { Text("Permissions") },
                supportingContent = {
                    Text(if (missing.none { it.required }) "Everything the ride needs is allowed" else "${missing.count { it.required }} still needed. Tap one to allow it.")
                },
                trailingContent = {
                    IconButton(onClick = { open = !open }) { Icon(if (showAll) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (showAll) "Hide" else "Show") }
                },
                colors = ListItemDefaults.colors(containerColor = CardDefaults.cardColors().containerColor),
                modifier = Modifier.clickable { open = !open },
            )
            AnimatedVisibility(showAll) {
                Column {
                    HorizontalDivider()
                    Need.entries.filter { it.applies }.forEach { need ->
                        val ok = need !in missing
                        NeedRow(need.title, need.why, ok, if (ok) null else ({ fix(need) }))
                    }
                    if (Need.autoLaunchSetting) {
                        NeedRow(
                            "Auto launch",
                            "${android.os.Build.MANUFACTURER} phones can block the ride from restarting. In app settings, allow auto launch and background activity.",
                            ok = null,
                        ) { startActivity(Need.appSettings(this@MainActivity)) }
                    }
                }
            }
        }
    }

    /** One checklist row; [ok] null means Android cannot tell (shown as a reminder). */
    @Composable
    private fun NeedRow(title: String, why: String, ok: Boolean?, onClick: (() -> Unit)?) {
        ListItem(
            leadingContent = {
                val (icon, tint) = when (ok) {
                    true -> Icons.Rounded.CheckCircle to MaterialTheme.colorScheme.primary
                    false -> Icons.Rounded.ErrorOutline to MaterialTheme.colorScheme.error
                    null -> Icons.Rounded.ErrorOutline to MaterialTheme.colorScheme.onSurfaceVariant
                }
                Icon(icon, null, tint = tint)
            },
            headlineContent = { Text(title) },
            supportingContent = { Text(why) },
            trailingContent = onClick?.let { { Text(if (ok == null) "Open" else "Allow", color = MaterialTheme.colorScheme.primary) } },
            colors = ListItemDefaults.colors(containerColor = CardDefaults.cardColors().containerColor),
            modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
        )
    }

    /** Debug builds only: drive the parts by hand. */
    @Composable
    private fun BenchCard() {
        var open by remember { mutableStateOf(false) }
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { open = !open }) {
                    Text("Bench (debug build)")
                    Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                }
                AnimatedVisibility(open) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = { CarPlay.start(this@MainActivity) }) { Text("Start CarPlay") }
                            OutlinedButton(onClick = { CarPlay.stop() }) { Text("Stop CarPlay") }
                        }
                        OutlinedTextField(benchHost, { benchHost = it }, label = { Text("Dash host:port") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = ::connectDash) { Text("Connect dash") }
                            OutlinedButton(onClick = { DashService.stop(this@MainActivity) }) { Text("Disconnect") }
                        }
                    }
                }
            }
        }
    }

    /**
     * Debug builds only, for the verify skill:
     * `--es dash host:port` connects the dash by hand;
     * `--es ride start|stop` with optional `--es bike_ssid`, `--es bike_host`, `--es bike_password`
     * (from the environment, never typed into a log) sets the bike's network and starts or stops the ride.
     */
    private fun bench(intent: Intent?) {
        if (intent == null || !debuggable) return
        intent.getStringExtra("bike_ssid")?.let { settings.wifiSsid = it }
        intent.getStringExtra("bike_host")?.let { settings.wifiHost = it }
        intent.getStringExtra("bike_password")?.let { settings.wifiPassword = it }
        when (intent.getStringExtra("ride")) {
            "start" -> Bike.start(this)
            "stop" -> stopRide()
        }
        intent.getStringExtra("dash")?.let { benchHost = it; connectDash() }
    }

    /** Bench entry: the dash (or the mock) at host:port, over the phone's current default network. */
    private fun connectDash() {
        val (host, port) = benchHost.trim().split(":").let { it[0] to it.getOrNull(1)?.toIntOrNull() }
        if (port == null) { hint = "Give the dash as host:port."; return }
        DashService.start(this, host, port)
    }

    private companion object {
        const val REQUEST_NEED = 3
        const val REQUEST_BLUETOOTH = 1
        const val SETUP_DONE = "setup_done"
    }
}

@Composable
private fun TracerPlayTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colors, content = content)
}
