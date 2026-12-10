package com.sloth.carwidget

import android.content.Context
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * All the real work. Blocking calls: run them via [exec] (widget taps) or from CarWorker.
 * Widget taps run here directly, not through WorkManager, so they start immediately.
 */
object CarRepo {
    val exec = Executors.newCachedThreadPool()

    private fun client(ctx: Context, p: Prefs) = HaClient(p.baseUrl, p.token, ctx.applicationContext, p.useMobileData)

    // ---------------------------------------------------------------- refresh

    /** Fetch everything in one request, update prefs, resolve pending commands, redraw. */
    fun refresh(ctx: Context, finalPoll: Boolean = false) {
        val p = Prefs(ctx)
        resolveStale(ctx, p)
        if (!p.isConfigured) { CarWidgetProvider.redrawAll(ctx); return }
        val c = client(ctx, p)
        val started = System.currentTimeMillis()
        val time = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(started))
        try {
            apply(ctx, p, c, c.getStates(allIds(p)))
            p.error = ""
            p.lastRun = String.format(
                Locale.getDefault(), "%s via %s, %.1f s",
                time, c.via, (System.currentTimeMillis() - started) / 1000.0
            )
        } catch (e: Exception) {
            p.error = e.message ?: e.javaClass.simpleName
            p.lastRun = "$time failed: ${p.error}"
        }
        checkPending(ctx, p, finalPoll)
        CarWidgetProvider.redrawAll(ctx)
        // Keep speed and live location fresh while someone is driving.
        if (p.driving && p.pending.isEmpty()) CarWidgetProvider.redrawAt(ctx, DRIVING_REFRESH_MS)
    }

    private const val DRIVING_REFRESH_MS = 30_000L
    private const val BURST_MS = 900L

    private fun allIds(p: Prefs) = listOf(
        p.lockEntity, p.fuelEntity, p.rangeEntity, p.odometerEntity, p.trackerEntity,
        p.warningEntity, p.healthEntity, p.drivingEntity, p.tripEntity, p.liveEntity, p.driveLocEntity, p.routeEntity, "zone.home",
    ) + p.alertEntities

    private fun apply(ctx: Context, p: Prefs, c: HaClient, st: Map<String, HaClient.EntityState>) {
        val lock = st[p.lockEntity] ?: throw RuntimeException("HA: lock entity not found")
        p.lockState = lock.state

        st[p.fuelEntity]?.let { f ->
            p.fuel = f.state.toDoubleOrNull()?.let { "${it.toInt()}${f.unit.ifEmpty { "%" }}" } ?: "–"
        }
        st[p.rangeEntity]?.let { r ->
            p.range = r.state.toDoubleOrNull()?.let { "${it.toInt()} ${r.unit}".trim() } ?: "–"
        }
        p.odometer = st[p.odometerEntity]?.let { o ->
            o.state.toDoubleOrNull()?.let { String.format("%,d %s", it.toLong(), o.unit).trim() }
        } ?: ""
        p.alerts = p.alertEntities.filter { st[it]?.state == "on" }.map { shortName(it) }

        st[p.trackerEntity]?.let {
            val la = it.attrs.optDouble("latitude", Double.NaN)
            val lo = it.attrs.optDouble("longitude", Double.NaN)
            if (!la.isNaN() && !lo.isNaN()) { p.lat = la.toString(); p.lon = lo.toString() }
            CarImage.update(ctx, p, c, it.attrs.optString("entity_picture", ""))
        }
        val lights = st[p.warningEntity]?.state?.toDoubleOrNull()?.toInt() ?: 0
        val health = st[p.healthEntity]?.state == "on"
        p.warning = when {
            lights > 0 -> if (lights == 1) "1 warning light" else "$lights warning lights"
            health -> "Vehicle health issue"
            else -> ""
        }
        st[p.tripEntity]?.let { Trips.check(ctx, p, it.attrs) }
        // This phone just left the car's Bluetooth: trust that over HA, which lags behind.
        val justLeft = p.btLeftAt > 0 && System.currentTimeMillis() - p.btLeftAt < Prefs.BT_OVERRIDE_MS
        // ...and when it just joined, show driving straight away while HA catches up.
        val justJoined = p.carBtConnected && System.currentTimeMillis() - p.btJoinedAt < Prefs.BT_JOIN_GRACE_MS
        p.driving = (st[p.drivingEntity]?.state == "on" && !justLeft) || justJoined
        p.liveStatus = st[p.liveEntity]?.state?.takeIf { it !in listOf("unknown", "unavailable") } ?: ""
        p.driveLoc = st[p.driveLocEntity]?.state
            ?.takeIf { p.driving && Regex("""-?\d+(\.\d+)?,-?\d+(\.\d+)?""").matches(it) } ?: ""
        st["zone.home"]?.let {
            val la = it.attrs.optDouble("latitude", Double.NaN)
            val lo = it.attrs.optDouble("longitude", Double.NaN)
            if (!la.isNaN() && !lo.isNaN()) { p.homeLat = la.toString(); p.homeLon = lo.toString() }
        }
        val route = st[p.routeEntity]?.takeIf { p.driving }
        p.routeMin = route?.state?.toFloatOrNull() ?: -1f
        p.routeKm = route?.attrs?.optDouble("distance", -1.0)?.toFloat()?.takeIf { p.routeMin >= 0 } ?: -1f
        updateDriveInfo(ctx, p)
        checkUnlockedNag(ctx, p, p.driving)
        p.updatedAt = System.currentTimeMillis()
    }

    /** Town + distance from home for the driving view; forgets it all once parked. */
    private fun updateDriveInfo(ctx: Context, p: Prefs) {
        val here = p.driveLoc.split(",").mapNotNull { it.toDoubleOrNull() }
        if (!p.driving || here.size != 2) {
            if (!p.driving) { p.driveTown = ""; p.driveTownAt = ""; p.homeDist = -1; p.headingHome = false }
            return
        }
        val (la, lo) = here
        val hla = p.homeLat.toDoubleOrNull()
        val hlo = p.homeLon.toDoubleOrNull()
        if (hla != null && hlo != null) {
            val d = distance(la, lo, hla, hlo).toInt()
            val prev = p.homeDist
            // Only flip the trend on a real change, so GPS jitter doesn't make it flicker.
            if (prev >= 0 && kotlin.math.abs(d - prev) > 150) p.headingHome = d < prev
            if (prev < 0 || kotlin.math.abs(d - prev) > 150) p.homeDist = d
        }
        // Look the town up again only after moving ~500 m (geocoding is a network call).
        val at = p.driveTownAt.split(",").mapNotNull { it.toDoubleOrNull() }
        if (p.driveTown.isEmpty() || at.size != 2 || distance(la, lo, at[0], at[1]) > 500) {
            Trips.townName(ctx, la, lo)?.let { p.driveTown = it; p.driveTownAt = "$la,$lo" }
        }
    }

    private fun distance(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val r = 6_371_000.0
        val dLa = Math.toRadians(la2 - la1)
        val dLo = Math.toRadians(lo2 - lo1)
        val a = Math.sin(dLa / 2).let { it * it } +
            Math.cos(Math.toRadians(la1)) * Math.cos(Math.toRadians(la2)) * Math.sin(dLo / 2).let { it * it }
        return 2 * r * Math.asin(Math.sqrt(a))
    }

    // ---------------------------------------------------------------- commands

    /** Lock or unlock. Confirmation comes from the follow-up polls (the car is slow). */
    fun lock(ctx: Context, locking: Boolean) {
        val p = Prefs(ctx)
        val what = if (locking) "Lock" else "Unlock"
        try {
            client(ctx, p).callService("lock", if (locking) "lock" else "unlock", p.lockEntity)
        } catch (e: Exception) {
            // The command never reached the car (HA refused it, or the widget couldn't send it): always beep.
            runCatching { client(ctx, p).let { cl -> apply(ctx, p, cl, cl.getStates(allIds(p))) } }
            val blocked = if (locking && e is HaError) lockBlocked(p) else null
            fail(
                ctx, p,
                blocked ?: if (e is HaError) "$what failed: ${e.message?.removePrefix("HA: ") ?: "error"}"
                else "$what not sent: ${if (e is java.io.IOException) "no connection" else e.message ?: "error"}",
                alert = true
            )
            return
        }
        CarWorker.schedulePolls(ctx)
        refresh(ctx)
    }

    /** Buzz the downstairs door and wait (max ~8 s) until the switch shows it happened. */
    fun door(ctx: Context) {
        val p = Prefs(ctx)
        val c = client(ctx, p)
        try {
            val before = runCatching { c.getState(p.doorEntity).lastChanged }.getOrDefault("")
            c.callService("switch", "turn_on", p.doorEntity)
            val deadline = System.currentTimeMillis() + 8_000
            var ok = false
            while (!ok && System.currentTimeMillis() < deadline) {
                val s = runCatching { c.getState(p.doorEntity) }.getOrNull()
                if (s != null && (s.state == "on" || s.lastChanged != before)) ok = true
                else Thread.sleep(400)
            }
            p.doorPending = false
            if (ok) {
                CarWidgetProvider.redrawAll(ctx)
                Feedback.play(ctx, Feedback.Kind.LOCKED)
            } else {
                fail(ctx, p, "Door didn't confirm", clearLockPending = false, alert = false)
            }
        } catch (e: Exception) {
            p.doorPending = false
            fail(
                ctx, p,
                if (e is HaError) "Door failed: ${e.message?.removePrefix("HA: ")}" else "Door: no connection",
                clearLockPending = false, alert = e is HaError
            )
        }
    }

    // ---------------------------------------------------------------- pending / results

    /** Resolve an in-flight lock/unlock: success once state matches, failure on the last poll. */
    private fun checkPending(ctx: Context, p: Prefs, finalPoll: Boolean) {
        val target = p.pending
        if (target.isEmpty()) return
        if (p.lockState == target) {
            p.pending = ""
            CarWorker.cancelPolls(ctx)
            p.burstUntil = System.currentTimeMillis() + BURST_MS
            CarWidgetProvider.redrawAll(ctx)
            val t0 = System.currentTimeMillis()
            Feedback.play(ctx, if (target == "locked") Feedback.Kind.LOCKED else Feedback.Kind.UNLOCKED)
            // Take the ring down again so the next confirmation replays it.
            Thread.sleep((BURST_MS - (System.currentTimeMillis() - t0)).coerceIn(0, BURST_MS))
            p.burstUntil = 0
            CarWidgetProvider.redrawAll(ctx)
        } else if (p.lockState == "jammed") {
            fail(ctx, p, "Lock jammed", alert = true)
        } else if (finalPoll) {
            // An open door blocking the lock beeps; a plain missing confirmation (slow car) doesn't.
            val blocked = if (target == "locked") lockBlocked(p) else null
            fail(ctx, p, blocked ?: if (target == "locked") "Lock didn't confirm" else "Unlock didn't confirm",
                alert = blocked != null)
        }
    }

    /** A command whose checks never ran (Doze, app killed): resolve it now. */
    private fun resolveStale(ctx: Context, p: Prefs) {
        val target = p.stalePending
        if (target.isEmpty()) return
        val recent = p.pendingAge() < 10 * 60_000
        p.pending = ""
        CarWorker.cancelPolls(ctx)
        if (recent) fail(ctx, p, if (target == "locked") "Lock didn't confirm" else "Unlock didn't confirm", alert = false)
    }

    private fun lockBlocked(p: Prefs): String? =
        p.alerts.filterNot { it.endsWith("unlocked") }.takeIf { it.isNotEmpty() }
            ?.let { "Can't lock: " + it.joinToString(", ") }

    /** Show a failure caption; [alert] adds the womp-womp + buzz (only for failures HA reported). */
    private fun fail(ctx: Context, p: Prefs, msg: String, clearLockPending: Boolean = true, alert: Boolean) {
        if (clearLockPending) p.pending = ""
        p.result = msg
        p.resultOk = false
        if (clearLockPending) CarWorker.cancelPolls(ctx)
        CarWidgetProvider.redrawAll(ctx)
        CarWidgetProvider.redrawAt(ctx, Prefs.RESULT_SHOW_MS + 1_000, onlyRedraw = true)
        if (alert) Feedback.play(ctx, Feedback.Kind.FAILED)
    }

    // ---------------------------------------------------------------- misc

    /** Notify once if the car sits unlocked (and not driving) for longer than nagMinutes. */
    private fun checkUnlockedNag(ctx: Context, p: Prefs, driving: Boolean) {
        val now = System.currentTimeMillis()
        if (p.lockState != "unlocked" || driving) {
            p.unlockedSince = 0
            if (p.nagged) Notify.cancel(ctx)
            p.nagged = false
            return
        }
        if (p.unlockedSince == 0L) p.unlockedSince = now
        val mins = (now - p.unlockedSince) / 60_000
        if (p.nagEnabled && !p.nagged && p.pending.isEmpty() && mins >= p.nagMinutes) {
            Notify.unlocked(ctx, mins)
            p.nagged = true
        }
    }

    /** binary_sensor.speedy_gonyaris_driverseat_window -> "Driver window" */
    private fun shortName(id: String): String {
        val part = id.substringAfter('.').split('_')
        val nice = when (part.dropLast(1).lastOrNull()) {
            "driverseat" -> "Driver"
            "passengerseat" -> "Passenger"
            "leftrearseat" -> "Rear L"
            "rightrearseat" -> "Rear R"
            "trunk" -> "Trunk"
            else -> ""
        }
        return when (part.last()) {
            "trunk" -> "Trunk open"
            "hood" -> "Hood open"
            "lock" -> "$nice unlocked".trim()
            "window" -> "$nice window".trim()
            "door" -> "$nice door".trim()
            else -> id.substringAfter('.').replace('_', ' ')
        }
    }
}
