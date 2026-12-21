package com.rootdeck.bootdroid.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LibraryAddCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rootdeck.bootdroid.MountUiState
import com.rootdeck.bootdroid.WriteSourceSelection
import com.rootdeck.bootdroid.data.DiskImage
import com.rootdeck.bootdroid.ui.theme.StatusActiveGreen
import com.rootdeck.bootdroid.ui.theme.StatusErrorRed
import com.rootdeck.bootdroid.ui.theme.StatusWarningAmber
import com.rootdeck.bootdroid.usb.host.UsbStorageTarget
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsbTargetSelectionScreen(
    mountUiState: MountUiState,
    libraryImages: List<DiskImage>,
    usbTargets: List<UsbStorageTarget>,
    selectedSource: WriteSourceSelection?,
    selectedTargetKey: String?,
    verifyReadback: Boolean,
    onRefreshTargets: () -> Unit,
    onRequestUsbPermission: (UsbStorageTarget) -> Unit,
    onSelectTarget: (String) -> Unit,
    onSelectLibrarySource: (DiskImage) -> Unit,
    onPickExternalSource: () -> Unit,
    onVerifyReadbackChanged: (Boolean) -> Unit,
    onConfirmStartWrite: () -> Unit,
    onBack: () -> Unit
) {
    var showLibraryPicker by remember { mutableStateOf(false) }
    var showDestructiveConfirm by remember { mutableStateOf(false) }

    val selectedTarget = usbTargets.firstOrNull { it.deviceKey == selectedTargetKey }
    val isGadgetMounted = mountUiState !is MountUiState.Idle
    val isWindowsIso = selectedSource?.inspection?.isWindowsSetupIso == true

    val sourceSize = selectedSource?.sizeBytes
    val targetCapacity = selectedTarget?.capacityBytes
    val capacityExceeded = sourceSize != null &&
        targetCapacity != null &&
        sourceSize > targetCapacity

    val canWrite = !isGadgetMounted &&
        !isWindowsIso &&
        selectedSource != null &&
        selectedTarget != null &&
        selectedTarget.isSupported &&
        selectedTarget.hasPermission &&
        !capacityExceeded

    if (showLibraryPicker) {
        ModalBottomSheet(
            onDismissRequest = { showLibraryPicker = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 240.dp, max = 480.dp)
                    .padding(horizontal = 20.dp)
            ) {
                Text("Select Image from Library", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Spacer(modifier = Modifier.height(10.dp))
                if (libraryImages.isEmpty()) {
                    Text(
                        text = "Your BootDroid library is empty. Use 'Pick File (SAF)' to stream any file directly.",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 24.dp)
                    )
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(libraryImages, key = { it.id }) { img ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showLibraryPicker = false
                                        onSelectLibrarySource(img)
                                    },
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Text(img.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        "${formatUsbBytes(img.fileSize)} • ${img.partitionScheme} • ${img.filesystemSummary}",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        item { Spacer(modifier = Modifier.height(20.dp)) }
                    }
                }
            }
        }
    }

    if (showDestructiveConfirm && selectedSource != null && selectedTarget != null) {
        AlertDialog(
            onDismissRequest = { showDestructiveConfirm = false },
            icon = { Icon(Icons.Filled.Warning, contentDescription = null, tint = StatusErrorRed) },
            title = { Text("Confirm Destructive USB Write") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "ALL DATA on the target USB drive will be permanently overwritten sector-by-sector.",
                        fontWeight = FontWeight.Bold,
                        color = StatusErrorRed
                    )
                    Text("Source Image: ${selectedSource.displayName}")
                    Text("Target Device: ${selectedTarget.displayTitle}")
                    Text("USB ID: VID:%04X PID:%04X".format(selectedTarget.vendorId, selectedTarget.productId))
                    selectedTarget.capacityBytes?.let { cap ->
                        Text("Target Capacity: ${formatUsbBytes(cap)}")
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDestructiveConfirm = false
                        onConfirmStartWrite()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = StatusErrorRed),
                    modifier = Modifier.testTag("confirm_erase_and_write_button")
                ) {
                    Text("Erase & Write")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDestructiveConfirm = false }) { Text("Cancel") }
            }
        )
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Write to USB Drive", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("usb_targets_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onRefreshTargets, modifier = Modifier.testTag("refresh_usb_targets_button")) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh USB devices")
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
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (isGadgetMounted) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = StatusErrorRed.copy(alpha = 0.16f)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Warning, contentDescription = null, tint = StatusErrorRed)
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "USB Gadget image is currently mounted. Eject the gadget on the Home screen before writing to a physical USB drive.",
                                fontSize = 12.sp
                            )
                        }
                    }
                }

                // 1. Source Image Selection
                ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("1. Source Image", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = { showLibraryPicker = true },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("pick_source_library_button")
                            ) {
                                Icon(Icons.Filled.LibraryAddCheck, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Library")
                            }
                            OutlinedButton(
                                onClick = onPickExternalSource,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("pick_source_saf_button")
                            ) {
                                Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Pick File (SAF)")
                            }
                        }

                        if (selectedSource == null) {
                            Text(
                                text = "Select a disk image (.img) or hybrid OS ISO (.iso). SAF streams directly without copying into internal storage.",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(selectedSource.displayName, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                    Text(
                                        text = selectedSource.sizeBytes?.let { formatUsbBytes(it) } ?: "Unknown stream size (indeterminate progress)",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    selectedSource.inspection?.let { report ->
                                        Text(
                                            text = "${report.partitionScheme.label} • ${report.bootCompatibility.label}",
                                            fontSize = 12.sp,
                                            color = if (report.rawUsbWriteSupported) StatusActiveGreen else StatusWarningAmber
                                        )
                                        if (!report.rawUsbWriteSupported) {
                                            Text(
                                                text = report.rawUsbWriteNote,
                                                fontSize = 11.sp,
                                                color = if (report.isWindowsSetupIso) StatusErrorRed else StatusWarningAmber
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 2. USB Host Targets
                ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("2. Physical USB Drive (OTG)", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            TextButton(onClick = onRefreshTargets) { Text("Rescan") }
                        }

                        if (usbTargets.isEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    Icons.Filled.Usb,
                                    contentDescription = null,
                                    modifier = Modifier.size(36.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "No USB Mass Storage drive detected.",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = "Connect an external USB flash drive or card reader via OTG adapter, then tap Rescan.",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            usbTargets.forEach { target ->
                                val isSelected = target.deviceKey == selectedTargetKey
                                Card(
                                    shape = RoundedCornerShape(12.dp),
                                    border = if (isSelected) {
                                        BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                                    } else null,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable(enabled = target.isSupported && target.hasPermission) {
                                            onSelectTarget(target.deviceKey)
                                        }
                                        .testTag("usb_target_${target.deviceId}")
                                ) {
                                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            RadioButton(
                                                selected = isSelected,
                                                onClick = { onSelectTarget(target.deviceKey) },
                                                enabled = target.isSupported && target.hasPermission
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(target.displayTitle, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                                Text(
                                                    text = "VID:%04X PID:%04X • %s".format(
                                                        target.vendorId,
                                                        target.productId,
                                                        target.transportLabel
                                                    ),
                                                    fontSize = 11.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            if (target.capacityBytes != null) {
                                                Text(
                                                    text = formatUsbBytes(target.capacityBytes),
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 12.sp,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }

                                        if (!target.isSupported) {
                                            Text(
                                                text = target.unsupportedReason ?: "Unsupported USB Mass Storage protocol",
                                                fontSize = 11.sp,
                                                color = StatusErrorRed
                                            )
                                        } else if (!target.hasPermission) {
                                            OutlinedButton(
                                                onClick = { onRequestUsbPermission(target) },
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .testTag("grant_usb_perm_${target.deviceId}")
                                            ) {
                                                Text("Grant USB Permission")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 3. Verification Toggle
                ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text("Verify Written Sectors (SHA-256)", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                Text(
                                    text = "Reads back written blocks from USB and compares SHA-256 against the source stream.",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = verifyReadback,
                            onCheckedChange = onVerifyReadbackChanged,
                            modifier = Modifier.testTag("verify_readback_switch")
                        )
                    }
                }

                if (capacityExceeded) {
                    Text(
                        text = "Selected source image is larger than the connected USB target drive capacity.",
                        color = StatusErrorRed,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Button(
                    onClick = { showDestructiveConfirm = true },
                    enabled = canWrite,
                    colors = ButtonDefaults.buttonColors(containerColor = StatusErrorRed),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .testTag("start_usb_write_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Write Image to USB Drive", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

private fun formatUsbBytes(bytes: Long): String {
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
