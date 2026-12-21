package com.rootdeck.bootdroid.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rootdeck.bootdroid.ui.theme.StatusActiveGreen
import com.rootdeck.bootdroid.ui.theme.StatusErrorRed
import com.rootdeck.bootdroid.ui.theme.StatusWarningAmber
import com.rootdeck.bootdroid.usb.host.RawWriteSummary
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WritingResultScreen(
    summary: RawWriteSummary,
    onDoneHome: () -> Unit,
    onWriteAnother: () -> Unit
) {
    val accent = when {
        summary.success -> StatusActiveGreen
        summary.cancelled -> StatusWarningAmber
        else -> StatusErrorRed
    }
    val icon = when {
        summary.success -> Icons.Filled.CheckCircle
        summary.cancelled -> Icons.Filled.Cancel
        else -> Icons.Filled.Error
    }
    val title = when {
        summary.success -> "USB Write Completed"
        summary.cancelled -> "USB Write Cancelled"
        else -> "USB Write Failed"
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Write Result", fontWeight = FontWeight.Bold) }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 600.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = accent.copy(alpha = 0.15f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("usb_write_result_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(32.dp))
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(title, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = accent)
                            if (!summary.errorMessage.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(summary.errorMessage, fontSize = 12.sp)
                            }
                        }
                    }
                }

                ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ResultRow("Source Image", summary.sourceName)
                        ResultRow("Target USB Drive", summary.targetLabel)
                        ResultRow("Bytes Written", formatResultSize(summary.bytesWritten))
                        ResultRow("Elapsed Time", String.format(Locale.US, "%.1f sec", summary.elapsedMs / 1000.0))
                        ResultRow("Verification", summary.verificationStatus.label)
                    }
                }

                if (!summary.sourceSha256.isNullOrBlank() || !summary.readbackSha256.isNullOrBlank()) {
                    ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("SHA-256 Checksums", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            summary.sourceSha256?.let { hash ->
                                Text("Source Stream:", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                Text(hash, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                            }
                            summary.readbackSha256?.let { hash ->
                                Text("USB Readback:", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                Text(hash, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = onWriteAnother,
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .testTag("write_another_button")
                    ) {
                        Text("Write Another")
                    }
                    Button(
                        onClick = onDoneHome,
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .testTag("write_result_done_button")
                    ) {
                        Text("Done")
                    }
                }
            }
        }
    }
}

@Composable
private fun ResultRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

private fun formatResultSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val mib = bytes / (1024.0 * 1024.0)
    return if (mib >= 1024.0) {
        String.format(Locale.US, "%.2f GiB", mib / 1024.0)
    } else if (mib >= 1.0) {
        String.format(Locale.US, "%.1f MiB", mib)
    } else {
        "${bytes / 1024L} KiB"
    }
}
