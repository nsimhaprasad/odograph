package `in`.odograph.tracker.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import `in`.odograph.tracker.core.Fix
import `in`.odograph.tracker.core.TripStats
import `in`.odograph.tracker.data.OdographDb
import `in`.odograph.tracker.record.TripRecorderService
import `in`.odograph.tracker.ui.gauge.SpeedSpring
import `in`.odograph.tracker.ui.theme.Settings
import `in`.odograph.tracker.ui.theme.ThemeMode
import `in`.odograph.tracker.ui.theme.Palette
import `in`.odograph.tracker.ui.theme.currentHour
import `in`.odograph.tracker.ui.theme.isNight
import `in`.odograph.tracker.ui.theme.paletteFor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Tab { DRIVE, TRIPS, ROUTES, CHARGE, INSIGHTS, SETUP }

/** At or above this the car is driving, km/h, and a charge flag from MG is stale. Walking pace. */
private const val CHARGE_FOCUS_MOVING_KMH = 5.0

@Composable
fun OdographApp() {
    val ctx = LocalContext.current
    val settings = remember { Settings(ctx) }
    val gstRatePct = settings.gstRatePct

    var tab by remember { mutableStateOf(Tab.DRIVE) }
    var detailed by remember { mutableStateOf(false) }
    var direction by remember { mutableStateOf(settings.direction) }
    var themeMode by remember { mutableStateOf(settings.themeMode) }
    var showTiles by remember { mutableStateOf(true) }
    var telematics by remember { mutableStateOf(settings.telematicsEnabled) }
    var hour by remember { mutableStateOf(currentHour(settings.zone)) }

    val live by TripRecorderService.state.collectAsState()

    // Drive mode is entered by hand (the telematics does not report it). The popup asks once a
    // drive is open and the mode is still unset, unless it has been snoozed or switched off.
    val modeTick by TripRecorderService.dataChanged.collectAsState()
    var tripMode by remember { mutableStateOf<String?>(null) }
    var modeSnoozeUntil by remember { mutableStateOf(0L) }
    var askMode by remember { mutableStateOf(settings.askDriveMode) }
    var modeNow by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(live.tripId, modeTick) {
        tripMode = if (live.tripId >= 0)
            withContext(Dispatchers.IO) { OdographDb.get(ctx).dao().tripById(live.tripId)?.driveMode }
        else null
    }
    LaunchedEffect(Unit) { while (true) { delay(15_000); modeNow = System.currentTimeMillis() } }
    val spring = remember { SpeedSpring() }
    var smoothed by remember { mutableFloatStateOf(0f) }
    var route by remember { mutableStateOf<List<Pair<Double, Double>>>(emptyList()) }
    var slowestKmMps by remember { mutableStateOf(0.0) }

    val night = isNight(themeMode, hour)
    val palette = paletteFor(direction, night)
    val scope = rememberCoroutineScope()

    // One frame-paced loop drives the needle. The spring both gives it mass and filters the
    // 2-3 km/h of GNSS jitter that would otherwise make the readout twitch.
    LaunchedEffect(Unit) {
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0.016f else ((now - last) / 1_000_000_000f).coerceIn(0f, 0.1f)
                last = now
                smoothed = spring.update(mpsToKmh(live.speedMps), dt)
            }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            hour = currentHour(settings.zone)
            val id = TripRecorderService.state.value.tripId
            if (id > 0) {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val points = OdographDb.get(ctx).dao().pointsFor(id)
                        val fixes = points.map {
                            Fix(
                                it.t, it.lat, it.lon, it.speedMps, it.accuracyM,
                                it.interpolated, it.altitudeM
                            )
                        }
                        route = buildSmoothRoute(fixes)
                        slowestKmMps = TripStats.compute(fixes).slowestKmSpeedMps
                    }
                }
            }
            delay(5_000)
        }
    }

    // The MG battery tile lives on the drive screen, and a charge in progress on the charge
    // screen. While either is in view the poller may run its normal cadence; entering one also
    // asks for a fresh sample immediately. The charge screen earns the cadence while a charger is
    // plugged in, not only once it is charging, so the start of the charge lands within one poll;
    // unplugged, its history is the same whether MG is asked every two minutes or every five.
    val plug = plugState(live.batteryCharging, live.batteryPluggedIn)
    val chargeLive = chargeWantsLivePolling(plug)
    LaunchedEffect(tab, chargeLive) {
        TripRecorderService.setTelematicsScreenVisible(tab == Tab.DRIVE || (tab == Tab.CHARGE && chargeLive))
        if (tab == Tab.DRIVE || tab == Tab.CHARGE) TripRecorderService.requestTelematicsRefresh()
    }

    // The charge comes to the driver instead of waiting on a tab nobody opens: see ChargeFocus.
    // Choosing a tab by hand hands the screen back to the driver, so unplugging leaves it alone.
    var lastPlug by remember { mutableStateOf<PlugState?>(null) }
    var openedByCharge by remember { mutableStateOf(false) }
    LaunchedEffect(plug) {
        val moving = mpsToKmh(live.speedMps) >= CHARGE_FOCUS_MOVING_KMH
        when (chargeTabMove(lastPlug, plug, openedByCharge, moving)) {
            ChargeTabMove.OPEN_CHARGE -> if (tab != Tab.CHARGE) {
                tab = Tab.CHARGE
                openedByCharge = true
            }
            ChargeTabMove.BACK_TO_DRIVE -> {
                if (tab == Tab.CHARGE) tab = Tab.DRIVE
                openedByCharge = false
            }
            ChargeTabMove.STAY -> Unit
        }
        if (plug != null) lastPlug = plug
    }
    val choose: (Tab) -> Unit = { tab = it; openedByCharge = false }

    // A charge the car locked and nobody priced comes back here, the moment the app is open
    // again. The durable reminder row (raised on the fast session's unpriced close) surfaces
    // as a prompt until the driver APPLYs or IGNOREs it — a dismissal at the car no longer
    // erases the debt silently.
    LaunchedEffect(Unit) {
        // The shell is the one thing that must never fail: it draws the tab bar, and the tab bar
        // is how the driver reaches every screen that still works.
        withContext(Dispatchers.IO) {
            loaded { TripRecorderService.raisePendingPriceReminder(OdographDb.get(ctx).dao()) }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(palette.ground)) {
      val m = rememberMetrics(maxWidth, maxHeight)
      Box(Modifier.fillMaxSize()) {
      Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = m.pad, vertical = m.gap / 2),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
        ) {
            // The tab chips scroll if the width demands it, so a narrow phone never clips them.
            // REC and the MG link stay pinned to the far corner regardless.
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(m.gap / 2),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Chip("DRIVE", tab == Tab.DRIVE, palette, m) { choose(Tab.DRIVE) }
                Chip("TRIPS", tab == Tab.TRIPS, palette, m) { choose(Tab.TRIPS) }
                Chip("ROUTES", tab == Tab.ROUTES, palette, m) { choose(Tab.ROUTES) }
                Chip("CHARGE", tab == Tab.CHARGE, palette, m) { choose(Tab.CHARGE) }
                Chip("INSIGHTS", tab == Tab.INSIGHTS, palette, m) { choose(Tab.INSIGHTS) }
                Chip("SETUP", tab == Tab.SETUP, palette, m) { choose(Tab.SETUP) }
                if (tab == Tab.DRIVE) {
                    Chip(if (detailed) "DETAILED" else "DRIVER", true, palette, m) {
                        detailed = !detailed
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            Text(
                text = if (live.hasFix) "REC" else "ACQUIRING",
                color = if (live.hasFix) palette.accent else palette.label,
                fontSize = m.label,
                letterSpacing = 1.8.sp,
                maxLines = 1,
                modifier = Modifier.padding(start = m.gap / 2)
            )
            TelematicsPill(live.telematicsConnected, palette, m)
        }

        when (tab) {
            Tab.DRIVE ->
                if (detailed) {
                    DetailScreen(live, smoothed, route, slowestKmMps, showTiles, direction, palette)
                } else {
                    // The battery's ions and the charging pulse run here, on the car's screen only.
                    CompositionLocalProvider(LocalAmbientMotion provides true) {
                        DriverScreen(live, smoothed, direction, palette)
                    }
                }
            Tab.TRIPS -> TripListScreen(showTiles, palette)
            Tab.ROUTES -> RoutesScreen(palette)
            Tab.CHARGE -> ChargingScreen(palette)
            Tab.INSIGHTS -> InsightsScreen(palette)
            Tab.SETUP -> SetupScreen(
                direction = direction,
                themeMode = themeMode,
                showTiles = showTiles,
                telematics = telematics,
                palette = palette,
                onDirection = { direction = it; settings.direction = it },
                onThemeMode = { themeMode = it; settings.themeMode = it },
                onTiles = { showTiles = it },
                onTelematics = { telematics = it; settings.telematicsEnabled = it }
            )
        }
      }

        // A fast charge the driver should price floats over everything: when one starts (enter the
        // tariff you agreed to pay) and when it finishes (correct it with the actual bill). A slow
        // session never prompts — the home rate stands.
        val prompt = live.pendingChargePrompt
        if (prompt != null) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.65f)),
                contentAlignment = androidx.compose.ui.Alignment.Center
            ) {
                ChargeCostDialog(
                    title = if (prompt.isOpen) "FAST CHARGE STARTED" else "FAST CHARGE FINISHED",
                    subtitle = if (prompt.isOpen) {
                        "Enter the tariff you agreed to pay. It is applied to whatever this session delivers."
                    } else {
                        "%.2f kWh · default ₹%.2f".format(prompt.energyKwh, prompt.currentCostInr ?: 0.0) +
                            " — correct it with the bill."
                    },
                    gstRatePct = gstRatePct,
                    palette = palette,
                    m = m,
                    onSave = { rate, bill ->
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                loaded {
                                val dao = OdographDb.get(ctx).dao()
                                if (prompt.isOpen) {
                                    dao.setChargeCostLedger(prompt.sessionId, rate, bill, gstRatePct)
                                } else {
                                    saveChargeCost(dao, prompt.sessionId, null, rate, bill, gstRatePct)
                                }
                                // Priced, so the durable ask is officially answered: delete the
                                // reminder row and clear the prompt.
                                TripRecorderService.acceptChargePrompt(prompt.sessionId, dao)
                                }
                            }
                        }
                    },
                    onDismiss = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                // Declined for now: the ask stops resurfacing, but the session's
                                // default pricing is untouched.
                                loaded {
                                    TripRecorderService.ignoreChargePrompt(
                                        prompt.sessionId, OdographDb.get(ctx).dao()
                                    )
                                }
                            }
                        }
                    }
                )
            }
        }

        // MG has asked for a verification code before it will sign the box in. Rare — password
        // login is the norm — but when it happens a headless box cannot answer on its own, so the
        // driver reads the SMS on their phone and types it here.
        val otp = live.pendingOtp
        if (otp != null) {
            OtpDialog(
                message = otp.message,
                palette = palette,
                m = m,
                onSubmit = { code -> TripRecorderService.submitOtp(code) },
                onDismiss = { TripRecorderService.clearOtpPrompt() }
            )
        }

        // Which mode is this drive in? Asked once a drive is open and the mode is still blank.
        if (live.tripId >= 0 && tripMode == null && askMode && modeNow >= modeSnoozeUntil) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.65f)),
                contentAlignment = androidx.compose.ui.Alignment.Center
            ) {
                val tripId = live.tripId
                DriveModeDialog(
                    current = null,
                    lastMode = settings.lastDriveMode,
                    palette = palette,
                    m = m,
                    onPick = { mode ->
                        tripMode = mode
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                OdographDb.get(ctx).dao().setDriveMode(tripId, mode)
                                settings.lastDriveMode = mode
                                TripRecorderService.dataChanged.value = TripRecorderService.dataChanged.value + 1
                            }
                        }
                    },
                    onSnooze = { modeSnoozeUntil = System.currentTimeMillis() + DRIVE_MODE_SNOOZE_MS },
                    onDontAsk = { settings.askDriveMode = false; askMode = false }
                )
            }
        }
      }
    }
}

