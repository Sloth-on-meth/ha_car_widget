package com.sloth.carwidget

import android.os.Build
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews

class CarWidgetProvider : AppWidgetProvider() {

    override fun onEnabled(context: Context) = CarWorker.schedulePeriodic(context)

    override fun onDisabled(context: Context) = CarWorker.cancelPeriodic(context)

    override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) {
        redrawAll(context)
        CarWorker.schedulePeriodic(context)
        inBackground(context) { CarRepo.refresh(it) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_REFRESH -> {
                Feedback.vibrate(context, Feedback.Kind.TAP)
                inBackground(context) { CarRepo.refresh(it) }
            }
            ACTION_REDRAW -> {
                redrawAll(context)
                inBackground(context) { CarRepo.refresh(it) }
            }
            ACTION_REDRAW_ONLY -> redrawAll(context)
            ACTION_LOCK, ACTION_UNLOCK -> {
                val locking = intent.action == ACTION_LOCK
                markPending(context, locking)
                inBackground(context) { CarRepo.lock(it, locking) }
            }
            ACTION_DOOR -> {
                val p = Prefs(context)
                if (p.doorPending) return
                p.doorPending = true
                p.result = ""
                redrawAll(context)
                redrawAt(context, 32_000, onlyRedraw = true)
                Feedback.vibrate(context, Feedback.Kind.TAP)
                inBackground(context) { CarRepo.door(it) }
            }
        }
    }

    /**
     * Run straight away on our own thread (not WorkManager, which may delay it), keeping the
     * receiver alive via goAsync() while it runs.
     */
    private fun inBackground(context: Context, block: (Context) -> Unit) {
        val pending = goAsync()
        val app = context.applicationContext
        CarRepo.exec.execute {
            try {
                block(app)
            } catch (_: Throwable) {
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_REFRESH = "com.sloth.carwidget.REFRESH"
        const val ACTION_LOCK = "com.sloth.carwidget.LOCK"
        const val ACTION_UNLOCK = "com.sloth.carwidget.UNLOCK"
        const val ACTION_DOOR = "com.sloth.carwidget.DOOR"
        const val ACTION_REDRAW = "com.sloth.carwidget.REDRAW"
        const val ACTION_REDRAW_ONLY = "com.sloth.carwidget.REDRAW_ONLY"

        private const val GREEN = 0xFF4CAF50.toInt()
        private const val ORANGE = 0xFFFF9800.toInt()
        private const val BLUE = 0xFF64B5F6.toInt()
        private const val RED = 0xFFF44336.toInt()
        private const val GREY = 0xFF9E9E9E.toInt()

        /** Show the spinner right away and arm the backstop that clears it no matter what. */
        fun markPending(context: Context, locking: Boolean) {
            val p = Prefs(context)
            p.pending = if (locking) "locked" else "unlocked"
            p.result = ""
            Feedback.vibrate(context, Feedback.Kind.TAP)
            redrawAll(context)
            redrawAt(context, Prefs.PENDING_MAX_MS + 2_000)
        }

        /** Lock/unlock from outside the widget (the unlock confirmation dialog). */
        fun command(context: Context, locking: Boolean) {
            markPending(context, locking)
            val app = context.applicationContext
            CarRepo.exec.execute { runCatching { CarRepo.lock(app, locking) } }
        }

        /**
         * Backstop alarm that fires even in Doze: redraws once the pending state has
         * expired, so the spinner disappears even if WorkManager never runs.
         */
        fun redrawAt(context: Context, delayMs: Long, onlyRedraw: Boolean = false) {
            val am = context.getSystemService(android.app.AlarmManager::class.java)
            am.setAndAllowWhileIdle(
                android.app.AlarmManager.ELAPSED_REALTIME,
                android.os.SystemClock.elapsedRealtime() + delayMs,
                if (onlyRedraw) broadcast(context, ACTION_REDRAW_ONLY, 10) else broadcast(context, ACTION_REDRAW, 9)
            )
        }

        fun redrawAll(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, CarWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val views = build(context)
            ids.forEach { mgr.updateAppWidget(it, views) }
        }

        private fun broadcast(context: Context, action: String, code: Int): PendingIntent =
            PendingIntent.getBroadcast(
                context, code,
                Intent(context, CarWidgetProvider::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

        private fun etaClock(minutes: Float): String =
            java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
                .format(java.util.Date(System.currentTimeMillis() + (minutes * 60_000).toLong()))

        private fun km(k: Float) = if (k < 10) "%.1f km".format(k) else "${k.toInt()} km"

        private fun mins(m: Float): String {
            val t = Math.round(m)
            return if (t < 60) "$t min" else "${t / 60} h ${t % 60} min"
        }

        /** Straight-line fallback: "≈ 14 km from home" (↓ = getting closer), "Almost home", or "" if unknown. */
        private fun homeText(metres: Int, closing: Boolean): String = when {
            metres < 0 -> ""
            metres < 400 -> "Almost home"
            else -> {
                val dist = if (metres < 10_000) "%.1f km".format(metres / 1000.0) else "${metres / 1000} km"
                (if (closing) "↓ " else "") + "≈ $dist from home"
            }
        }

        private fun spinner(v: RemoteViews, btn: Int, prog: Int, on: Boolean) {
            v.setViewVisibility(prog, if (on) View.VISIBLE else View.GONE)
            v.setInt(btn, "setImageAlpha", if (on) 0 else 255)
        }

        private fun build(context: Context): RemoteViews {
            val p = Prefs(context)
            val v = RemoteViews(context.packageName, R.layout.widget_car)

            // Clicks
            v.setOnClickPendingIntent(R.id.btn_lock, broadcast(context, ACTION_LOCK, 1))
            val unlockIntent = if (p.confirmUnlock) {
                PendingIntent.getActivity(
                    context, 2,
                    Intent(context, ConfirmActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            } else broadcast(context, ACTION_UNLOCK, 2)
            v.setOnClickPendingIntent(R.id.btn_unlock, unlockIntent)
            v.setOnClickPendingIntent(R.id.btn_door, broadcast(context, ACTION_DOOR, 6))
            v.setViewVisibility(R.id.btn_door, if (p.doorEntity.isBlank()) View.GONE else View.VISIBLE)

            if (!p.isConfigured) {
                val open = PendingIntent.getActivity(
                    context, 3, Intent(context, SettingsActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE
                )
                v.setOnClickPendingIntent(R.id.status_area, open)
                v.setImageViewResource(R.id.status_icon, R.drawable.ic_lock)
                v.setInt(R.id.status_icon, "setColorFilter", GREY)
                v.setInt(R.id.chip, "setColorFilter", GREY)
                v.setTextViewText(R.id.status_sub, "Tap to set up")
                v.setTextColor(R.id.status_sub, GREY)
                v.setTextViewText(R.id.fuel, "–")
                v.setTextViewText(R.id.range, "")
                return v
            }
            v.setOnClickPendingIntent(R.id.status_area, broadcast(context, ACTION_REFRESH, 4))
            v.setOnClickPendingIntent(R.id.fuel_area, broadcast(context, ACTION_REFRESH, 5))
            v.setOnClickPendingIntent(R.id.drive_area, broadcast(context, ACTION_REFRESH, 5))
            // Map button: while driving, the phone's live location; otherwise the parked car.
            val driving = p.driving && p.driveLoc.isNotEmpty()
            val loc = if (driving) p.driveLoc else if (p.lat.isNotEmpty()) "${p.lat},${p.lon}" else ""
            val mapClick = if (loc.isNotEmpty()) {
                val label = if (driving) "Car (driving)" else "Car"
                val geo = android.net.Uri.parse("geo:$loc?q=$loc(${android.net.Uri.encode(label)})")
                PendingIntent.getActivity(
                    context, 7,
                    Intent(Intent.ACTION_VIEW, geo).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            } else broadcast(context, ACTION_REFRESH, 8)
            v.setOnClickPendingIntent(R.id.btn_map, mapClick)

            CarImage.load(context)?.let {
                v.setImageViewBitmap(R.id.car_img, it)
                v.setViewVisibility(R.id.car_img, View.VISIBLE)
            }

            val locked = p.lockState == "locked"
            val alerts = listOfNotNull(p.warning.ifEmpty { null }) + p.alerts
            v.setViewVisibility(R.id.warn_icon, if (p.warning.isNotEmpty()) View.VISIBLE else View.GONE)
            val color = when {
                p.error.isNotEmpty() -> GREY
                !locked -> RED
                alerts.isNotEmpty() -> ORANGE
                else -> GREEN
            }
            // The car stops reporting lock state while driving, so show a car instead of a stale lock.
            v.setImageViewResource(
                R.id.status_icon,
                when { p.driving -> R.drawable.ic_car; locked -> R.drawable.ic_lock; else -> R.drawable.ic_lock_open }
            )
            v.setInt(R.id.status_icon, "setColorFilter", if (p.driving && p.error.isEmpty()) BLUE else color)
            // The tapped button shows a spinner until the command is confirmed.
            val busy = p.pending.isNotEmpty()
            spinner(v, R.id.btn_lock, R.id.prog_lock, p.pending == "locked")
            spinner(v, R.id.btn_unlock, R.id.prog_unlock, p.pending == "unlocked")
            spinner(v, R.id.btn_door, R.id.prog_door, p.doorPending)

            // Status chip: tonal container in the status colour (blue while driving).
            v.setInt(R.id.chip, "setColorFilter", if (p.driving && p.error.isEmpty()) BLUE else color)
            val burst = System.currentTimeMillis() < p.burstUntil
            v.setViewVisibility(R.id.burst, if (burst) View.VISIBLE else View.GONE)
            if (burst && Build.VERSION.SDK_INT >= 31) {
                v.setColorStateList(R.id.burst, "setIndeterminateTintList",
                    android.content.res.ColorStateList.valueOf(color))
            }

            val (sub, subColor) = when {
                p.result.isNotEmpty() && !p.resultOk -> p.result to RED
                p.error.isNotEmpty() -> p.error to RED
                p.driving -> "Driving" to BLUE
                alerts.isNotEmpty() -> alerts.joinToString(", ") to ORANGE
                else -> "" to GREY
            }
            v.setTextViewText(R.id.status_sub, sub)
            v.setTextColor(R.id.status_sub, subColor)
            v.setViewVisibility(R.id.status_sub, if (sub.isEmpty()) View.GONE else View.VISIBLE)

            val onSurface = context.getColor(R.color.w_on_surface)
            val pct = p.fuel.filter { it.isDigit() }.toIntOrNull()
            val fuelColor = when {
                pct == null -> onSurface
                pct < 10 -> RED
                pct < 25 -> ORANGE
                else -> onSurface
            }
            // While driving: just the speed (the car only reports fuel/range when parked).
            val speed = Regex("""(\d+)\s*km/h""").find(p.liveStatus)?.groupValues?.get(1)
            val showDrive = p.driving
            v.setViewVisibility(R.id.drive_area, if (showDrive) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.fuel_area, if (showDrive) View.GONE else View.VISIBLE)
            // The car ignores lock/unlock while it's being driven, so hide those buttons.
            val parked = if (p.driving) View.GONE else View.VISIBLE
            v.setViewVisibility(R.id.frame_lock, parked)
            v.setViewVisibility(R.id.frame_unlock, parked)
            if (showDrive) {
                v.setTextViewText(R.id.speed, speed ?: "–")
                val hasRoute = p.routeKm >= 0 && p.routeMin >= 0
                v.setViewVisibility(R.id.eta_row, if (hasRoute) View.VISIBLE else View.GONE)
                val line2 = if (hasRoute) {
                    v.setTextViewText(R.id.eta, if (p.routeKm < 0.4f) "Here" else etaClock(p.routeMin))
                    "${km(p.routeKm)} · ${mins(p.routeMin)}"
                } else homeText(p.homeDist, p.headingHome)
                v.setTextViewText(R.id.drive_home, line2)
                v.setViewVisibility(R.id.drive_home, if (line2.isEmpty()) View.GONE else View.VISIBLE)
                v.setTextViewText(R.id.drive_town, p.driveTown)
                v.setViewVisibility(R.id.drive_town, if (p.driveTown.isEmpty()) View.GONE else View.VISIBLE)
            }
            // While driving the chip just shows a car; the photo makes room for the trip info.
            if (p.driving) v.setViewVisibility(R.id.car_img, View.GONE)
            v.setTextViewText(R.id.fuel, p.fuel.ifEmpty { "–" })
            v.setTextColor(R.id.fuel, fuelColor)
            v.setInt(R.id.fuel_icon, "setColorFilter", if (pct != null && pct < 25) fuelColor else context.getColor(R.color.w_on_surface_var))
            v.setTextViewText(R.id.range, p.range)
            v.setTextViewText(R.id.odometer, p.odometer)
            v.setViewVisibility(R.id.odometer, if (p.odometer.isEmpty()) View.GONE else View.VISIBLE)
            return v
        }
    }
}
