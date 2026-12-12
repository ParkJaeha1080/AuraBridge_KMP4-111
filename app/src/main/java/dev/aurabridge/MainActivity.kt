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
                log(if (granted) "USB 권한 허용됨: ${device?.deviceName}" else "USB 권한이 거부됨")
                if (granted) device?.let { inspect(it) }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        manager = getSystemService(Context.USB_SERVICE) as UsbManager
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 18)
        }
        val title = TextView(this).apply {
            text = "AuraBridge 0.3.0\nKMP4-111 휠 · 페달 입력"
            textSize = 22f
            gravity = Gravity.CENTER
        }
        status = TextView(this).apply {
            text = "휠 연결을 기다리는 중"
            textSize = 16f
            setPadding(0, 12, 0, 8)
        }
        val ps5Info = TextView(this).apply {
            text = "PS5 연결 안내\n현재 앱은 휠의 USB 입력을 휴대폰에서 읽습니다. PS5에 컨트롤러 신호를 보내려면 PS5 호환 입력 어댑터 또는 별도 중계 하드웨어가 필요합니다. 휴대폰 USB-C 포트는 지금 휠을 USB 호스트로 읽는 데 사용 중이므로, 이 앱만으로 PS5에 USB 게임패드로 직접 출력할 수는 없습니다. 인증 우회 기능은 사용하지 않습니다."
            textSize = 13f
            setPadding(0, 8, 0, 12)
        }
        val scan = Button(this).apply {
            text = "USB 휠 검색 / 다시 연결"
            setOnClickListener { scanDevices() }
        }
        val stop = Button(this).apply {
            text = "입력 읽기 중지"
            setOnClickListener {
                stopReader()
                status.text = "입력 읽기를 중지했어요"
                log("입력 읽기를 사용자가 중지함")
            }
        }
        output = TextView(this).apply {
            textSize = 13f
            text = "USB-C OTG로 KMP4-111을 연결한 뒤 검색하세요.\n핸들·버튼·페달의 원시 입력값이 아래에 표시됩니다."
            setTextIsSelectable(true)
        }
        root.addView(title)
        root.addView(status)
        root.addView(ps5Info)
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
            if (output.text.length > 14000) {
                output.text = output.text.substring(output.text.length - 9000)
            }
        }
    }

    private fun scanDevices() {
        stopReader()
        output.text = "USB 장치를 검색하는 중..."
        val devices = manager.deviceList.values
        if (devices.isEmpty()) {
            log("USB 장치를 찾지 못했어요. OTG 연결과 휠 전원을 확인하세요.")
            status.text = "휠을 찾지 못했어요"
            return
        }
        for (device in devices) {
            log("\n장치 발견: ${device.deviceName}")
            log("VID:PID = %04X:%04X".format(device.vendorId, device.productId))
            log("USB 클래스=${device.deviceClass}, 서브클래스=${device.deviceSubclass}")
            log("인터페이스 수: ${device.interfaceCount}")
            if (manager.hasPermission(device)) inspect(device) else requestPermission(device)
        }
    }

    private fun requestPermission(device: UsbDevice) {
        val intent = Intent(permissionAction).setPackage(packageName)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val pending = PendingIntent.getBroadcast(this, device.deviceId, intent, flags)
        manager.requestPermission(device, pending)
        log("Android USB 권한 요청: ${device.deviceName}")
    }

    private fun inspect(device: UsbDevice) {
        val connection = manager.openDevice(device)
        if (connection == null) {
            log("USB 장치를 열 수 없어요. 다시 연결하고 권한을 허용해 주세요.")
            status.text = "USB 장치를 열 수 없음"
            return
        }
        usbConnection = connection
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            log("인터페이스 $i: 클래스=${intf.interfaceClass}, 서브클래스=${intf.interfaceSubclass}, 프로토콜=${intf.interfaceProtocol}")
            for (j in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(j)
                val dir = if (ep.direction == 0x80) "입력(IN)" else "출력(OUT)"
                val type = when (ep.type) { 0 -> "제어"; 1 -> "등시성"; 2 -> "벌크"; 3 -> "인터럽트"; else -> "알 수 없음" }
                log("  엔드포인트 $j: $dir / $type / 주소=0x%02X / 최대패킷=${ep.maxPacketSize}".format(ep.address))
            }
            if (intf.interfaceClass == 3) {
                val descriptor = ByteArray(512)
                val length = connection.controlTransfer(
                    0x81, 0x06, 0x2200, intf.id, descriptor, descriptor.size, 1000
                )
                if (length > 0) {
                    val hex = descriptor.take(length).joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
                    log("HID 보고서 디스크립터 ($length 바이트): $hex")
                } else {
                    log("HID 보고서 디스크립터를 읽지 못했어요 (결과=$length)")
                }
                val inputEndpoint = (0 until intf.endpointCount)
                    .map { intf.getEndpoint(it) }
                    .firstOrNull { it.direction == 0x80 && it.type == 3 }
                if (inputEndpoint != null) {
                    if (connection.claimInterface(intf, true)) {
                        log("HID 인터페이스 연결 성공. 실시간 입력 읽기를 시작합니다.")
                        startReader(connection, inputEndpoint)
                    } else {
                        log("HID 인터페이스를 사용할 수 없어요.")
                    }
                } else {
                    log("인터럽트 입력(IN) 엔드포인트를 찾지 못했어요.")
                }
            }
        }
        log("USB 검사 완료. 핸들을 돌리고 버튼과 페달을 조작해 입력값을 확인하세요.")
    }

    private fun startReader(connection: UsbDeviceConnection, endpoint: UsbEndpoint) {
        reading.set(false)
        readerThread?.interrupt()
        reading.set(true)
        status.text = "휠 · 버튼 · 페달 입력을 읽는 중"
        log("입력 수신 시작: 핸들 / 버튼 / 가속 페달 / 브레이크 페달")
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
                    log("입력 #$reportCount [$count 바이트] 16진수: $hex | 숫자: $decimal")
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

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.device?.isExternal == true) {
            log("외부 휠의 뒤로가기 입력을 무시했어요: ${event.device?.name ?: "알 수 없는 장치"}")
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
