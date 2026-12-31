package com.rfwatch.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.rfwatch.app.monitor.MonitorAction
import com.rfwatch.app.monitor.MonitorControl
import com.rfwatch.app.monitor.MonitorService
import com.rfwatch.app.monitor.monitorControl
import com.rfwatch.app.monitor.monitorProblem
import com.rfwatch.app.scan.BleScanState
import com.rfwatch.app.ui.RfWatchViewModel
import com.rfwatch.app.ui.screens.CellScreen
import com.rfwatch.app.ui.screens.DevicesScreen
import com.rfwatch.app.ui.screens.EventLogScreen
import com.rfwatch.app.ui.screens.MapScreen
import com.rfwatch.app.ui.screens.MoreScreen
import com.rfwatch.app.ui.screens.RadarScreen
import com.rfwatch.app.ui.screens.RoomSweepScreen
import com.rfwatch.app.ui.screens.SettingsScreen
import com.rfwatch.app.ui.screens.SweepScreen
import com.rfwatch.app.ui.theme.RfWatchTheme
import com.rfwatch.app.ui.theme.ConsoleBackground
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.ConsoleText
import com.rfwatch.app.ui.theme.OkGreen
import com.rfwatch.app.ui.theme.WarnAmber

private enum class Tab(val label: String, val primary: Boolean = false) {
    RADAR("Radar", true), DEVICES("Devices", true), SWEEP("Find", true), MAP("Map", true), MORE("Protect", true),
    CELL("Cell tower check"), ROOM("Room sweep"), LOG("Event log"), SETTINGS("Settings"), SKIMMER("Skimmer check"),
    STALKERWARE("Stalkerware check"), CAR("Car check"), CAMERA_FINDER("Hidden camera finder"), ULTRASONIC("Ultrasonic beacon check"),
    MAG_SWEEP("Magnetic field sweep"), RF_ENV("Radio env & GPS"),
    HOME("Home watch"), DISCREET("Discreet mode")
}

/**
 * Screen history so the system Back button behaves: a tool returns to whatever opened it,
 * a cross-link (Details → Map) returns to where you were, any other tab returns to Radar,
 * and Back on Radar leaves the app. Bottom-bar taps start fresh from that tab.
 */
private class TabNav {
    var current by mutableStateOf(Tab.RADAR)
        private set
    private val stack = androidx.compose.runtime.mutableStateListOf<Tab>()

    /** In-app navigation (tools, cross-links): remember where we came from. */
    operator fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>): Tab = current
    operator fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Tab) {
        if (value == current) return
        stack.remove(value) // no loops: revisiting a screen trims it from history
        stack.add(current)
        if (stack.size > 12) stack.removeAt(0)
        current = value
    }

    /** Bottom-bar tap: that tab becomes the root. */
    fun select(tab: Tab) { stack.clear(); current = tab }

    val canGoBack: Boolean get() = stack.isNotEmpty() || current != Tab.RADAR
    fun back() { current = if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) else Tab.RADAR }

    /** The bottom-bar item to highlight: this tab, or the tab a tool was opened from. */
    val highlighted: Tab get() = if (current.primary) current else stack.lastOrNull { it.primary } ?: Tab.MORE
    /** Where Back goes, for the tool header ("← Protect"). */
    val backLabel: String get() = (stack.lastOrNull() ?: Tab.RADAR).label
}

/**
 * Decides whether coming back to the app must lock it. Times are from a clock that counts sleep and
 * can't be set by the user. A configuration change (rotation) is not an exit unless it takes too long.
 */
internal class LeaveTimer(private val relockAfterMs: Long) {
    private var stoppedAtMs: Long? = null
    private var configChange = false

    fun onStop(nowMs: Long, configChange: Boolean) {
        stoppedAtMs = nowMs
        this.configChange = configChange
    }

