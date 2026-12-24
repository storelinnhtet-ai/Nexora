package com.nexora.pos.core.printer

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.nexora.pos.core.common.HardwareDevice
import com.nexora.pos.core.common.NexoraError
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.receipt.ReceiptDocument
import com.nexora.pos.core.data.receipt.ReceiptTextFormatter
import com.nexora.pos.core.datastore.NexoraSettings
import com.nexora.pos.core.datastore.PrinterRenderMode
import com.nexora.pos.core.export.ReceiptImageExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

data class PairedPrinterDevice(
    val name: String,
    val macAddress: String
)

enum class PrinterConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

interface ThermalPrinterClient {
    val connectionState: StateFlow<PrinterConnectionState>
    val connectedDevice: StateFlow<PairedPrinterDevice?>
    fun isBluetoothAvailable(): Boolean
    fun hasConnectPermission(): Boolean
    fun listPairedDevices(): NexoraResult<List<PairedPrinterDevice>>
    suspend fun connect(device: PairedPrinterDevice): NexoraResult<Unit>
    suspend fun disconnect()
    suspend fun printReceipt(
        doc: ReceiptDocument,
        settings: NexoraSettings,
        isBurmese: Boolean
    ): NexoraResult<Unit>
    suspend fun printTestPage(settings: NexoraSettings, isBurmese: Boolean): NexoraResult<Unit>
}

/**
 * Bluetooth Classic SPP (ESC/POS) thermal printer implementation.
 *
 * Important hardware capability note:
 * - Requires physical Bluetooth Classic ESC/POS printer hardware for end-to-end verification.
 * - Burmese text automatically uses GS v 0 raster bitmap printing when `containsBurmese` is true
 *   so printers lacking Myanmar font ROMs do not silently output garbled bytes.
 * - Connection and write failures always return [NexoraResult.Failure] and never falsely report success.
 */
