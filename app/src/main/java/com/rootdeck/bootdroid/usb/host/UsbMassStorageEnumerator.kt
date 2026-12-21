package com.rootdeck.bootdroid.usb.host

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.rootdeck.bootdroid.logging.RedactedLogBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class UsbStorageTarget(
    val deviceKey: String,
    val deviceId: Int,
    val vendorId: Int,
    val productId: Int,
    val manufacturerName: String,
    val productName: String,
    val interfaceClass: Int,
    val interfaceSubclass: Int,
    val interfaceProtocol: Int,
    val transportLabel: String,
    val isSupported: Boolean,
    val unsupportedReason: String?,
    val hasPermission: Boolean,
    val capacityBytes: Long? = null,
    val blockSizeBytes: Int? = null,
    val isConnected: Boolean = true
) {
    val displayTitle: String
        get() = listOf(manufacturerName, productName)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .ifBlank { "USB Mass Storage (VID:%04X PID:%04X)".format(vendorId, productId) }
}

class AndroidUsbBotTransport(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val bulkInEndpoint: UsbEndpoint,
    private val bulkOutEndpoint: UsbEndpoint
) : RawBulkTransport {

    override val maxTransferBytes: Int
        get() = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            UsbBotScsiDevice.MAX_PRE_API28_TRANSFER_BYTES
        } else {
            UsbBotScsiDevice.MAX_MODERN_TRANSFER_BYTES
        }

    override fun bulkOut(data: ByteArray, length: Int, timeoutMs: Int): Int {
        return connection.bulkTransfer(bulkOutEndpoint, data, length, timeoutMs)
    }

    override fun bulkIn(buffer: ByteArray, length: Int, timeoutMs: Int): Int {
        return connection.bulkTransfer(bulkInEndpoint, buffer, length, timeoutMs)
    }

    override fun resetRecovery() {
        // Class-specific Bulk-Only Mass Storage Reset (bmRequestType=0x21, bRequest=0xFF)
        connection.controlTransfer(
            0x21,
            0xFF,
            0,
            usbInterface.id,
            null,
            0,
            5_000
        )
        // Clear endpoint HALT on bulk IN and bulk OUT
        connection.controlTransfer(0x02, 0x01, 0, bulkInEndpoint.address, null, 0, 2_000)
        connection.controlTransfer(0x02, 0x01, 0, bulkOutEndpoint.address, null, 0, 2_000)
    }

    override fun close() {
        runCatching { connection.releaseInterface(usbInterface) }
        runCatching { connection.close() }
    }
}

class UsbMassStorageEnumerator(private val context: Context) {

    private val usbManager: UsbManager? =
        context.getSystemService(Context.USB_SERVICE) as? UsbManager

    fun enumerateTargets(): List<UsbStorageTarget> {
        val manager = usbManager ?: return emptyList()
        val devices = manager.deviceList.values
        val targets = mutableListOf<UsbStorageTarget>()

        for (device in devices) {
            val inspection = inspectDeviceInterfaces(device) ?: continue
            val hasPerm = manager.hasPermission(device)
            targets += UsbStorageTarget(
                deviceKey = device.deviceName,
                deviceId = device.deviceId,
                vendorId = device.vendorId,
                productId = device.productId,
                manufacturerName = device.manufacturerName?.trim().orEmpty(),
                productName = device.productName?.trim().orEmpty(),
                interfaceClass = inspection.usbInterface.interfaceClass,
                interfaceSubclass = inspection.usbInterface.interfaceSubclass,
                interfaceProtocol = inspection.usbInterface.interfaceProtocol,
                transportLabel = inspection.transportLabel,
                isSupported = inspection.isSupported,
                unsupportedReason = inspection.unsupportedReason,
                hasPermission = hasPerm
            )
        }
        return targets
    }

    suspend fun probeCapacityIfPermitted(target: UsbStorageTarget): UsbStorageTarget =
        withContext(Dispatchers.IO) {
            if (!target.isSupported || !target.hasPermission) return@withContext target
            runCatching {
                openScsiDevice(target.deviceKey).use { scsi ->
                    val info = scsi.initialize()
                    target.copy(
                        capacityBytes = info.totalBytes,
                        blockSizeBytes = info.blockSizeBytes,
                        manufacturerName = target.manufacturerName.ifBlank { info.vendor },
                        productName = target.productName.ifBlank { info.product }
                    )
                }
            }.getOrElse { err ->
                RedactedLogBuffer.w("UsbHost", "Capacity probe failed: ${err.message ?: err.javaClass.simpleName}")
                target
            }
        }

