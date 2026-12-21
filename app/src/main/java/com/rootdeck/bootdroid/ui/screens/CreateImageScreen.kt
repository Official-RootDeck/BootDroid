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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rootdeck.bootdroid.ImageCreationDraft
import com.rootdeck.bootdroid.data.DiskImage
import com.rootdeck.bootdroid.disk.creator.CapacityUnit
import com.rootdeck.bootdroid.disk.creator.FilesystemBackendId
import com.rootdeck.bootdroid.disk.creator.ImageCreationStage
import com.rootdeck.bootdroid.disk.creator.PartitionTableScheme
import com.rootdeck.bootdroid.ui.theme.StatusActiveGreen
import com.rootdeck.bootdroid.ui.theme.StatusErrorRed
import com.rootdeck.bootdroid.ui.theme.StatusWarningAmber

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateImageScreen(
    draft: ImageCreationDraft,
    creationStage: ImageCreationStage?,
    creationError: String?,
    lastCreatedImage: DiskImage?,
    onFilenameChanged: (String) -> Unit,
    onCapacityChanged: (String, CapacityUnit) -> Unit,
    onSchemeChanged: (PartitionTableScheme) -> Unit,
    onSectorSizeChanged: (Int) -> Unit,
    onQuickFsChanged: (FilesystemBackendId, String) -> Unit,
    onComputeShaChanged: (Boolean) -> Unit,
    onOpenPartitionEditor: () -> Unit,
    onPickPopulateFiles: () -> Unit,
    onRemovePopulateFile: (Long) -> Unit,
    onPopulatePartitionSelected: (Int) -> Unit,
    onCreateClick: () -> Unit,
    onInspectCreated: (DiskImage) -> Unit,
    onExportCreated: (DiskImage) -> Unit,
    onClearError: () -> Unit,
    onBack: () -> Unit
) {
    val isCreating = creationStage != null

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Create Disk Image", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        enabled = !isCreating,
                        modifier = Modifier.testTag("create_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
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
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (creationError != null) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = StatusErrorRed.copy(alpha = 0.16f)
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Filled.Warning, contentDescription = null, tint = StatusErrorRed)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = creationError,
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(onClick = onClearError) { Text("Dismiss") }
                        }
                    }
                }

                if (lastCreatedImage != null && creationStage == null) {
                    ElevatedCard(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.elevatedCardColors(
                            containerColor = StatusActiveGreen.copy(alpha = 0.15f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("created_image_success_card")
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = StatusActiveGreen)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Image Created: ${lastCreatedImage.name}",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp
                                )
                            }
                            Text(
                                text = "Scheme: ${lastCreatedImage.partitionScheme} • FS: ${lastCreatedImage.filesystemSummary}",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(
                                    onClick = { onInspectCreated(lastCreatedImage) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Inspect")
                                }
                                Button(
                                    onClick = { onExportCreated(lastCreatedImage) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Export .img")
                                }
                            }
                        }
                    }
                }

                if (creationStage != null) {
                    ElevatedCard(
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("creation_progress_card")
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = creationStage.label,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            LinearProgressIndicator(
                                progress = { creationStage.progress },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Image Identity & Capacity", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        OutlinedTextField(
                            value = draft.fileName,
                            onValueChange = onFilenameChanged,
                            label = { Text("Filename (.img)") },
                            singleLine = true,
                            enabled = !isCreating,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("create_filename_input")
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = draft.capacityValueText,
                                onValueChange = { onCapacityChanged(it, draft.capacityUnit) },
                                label = { Text("Size") },
                                singleLine = true,
                                enabled = !isCreating,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("create_capacity_input")
                            )
                            CapacityUnit.entries.forEach { unit ->
                                FilterChip(
                                    selected = draft.capacityUnit == unit,
                                    onClick = { onCapacityChanged(draft.capacityValueText, unit) },
                                    enabled = !isCreating,
                                    label = { Text(unit.label) }
                                )
                            }
                        }

                        Text("Logical Sector Size", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(512, 4096).forEach { sec ->
                                FilterChip(
                                    selected = draft.sectorSize == sec,
                                    onClick = { onSectorSizeChanged(sec) },
                                    enabled = !isCreating,
                                    label = { Text("$sec bytes") }
                                )
                            }
                        }
                    }
                }

                ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Partition Table Scheme", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            PartitionTableScheme.entries.forEach { scheme ->
                                FilterChip(
                                    selected = draft.scheme == scheme,
                                    onClick = { onSchemeChanged(scheme) },
                                    enabled = !isCreating,
                                    label = { Text(scheme.label) },
                                    modifier = Modifier.testTag("scheme_chip_${scheme.name}")
                                )
                            }
                        }

                        if (draft.scheme != PartitionTableScheme.NONE) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Partitions (${draft.partitions.size})",
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 13.sp
                                        )
                                        OutlinedButton(
                                            onClick = onOpenPartitionEditor,
                                            enabled = !isCreating,
                                            modifier = Modifier.testTag("open_partition_editor_button")
                                        ) {
                                            Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Customize Partitions")
                                        }
                                    }

                                    val firstPart = draft.partitions.firstOrNull()
                                    if (firstPart != null && draft.partitions.size == 1) {
                                        Text(
                                            text = "Quick Filesystem (Partition 1)",
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            listOf(
                                                FilesystemBackendId.FAT32,
                                                FilesystemBackendId.FAT16,
                                                FilesystemBackendId.RAW
                                            ).forEach { fs ->
                                                FilterChip(
                                                    selected = firstPart.filesystem == fs,
                                                    onClick = { onQuickFsChanged(fs, firstPart.volumeLabel) },
                                                    enabled = !isCreating,
                                                    label = { Text(fs.label.substringBefore(" ")) }
                                                )
                                            }
                                        }
                                        OutlinedTextField(
                                            value = firstPart.volumeLabel,
                                            onValueChange = { onQuickFsChanged(firstPart.filesystem, it) },
                                            label = { Text("Volume Label") },
                                            singleLine = true,
                                            enabled = !isCreating,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    } else {
                                        draft.partitions.forEachIndexed { idx, part ->
                                            Text(
                                                text = "#${idx + 1}: ${part.sizeMiB} MiB • ${part.filesystem.label} (${part.volumeLabel})",
                                                fontSize = 12.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    Text(
                                        text = "Supported formatting: Unformatted (RAW), FAT16, FAT32. exFAT / NTFS / ext4 are inspection-only without native mkfs binaries.",
                                        fontSize = 11.sp,
                                        color = StatusWarningAmber
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = "Creates a genuinely blank zero-filled .img container with no partition table.",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (draft.scheme != PartitionTableScheme.NONE &&
                    draft.partitions.any { it.filesystem.supportsFilePopulation }
                ) {
                    ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Populate Files (FAT16 / FAT32)", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                    Text(
                                        text = "Copies selected files directly into the formatted partition.",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                OutlinedButton(
                                    onClick = onPickPopulateFiles,
                                    enabled = !isCreating,
                                    modifier = Modifier.testTag("pick_populate_files_button")
                                ) {
                                    Icon(Icons.Filled.AttachFile, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Add Files")
                                }
                            }

                            if (draft.partitions.size > 1) {
                                Text("Target Partition:", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    draft.partitions.forEachIndexed { idx, part ->
                                        if (part.filesystem.supportsFilePopulation) {
                                            FilterChip(
                                                selected = draft.populatePartitionIndex == idx,
                                                onClick = { onPopulatePartitionSelected(idx) },
                                                enabled = !isCreating,
                                                label = { Text("P${idx + 1} (${part.filesystem.label})") }
                                            )
                                        }
                                    }
                                }
                            }

                            if (draft.populateFiles.isEmpty()) {
                                Text(
                                    text = "No files queued. Partition will be formatted empty.",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                draft.populateFiles.forEach { fileItem ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(
                                                Icons.Filled.Storage,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = "${fileItem.relativePath} (${fileItem.sizeBytes / 1024} KiB)",
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        IconButton(
                                            onClick = { onRemovePopulateFile(fileItem.id) },
                                            enabled = !isCreating
                                        ) {
                                            Icon(Icons.Filled.Delete, contentDescription = "Remove file", modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Compute SHA-256 Checksum", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text(
                                text = "Computes SHA-256 after creation for images up to 512 MiB.",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = draft.computeSha256,
                            onCheckedChange = onComputeShaChanged,
                            enabled = !isCreating
                        )
                    }
                }

                Button(
                    onClick = onCreateClick,
                    enabled = !isCreating,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .testTag("create_image_submit_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Filled.AddCircleOutline, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isCreating) "Creating Disk Image…" else "Create Disk Image",
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}