    /** True if the app must lock now. */
    fun onStart(nowMs: Long, lockOnEveryExit: Boolean): Boolean {
        val away = nowMs - (stoppedAtMs ?: return false)
        stoppedAtMs = null
        return away < 0 || away > relockAfterMs || (lockOnEveryExit && !configChange)
    }
}

/**
 * State kept across rotation and relock. Memory only and never saved: when the process dies or the
 * activity finishes it is gone, so the next start is locked again.
 */
private class Session(startLocked: Boolean) : androidx.lifecycle.ViewModel() {
    /** Discreet-mode lock: true while the calculator lock screen is shown. */
    val locked = mutableStateOf(startLocked)
    val leaveTimer = LeaveTimer(relockAfterMs = 30_000L)
    val tabNav = TabNav()
    var permissionsAsked = false
    /** The last "open Devices" request acted on, so rebuilding the screen doesn't repeat it. */
    var handledDevicesRequest = 0L
}

class MainActivity : androidx.fragment.app.FragmentActivity() {

    private val session: Session by viewModels {
        viewModelFactory { initializer { Session(com.rfwatch.app.discreet.Discreet.lockEnabled(this@MainActivity)) } }
    }
    private val locked get() = session.locked
    private val monitorChoice get() = (application as RfWatchApp).container.monitorChoice
    private var shakeListener: android.hardware.SensorEventListener? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applySecureFlag()
        // After rotation, or when reopened from Recents, this is an old intent and not a new tap.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) readStartRequest(intent)

        val repo = (application as RfWatchApp).container.repository

