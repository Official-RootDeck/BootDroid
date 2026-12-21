package com.rootdeck.bootdroid.usb.host

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.rootdeck.bootdroid.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

data class UsbWriteJobRequest(
    val source: RawImageSource,
    val target: UsbStorageTarget,
    val verifyReadback: Boolean
)

sealed class UsbWriteJobState {
    data object Idle : UsbWriteJobState()
    data class Running(
        val sourceName: String,
        val targetLabel: String,
        val progress: RawWriteProgress
    ) : UsbWriteJobState()

    data class Finished(val summary: RawWriteSummary) : UsbWriteJobState()
}

/**
 * Application-scoped coordinator preserving USB write job state across
 * Activity recreation and Compose navigation transitions.
 */
object UsbWriteCoordinator {
    private val _jobState = MutableStateFlow<UsbWriteJobState>(UsbWriteJobState.Idle)
    val jobState: StateFlow<UsbWriteJobState> = _jobState.asStateFlow()

    @Volatile
    private var pendingRequest: UsbWriteJobRequest? = null

    private val cancelRequested = AtomicBoolean(false)

    val isWriteActive: Boolean
        get() = _jobState.value is UsbWriteJobState.Running

    fun stageAndStart(context: Context, request: UsbWriteJobRequest): Boolean {
        if (isWriteActive) return false
        cancelRequested.set(false)
        pendingRequest = request
        _jobState.value = UsbWriteJobState.Running(
            sourceName = request.source.displayName,
            targetLabel = request.target.displayTitle,
            progress = RawWriteProgress(WriteProgressStage.DETECTING_TARGET, 0L, request.source.knownSizeBytes)
        )

        val intent = Intent(context, UsbWriteService::class.java).apply {
            action = UsbWriteService.ACTION_START_WRITE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
        return true
    }

    internal fun consumePendingRequest(): UsbWriteJobRequest? {
        val req = pendingRequest
        pendingRequest = null
        return req
    }

    internal fun updateRunning(sourceName: String, targetLabel: String, progress: RawWriteProgress) {
        _jobState.value = UsbWriteJobState.Running(sourceName, targetLabel, progress)
    }

    internal fun markFinished(summary: RawWriteSummary) {
        _jobState.value = UsbWriteJobState.Finished(summary)
    }

    fun requestCancel() {
        cancelRequested.set(true)
    }

    internal fun isCancelled(): Boolean = cancelRequested.get()

    fun resetToIdle() {
        if (!isWriteActive) {
            _jobState.value = UsbWriteJobState.Idle
        }
    }
}

class UsbWriteService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL_WRITE) {
            UsbWriteCoordinator.requestCancel()
            return START_NOT_STICKY
        }

        val request = UsbWriteCoordinator.consumePendingRequest()
        if (request == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        startForegroundCompat(
            buildNotification(
                title = "Writing ${request.source.displayName}",
                text = "Preparing ${request.target.displayTitle}…",
                progressPct = -1,
                indeterminate = true,
                ongoing = true
            )
        )

        activeJob = serviceScope.launch {
            val enumerator = UsbMassStorageEnumerator(applicationContext)
            val writer = RawImageWriter()
            val summary = try {
                enumerator.openScsiDevice(request.target.deviceKey).use { scsi ->
                    writer.writeImage(
                        source = request.source,
                        device = scsi,
                        targetLabel = request.target.displayTitle,
                        verifyReadback = request.verifyReadback,
                        isCancelled = { UsbWriteCoordinator.isCancelled() },
                        onProgress = { progress ->
                            UsbWriteCoordinator.updateRunning(
                                sourceName = request.source.displayName,
                                targetLabel = request.target.displayTitle,
                                progress = progress
                            )
                            val pct = progress.progressFraction?.let { (it * 100).toInt() } ?: -1
                            updateNotification(
                                buildNotification(
                                    title = "Writing ${request.source.displayName}",
                                    text = "${progress.stage.label} (${formatBytes(progress.bytesWritten)})",
                                    progressPct = pct,
                                    indeterminate = pct < 0,
                                    ongoing = true
                                )
                            )
                        }
                    )
                }
            } catch (e: Exception) {
                RawWriteSummary(
                    success = false,
                    cancelled = UsbWriteCoordinator.isCancelled(),
                    targetLabel = request.target.displayTitle,
                    sourceName = request.source.displayName,
                    bytesWritten = 0L,
                    totalSourceBytes = request.source.knownSizeBytes,
                    sourceSha256 = null,
                    readbackSha256 = null,
                    verificationStatus = VerificationStatus.NOT_REQUESTED,
                    elapsedMs = 0L,
                    errorMessage = e.message ?: "Unable to communicate with USB target"
                )
            }

            UsbWriteCoordinator.markFinished(summary)
            val resultTitle = when {
                summary.success -> "USB Write Complete"
                summary.cancelled -> "USB Write Cancelled"
                else -> "USB Write Failed"
            }
            val resultText = summary.errorMessage ?: "${summary.verificationStatus.label} (${formatBytes(summary.bytesWritten)})"
            updateNotification(
                buildNotification(
                    title = resultTitle,
                    text = resultText,
                    progressPct = if (summary.success) 100 else 0,
                    indeterminate = false,
                    ongoing = false
                ),
                id = RESULT_NOTIFICATION_ID
            )
            ServiceCompat.stopForeground(this@UsbWriteService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        activeJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification) {
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "USB Image Writer",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows progress and cancellation controls while writing images to USB drives."
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun updateNotification(notification: Notification, id: Int = NOTIFICATION_ID) {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(id, notification)
        }
    }

    private fun buildNotification(
        title: String,
        text: String,
        progressPct: Int,
        indeterminate: Boolean,
        ongoing: Boolean
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cancelIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, UsbWriteService::class.java).setAction(ACTION_CANCEL_WRITE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)

        if (ongoing) {
            builder.setProgress(100, progressPct.coerceIn(0, 100), indeterminate)
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelIntent)
        }
        return builder.build()
    }

    private fun formatBytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) "%.2f GiB".format(mb / 1024.0) else "%.1f MiB".format(mb)
    }

    companion object {
        const val ACTION_START_WRITE = "com.rootdeck.bootdroid.action.START_USB_WRITE"
        const val ACTION_CANCEL_WRITE = "com.rootdeck.bootdroid.action.CANCEL_USB_WRITE"
        private const val CHANNEL_ID = "bootdroid_usb_writer"
        private const val NOTIFICATION_ID = 4201
        private const val RESULT_NOTIFICATION_ID = 4202
    }
}
