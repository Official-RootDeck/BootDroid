package com.rootdeck.bootdroid.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rootdeck.bootdroid.ImageCreationDraft
import com.rootdeck.bootdroid.disk.creator.FilesystemBackendId
import com.rootdeck.bootdroid.disk.creator.PartitionSpec
import com.rootdeck.bootdroid.disk.creator.PartitionTableScheme
import com.rootdeck.bootdroid.ui.theme.CyberCyanPrimary
import com.rootdeck.bootdroid.ui.theme.CyberVioletTertiary
import com.rootdeck.bootdroid.ui.theme.MatrixGreenSecondary
import com.rootdeck.bootdroid.ui.theme.StatusWarningAmber

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PartitionEditorScreen(
    draft: ImageCreationDraft,
    onAddPartition: (
        sizeMiB: Long,
        filesystem: FilesystemBackendId,
        volumeLabel: String,
        bootable: Boolean,
        isEfiSystem: Boolean
    ) -> Unit,
    onUpdatePartition: (PartitionSpec) -> Unit,
    onRemovePartition: (Long) -> Unit,
    onBack: () -> Unit
) {
    val totalMiB = (draft.totalCapacityMiB() ?: 256L).coerceAtLeast(4L)
    val overheadMiB = if (draft.scheme == PartitionTableScheme.MBR && draft.partitions.size > 4) {
        2L + (draft.partitions.size - 3).toLong()
    } else 2L
    val allocatedMiB = draft.partitions.sumOf { it.sizeMiB }
    val unallocatedMiB = (totalMiB - overheadMiB - allocatedMiB).coerceAtLeast(0L)

    var showAddDialog by remember { mutableStateOf(false) }
    var editingPartition by remember { mutableStateOf<PartitionSpec?>(null) }

    if (showAddDialog) {
        PartitionSpecDialog(
            title = "Add Partition",
            initialSpec = PartitionSpec(
                id = 0L,
                sizeMiB = unallocatedMiB.coerceIn(4L, 128L),
                filesystem = if (unallocatedMiB >= 33L) FilesystemBackendId.FAT32 else FilesystemBackendId.FAT16,
                volumeLabel = "PART${draft.partitions.size + 1}",
                bootable = false,
                isEfiSystem = false
            ),
            onDismiss = { showAddDialog = false },
            onSave = { spec ->
                showAddDialog = false
                onAddPartition(
                    spec.sizeMiB,
                    spec.filesystem,
                    spec.volumeLabel,
                    spec.bootable,
                    spec.isEfiSystem
                )
            }
        )
    }

    val currentEdit = editingPartition
    if (currentEdit != null) {
        PartitionSpecDialog(
            title = "Edit Partition",
            initialSpec = currentEdit,
            onDismiss = { editingPartition = null },
            onSave = { updated ->
                editingPartition = null
                onUpdatePartition(updated)
            }
        )
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Partition Editor", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("partition_editor_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { showAddDialog = true },
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text("Add Partition") },
                modifier = Modifier.testTag("fab_add_partition")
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
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                ElevatedCard(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "${draft.scheme.label} • Total ${totalMiB} MiB (${draft.sectorSize}B sectors)",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        PartitionAllocationBar(
                            partitions = draft.partitions,
                            totalMiB = totalMiB
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Allocated: $allocatedMiB MiB", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                            Text(
                                text = "Free: $unallocatedMiB MiB",
                                fontSize = 12.sp,
                                color = if (allocatedMiB + overheadMiB > totalMiB) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                        if (draft.scheme == PartitionTableScheme.MBR && draft.partitions.size > 4) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.Info, contentDescription = null, modifier = Modifier.size(16.dp), tint = StatusWarningAmber)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "MBR with >4 partitions places #4+ inside an Extended/EBR chain (1 MiB aligned).",
                                    fontSize = 11.sp,
                                    color = StatusWarningAmber
                                )
                            }
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    itemsIndexed(draft.partitions, key = { _, p -> p.id }) { idx, part ->
                        val isLogical = draft.scheme == PartitionTableScheme.MBR &&
                            draft.partitions.size > 4 && idx >= 3

                        Card(
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("partition_card_${part.id}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = "Partition ${idx + 1}",
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 15.sp
                                        )
                                        if (isLogical) {
                                            BadgeChip("Logical (EBR)")
                                        }
                                        if (part.isEfiSystem) {
                                            BadgeChip("EFI System")
                                        }
                                        if (part.bootable) {
                                            BadgeChip("Bootable")
                                        }
                                    }
                                    Text(
                                        text = "${part.sizeMiB} MiB • ${part.filesystem.label} • Label: ${part.volumeLabel}",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Row {
                                    IconButton(onClick = { editingPartition = part }) {
                                        Icon(Icons.Filled.Edit, contentDescription = "Edit partition")
                                    }
                                    IconButton(onClick = { onRemovePartition(part.id) }) {
                                        Icon(Icons.Filled.Delete, contentDescription = "Remove partition")
                                    }
                                }
                            }
                        }
                    }
                    item { Spacer(modifier = Modifier.height(76.dp)) }
                }
            }
        }
    }
}