class AndroidBluetoothEscPosPrinter(
    private val context: Context,
    private val connectTimeoutMs: Long = 8_000L
) : ThermalPrinterClient {

    private val sppUuid: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private val _connectionState = MutableStateFlow(PrinterConnectionState.DISCONNECTED)
    private val _connectedDevice = MutableStateFlow<PairedPrinterDevice?>(null)
    private var socket: BluetoothSocket? = null

    override val connectionState: StateFlow<PrinterConnectionState> = _connectionState.asStateFlow()
    override val connectedDevice: StateFlow<PairedPrinterDevice?> = _connectedDevice.asStateFlow()

    private fun adapter(): BluetoothAdapter? {
        val manager = context.getSystemService(BluetoothManager::class.java)
        return manager?.adapter
    }

    override fun isBluetoothAvailable(): Boolean {
        val ad = adapter() ?: return false
        return ad.isEnabled
    }

    override fun hasConnectPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    @SuppressLint("MissingPermission")
    override fun listPairedDevices(): NexoraResult<List<PairedPrinterDevice>> {
        if (!hasConnectPermission()) {
            return NexoraResult.Failure(NexoraError.PermissionDenied("BLUETOOTH_CONNECT"))
        }
        val ad = adapter()
            ?: return NexoraResult.Failure(NexoraError.HardwareError(HardwareDevice.BLUETOOTH, "unavailable"))
        if (!ad.isEnabled) {
            return NexoraResult.Failure(NexoraError.HardwareError(HardwareDevice.BLUETOOTH, "disabled"))
        }
        val paired = try {
            ad.bondedDevices.orEmpty().map {
                PairedPrinterDevice(
                    name = it.name ?: it.address,
                    macAddress = it.address
                )
            }.sortedBy { it.name.lowercase() }
        } catch (se: SecurityException) {
            return NexoraResult.Failure(NexoraError.PermissionDenied("BLUETOOTH_CONNECT"))
        }
        return NexoraResult.Success(paired)
    }

    @SuppressLint("MissingPermission")
    override suspend fun connect(device: PairedPrinterDevice): NexoraResult<Unit> = withContext(Dispatchers.IO) {
        if (!hasConnectPermission()) {
            _connectionState.value = PrinterConnectionState.ERROR
            return@withContext NexoraResult.Failure(NexoraError.PermissionDenied("BLUETOOTH_CONNECT"))
        }
        val ad = adapter() ?: run {
            _connectionState.value = PrinterConnectionState.ERROR
            return@withContext NexoraResult.Failure(NexoraError.HardwareError(HardwareDevice.BLUETOOTH, "unavailable"))
        }
        if (!ad.isEnabled) {
            _connectionState.value = PrinterConnectionState.ERROR
            return@withContext NexoraResult.Failure(NexoraError.HardwareError(HardwareDevice.BLUETOOTH, "disabled"))
        }

        disconnectInternal()
        _connectionState.value = PrinterConnectionState.CONNECTING

        val btDevice = try {
            ad.getRemoteDevice(device.macAddress)
        } catch (_: IllegalArgumentException) {
            _connectionState.value = PrinterConnectionState.ERROR
            return@withContext NexoraResult.Failure(NexoraError.ValidationError("printer.mac", "invalid"))
        }

        val candidateSocket = try {
            btDevice.createRfcommSocketToServiceRecord(sppUuid)
        } catch (se: SecurityException) {
            _connectionState.value = PrinterConnectionState.ERROR
            return@withContext NexoraResult.Failure(NexoraError.PermissionDenied("BLUETOOTH_CONNECT"))
        } catch (e: IOException) {
            _connectionState.value = PrinterConnectionState.ERROR
            return@withContext NexoraResult.Failure(NexoraError.HardwareError(HardwareDevice.PRINTER, "socket_create_failed"))
        }

        val connected = withTimeoutOrNull(connectTimeoutMs) {
            try {
                candidateSocket.connect()
                true
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }

        if (connected == true && candidateSocket.isConnected) {
            socket = candidateSocket
            _connectedDevice.value = device
            _connectionState.value = PrinterConnectionState.CONNECTED
            NexoraResult.Success(Unit)
        } else {
            runCatching { candidateSocket.close() }
            _connectedDevice.value = null
            _connectionState.value = PrinterConnectionState.ERROR
            val reason = if (connected == null) "connect_timeout" else "connect_failed"
            NexoraResult.Failure(NexoraError.HardwareError(HardwareDevice.PRINTER, reason))
        }
    }

    override suspend fun disconnect() = withContext(Dispatchers.IO) {
        disconnectInternal()
    }

    private fun disconnectInternal() {
        runCatching { socket?.close() }
        socket = null
        _connectedDevice.value = null
        _connectionState.value = PrinterConnectionState.DISCONNECTED
    }

    override suspend fun printReceipt(
        doc: ReceiptDocument,
        settings: NexoraSettings,
        isBurmese: Boolean
    ): NexoraResult<Unit> = withContext(Dispatchers.IO) {
        val activeSocket = socket
        if (activeSocket == null || !activeSocket.isConnected) {
            return@withContext NexoraResult.Failure(
                NexoraError.HardwareError(HardwareDevice.PRINTER, "not_connected")
            )
        }

        val plainText = ReceiptTextFormatter.formatPlainText(doc, settings.printerPaperWidthMm, isBurmese)
        val mustRasterize = settings.printerRenderMode == PrinterRenderMode.RASTER_BITMAP ||
            EscPosEncoder.containsBurmese(plainText)

        val payload = try {
            if (mustRasterize) {
                val dotWidth = EscPosEncoder.dotWidthForPaper(settings.printerPaperWidthMm)
                val bitmap = ReceiptImageExporter.renderReceiptBitmap(
                    doc = doc,
                    paperWidthMm = settings.printerPaperWidthMm,
                    isBurmese = isBurmese,
                    targetWidthPx = dotWidth
                )
                try {
                    EscPosEncoder.encodeBitmapRaster(bitmap, density = settings.printerDensity)
                } finally {
                    bitmap.recycle()
                }
            } else {
                EscPosEncoder.encodePlainText(plainText)
            }
        } catch (e: Exception) {
            return@withContext NexoraResult.Failure(
                NexoraError.HardwareError(HardwareDevice.PRINTER, "encode_failed:${e.javaClass.simpleName}")
            )
        }

        writePayload(activeSocket, payload)
    }

    override suspend fun printTestPage(
        settings: NexoraSettings,
        isBurmese: Boolean
    ): NexoraResult<Unit> = withContext(Dispatchers.IO) {
        val activeSocket = socket
        if (activeSocket == null || !activeSocket.isConnected) {
            return@withContext NexoraResult.Failure(
                NexoraError.HardwareError(HardwareDevice.PRINTER, "not_connected")
            )
        }
        val sep = "-".repeat(ReceiptTextFormatter.lineWidthForPaper(settings.printerPaperWidthMm))
        val text = buildString {
            appendLine(settings.businessName)
            appendLine(sep)
            appendLine("NEXORA PRINTER TEST")
            appendLine("Paper: ${settings.printerPaperWidthMm} mm")
            appendLine("Mode: ${settings.printerRenderMode.name}")
            appendLine("Density: ${settings.printerDensity}/5")
            if (isBurmese) appendLine("မြန်မာစာ စမ်းသပ်ချက် အောင်မြင်ပါသည်။")
            appendLine(sep)
        }
        val payload = if (settings.printerRenderMode == PrinterRenderMode.RASTER_BITMAP ||
            EscPosEncoder.containsBurmese(text)
        ) {
            val dotWidth = EscPosEncoder.dotWidthForPaper(settings.printerPaperWidthMm)
            val bitmap = ReceiptImageExporter.renderTextBlockBitmap(text, dotWidth)
            try {
                EscPosEncoder.encodeBitmapRaster(bitmap, density = settings.printerDensity)
            } finally {
                bitmap.recycle()
            }
        } else {
            EscPosEncoder.encodePlainText(text)
        }
        writePayload(activeSocket, payload)
    }

    private fun writePayload(activeSocket: BluetoothSocket, payload: ByteArray): NexoraResult<Unit> = try {
        val out = activeSocket.outputStream
        out.write(payload)
        out.flush()
        NexoraResult.Success(Unit)
    } catch (_: IOException) {
        _connectionState.value = PrinterConnectionState.ERROR
        NexoraResult.Failure(NexoraError.HardwareError(HardwareDevice.PRINTER, "write_failed"))
    }
}
