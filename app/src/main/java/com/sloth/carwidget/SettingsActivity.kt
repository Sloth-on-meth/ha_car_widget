package com.sloth.carwidget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView

class SettingsActivity : Activity() {

    private lateinit var prefs: Prefs
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        prefs = Prefs(this)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        // Needed to see the car's Bluetooth connect/disconnect (instant driving mode on/off).
        if (android.os.Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), 2)

        widgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // If launched as widget config and user backs out, don't add the widget.
        if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) setResult(RESULT_CANCELED, result())

        val url = findViewById<EditText>(R.id.url)
        val token = findViewById<EditText>(R.id.token)
        val lock = findViewById<EditText>(R.id.lock_entity)
        val fuel = findViewById<EditText>(R.id.fuel_entity)
        val range = findViewById<EditText>(R.id.range_entity)
        val alerts = findViewById<EditText>(R.id.alert_entities)
        val confirm = findViewById<CheckBox>(R.id.confirm_unlock)
        val tripNotify = findViewById<CheckBox>(R.id.trip_notify)
        val trips = findViewById<EditText>(R.id.trip_entity)
        val odo = findViewById<EditText>(R.id.odometer_entity)
        val door = findViewById<EditText>(R.id.door_entity)
        val tracker = findViewById<EditText>(R.id.tracker_entity)
        val warning = findViewById<EditText>(R.id.warning_entity)
        val health = findViewById<EditText>(R.id.health_entity)
        val driving = findViewById<EditText>(R.id.driving_entity)
        val live = findViewById<EditText>(R.id.live_entity)
        val driveLoc = findViewById<EditText>(R.id.drive_loc_entity)
        val route = findViewById<EditText>(R.id.route_entity)
        val nag = findViewById<CheckBox>(R.id.nag)
        val nagMinutes = findViewById<EditText>(R.id.nag_minutes)
        val mobile = findViewById<CheckBox>(R.id.mobile_data)
        val sound = findViewById<CheckBox>(R.id.sound)
        val vibrate = findViewById<CheckBox>(R.id.vibrate)
        val status = findViewById<TextView>(R.id.status)

        url.setText(prefs.baseUrl)
        token.setText(prefs.token)
        lock.setText(prefs.lockEntity)
        fuel.setText(prefs.fuelEntity)
        range.setText(prefs.rangeEntity)
        alerts.setText(prefs.alertEntities.joinToString("\n"))
        confirm.isChecked = prefs.confirmUnlock
        mobile.isChecked = prefs.useMobileData
        sound.isChecked = prefs.sound
        tripNotify.isChecked = prefs.tripNotify
        trips.setText(prefs.tripEntity)
        odo.setText(prefs.odometerEntity)
        door.setText(prefs.doorEntity)
        tracker.setText(prefs.trackerEntity)
        warning.setText(prefs.warningEntity)
        health.setText(prefs.healthEntity)
        driving.setText(prefs.drivingEntity)
        live.setText(prefs.liveEntity)
        driveLoc.setText(prefs.driveLocEntity)
        route.setText(prefs.routeEntity)
        nag.isChecked = prefs.nagEnabled
        nagMinutes.setText(prefs.nagMinutes.toString())
        vibrate.isChecked = prefs.vibrate

        fun save() {
            prefs.baseUrl = url.text.toString()
            prefs.token = token.text.toString()
            prefs.lockEntity = lock.text.toString()
            prefs.fuelEntity = fuel.text.toString()
            prefs.rangeEntity = range.text.toString()
            prefs.alertEntities = alerts.text.lines()
            prefs.confirmUnlock = confirm.isChecked
            prefs.useMobileData = mobile.isChecked
            prefs.sound = sound.isChecked
            prefs.tripNotify = tripNotify.isChecked
            prefs.tripEntity = trips.text.toString()
            prefs.odometerEntity = odo.text.toString()
            prefs.doorEntity = door.text.toString()
            prefs.trackerEntity = tracker.text.toString()
            prefs.warningEntity = warning.text.toString()
            prefs.healthEntity = health.text.toString()
            prefs.drivingEntity = driving.text.toString()
            prefs.liveEntity = live.text.toString()
            prefs.driveLocEntity = driveLoc.text.toString()
            prefs.routeEntity = route.text.toString()
            prefs.nagEnabled = nag.isChecked
            prefs.nagMinutes = nagMinutes.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 10
            prefs.vibrate = vibrate.isChecked
        }

        status.text = "Last widget refresh: " + prefs.lastRun.ifEmpty { "never" }

        // Battery optimisation (Samsung "sleeping apps" etc.) kills background refreshes.
        val battery = findViewById<Button>(R.id.battery)
        fun updateBattery() {
            val pm = getSystemService(android.os.PowerManager::class.java)
            val ok = pm.isIgnoringBatteryOptimizations(packageName)
            battery.isEnabled = !ok
            battery.text = if (ok) "Background running allowed ✓" else "Let the widget run in the background"
        }
        updateBattery()
        battery.setOnClickListener {
            runCatching {
                startActivity(
                    Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(android.net.Uri.parse("package:$packageName"))
                )
            }
        }
        batteryCheck = ::updateBattery

        findViewById<Button>(R.id.test).setOnClickListener {
            save()
            status.text = "Testing…"
            Thread {
                val t0 = System.currentTimeMillis()
                val msg = try {
                    val c = HaClient(prefs.baseUrl, prefs.token, this, prefs.useMobileData)
                    val l = c.getState(prefs.lockEntity)
                    val f = c.getState(prefs.fuelEntity)
                    val r = c.getState(prefs.rangeEntity)
                    val secs = (System.currentTimeMillis() - t0) / 1000.0
                    "OK via ${c.via} in ${"%.1f".format(secs)} s: ${l.state}, fuel ${f.state}${f.unit}, range ${r.state} ${r.unit}"
                } catch (e: Exception) {
                    "Failed: ${e.message ?: e.javaClass.simpleName}"
                }
                runOnUiThread { status.text = msg + "\n\nLast widget refresh: " + prefs.lastRun.ifEmpty { "never" } }
            }.start()
        }

        findViewById<Button>(R.id.test_sound).setOnClickListener {
            save()
            val app = applicationContext
            Thread {
                Feedback.play(app, Feedback.Kind.LOCKED)
                Thread.sleep(300)
                Feedback.play(app, Feedback.Kind.UNLOCKED)
            }.start()
        }

        findViewById<Button>(R.id.export_cfg).setOnClickListener {
            save()
            android.app.AlertDialog.Builder(this)
                .setTitle("Export settings")
                .setMessage("The file includes your HA access token. Only send it to people you trust, over a private chat.")
                .setPositiveButton("Share") { _, _ ->
                    val send = Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "Car widget setup")
                        .putExtra(Intent.EXTRA_TEXT, prefs.exportJson())
                    startActivity(Intent.createChooser(send, "Share car widget setup"))
                }
                .setNeutralButton("Save file") { _, _ ->
                    startActivityForResult(
                        Intent(Intent.ACTION_CREATE_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("application/json")
                            .putExtra(Intent.EXTRA_TITLE, "car-widget-setup.json"),
                        REQ_EXPORT
                    )
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        findViewById<Button>(R.id.import_cfg).setOnClickListener {
            android.app.AlertDialog.Builder(this)
                .setTitle("Import settings")
                .setMessage("Replaces the current settings. Copy the shared setup text first, or pick the saved file.")
                .setPositiveButton("From clipboard") { _, _ ->
                    val clip = getSystemService(android.content.ClipboardManager::class.java)
                        ?.primaryClip?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
                    importText(clip)
                }
                .setNeutralButton("From file") { _, _ ->
                    startActivityForResult(
                        Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("*/*"),
                        REQ_IMPORT
                    )
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        findViewById<Button>(R.id.save).setOnClickListener {
            save()
            CarWorker.schedulePeriodic(this)
            val app = applicationContext
            CarRepo.exec.execute { runCatching { CarRepo.refresh(app) } }
            CarWidgetProvider.redrawAll(this)
            if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) setResult(RESULT_OK, result())
            finish()
        }
    }

    private fun importText(text: String) {
        try {
            val n = prefs.importJson(text)
            CarWorker.schedulePeriodic(this)
            val app = applicationContext
            CarRepo.exec.execute { runCatching { CarRepo.refresh(app) } }
            android.widget.Toast.makeText(this, "Imported $n settings", android.widget.Toast.LENGTH_SHORT).show()
            recreate() // reload the fields from the imported settings
        } catch (e: Exception) {
            android.widget.Toast.makeText(
                this, "Import failed: ${e.message ?: "not a car widget config"}", android.widget.Toast.LENGTH_LONG
            ).show()
        }
    }

    @Deprecated("Activity result API needs AndroidX; plain callback is fine here")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        try {
            when (requestCode) {
                REQ_EXPORT -> {
                    contentResolver.openOutputStream(uri, "wt")?.use { it.write(prefs.exportJson().toByteArray()) }
                    android.widget.Toast.makeText(this, "Settings saved", android.widget.Toast.LENGTH_SHORT).show()
                }
                REQ_IMPORT -> {
                    val text = contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }.orEmpty()
                    importText(text)
                }
            }
        } catch (e: Exception) {
            android.widget.Toast.makeText(this, "Failed: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private var batteryCheck: (() -> Unit)? = null

    override fun onResume() {
        super.onResume()
        batteryCheck?.invoke()
    }

    private fun result() = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)

    companion object {
        private const val REQ_EXPORT = 21
        private const val REQ_IMPORT = 22
    }
}