@Composable
private fun PartitionAllocationBar(
    partitions: List<PartitionSpec>,
    totalMiB: Long
) {
    val palette = listOf(
        CyberCyanPrimary,
        MatrixGreenSecondary,
        CyberVioletTertiary,
        StatusWarningAmber
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(22.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        partitions.forEachIndexed { idx, part ->
            val weight = (part.sizeMiB.toFloat() / totalMiB.toFloat()).coerceAtLeast(0.03f)
            Box(
                modifier = Modifier
                    .weight(weight)
                    .fillMaxHeight()
                    .background(palette[idx % palette.size])
            )
        }
        val used = partitions.sumOf { it.sizeMiB }
        val free = (totalMiB - used).coerceAtLeast(0L)
        if (free > 0L) {
            Box(
                modifier = Modifier
                    .weight((free.toFloat() / totalMiB.toFloat()).coerceAtLeast(0.02f))
                    .fillMaxHeight()
                    .background(Color.Transparent)
            )
        }
    }
}

@Composable
private fun BadgeChip(text: String) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.primaryContainer
    ) {
        Text(
            text = text,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun PartitionSpecDialog(
    title: String,
    initialSpec: PartitionSpec,
    onDismiss: () -> Unit,
    onSave: (PartitionSpec) -> Unit
) {
    var sizeText by remember { mutableStateOf(initialSpec.sizeMiB.toString()) }
    var label by remember { mutableStateOf(initialSpec.volumeLabel) }
    var fs by remember { mutableStateOf(initialSpec.filesystem) }
    var bootable by remember { mutableStateOf(initialSpec.bootable) }
    var efiSystem by remember { mutableStateOf(initialSpec.isEfiSystem) }

    val parsedSize = sizeText.trim().toLongOrNull()
    val validSize = parsedSize != null && parsedSize > 0L

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = sizeText,
                    onValueChange = { sizeText = it },
                    label = { Text("Size (MiB)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Volume Label") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Filesystem Backend", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilesystemBackendId.entries.forEach { option ->
                        FilterChip(
                            selected = fs == option,
                            onClick = { fs = option },
                            label = {
                                Text(
                                    text = option.label,
                                    fontSize = 12.sp
                                )
                            }
                        )
                    }
                }
                if (!fs.supportsFormatting) {
                    Text(
                        text = fs.note,
                        fontSize = 11.sp,
                        color = StatusWarningAmber
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Bootable flag (0x80 / Legacy BIOS)", fontSize = 12.sp)
                    Switch(checked = bootable, onCheckedChange = { bootable = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("EFI System Partition (ESP)", fontSize = 12.sp)
                    Switch(checked = efiSystem, onCheckedChange = { efiSystem = it })
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (parsedSize != null && fs.supportsFormatting) {
                        onSave(
                            initialSpec.copy(
                                sizeMiB = parsedSize,
                                filesystem = fs,
                                volumeLabel = label.trim().ifBlank { "BOOTDROID" },
                                bootable = bootable,
                                isEfiSystem = efiSystem
                            )
                        )
                    }
                },
                enabled = validSize && fs.supportsFormatting
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
