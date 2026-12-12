package dev.aurabridge

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executor

class BluetoothGamepadActivity : Activity() {
    private lateinit var logView: TextView
    private lateinit var statusView: TextView
    private var adapter: BluetoothAdapter? = null
    private var hid: BluetoothHidDevice? = null
    private var registered = false
    private val permissionCode = 4102

    private val descriptor = byteArrayOf(
        0x05, 0x01, 0x09, 0x05, 0xA1.toByte(), 0x01,
        0x85.toByte(), 0x01,
        0x05, 0x09, 0x19, 0x01, 0x29, 0x08,
        0x15, 0x00, 0x25, 0x01, 0x95.toByte(), 0x08,
        0x75, 0x01, 0x81.toByte(), 0x02,
        0x05, 0x01, 0x15, 0x81.toByte(), 0x25, 0x7F,
        0x09, 0x30, 0x09, 0x31, 0x09, 0x33, 0x09, 0x34,
        0x75, 0x08, 0x95.toByte(), 0x04, 0x81.toByte(), 0x02,
        0xC0.toByte()
    )

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(device: BluetoothDevice?, isRegistered: Boolean) {
            registered = isRegistered
            append(if (isRegistered) {
                "HID 등록 성공: AuraBridge Gamepad가 블루투스 게임패드 기기로 등록됐어요."
            } else {
                "HID 등록 해제됨: 앱이 화면에 보이는 상태인지 확인하고 다시 시작해 주세요."
            })
            statusView.text = if (isRegistered) "게임패드 등록됨 · 호스트 연결 대기" else "등록되지 않음"
        }

        override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
            val stateText = when (state) {
                BluetoothProfile.STATE_CONNECTED -> "호스트 연결 성공"
                BluetoothProfile.STATE_CONNECTING -> "호스트 연결 중"
                BluetoothProfile.STATE_DISCONNECTED -> "호스트 연결 끊김"
                BluetoothProfile.STATE_DISCONNECTING -> "호스트 연결 해제 중"
                else -> "알 수 없는 연결 상태: " + state
            }
            append(stateText + (device?.name?.let { " / " + it } ?: ""))
            statusView.text = stateText
        }
    }

    private val listener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile != BluetoothProfile.HID_DEVICE) return
            hid = proxy as BluetoothHidDevice
            append("Android HID Device 서비스에 연결됐어요.")
            registerGamepad()
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.HID_DEVICE) {
                hid = null
                registered = false
                append("HID 서비스 연결이 끊겼어요.")
                statusView.text = "HID 서비스 연결 끊김"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 22, 22, 18)
        }
        val title = TextView(this).apply {
            text = "AuraBridge Bluetooth HID"
            textSize = 22f
            gravity = Gravity.CENTER
        }
        statusView = TextView(this).apply {
            text = "등록 전"
            textSize = 17f
            setPadding(0, 14, 0, 10)
        }
        val explanation = TextView(this).apply {
            text = "이 기능은 S25를 표준 Bluetooth HID 게임패드로 등록하는 실험 기능입니다. 등록 성공과 PS5 호환은 서로 달라요. PS5가 기기를 받아들이는지는 직접 페어링해 확인해야 합니다. 휠과 페달의 값은 아직 보정되지 않았으므로 실제 조작 데이터는 전송하지 않습니다."
            textSize = 14f
            setPadding(0, 8, 0, 12)
        }
        val start = Button(this).apply {
            text = "HID 게임패드 등록 시작"
            setOnClickListener { begin() }
        }
        val stop = Button(this).apply {
            text = "HID 등록 해제"
            setOnClickListener {
                try {
                    if (hid != null && registered) hid?.unregisterApp()
                    registered = false
                    statusView.text = "등록 해제 요청"
                    append("HID 등록 해제를 요청했어요.")
                } catch (e: Exception) {
                    append("등록 해제 오류: " + e.message)
                }
            }
        }
        logView = TextView(this).apply {
            textSize = 13f
            text = "안내: 시작 버튼을 누르고 Android 권한 요청을 허용하세요. 등록 성공 후 호스트(PS5 등)가 검색하고 연결할 수 있는지 확인합니다."
            setTextIsSelectable(true)
        }
        root.addView(title)
        root.addView(statusView)
        root.addView(explanation)
        root.addView(start)
        root.addView(stop)
        root.addView(ScrollView(this).apply { addView(logView) },
            LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun begin() {
        if (Build.VERSION.SDK_INT < 28) {
            append("이 기능은 Android 9(API 28) 이상이 필요합니다.")
            return
        }
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), permissionCode)
            return
        }
        try {
            adapter = getSystemService(BluetoothManager::class.java)?.adapter
            val bt = adapter
            if (bt == null) {
                append("Bluetooth 어댑터를 찾을 수 없습니다.")
                return
            }
            if (!bt.isEnabled) {
                append("Bluetooth가 꺼져 있습니다. 휴대전화 설정에서 Bluetooth를 켠 뒤 다시 눌러 주세요.")
                startActivity(android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
                return
            }
            if (hid != null) {
                registerGamepad()
                return
            }
            append("Android Bluetooth HID Device 프로필을 요청합니다.")
            if (!bt.getProfileProxy(this, listener, BluetoothProfile.HID_DEVICE)) {
                append("HID Device 프로필을 열지 못했습니다. 기기 제조사에서 기능을 비활성화했을 수 있습니다.")
            }
        } catch (e: SecurityException) {
            append("Bluetooth 권한 오류: " + e.message)
        } catch (e: Exception) {
            append("Bluetooth 시작 오류: " + e.javaClass.simpleName + ": " + e.message)
        }
    }

    private fun registerGamepad() {
        val service = hid ?: return
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), permissionCode)
            return
        }
        try {
            val subclass = (BluetoothHidDevice.SUBCLASS1_NONE.toInt() or
                BluetoothHidDevice.SUBCLASS2_GAMEPAD.toInt()).toByte()
            val sdp = BluetoothHidDeviceAppSdpSettings(
                "AuraBridge Gamepad",
                "KMP4-111 wheel bridge",
                "AuraBridge",
                subclass,
                descriptor
            )
            val accepted = service.registerApp(
                sdp,
                null,
                null,
                Executor { task -> runOnUiThread(task) },
                callback
            )
            append(if (accepted) {
                "등록 요청을 전송했어요. 실제 성공 여부는 Android 시스템 콜백으로 확인합니다."
            } else {
                "등록 요청이 거부됐어요. 다른 HID 앱이 사용 중이거나 기기에서 지원하지 않을 수 있습니다."
            })
        } catch (e: SecurityException) {
            append("권한 오류: " + e.message)
        } catch (e: Exception) {
            append("HID 등록 오류: " + e.javaClass.simpleName + ": " + e.message)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == permissionCode) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                append("Bluetooth 연결 권한이 허용됐어요.")
                begin()
            } else {
                append("Bluetooth 연결 권한이 거부되어 시작할 수 없습니다.")
            }
        }
    }

    private fun append(message: String) {
        runOnUiThread {
            logView.append("\n" + message)
            if (logView.text.length > 10000) {
                logView.text = logView.text.substring(logView.text.length - 7000)
            }
        }
    }

    override fun onDestroy() {
        try {
            if (registered) hid?.unregisterApp()
            if (hid != null) adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }
}
