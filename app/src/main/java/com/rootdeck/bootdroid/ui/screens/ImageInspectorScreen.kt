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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import com.rootdeck.bootdroid.InspectionUiState
import com.rootdeck.bootdroid.disk.inspector.ImageInspectionReport
import com.rootdeck.bootdroid.ui.theme.StatusActiveGreen
import com.rootdeck.bootdroid.ui.theme.StatusErrorRed
import com.rootdeck.bootdroid.ui.theme.StatusWarningAmber
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImageInspectorScreen(
    state: InspectionUiState,
    onPickExternalFile: () -> Unit,
    onComputeSha256: () -> Unit,
    onBack: () -> Unit
) {
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Image Inspector", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("inspector_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onPickExternalFile, modifier = Modifier.testTag("inspector_pick_uri")) {
                        Icon(Icons.Filled.FolderOpen, contentDescription = "Inspect ISO or IMG file")
                    }
                }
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
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                when (state) {
                    is InspectionUiState.Idle -> {
                        ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    Icons.Filled.Search,
                                    contentDescription = null,
                                    modifier = Modifier.size(48.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text("Inspect Disk Image or ISO", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                                Text(
                                    text = "Reads MBR/EBR, GPT CRC32 headers, ISO9660/El Torito/UDF descriptors, UEFI fallback binaries, and Windows Setup media directly from disk offsets.",
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(
                                    onClick = onPickExternalFile,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .testTag("inspector_open_file_button")
                                ) {
                                    Icon(Icons.Filled.FolderOpen, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Select .ISO or .IMG File")
                                }
                            }
                        }
                    }

                    is InspectionUiState.Loading -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(36.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator()
                                Spacer(modifier = Modifier.height(12.dp))
                                Text("Analyzing ${state.label}…", fontSize = 13.sp)
                            }
                        }
                    }

                    is InspectionUiState.Error -> {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = StatusErrorRed.copy(alpha = 0.16f)),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Inspection Failed", fontWeight = FontWeight.Bold, color = StatusErrorRed)
                                Text(state.message, fontSize = 13.sp)
                                OutlinedButton(onClick = onPickExternalFile) { Text("Pick Another File") }
                            }
                        }
                    }

                    is InspectionUiState.Ready -> {
                        InspectionReportContent(
                            report = state.report,
                            canHashFile = state.filePath != null,
                            isHashing = state.isHashing,
                            onComputeSha256 = onComputeSha256,
                            onPickExternalFile = onPickExternalFile
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InspectionReportContent(
    report: ImageInspectionReport,
    canHashFile: Boolean,
    isHashing: Boolean,
    onComputeSha256: () -> Unit,
    onPickExternalFile: () -> Unit
) {
    ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(report.displayName, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text(
                text = "${formatInspectBytes(report.totalSizeBytes)} • ${report.sectorSize}B sectors",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            InspectorRow("Partition Scheme", report.partitionScheme.label)
            InspectorRow("Filesystems", report.summaryFilesystem())
            InspectorRow("Boot Compatibility", report.bootCompatibility.label)
            if (!report.isoVolumeLabel.isNullOrBlank()) {
                InspectorRow("ISO Volume Label", report.isoVolumeLabel)
            }
        }
    }

    val compatColor = when {
        report.isWindowsSetupIso -> StatusErrorRed
        report.rawUsbWriteSupported -> StatusActiveGreen
        else -> StatusWarningAmber
    }
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = compatColor.copy(alpha = 0.14f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
            Icon(
                imageVector = if (report.rawUsbWriteSupported) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                contentDescription = null,
                tint = compatColor
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Text(
                    text = if (report.rawUsbWriteSupported) "Compatible with Raw USB Writing" else "Raw USB Write Warning",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = compatColor
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(report.rawUsbWriteNote, fontSize = 12.sp)
            }
        }
    }

    ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Header & Integrity Checks", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            InspectorRow("MBR 0x55AA Signature", if (report.hasMbrSignature) "Present" else "Absent")
            InspectorRow("Protective MBR (0xEE)", if (report.hasProtectiveMbr) "Present" else "No")
            if (report.gptHeaderValid != null) {
                InspectorRow("Primary GPT Header CRC32", if (report.gptHeaderValid) "Valid" else "INVALID")
                InspectorRow("GPT Partition Entries CRC32", if (report.gptEntriesCrcValid == true) "Valid" else "INVALID")
                InspectorRow("Backup GPT Header", if (report.hasBackupGptHeader == true) "Valid" else "Missing/Corrupt")
            }
            InspectorRow("ISO9660 (CD001)", if (report.hasIso9660) "Present" else "No")
            InspectorRow("El Torito Boot Catalog", if (report.hasElToritoBootRecord) "Present" else "No")
            InspectorRow("UDF Bridge / Descriptor", if (report.hasUdf) "Present" else "No")
        }
    }

    if (report.bootloaderIndicators.isNotEmpty()) {
        ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Bootloader Indicators", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                report.bootloaderIndicators.forEach { hint ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            text = hint,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }

    ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Partitions (${report.partitions.size})", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            if (report.partitions.isEmpty()) {
                Text(
                    text = "No MBR or GPT partition entries found." +
                        (report.rootFilesystem?.let { " Root signature: ${it.label}." }.orEmpty()),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                report.partitions.forEach { part ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = "Partition #${part.partitionNumber} • ${part.filesystem.label}",
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp
                            )
                            Text("Type: ${part.partitionType}", fontSize = 12.sp)
                            Text(
                                text = "LBA ${part.startSector} – ${part.endSector} (${formatInspectBytes(part.sizeBytes)})",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (part.volumeLabel.isNotBlank()) {
                                Text("Label: ${part.volumeLabel}", fontSize = 12.sp)
                            }
                            if (part.notes.isNotBlank()) {
                                Text(part.notes, fontSize = 11.sp, color = StatusActiveGreen)
                            }
                        }
                    }
                }
            }
        }
    }

    ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("SHA-256 Digest", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            if (!report.sha256.isNullOrBlank()) {
                Text(
                    text = report.sha256,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                )
            } else if (canHashFile) {
                OutlinedButton(
                    onClick = onComputeSha256,
                    enabled = !isHashing,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.Fingerprint, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (isHashing) "Computing SHA-256…" else "Compute SHA-256")
                }
            } else {
                Text(
                    text = "Digest available after staging or during USB write verification.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    OutlinedButton(
        onClick = onPickExternalFile,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
    ) {
        Text("Inspect Another File")
    }
    Spacer(modifier = Modifier.height(12.dp))
}

@Composable
private fun InspectorRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

private fun formatInspectBytes(bytes: Long): String {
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
