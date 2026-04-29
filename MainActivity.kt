package com.example.keypadlock

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.keypadlock.ui.theme.KeypadLockTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresPermission
import androidx.compose.runtime.LaunchedEffect
import java.nio.charset.Charset
import java.util.UUID


class MainActivity : ComponentActivity() {

    //variable for BLE management
    private lateinit var bleManager: BleManager

    //makes a permission request handler, The API is used to request multiple permissions at once
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        //checks if all permissions werr granted
        val allGranted = results.values.all { it }
        Log.d("BLE", "Permissions result: $results")
        if (allGranted) {
            Log.d("BLE", "All permissions granted, starting scan")
            bleManager.startScan()
        } else {
            Log.e("BLE", "Not all permissions granted")
        }
    }

    //Required for apps to run correctly, calls the componentActivity setup
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        //initializes the BLS manager from above
        bleManager = BleManager(this)

        //All this is setup for the BLE similar to the I2C protocol
        setContent {
            KeypadLockTheme {
                var bleStatus by remember { mutableStateOf("Not connected") }

                LaunchedEffect(Unit) {
                    bleManager.onStatus = { msg -> bleStatus = msg }
                }

                //code for the keypad UI
                KeypadScreen(
                    statusText = bleStatus,
                    onConnect = { requestBlePermissionsAndScan() },
                    onEnter = { code ->
                        bleManager.sendCode(code)
                    }
                )
            }
        }
    }

    //this is for the BLE permissions when you first press connect to the lock on a new phone
    private fun requestBlePermissionsAndScan() {
        val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        } else {
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        }
        Log.d("BLE", "Requesting permissions: ${permissions.joinToString()}")
        permissionLauncher.launch(permissions)
    }

    override fun onDestroy() {
        bleManager.disconnect()
        super.onDestroy()
    }
}

//This is where the meat of the BLE is happening and the logs that send back the info
class BleManager(private val context: Context) {

    companion object {
        private const val TAG = "BleManager"
        //code for the ESP32
        val SERVICE_UUID: UUID = UUID.fromString("12345678-1234-1234-1234-1234567890ab")
        val COMMAND_CHAR_UUID: UUID = UUID.fromString("12345678-1234-1234-1234-1234567890ac")
    }

    private val bluetoothManager = context.getSystemService(BluetoothManager::class.java)
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager?.adapter

    private var bluetoothGatt: BluetoothGatt? = null
    private var commandCharacteristic: BluetoothGattCharacteristic? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    var onStatus: ((String) -> Unit)? = null

    private val scanCallback = object : ScanCallback() {
        @RequiresPermission(Manifest.permission.BLUETOOTH_SCAN)
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val deviceName = result.scanRecord?.deviceName ?: device.name ?: "Unknown"
            val rssi = result.rssi

            Log.d(TAG, "Found device: $deviceName (${device.address}) RSSI: $rssi")

            // Log advertised services
            result.scanRecord?.serviceUuids?.forEach { uuid ->
                Log.d(TAG, "  Service UUID: $uuid")
            }

            handler.post {
                onStatus?.invoke("Found: $deviceName")
            }

            if (deviceName == "ESP32_Lock") {
                Log.d(TAG, "Found ESP32_Lock! Stopping scan and connecting...")
                bluetoothAdapter?.bluetoothLeScanner?.stopScan(this)

                handler.postDelayed({
                    connectToDevice(device)
                }, 500)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.e(TAG, "Scan failed with error: $errorCode")
            handler.post {
                onStatus?.invoke("Scan failed: $errorCode")
            }
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            Log.d(TAG, "Batch scan results: ${results.size} devices")
        }
    }

