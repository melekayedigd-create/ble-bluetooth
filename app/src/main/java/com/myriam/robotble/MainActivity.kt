package com.myriam.robotble

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import java.util.UUID

@SuppressLint("MissingPermission", "ClickableViewAccessibility", "SetTextI18n")
class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private var btAdapter: BluetoothAdapter? = null
    private var scanner: BluetoothLeScanner? = null
    private var gatt: BluetoothGatt? = null
    private var txChar: BluetoothGattCharacteristic? = null

    private val found = LinkedHashMap<String, BluetoothDevice>()
    private val names = ArrayList<String>()
    private lateinit var listAdapter: ArrayAdapter<String>
    private lateinit var status: TextView
    private lateinit var scanBtn: Button
    private lateinit var autoBtn: Button
    private lateinit var speedLabel: TextView

    private var scanning = false
    private var autoOn = false
    private var repeatCmd: String? = null

    // Serial characteristic used by HM-10, AT-09, BT05, HC-08 and most BLE serial modules
    private val serialUuid: UUID = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb")

    // Sends the held direction again every 150 ms so the robot keeps going
    private val repeater = object : Runnable {
        override fun run() {
            val c = repeatCmd ?: return
            send(c)
            handler.postDelayed(this, 150)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mgr = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager?
        btAdapter = mgr?.adapter
        buildUi()
        if (btAdapter == null) setStatus("This phone has no Bluetooth.")
        askPermissions()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        if (scanning) stopScan()
        gatt?.close()
        gatt = null
    }

    // ---------- permissions ----------
    private fun neededPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun hasPermissions(): Boolean =
        neededPermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun askPermissions() {
        if (!hasPermissions()) requestPermissions(neededPermissions(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        setStatus(if (hasPermissions()) "Ready. Tap Scan." else "Bluetooth permission is needed to find the robot.")
    }

    // ---------- scanning ----------
    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val d = result.device
            val name = result.scanRecord?.deviceName ?: d.name ?: return
            if (!found.containsKey(d.address)) {
                found[d.address] = d
                names.add("$name   (${d.address})")
                listAdapter.notifyDataSetChanged()
            }
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            scanBtn.text = "Scan"
            setStatus("Scan failed (code $errorCode). Turn Bluetooth off and on, then try again.")
        }
    }

    private fun toggleScan() {
        val a = btAdapter
        if (a == null) { setStatus("This phone has no Bluetooth."); return }
        if (!hasPermissions()) { askPermissions(); return }
        if (!a.isEnabled) { setStatus("Turn Bluetooth on first."); return }
        if (scanning) { stopScan(); return }
        found.clear()
        names.clear()
        listAdapter.notifyDataSetChanged()
        scanner = a.bluetoothLeScanner
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner?.startScan(null, settings, scanCallback)
        scanning = true
        scanBtn.text = "Stop scan"
        setStatus(
            if (Build.VERSION.SDK_INT < 31) "Scanning… (Location must be ON on this phone). Tap your module."
            else "Scanning… tap your module in the list."
        )
        handler.postDelayed({ if (scanning) stopScan() }, 12000)
    }

    private fun stopScan() {
        try { scanner?.stopScan(scanCallback) } catch (e: Exception) { }
        scanning = false
        scanBtn.text = "Scan"
    }

    // ---------- connection ----------
    private fun connect(d: BluetoothDevice) {
        if (scanning) stopScan()
        gatt?.close()
        gatt = null
        txChar = null
        setStatus("Connecting to ${d.name ?: d.address}…")
        gatt = d.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, st: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                ui { setStatus("Connected. Looking for the serial channel…") }
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                txChar = null
                g.close()
                if (gatt === g) gatt = null
                ui { setStatus("Disconnected" + (if (st != 0) " (code $st)." else ".") + " Tap Scan to reconnect.") }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, st: Int) {
            val writeFlags = BluetoothGattCharacteristic.PROPERTY_WRITE or
                    BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
            val writable = g.services
                .filter {
                    val u = it.uuid.toString()
                    !u.startsWith("00001800") && !u.startsWith("00001801")
                }
                .flatMap { it.characteristics }
                .filter { (it.properties and writeFlags) != 0 }
            txChar = writable.firstOrNull { it.uuid == serialUuid } ?: writable.firstOrNull()
            ui {
                setStatus(
                    if (txChar != null) "Connected to the robot ✓"
                    else "Connected, but this module has no serial channel."
                )
            }
        }
    }

    // ---------- sending ----------
    private fun send(text: String) {
        val g = gatt ?: return
        val c = txChar ?: return
        val bytes = text.toByteArray()
        val type =
            if ((c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0)
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, bytes, type)
        } else {
            legacyWrite(g, c, bytes, type)
        }
    }

    @Suppress("DEPRECATION")
    private fun legacyWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, bytes: ByteArray, type: Int) {
        c.writeType = type
        c.value = bytes
        g.writeCharacteristic(c)
    }

    // ---------- UI ----------
    private fun ui(block: () -> Unit) {
        handler.post { block() }
    }

    private fun setStatus(t: String) {
        status.text = t
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun button(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 17f
            setOnClickListener { onClick() }
        }

    private fun holdButton(label: String, cmd: String): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 22f
            setOnTouchListener { v, e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        v.isPressed = true
                        if (autoOn) { autoOn = false; autoBtn.text = "Start forward/back loop" }
                        repeatCmd = cmd
                        handler.removeCallbacks(repeater)
                        handler.post(repeater)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.isPressed = false
                        repeatCmd = null
                        handler.removeCallbacks(repeater)
                        send("S")
                    }
                }
                true
            }
        }

    private fun cell(v: View?): View {
        val lp = LinearLayout.LayoutParams(0, dp(76), 1f)
        lp.setMargins(dp(4), dp(4), dp(4), dp(4))
        val view = v ?: View(this)
        view.layoutParams = lp
        return view
    }

    private fun row(vararg views: View?): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            views.forEach { addView(cell(it)) }
        }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(20))
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0D3B3E"))
            addView(root)
        }

        root.addView(TextView(this).apply {
            text = "Robot BLE remote"
            textSize = 26f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
        })
        status = TextView(this).apply {
            text = "Tap Scan to find your Bluetooth module."
            textSize = 15f
            setTextColor(Color.parseColor("#A9C9CA"))
            setPadding(0, dp(6), 0, dp(10))
        }
        root.addView(status)

        scanBtn = button("Scan") { toggleScan() }
        root.addView(scanBtn)

        listAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, names)
        val list = ListView(this).apply {
            adapter = listAdapter
            setBackgroundColor(Color.WHITE)
            setOnItemClickListener { _, _, pos, _ ->
                found.values.elementAtOrNull(pos)?.let { connect(it) }
            }
        }
        root.addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(170)))

        root.addView(TextView(this).apply {
            text = "Drive (hold a button)"
            textSize = 18f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(16), 0, dp(4))
        })
        root.addView(row(null, holdButton("▲", "F"), null))
        root.addView(row(holdButton("◀", "L"), button("STOP") {
            repeatCmd = null
            autoOn = false
            autoBtn.text = "Start forward/back loop"
            send("X")
        }, holdButton("▶", "R")))
        root.addView(row(null, holdButton("▼", "B"), null))

        autoBtn = button("Start forward/back loop") {
            autoOn = !autoOn
            send(if (autoOn) "A" else "X")
            autoBtn.text = if (autoOn) "Stop the loop" else "Start forward/back loop"
        }
        root.addView(autoBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(64)).apply {
            topMargin = dp(10)
        })

        speedLabel = TextView(this).apply {
            text = "Speed: 150"
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(0, dp(14), 0, 0)
            gravity = Gravity.START
        }
        root.addView(speedLabel)
        val seek = SeekBar(this).apply {
            max = 215          // 40 + 215 = 255
            progress = 110     // 150
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    speedLabel.text = "Speed: ${40 + p}"
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {
                    send("V${40 + s.progress}\n")
                }
            })
        }
        root.addView(seek, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)))

        setContentView(scroll)
    }
}
