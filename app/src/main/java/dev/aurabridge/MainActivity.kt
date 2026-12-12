package dev.aurabridge

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.app.Activity

class MainActivity : Activity() {
    private lateinit var manager: UsbManager
    private lateinit var output: TextView
    private val permissionAction = "dev.aurabridge.USB_PERMISSION"

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == permissionAction) {
                val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                log(if (granted) "USB permission granted: ${device?.deviceName}" else "USB permission denied")
                if (granted) device?.let { inspect(it) }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        manager = getSystemService(Context.USB_SERVICE) as UsbManager
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 36, 28, 24)
        }
        val title = TextView(this).apply {
            text = "AuraBridge 0.1.0\nKMP4-111 USB diagnostic"
            textSize = 23f
            gravity = Gravity.CENTER
        }
        val scan = Button(this).apply {
            text = "Scan USB devices"
            setOnClickListener { scanDevices() }
        }
        output = TextView(this).apply { textSize = 14f; text = "Connect the wheel with USB-C OTG, then scan." }
        root.addView(title)
        root.addView(scan)
        root.addView(ScrollView(this).apply { addView(output) },
            LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        val filter = IntentFilter(permissionAction)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(permissionReceiver, filter, RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(permissionReceiver, filter)
        scanDevices()
    }

    private fun log(message: String) {
        runOnUiThread { output.append("\n$message") }
    }

    private fun scanDevices() {
        output.text = "Scanning USB devices..."
        val devices = manager.deviceList.values
        if (devices.isEmpty()) {
            log("No USB devices found. Check OTG and wheel power.")
            return
        }
        for (device in devices) {
            log("\nFound: ${device.deviceName}")
            log("VID:PID = %04X:%04X".format(device.vendorId, device.productId))
            log("USB class=${device.deviceClass}, subclass=${device.deviceSubclass}")
            log("Interfaces: ${device.interfaceCount}")
            if (manager.hasPermission(device)) inspect(device) else requestPermission(device)
        }
    }

    private fun requestPermission(device: UsbDevice) {
        val intent = Intent(permissionAction).setPackage(packageName)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val pending = PendingIntent.getBroadcast(this, device.deviceId, intent, flags)
        manager.requestPermission(device, pending)
        log("Requested Android USB permission for ${device.deviceName}")
    }

    private fun inspect(device: UsbDevice) {
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            log("Interface $i: class=${intf.interfaceClass}, subclass=${intf.interfaceSubclass}, protocol=${intf.interfaceProtocol}")
            for (j in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(j)
                val dir = if (ep.direction == 0x80) "IN" else "OUT"
                val type = when (ep.type) { 0 -> "CONTROL"; 1 -> "ISO"; 2 -> "BULK"; 3 -> "INTERRUPT"; else -> "?" }
                log("  Endpoint $j: $dir $type address=0x%02X maxPacket=${ep.maxPacketSize}".format(ep.address))
            }
        }
        log("Descriptor scan complete. This build does not yet read HID reports or emulate a controller.")
    }

    // Some wheels expose their B button to Android as the system BACK key.
    // Consume BACK only when it comes from an external input device (the wheel),
    // so the wheel cannot accidentally close AuraBridge.
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_BACK && event.device?.isExternal == true) {
            log("Ignored BACK key from external device: ${event.device?.name ?: "unknown"}")
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_BACK && event.device?.isExternal == true) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onDestroy() {
        unregisterReceiver(permissionReceiver)
        super.onDestroy()
    }
}