        setContent {
            RfWatchTheme {
                if (locked.value) {
                    val discreet = com.rfwatch.app.discreet.Discreet
                    val credential = discreet.biometricLock(this@MainActivity)
                    androidx.compose.runtime.LaunchedEffect(Unit) {
                        if (!discreet.hasPin(this@MainActivity) && credential) promptDeviceCredential()
                    }
                    // Targeting Android 15+ draws under the system bars. The lock screen has no Scaffold,
                    // so pad it here or its bottom keys (= unlocks) sit under the navigation bar.
                    Box(Modifier.fillMaxSize().background(LOCK_BACKGROUND).safeDrawingPadding()) {
                        com.rfwatch.app.ui.CalculatorLockScreen(
                            checkPin = { discreet.verifyPin(this@MainActivity, it) },
                            // The PIN is checked in the background: if the app was left meanwhile, it stays locked.
                            onUnlocked = { if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) locked.value = false },
                            onBiometric = if (credential) ({ promptDeviceCredential() }) else null,
                        )
                    }
                } else {
                val vm: RfWatchViewModel = viewModel(factory = RfWatchViewModel.Factory(repo, applicationContext))
                val spyware: com.rfwatch.app.ui.screens.spyware.SpywareViewModel =
                    viewModel(factory = com.rfwatch.app.ui.screens.spyware.SpywareViewModel.Factory({ (application as RfWatchApp).container.spyware.looks }) { (application as RfWatchApp).container.spyware.parts })

                var mayMonitor by remember { mutableStateOf(mayMonitorNow()) }
                var mayScanBluetooth by remember { mutableStateOf(mayScanBluetoothNow()) }
                var alertsHidden by remember { mutableStateOf(notificationsHidden()) }
                var permissionsAnswered by remember { mutableStateOf(session.permissionsAsked) }
                val permLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions()
                ) {
                    permissionsAnswered = true
                    mayMonitor = mayMonitorNow()
                    mayScanBluetooth = mayScanBluetoothNow()
                    alertsHidden = notificationsHidden()
                    if (mayMonitor && monitorChoice.mayAutoStart) MonitorService.start(this)
                }

                LaunchedEffect(Unit) {
                    // Runs again after every unlock and rotation: ask once, then just resume monitoring
                    // unless the user stopped it.
                    if (!session.permissionsAsked) {
                        session.permissionsAsked = true
                        permLauncher.launch(runtimePermissions(Build.VERSION.SDK_INT).toTypedArray())
                    } else if (monitorChoice.mayAutoStart && mayMonitorNow()) MonitorService.start(this@MainActivity)
                }

                val tabNav = session.tabNav
                var tab by tabNav
                androidx.activity.compose.BackHandler(enabled = tabNav.canGoBack) { tabNav.back() }
                // Cross-screen device links (Details / Locate / Hunt / Map) switch tabs here;
                // the target screen selects the device and consumes the request.
                val deviceNav by vm.deviceNav.collectAsState()
                val devicesRequest by vm.devicesRequest.collectAsState()
                LaunchedEffect(devicesRequest) {
                    // 0 means none, or already consumed by the Devices screen.
                    if (devicesRequest != 0L && devicesRequest != session.handledDevicesRequest) {
                        session.handledDevicesRequest = devicesRequest
                        tab = Tab.DEVICES
                    }
                }
                LaunchedEffect(deviceNav) {
                    val nav = deviceNav ?: return@LaunchedEffect
                    tab = when (nav.dest) {
                        com.rfwatch.app.ui.DeviceDest.DETAILS -> Tab.DEVICES
                        com.rfwatch.app.ui.DeviceDest.LOCATE -> Tab.RADAR
                        com.rfwatch.app.ui.DeviceDest.HUNT -> Tab.SWEEP
                        com.rfwatch.app.ui.DeviceDest.MAP -> Tab.MAP
                    }
                    // Hunt is carried by huntRequest (SweepScreen already consumes it).
                    if (nav.dest == com.rfwatch.app.ui.DeviceDest.HUNT) vm.consumeNav(nav)
                }
                var locationEnabled by remember { mutableStateOf(isLocationEnabled()) }
                val lifecycleOwner = LocalLifecycleOwner.current
                LaunchedEffect(lifecycleOwner) {
                    lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { vm.recheckHistory() }
                }
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            locationEnabled = isLocationEnabled()
                            // Location was allowed in system settings after being refused here.
                            val allowed = mayMonitorNow()
                            if (allowed && !mayMonitor && monitorChoice.mayAutoStart) MonitorService.start(this@MainActivity)
                            mayMonitor = allowed
                            mayScanBluetooth = mayScanBluetoothNow()
                            alertsHidden = notificationsHidden()
                        }
                    }
                    // The Location switch in quick settings doesn't pause the activity.
                    val locationSwitch = object : BroadcastReceiver() {
                        override fun onReceive(context: Context?, intent: Intent?) { locationEnabled = isLocationEnabled() }
                    }
                    androidx.core.content.ContextCompat.registerReceiver(
                        this@MainActivity, locationSwitch,
                        IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION).apply { addAction(LocationManager.MODE_CHANGED_ACTION) },
                        androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
                    )
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                        unregisterReceiver(locationSwitch)
                    }
                }

                var radarFull by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
                LaunchedEffect(tab) { if (tab != Tab.RADAR) radarFull = false }
                val full = radarFull && tab == Tab.RADAR
                // Scaffold and NavigationBar handle the system bars; in landscape the camera cutout needs its own padding.
                Box(
                    Modifier.fillMaxSize().background(ConsoleBackground)
                        .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)),
                ) {
                Scaffold(
                    containerColor = ConsoleBackground,
                    bottomBar = {
                        if (!full) NavigationBar(
                            containerColor = ConsolePanel,
                            contentColor = ConsoleText,
                            tonalElevation = 0.dp,
                        ) {
                            val items = listOf(
                                Tab.RADAR to Icons.Filled.LocationOn,
                                Tab.DEVICES to Icons.Filled.List,
                                Tab.SWEEP to Icons.Filled.Search,
                                Tab.MAP to Icons.Filled.Place,
                                Tab.MORE to Icons.Filled.Shield,
                            )
                            items.forEach { (t, icon) ->
                                NavigationBarItem(
                                    selected = tabNav.highlighted == t,
                                    onClick = { tabNav.select(t) },
                                    icon = { Icon(icon, contentDescription = t.label) },
                                    label = { Text(t.label, maxLines = 1) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = OkGreen,
                                        selectedTextColor = OkGreen,
                                        indicatorColor = OkGreen.copy(alpha = 0.14f),
                                        unselectedIconColor = ConsoleMuted,
                                        unselectedTextColor = ConsoleMuted,
                                    ),
                                )
                            }
                        }
                    }
                ) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding)) {
                        if (tab.primary && tab != Tab.MAP && !full) {
                            Surface(
                                color = ConsoleBackground,
                                border = androidx.compose.foundation.BorderStroke(1.dp, ConsoleOutline.copy(alpha = 0.7f)),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        Text("RF//WATCH", style = MaterialTheme.typography.labelSmall, color = OkGreen)
                                        Text("FIELD CONSOLE", style = MaterialTheme.typography.labelSmall, color = ConsoleMuted)
                                    }
                                    val scanning by MonitorService.running.collectAsState()
                                    val bleState by vm.bleScanState.collectAsState()
                                    val problem = scanProblem(scanning, locationEnabled, mayScanBluetooth, bleState)
                                    val badgeColor = if (problem == null) OkGreen else WarnAmber
                                    Surface(
                                        color = badgeColor.copy(alpha = 0.1f),
                                        shape = androidx.compose.foundation.shape.RoundedCornerShape(50),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, badgeColor.copy(alpha = 0.35f)),
                                    ) {
                                        Text(
                                            if (problem == null) "●  PASSIVE RX" else "○  $problem",
                                            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = badgeColor,
                                        )
                                    }
                                }
                            }
                        }
                        if (tab == Tab.RADAR && !full) {
                            val running by MonitorService.running.collectAsState()
                            val bleState by vm.bleScanState.collectAsState()
                            val lasting by repo.scanProblem.collectAsState()
                            val wanted by monitorChoice.state.collectAsState()
                            MonitorControlCard(
                                monitorControl(running, wanted, mayMonitor, monitorProblem(locationEnabled, mayScanBluetooth, bleState), lasting),
                                onAction = { action ->
                                    when (action) {
                                        MonitorAction.START -> {
                                            monitorChoice.startRequested()
                                            if (monitorChoice.takeStartRequest()) MonitorService.start(this@MainActivity)
                                        }
                                        MonitorAction.STOP -> {
                                            monitorChoice.stoppedByUser() // before the stop, so the app cannot restart it
                                            MonitorService.stop(this@MainActivity)
                                        }
                                        MonitorAction.ALLOW_LOCATION -> com.rfwatch.app.ui.openAppSettings(this@MainActivity)
                                    }
                                },
                                onKeepOff = {
                                    monitorChoice.stoppedByUser()
                                    MonitorService.hideOff(this@MainActivity)
                                },
                            )
                        }
                        // The full screen radar says these in one line of its own.
                        if (full) Unit
                        else if (permissionsAnswered && !mayMonitor) {
                            // On Radar the control above says it, with the same button.
                            if (tab != Tab.RADAR) LocationNotice(
                                title = "Not scanning: precise location isn't allowed",
                                text = "Android hides nearby Bluetooth and Wi-Fi devices without it, so nothing is being checked and no alerts " +
                                    "will appear. In Permissions, set Location to \"While using the app\" with precise location on.",
                                button = "Settings",
                            ) {
                                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null)))
                            }
                        } else if (!locationEnabled) {
                            LocationNotice(
                                title = "Location is off",
                                text = "While it is off, Android hides nearby Bluetooth and Wi-Fi devices from this app, so they can't be " +
                                    "checked and no tracker alerts will appear.",
                                button = "Enable",
                            ) {
                                startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                            }
                        } else if (permissionsAnswered && !mayScanBluetooth) {
                            LocationNotice(
                                title = "Bluetooth isn't being checked",
                                text = "Trackers and other Bluetooth devices can't be found without the \"Nearby devices\" permission, so no " +
                                    "Bluetooth tracker alerts will appear. Other checks can still run.",
                                button = "Settings",
                            ) {
                                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null)))
                            }
                        } else if (permissionsAnswered && alertsHidden && tab == Tab.RADAR) {
                            LocationNotice(
                                title = "Notifications are off",
                                text = "Scanning still works, but Android won't show any alerts. Some appear as a banner while this app is open. " +
                                    "Alerts about trackers or devices travelling with you don't: check Radar and the event log for those.",
                                button = "Settings",
                            ) {
                                startActivity(
                                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
                                )
                            }
                        }
                        val historyProblems by vm.historyProblems.collectAsState()
                        if (!full) historyProblems.forEach { LocationNotice(title = it.title, text = it.text) }
                        if (!tab.primary && tab != Tab.STALKERWARE) ToolHeader(tab.label, tabNav.backLabel) { tabNav.back() }
                        Box(Modifier.fillMaxWidth().weight(1f)) {
                            val contentModifier = Modifier.fillMaxSize()
                            when (tab) {
                                Tab.RADAR -> {
                                    val running by MonitorService.running.collectAsState()
                                    val bleState by vm.bleScanState.collectAsState()
                                    val lasting by repo.scanProblem.collectAsState()
                                    val problem = listOfNotNull(
                                        scanProblem(running, locationEnabled, mayScanBluetooth, bleState),
                                        lasting,
                                        "Notifications are off".takeIf { permissionsAnswered && alertsHidden },
                                    ) + historyProblems.map { it.title }
                                    RadarScreen(vm, contentModifier, full, problem.joinToString(" · ").ifEmpty { null }) { radarFull = it }
                                }
                                Tab.DEVICES -> DevicesScreen(vm, contentModifier, onRoom = { tab = Tab.ROOM })
                                Tab.SWEEP -> SweepScreen(vm, contentModifier)
                                Tab.CELL -> CellScreen(vm, contentModifier)
                                Tab.ROOM -> RoomSweepScreen(vm, contentModifier)
                                Tab.MAP -> MapScreen(vm, contentModifier)
                                Tab.LOG -> EventLogScreen(vm, contentModifier)
                                Tab.SETTINGS -> SettingsScreen(contentModifier, onExport = { vm.requestReport(null) })
                                Tab.SKIMMER -> com.rfwatch.app.ui.screens.SkimmerScreen(contentModifier)
                                Tab.STALKERWARE -> com.rfwatch.app.ui.screens.spyware.SpywareTab(spyware, ::hideNow, { tabNav.back() }, contentModifier, tabNav.backLabel)
                                Tab.CAMERA_FINDER -> com.rfwatch.app.ui.screens.CameraFinderScreen(vm, contentModifier)
                                Tab.ULTRASONIC -> com.rfwatch.app.ui.screens.UltrasonicScreen(vm, contentModifier)
                                Tab.MAG_SWEEP -> com.rfwatch.app.ui.screens.MagSweepScreen(vm, contentModifier)
                                Tab.RF_ENV -> com.rfwatch.app.ui.screens.RfEnvScreen(vm, contentModifier)
                                Tab.CAR -> com.rfwatch.app.ui.screens.CarSweepScreen(vm, contentModifier) { id -> vm.huntRequest.value = id; tab = Tab.SWEEP }
                                Tab.HOME -> com.rfwatch.app.ui.screens.HomeWatchScreen(contentModifier)
                                Tab.DISCREET -> com.rfwatch.app.ui.screens.DiscreetScreen(contentModifier)
                                Tab.MORE -> com.rfwatch.app.ui.screens.ProtectHub(vm, contentModifier) { dest ->
                                    tab = when (dest) {
                                        com.rfwatch.app.ui.screens.HubDest.STALKERWARE -> Tab.STALKERWARE
                                        com.rfwatch.app.ui.screens.HubDest.CAMERA_FINDER -> Tab.CAMERA_FINDER
                                        com.rfwatch.app.ui.screens.HubDest.ROOM -> Tab.ROOM
                                        com.rfwatch.app.ui.screens.HubDest.SKIMMER -> Tab.SKIMMER
                                        com.rfwatch.app.ui.screens.HubDest.CAR -> Tab.CAR
                                        com.rfwatch.app.ui.screens.HubDest.CELL -> Tab.CELL
                                        com.rfwatch.app.ui.screens.HubDest.LOG -> Tab.LOG
                                        com.rfwatch.app.ui.screens.HubDest.SETTINGS -> Tab.SETTINGS
                                        com.rfwatch.app.ui.screens.HubDest.ULTRASONIC -> Tab.ULTRASONIC
                                        com.rfwatch.app.ui.screens.HubDest.MAG_SWEEP -> Tab.MAG_SWEEP
                                        com.rfwatch.app.ui.screens.HubDest.RF_ENV -> Tab.RF_ENV
                                        com.rfwatch.app.ui.screens.HubDest.HOME -> Tab.HOME
                                        com.rfwatch.app.ui.screens.HubDest.DISCREET -> Tab.DISCREET
                                    }
                                }
                            }
                        }
                    }
                }
                    val reportRequest by vm.reportRequest.collectAsState()
                    val reportBusy by vm.reportBusy.collectAsState()
                    reportRequest?.let { request ->
                        com.rfwatch.app.ui.screens.ReportWarning(
                            oneDevice = request.deviceId != null,
                            onMake = { vm.makeReport(::openReport) },
                            onCancel = vm::cancelReport,
                        )
                    }
                    if (reportBusy) com.rfwatch.app.ui.screens.MakingReport()
                    val readyReport by vm.readyReport.collectAsState()
                    if (readyReport != null) ReportReady(onShare = { vm.takeReadyReport()?.let(::startActivity) }, onDrop = { vm.takeReadyReport() })
                    com.rfwatch.app.ui.AlertFlashOverlay((application as RfWatchApp).container.alertManager.flashes)
                }
                            }
            }
        }
    }

    /** False if it can't be shown now: from the background the share sheet would open over other apps or the lock. */
    private fun openReport(intent: Intent): Boolean {
        if (isFinishing || !mayOpenReport(lifecycle.currentState, locked.value)) return false
        startActivity(intent)
        return true
    }

    private fun isLocationEnabled(): Boolean {
        val manager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            manager.isLocationEnabled
        } else {
            Settings.Secure.getInt(
                contentResolver,
                Settings.Secure.LOCATION_MODE,
                Settings.Secure.LOCATION_MODE_OFF,
            ) != Settings.Secure.LOCATION_MODE_OFF
        }
    }

    override fun onStart() {
        super.onStart()
        val d = com.rfwatch.app.discreet.Discreet
        val due = session.leaveTimer.onStart(android.os.SystemClock.elapsedRealtime(), lockOnEveryExit = d.isDisguised(this))
        if (due && d.lockEnabled(this)) locked.value = true
        // The phone's screen lock was the only way in and has been removed: open, as a fresh start would.
        val phoneSecure = (getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isDeviceSecure
        if (locked.value && !d.hasPin(this) && !phoneSecure) locked.value = false
        applySecureFlag()
    }

    override fun onStop() {
        super.onStop()
        session.leaveTimer.onStop(android.os.SystemClock.elapsedRealtime(), configChange = isChangingConfigurations)
    }

    override fun onResume() {
        super.onResume()
        // From here, not onCreate: Android 14+ allows a location service only once the app is on screen.
        // This starts monitoring even while locked, but never unlocks.
        if (monitorChoice.takeStartRequest() && mayMonitorNow()) MonitorService.start(this)
        if (!com.rfwatch.app.discreet.Discreet.shakeToHide(this)) return
        val sm = getSystemService(Context.SENSOR_SERVICE) as android.hardware.SensorManager
        val accel = sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER) ?: return
        var lastSpikeMs = 0L
        val listener = object : android.hardware.SensorEventListener {
            override fun onSensorChanged(e: android.hardware.SensorEvent) {
                val g = kotlin.math.sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]) / 9.81f
                if (g < SHAKE_G) return
                val now = System.currentTimeMillis()
                if (now - lastSpikeMs in 120..800) hideNow() else lastSpikeMs = now
            }
            override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) = Unit
        }
        sm.registerListener(listener, accel, android.hardware.SensorManager.SENSOR_DELAY_GAME)
        shakeListener = listener
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readStartRequest(intent)
    }

    /** Any app can open this activity, so only an intent with our own key counts as the user's start. */
    private fun readStartRequest(intent: Intent) {
        // Reading extras from another app can throw on malformed data.
        val key = runCatching { intent.getStringExtra(EXTRA_START_KEY) }.getOrNull() ?: return
        if (key == startKey(this)) monitorChoice.startRequested()
    }

    override fun onPause() {
        super.onPause()
        shakeListener?.let { (getSystemService(Context.SENSOR_SERVICE) as android.hardware.SensorManager).unregisterListener(it) }
        shakeListener = null
    }

    /** Shake-to-hide: lock and remove the app from Recents immediately. */
    private fun hideNow() {
        if (com.rfwatch.app.discreet.Discreet.lockEnabled(this)) locked.value = true
        finishAndRemoveTask()
    }

    /** Block screenshots and Recents thumbnails while a lock, the disguise or neutral notifications are on. */
    private fun applySecureFlag() {
        val d = com.rfwatch.app.discreet.Discreet
        d.nameInRecents(this)
        if (d.isDisguised(this) || d.neutralNotifications(this) || d.lockEnabled(this)) {
            window.setFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE, android.view.WindowManager.LayoutParams.FLAG_SECURE)
        } else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    }

    /** Unlock with the phone's own PIN / pattern / password (or fingerprint where present). */
    private fun promptDeviceCredential() {
        val auth = androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK or
            androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (androidx.biometric.BiometricManager.from(this).canAuthenticate(auth) != androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS) return
        val prompt = androidx.biometric.BiometricPrompt(
            this, androidx.core.content.ContextCompat.getMainExecutor(this),
            object : androidx.biometric.BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: androidx.biometric.BiometricPrompt.AuthenticationResult) { locked.value = false }
            },
        )
        prompt.authenticate(
            androidx.biometric.BiometricPrompt.PromptInfo.Builder().setTitle("Unlock").setAllowedAuthenticators(auth).build(),
        )
    }

    companion object {
        private const val EXTRA_START_KEY = "com.rfwatch.app.START_KEY"
        private const val PREF_START_KEY = "monitoring_start_key"

        /** Opens the app and starts monitoring, for the tile and the "off" notification. */
        internal fun startMonitoringIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(EXTRA_START_KEY, startKey(context))

        /** A secret of this installation. Saved, because a notification outlives the process that posted it. */
        private fun startKey(context: Context): String {
            val prefs = context.getSharedPreferences("rfwatch_settings", MODE_PRIVATE)
            return prefs.getString(PREF_START_KEY, null)
                ?: java.util.UUID.randomUUID().toString().also { prefs.edit().putString(PREF_START_KEY, it).apply() }
        }

        private const val SHAKE_G = 2.6f
        /** Same colour as the calculator lock screen, so the inset area doesn't show as a band. */
        private val LOCK_BACKGROUND = androidx.compose.ui.graphics.Color(0xFF1C1C1E)
    }

    /** Refused, or switched off later in system settings: alerts are then dropped without a word. */
    private fun notificationsHidden() = !androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled()

    private fun mayScanBluetoothNow() = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun mayMonitorNow() = canMonitor {
        checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }
}

