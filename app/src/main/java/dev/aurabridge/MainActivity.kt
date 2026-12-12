package dev.aurabridge

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity() {
    private lateinit var manager: UsbManager
    private lateinit var output: TextView
    private lateinit var status: TextView
    private val permissionAction = "dev.aurabridge.USB_PERMISSION"
    private var usbConnection: UsbDeviceConnection? = null
    private var readerThread: Thread? = null
    private val reading = AtomicBoolean(false)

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
            setPadding(24, 28, 24, 20)
        }
        val title = TextView(this).apply {
            text = "AuraBridge 0.2.0\nKMP4-111 wheel + pedal reader"
            textSize = 22f
            gravity = Gravity.CENTER
        }
        status = TextView(this).apply {
            text = "Waiting for wheel input"
            textSize = 16f
            setPadding(0, 16, 0, 12)
        }
        val scan = Button(this).apply {
            text = "Scan / reconnect USB"
            setOnClickListener { scanDevices() }
        }
        val stop = Button(this).apply {
            text = "Stop input reader"
            setOnClickListener { stopReader(); status.text = "Input reader stopped" }
        }
        output = TextView(this).apply {
            textSize = 13f
            text = "Connect KMP4-111 using USB-C OTG, then scan.\nRaw HID input reports will appear here."
            setTextIsSelectable(true)
        }
        root.addView(title)
        root.addView(status)
        root.addView(scan)
        root.addView(stop)
        root.addView(ScrollView(this).apply { addView(output) },
            LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        val filter = IntentFilter(permissionAction)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(permissionReceiver, filter, RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(permissionReceiver, filter)
        scanDevices()
    }

    private fun log(message: String) {
        runOnUiThread {
            output.append("\n$message")
            // Keep the diagnostic view bounded during continuous input.
            if (output.text.length > 14000) {
                output.text = output.text.substring(output.text.length - 9000)
            }
        }
    }

    private fun scanDevices() {
        stopReader()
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
        val connection = manager.openDevice(device)
        if (connection == null) {
            log("Could not open USB device. Reconnect and grant permission.")
            return
        }
        usbConnection = connection
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            log("Interface $i: class=${intf.interfaceClass}, subclass=${intf.interfaceSubclass}, protocol=${intf.interfaceProtocol}")
            for (j in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(j)
                val dir = if (ep.direction == 0x80) "IN" else "OUT"
                val type = when (ep.type) { 0 -> "CONTROL"; 1 -> "ISO"; 2 -> "BULK"; 3 -> "INTERRUPT"; else -> "?" }
                log("  Endpoint $j: $dir $type address=0x%02X maxPacket=${ep.maxPacketSize}".format(ep.address))
            }
            if (intf.interfaceClass == 3) {
                val descriptor = ByteArray(512)
                val length = connection.controlTransfer(
                    0x81, 0x06, 0x2200, intf.id, descriptor, descriptor.size, 1000
                )
                if (length > 0) {
                    val hex = descriptor.take(length).joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
                    log("HID report descriptor ($length bytes): $hex")
                } else {
                    log("HID report descriptor unavailable (controlTransfer=$length)")
                }
                val inputEndpoint = (0 until intf.endpointCount)
                    .map { intf.getEndpoint(it) }
                    .firstOrNull { it.direction == 0x80 && it.type == 3 }
                if (inputEndpoint != null) {
                    if (connection.claimInterface(intf, true)) {
                        log("Claimed HID interface. Starting live input reader...")
                        startReader(connection, inputEndpoint)
                    } else {
                        log("Could not claim HID interface.")
                    }
                } else {
                    log("No interrupt-IN endpoint found.")
                }
            }
        }
        log("USB inspection complete. Move the wheel and press pedals/buttons to capture raw reports.")
    }

    private fun startReader(connection: UsbDeviceConnection, endpoint: UsbEndpoint) {
        reading.set(false)
        readerThread?.interrupt()
        reading.set(true)
        status.text = "Reading wheel, buttons and pedals..."
        val buffer = ByteArray(maxOf(endpoint.maxPacketSize, 64))
        readerThread = Thread {
            var reportCount = 0
            while (reading.get()) {
                val count = connection.bulkTransfer(endpoint, buffer, buffer.size, 250)
                if (count > 0) {
                    reportCount++
                    val bytes = buffer.copyOf(count)
                    val hex = bytes.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
                    val decimal = bytes.joinToString(" ") { (it.toInt() and 0xFF).toString() }
                    log("HID #$reportCount [$count bytes] HEX: $hex | DEC: $decimal")
                }
            }
        }.apply {
            name = "AuraBridge-HID-Reader"
            isDaemon = true
            start()
        }
    }

    private fun stopReader() {
        reading.set(false)
        readerThread?.interrupt()
        readerThread = null
        try { usbConnection?.close() } catch (_: Exception) {}
        usbConnection = null
    }

    // Some wheels expose B as Android's BACK key. Do not let an external wheel
    // BACK event close the diagnostic app.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.device?.isExternal == true) {
            log("Ignored BACK key from external device: ${event.device?.name ?: "unknown"}")
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.device?.isExternal == true) return true
        return super.onKeyUp(keyCode, event)
    }

    override fun onDestroy() {
        stopReader()
        unregisterReceiver(permissionReceiver)
        super.onDestroy()
    }
}
