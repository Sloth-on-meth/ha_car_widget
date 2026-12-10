package com.sloth.carwidget

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Flips the widget in/out of driving mode the moment this phone's Bluetooth link to the car
 * changes, instead of waiting for Home Assistant (which can lag minutes behind).
 */
class CarBtReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val device: BluetoothDevice = (if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)) ?: return
        val p = Prefs(context)
        if (!isCar(device, p)) return
        when (intent.action) {
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                p.carBtConnected = false
                p.btLeftAt = System.currentTimeMillis()
                p.driving = false
            }
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                p.carBtConnected = true
                p.btLeftAt = 0
                p.btJoinedAt = System.currentTimeMillis()
                p.driving = true
            }
            else -> return
        }
        CarWidgetProvider.redrawAll(context)
        // Then fetch fresh state (lock status comes back once the car reports in after parking).
        val pending = goAsync()
        val app = context.applicationContext
        CarRepo.exec.execute {
            try { CarRepo.refresh(app) } catch (_: Throwable) {} finally { pending.finish() }
        }
    }

    private fun isCar(d: BluetoothDevice, p: Prefs): Boolean {
        val mac = runCatching { d.address }.getOrNull().orEmpty()
        if (p.carBtMac.isNotBlank() && mac.equals(p.carBtMac, ignoreCase = true)) return true
        val name = runCatching { @Suppress("MissingPermission") d.name }.getOrNull().orEmpty()
        return p.carBtName.isNotBlank() && name.equals(p.carBtName, ignoreCase = true)
    }
}