    //more BLE stuff and logs for debugging
    private val gattCallback = object : BluetoothGattCallback() {
        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            Log.d(TAG, "Connection state changed. Status: $status, NewState: $newState")

            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.e(TAG, "GATT error: $status")
                handler.post {
                    onStatus?.invoke("GATT error: $status")
                }
                gatt.close()
                return
            }

            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    Log.d(TAG, "Connected to GATT server")
                    handler.post {
                        onStatus?.invoke("Connected, discovering services...")
                    }
                    gatt.discoverServices()
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    Log.d(TAG, "Disconnected from GATT server")
                    handler.post {
                        onStatus?.invoke("Disconnected")
                    }
                    commandCharacteristic = null
                    gatt.close()
                }
            }
        }

        //more logs for when the stuff is connected
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            Log.d(TAG, "Services discovered. Status: $status")

            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.e(TAG, "Service discovery failed: $status")
                handler.post {
                    onStatus?.invoke("Service discovery failed: $status")
                }
                return
            }

            // Log all discovered services
            gatt.services.forEach { service ->
                Log.d(TAG, "Service: ${service.uuid}")
                service.characteristics.forEach { char ->
                    Log.d(TAG, "  Characteristic: ${char.uuid}")
                }
            }

            val service = gatt.getService(SERVICE_UUID)
            if (service == null) {
                Log.e(TAG, "Service $SERVICE_UUID not found!")
                handler.post {
                    onStatus?.invoke("Service not found")
                }
                return
            }

            val characteristic = service.getCharacteristic(COMMAND_CHAR_UUID)
            if (characteristic != null) {
                commandCharacteristic = characteristic
                Log.d(TAG, "Command characteristic found!")
                handler.post {
                    onStatus?.invoke("Ready")
                }
            } else {
                Log.e(TAG, "Command characteristic not found")
                handler.post {
                    onStatus?.invoke("Command characteristic not found")
                }
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            Log.d(TAG, "Characteristic write. Status: $status")
            if (status == BluetoothGatt.GATT_SUCCESS) {
                handler.post {
                    onStatus?.invoke("PIN sent")
                }
            } else {
                handler.post {
                    onStatus?.invoke("Write failed: $status")
                }
            }
        }
    }

    //more logs for when it finds the wrong device
    @SuppressLint("MissingPermission")
    fun startScan() {
        val scanner = bluetoothAdapter?.bluetoothLeScanner
        if (scanner == null) {
            Log.e(TAG, "Bluetooth scanner not available")
            onStatus?.invoke("Bluetooth not available")
            return
        }

        if (bluetoothAdapter?.isEnabled != true) {
            Log.e(TAG, "Bluetooth is not enabled")
            onStatus?.invoke("Please enable Bluetooth")
            return
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        Log.d(TAG, "Starting BLE scan...")
        onStatus?.invoke("Scanning...")

        // Scan without filter to see all devices
        scanner.startScan(null, settings, scanCallback)

        // Stop scan after 10 seconds
        handler.postDelayed({
            Log.d(TAG, "Scan timeout - stopping scan")
            scanner.stopScan(scanCallback)
            if (bluetoothGatt == null) {
                onStatus?.invoke("Device not found")
            }
        }, 10000)
    }

    @SuppressLint("MissingPermission")
    private fun connectToDevice(device: BluetoothDevice) {
        Log.d(TAG, "Connecting to device: ${device.address}")
        handler.post {
            onStatus?.invoke("Connecting...")
        }

        bluetoothGatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(context, false, gattCallback)
        }
    }

    @SuppressLint("MissingPermission")
    fun sendCode(code: String) {
        val gatt = bluetoothGatt
        val characteristic = commandCharacteristic

        if (gatt == null || characteristic == null) {
            Log.w(TAG, "Cannot send code - not connected")
            onStatus?.invoke("Not connected yet")
            return
        }

        val bytes = code.toByteArray(Charset.forName("UTF-8"))
        Log.d(TAG, "Sending code: $code (${bytes.size} bytes)")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val result = gatt.writeCharacteristic(
                characteristic,
                bytes,
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            )
            Log.d(TAG, "Write result: $result")
            onStatus?.invoke("Write requested: $result")
        } else {
            @Suppress("DEPRECATION")
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            characteristic.value = bytes
            @Suppress("DEPRECATION")
            val result = gatt.writeCharacteristic(characteristic)
            Log.d(TAG, "Write result: $result")
            onStatus?.invoke("Write requested: $result")
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        Log.d(TAG, "Disconnecting...")
        bluetoothGatt?.disconnect()
        bluetoothGatt?.close()
        bluetoothGatt = null
        commandCharacteristic = null
    }
}

// functions for the actual keypadUI
@Composable
fun KeypadScreen(
    statusText: String,
    onConnect: () -> Unit,
    onEnter: (String) -> Unit
) {
    var code by remember { mutableStateOf("") }

    //display
    val keys = listOf(
        listOf("1","2","3"),
        listOf("4","5","6"),
        listOf("7","8","9"),
        listOf("C","0","↵")
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = statusText,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center
        )

        Button(
            onClick = onConnect,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Connect to Lock")
        }

        Text(
            text = if (code.isEmpty()) " " else "•".repeat(code.length),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.weight(1f))

        keys.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                row.forEach { label ->
                    KeypadButton(
                        label = label,
                        modifier = Modifier.weight(1f)
                    ) {
                        when (label) {
                            "C" -> code = ""
                            "↵" -> {
                                onEnter(code)
                                code = ""
                            }
                            else -> if (code.length < 12) code += label
                        }
                    }
                }
            }
        }
    }
}

//setting for the keypad buttons
@Composable
fun KeypadButton(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        modifier = modifier.aspectRatio(1f),
        contentPadding = PaddingValues(0.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.headlineMedium
        )
    }
}