    fun openScsiDevice(deviceKey: String): UsbBotScsiDevice {
        val manager = usbManager ?: throw IllegalStateException("USB Host service unavailable on this device")
        val device = manager.deviceList[deviceKey]
            ?: throw BotTransportException.Disconnected("Selected USB drive is no longer connected")
        if (!manager.hasPermission(device)) {
            throw SecurityException("USB permission not granted for target device")
        }

        val inspection = inspectDeviceInterfaces(device)
            ?: throw BotTransportException.PhaseError("No USB Mass Storage interface found on device")
        if (!inspection.isSupported) {
            throw UnsupportedOperationException(
                inspection.unsupportedReason ?: "Unsupported USB storage transport (${inspection.transportLabel})"
            )
        }
        val bulkIn = inspection.bulkIn
            ?: throw BotTransportException.PhaseError("Missing Bulk IN endpoint")
        val bulkOut = inspection.bulkOut
            ?: throw BotTransportException.PhaseError("Missing Bulk OUT endpoint")

        val connection = manager.openDevice(device)
            ?: throw BotTransportException.Disconnected("Unable to open USB device connection")
        if (!connection.claimInterface(inspection.usbInterface, true)) {
            connection.close()
            throw BotTransportException.PhaseError("Failed to claim USB Mass Storage interface")
        }

        val transport = AndroidUsbBotTransport(
            connection = connection,
            usbInterface = inspection.usbInterface,
            bulkInEndpoint = bulkIn,
            bulkOutEndpoint = bulkOut
        )
        return UsbBotScsiDevice(transport = transport)
    }

    fun requestPermission(target: UsbStorageTarget) {
        val manager = usbManager ?: return
        val device = manager.deviceList[target.deviceKey] ?: return
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pi = PendingIntent.getBroadcast(context, target.deviceId, intent, flags)
        manager.requestPermission(device, pi)
    }

    fun registerUsbEventsReceiver(
        onPermissionResult: (deviceKey: String?, granted: Boolean) -> Unit,
        onDeviceTopologyChanged: (detachedKey: String?) -> Unit
    ): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                when (intent.action) {
                    ACTION_USB_PERMISSION -> {
                        val device = getUsbDeviceExtra(intent)
                        val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                        onPermissionResult(device?.deviceName, granted)
                    }
                    UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                        onDeviceTopologyChanged(null)
                    }
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                        val device = getUsbDeviceExtra(intent)
                        onDeviceTopologyChanged(device?.deviceName)
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        return receiver
    }

    @Suppress("DEPRECATION")
    private fun getUsbDeviceExtra(intent: Intent): UsbDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
    }

    private data class InterfaceInspection(
        val usbInterface: UsbInterface,
        val bulkIn: UsbEndpoint?,
        val bulkOut: UsbEndpoint?,
        val transportLabel: String,
        val isSupported: Boolean,
        val unsupportedReason: String?
    )

    private fun inspectDeviceInterfaces(device: UsbDevice): InterfaceInspection? {
        var fallbackUnsupported: InterfaceInspection? = null
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            if (intf.interfaceClass != UsbConstants.USB_CLASS_MASS_STORAGE) continue

            val subclass = intf.interfaceSubclass
            val protocol = intf.interfaceProtocol
            var bulkIn: UsbEndpoint? = null
            var bulkOut: UsbEndpoint? = null
            for (e in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(e)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.direction == UsbConstants.USB_DIR_IN && bulkIn == null) bulkIn = ep
                    if (ep.direction == UsbConstants.USB_DIR_OUT && bulkOut == null) bulkOut = ep
                }
            }

            if (subclass == SUBCLASS_SCSI && protocol == PROTOCOL_BOT && bulkIn != null && bulkOut != null) {
                return InterfaceInspection(
                    usbInterface = intf,
                    bulkIn = bulkIn,
                    bulkOut = bulkOut,
                    transportLabel = "Bulk-Only Transport (BOT 0x50)",
                    isSupported = true,
                    unsupportedReason = null
                )
            }

            val reason = when {
                protocol == PROTOCOL_UAS ->
                    "UAS (USB Attached SCSI, protocol 0x62) is unsupported; only Bulk-Only Transport (0x50) is supported."
                subclass != SUBCLASS_SCSI ->
                    "Unsupported Mass Storage subclass 0x%02X (SCSI transparent 0x06 required).".format(subclass)
                else ->
                    "Unsupported Mass Storage protocol 0x%02X (BOT 0x50 required).".format(protocol)
            }
            val label = if (protocol == PROTOCOL_UAS) "USB Attached SCSI (UAS 0x62)" else "Protocol 0x%02X".format(protocol)
            fallbackUnsupported = InterfaceInspection(
                usbInterface = intf,
                bulkIn = bulkIn,
                bulkOut = bulkOut,
                transportLabel = label,
                isSupported = false,
                unsupportedReason = reason
            )
        }
        return fallbackUnsupported
    }

    companion object {
        const val ACTION_USB_PERMISSION = "com.rootdeck.bootdroid.USB_PERMISSION"
        private const val SUBCLASS_SCSI = 0x06
        private const val PROTOCOL_BOT = 0x50
        private const val PROTOCOL_UAS = 0x62
    }
}
