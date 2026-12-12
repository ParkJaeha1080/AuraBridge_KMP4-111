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
    private var previousReport: ByteArray? = null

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
            text = "PS5 중계 상태: 준비 전\n현재 확인된 것은 휠 → S25 입력까지입니다. PS5로 보내려면 PS5가 지원하는 정식 컨트롤러 어댑터/중계 장치가 필요합니다. S25의 USB-C 한 포트는 현재 휠을 읽는 호스트 역할이므로, 앱 업데이트만으로 PS5용 USB 컨트롤러 출력을 만들 수는 없습니다. 어댑터 모델을 확인하면 해당 장치에 맞는 연결 기능을 추가할 수 있습니다."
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
            text = "연결 안내\n1) KMP4-111을 OTG로 연결하고 [USB 휠 검색]을 누르세요.\n2) 핸들·페달·버튼을 움직이면 바뀐 데이터 항목만 표시됩니다.\n3) 항목 번호와 숫자는 아직 실제 핸들/가속/브레이크 축으로 판별 전인 원시값입니다."
            setTextIsSelectable(true)
        }
        root.addView(title)
        root.addView(status)
        root.addView(Button(this).apply {
            text = "블루투스 게임패드 모드"
            setOnClickListener { startActivity(Intent(this@MainActivity, BluetoothGamepadActivity::class.java)) }
        })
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
        previousReport = null
        log("입력 읽기 시작됨")
        log("이제 핸들, 가속 페달, 브레이크 페달, 버튼을 하나씩 움직여 보세요.")
        log("움직일 때 달라지는 데이터 항목을 비교해 각 조작을 구분합니다.")
        val buffer = ByteArray(maxOf(endpoint.maxPacketSize, 64))
        readerThread = Thread {
            var reportCount = 0
            while (reading.get()) {
                val count = connection.bulkTransfer(endpoint, buffer, buffer.size, 250)
                if (count > 0) {
                    reportCount++
                    val bytes = buffer.copyOf(count)
                    val previous = previousReport
                    if (previous == null || !bytes.contentEquals(previous)) {
                        val changes = if (previous == null) {
                            bytes.indices.joinToString(", ") { index ->
                                "항목 ${index + 1}: ${bytes[index].toInt() and 0xFF}"
                            }
                        } else {
                            bytes.indices
                                .filter { it >= previous.size || bytes[it] != previous[it] }
                                .joinToString(", ") { index ->
                                    val oldValue = if (index < previous.size) previous[index].toInt() and 0xFF else -1
                                    val newValue = bytes[index].toInt() and 0xFF
                                    "항목 ${index + 1}: $oldValue → $newValue"
                                }
                        }
                        log("조작 입력 변화 감지 (#$reportCount)")
                        log(changes.ifBlank { "데이터 길이가 변경됨: ${bytes.size}바이트" })
                        log("설명: 항목 번호는 USB 데이터의 위치이며, 숫자는 장치가 보낸 값입니다. 아직 어떤 항목이 핸들/가속/브레이크인지는 보정 전입니다.")
                        previousReport = bytes
                    }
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