/** Whether a finished report may open its share sheet by itself. Only in front: while the app is being left it is still started for a moment. */
internal fun mayOpenReport(state: Lifecycle.State, locked: Boolean): Boolean = !locked && state == Lifecycle.State.RESUMED

/** Why nearby Bluetooth devices aren't being checked, in badge wording, or null when they are. */
internal fun scanProblem(running: Boolean, locationOn: Boolean, bluetoothAllowed: Boolean, ble: BleScanState): String? = when {
    !running -> "NOT SCANNING"
    !locationOn -> "LOCATION OFF"
    !bluetoothAllowed -> "NO BLUETOOTH SCAN"
    ble == BleScanState.BLUETOOTH_OFF -> "BLUETOOTH OFF"
    ble != BleScanState.SCANNING -> "NO BLUETOOTH SCAN"
    else -> null
}

/** Runtime permissions to ask for on Android API level [sdk]. */
internal fun runtimePermissions(sdk: Int): List<String> = buildList {
    // Android 12+ can ignore a request for precise location that doesn't also ask for approximate.
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    add(Manifest.permission.ACCESS_COARSE_LOCATION)
    add(Manifest.permission.READ_PHONE_STATE)
    if (sdk >= Build.VERSION_CODES.S) {
        add(Manifest.permission.BLUETOOTH_SCAN)
        add(Manifest.permission.BLUETOOTH_CONNECT)
    }
    if (sdk >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.NEARBY_WIFI_DEVICES)
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
}