/**
 * The MG link chip in the header's far corner. A green tick means the last poll round-trip
 * reached the car, a red cross means the last attempt failed, and a dim idle dot means the
 * poller has never talked to the car or is switched off. Tapping it asks for a fresh sample —
 * handy right after a red cross, or to peel the dot off the screen when the poller is idle.
 */
@Composable
private fun TelematicsPill(connected: Boolean?, palette: Palette, m: Metrics) {
    val (glyph, color) = when (connected) {
        true -> "✓" to Color(0xFF2ECC71)
        false -> "✗" to Color(0xFFE74C3C)
        null -> "·" to palette.dim
    }
    Box(
        modifier = Modifier
            .padding(start = m.gap)
            .background(Color.Black.copy(alpha = 0.35f), RoundedCornerShape(5.dp))
            .border(1.dp, color.copy(alpha = 0.55f), RoundedCornerShape(5.dp))
            .clickable { TripRecorderService.requestTelematicsRefresh() }
            .padding(horizontal = m.gap, vertical = m.gap / 4),
        contentAlignment = androidx.compose.ui.Alignment.Center
    ) {
        Text(
            text = "$glyph MG",
            color = color,
            fontSize = m.label,
            letterSpacing = 1.2.sp,
            maxLines = 1
        )
    }
}