/**
 * Whether monitoring can hear anything. Android gives BLE, Wi-Fi and cell results only to apps with
 * precise location; with less, the service would stop at once or run without finding anything.
 */
internal fun canMonitor(isGranted: (String) -> Boolean): Boolean = isGranted(Manifest.permission.ACCESS_FINE_LOCATION)

/** Offers a report that was finished while the app was away or locked. A tap beside it doesn't lose the report. */
@androidx.compose.runtime.Composable
private fun ReportReady(onShare: () -> Unit, onDrop: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Your report is ready") },
        text = { Text("Nothing has been sent. Tap Share to choose where it goes.") },
        confirmButton = { TextButton(onClick = onShare) { Text("Share") } },
        dismissButton = { TextButton(onClick = onDrop) { Text("Don't share") } },
    )
}

@androidx.compose.runtime.Composable
private fun LocationNotice(title: String, text: String, button: String? = null, onClick: () -> Unit = {}) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (button != null) Button(onClick = onClick) { Text(button) }
        }
    }
}

/** The one place in the app to start and stop monitoring; says plainly when nothing is being watched. */
@androidx.compose.runtime.Composable
private fun MonitorControlCard(state: MonitorControl, onAction: (MonitorAction) -> Unit, onKeepOff: () -> Unit) {
    val accent = if (state.warn) WarnAmber else OkGreen
    Surface(
        color = accent.copy(alpha = 0.08f),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(state.title, style = MaterialTheme.typography.titleSmall, color = accent)
                Text(state.text, style = MaterialTheme.typography.bodySmall, color = ConsoleText)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                when (state.action) {
                    MonitorAction.START -> Button(onClick = { onAction(state.action) }) { Text("Start") }
                    MonitorAction.STOP -> androidx.compose.material3.OutlinedButton(onClick = { onAction(state.action) }) { Text("Stop") }
                    MonitorAction.ALLOW_LOCATION -> Button(onClick = { onAction(state.action) }) { Text("Settings") }
                }
                if (state.offerKeepOff) androidx.compose.material3.TextButton(onClick = onKeepOff) { Text("Keep off", color = ConsoleMuted) }
            }
        }
    }
}

/** Title bar for tool screens opened from Protect / Devices / Car check: where Back goes, and what this is. */
@androidx.compose.runtime.Composable
private fun ToolHeader(title: String, backTo: String, onBack: () -> Unit) {
    Surface(color = ConsolePanel) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.TextButton(onClick = onBack) { Text("‹ $backTo", color = OkGreen) }
            Text(title, style = MaterialTheme.typography.titleMedium, color = ConsoleText, maxLines = 1,
                modifier = Modifier.padding(start = 4.dp))
        }
    }
}