/**
 * The one-time verification prompt. Deliberately plain: a code field and two actions, over a dim
 * scrim, so it reads the same on the driving glass as on the passenger screen. Submitting hands
 * the code to the poller, which completes the sign-in and clears this on success.
 */
@Composable
private fun OtpDialog(
    message: String,
    palette: `in`.odograph.tracker.ui.theme.Palette,
    m: Metrics,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit
) {
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.65f)),
        contentAlignment = androidx.compose.ui.Alignment.Center
    ) {
        var code by remember { mutableStateOf("") }
        Column(
            Modifier
                .background(palette.trackSoft, RoundedCornerShape(10.dp))
                .padding(m.pad),
            verticalArrangement = Arrangement.spacedBy(m.gap / 2)
        ) {
            Text("MG VERIFICATION", color = palette.label, fontSize = m.label, letterSpacing = 2.2.sp)
            Text(message, color = palette.numeral, fontSize = m.body)
            OutlinedTextField(
                value = code,
                onValueChange = { code = it.filter { c -> c.isDigit() }.take(8) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = textFieldColors(palette),
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(m.gap / 2)) {
                Chip("SUBMIT", code.length >= 4, palette, m) {
                    if (code.length >= 4) onSubmit(code)
                }
                Chip("DISMISS", false, palette, m) { onDismiss() }
            }
        }
    }
}
