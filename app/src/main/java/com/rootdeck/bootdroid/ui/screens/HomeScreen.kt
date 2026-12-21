package com.rootdeck.bootdroid.ui.screens

import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Eject
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rootdeck.bootdroid.MountUiState
import com.rootdeck.bootdroid.data.DiskImage
import com.rootdeck.bootdroid.ui.theme.StatusActiveGreen
import com.rootdeck.bootdroid.ui.theme.StatusErrorRed
import com.rootdeck.bootdroid.ui.theme.StatusWarningAmber
import com.rootdeck.bootdroid.update.UpdateDownloadManager
import com.rootdeck.bootdroid.usb.host.UsbWriteJobState
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    mountUiState: MountUiState,
    images: List<DiskImage>,
    isRootAvailable: Boolean,
    usbTargetCount: Int,
    usbWriteJobState: UsbWriteJobState,
    defaultEmulationMode: String,
    defaultReadOnly: Boolean,
    statusBannerMessage: String?,
    onDismissStatusBanner: () -> Unit,
    onGrantRootClick: () -> Unit,
    onAddImageClick: () -> Unit,
    onPrepareAndMount: (image: DiskImage, isCdRom: Boolean, isReadOnly: Boolean) -> Unit,
    onEjectClick: () -> Unit,
    onRemountClick: () -> Unit,
    onRenameImage: (DiskImage, String) -> Unit,
    onDeleteImage: (DiskImage) -> Unit,
    onInspectImage: (DiskImage) -> Unit,
    onExportImage: (DiskImage) -> Unit,
    onWriteImageToUsb: (DiskImage) -> Unit,
    onNavigateCreateImage: () -> Unit,
    onNavigateInspectImage: () -> Unit,
    onNavigateUsbWrite: () -> Unit,
    onNavigateActiveWrite: () -> Unit,
    onNavigateSettings: () -> Unit,
    onNavigateAbout: () -> Unit
) {
    var showImageLibrarySheet by remember { mutableStateOf(false) }
    var imageForMountControl by remember { mutableStateOf<DiskImage?>(null) }

    if (showImageLibrarySheet) {
        ImageLibrarySheet(
            images = images,
            onDismiss = { showImageLibrarySheet = false },
            onAddImageClick = onAddImageClick,
            onSelectForMount = { selected ->
                showImageLibrarySheet = false
                imageForMountControl = selected
            },
            onInspectImage = { selected ->
                showImageLibrarySheet = false
                onInspectImage(selected)
            },
            onWriteToUsb = { selected ->
                showImageLibrarySheet = false
                onWriteImageToUsb(selected)
            },
            onExportImage = { selected ->
                showImageLibrarySheet = false
                onExportImage(selected)
            },
            onRenameImage = onRenameImage,
            onDeleteImage = onDeleteImage
        )
    }

    val pendingMountImage = imageForMountControl
    if (pendingMountImage != null) {
        MountControlSheet(
            image = pendingMountImage,
            defaultCdRom = defaultEmulationMode == "CD_ROM",
            defaultReadOnly = defaultReadOnly,
            onDismiss = { imageForMountControl = null },
            onConfirmMount = { isCdRom, isReadOnly ->
                imageForMountControl = null
                onPrepareAndMount(pendingMountImage, isCdRom, isReadOnly)
            }
        )
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "BootDroid",
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                text = "v${UpdateDownloadManager.CURRENT_VERSION}",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                },
                actions = {
                    IconButton(
                        onClick = onNavigateSettings,
                        modifier = Modifier.testTag("action_settings")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = "Settings"
                        )
                    }
                    IconButton(
                        onClick = onNavigateAbout,
                        modifier = Modifier.testTag("action_about")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = "About BootDroid"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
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
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                StatusIndicatorStrip(
                    isRootAvailable = isRootAvailable,
                    mountUiState = mountUiState,
                    usbTargetCount = usbTargetCount,
                    usbWriteJobState = usbWriteJobState,
                    onClickActiveWrite = onNavigateActiveWrite
                )

                if (!isRootAvailable) {
                    MissingRootBanner(onGrantRootClick = onGrantRootClick)
                }

                if (statusBannerMessage != null) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = statusBannerMessage,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = onDismissStatusBanner) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Dismiss message",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    AnimatedContent(
                        targetState = mountUiState,
                        label = "mount_state_transition"
                    ) { state ->
                        when (state) {
                            is MountUiState.Idle -> {
                                IdleMountSection(
                                    onMountImageClick = { showImageLibrarySheet = true }
                                )
                            }

                            is MountUiState.Preparing -> {
                                PreparingMountCard(state = state)
                            }

                            is MountUiState.Mounted -> {
                                MountedDriveCard(
                                    state = state,
                                    onEjectClick = onEjectClick,
                                    onRemountClick = onRemountClick
                                )
                            }
                        }
                    }
                }

                ToolsActionStrip(
                    onNavigateCreateImage = onNavigateCreateImage,
                    onNavigateInspectImage = onNavigateInspectImage,
                    onNavigateUsbWrite = onNavigateUsbWrite
                )
            }
        }
    }
}

@Composable
private fun StatusIndicatorStrip(
    isRootAvailable: Boolean,
    mountUiState: MountUiState,
    usbTargetCount: Int,
    usbWriteJobState: UsbWriteJobState,
    onClickActiveWrite: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_status_strip"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StatusPill(
            label = if (isRootAvailable) "Root: Ready" else "Root: Missing",
            active = isRootAvailable,
            modifier = Modifier.weight(1f)
        )
        StatusPill(
            label = if (mountUiState is MountUiState.Mounted) "Gadget: Mounted" else "Gadget: Idle",
            active = mountUiState is MountUiState.Mounted,
            modifier = Modifier.weight(1f)
        )
        if (usbWriteJobState is UsbWriteJobState.Running) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = StatusWarningAmber.copy(alpha = 0.22f),
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onClickActiveWrite)
            ) {
                Text(
                    text = "Writing USB…",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = StatusWarningAmber,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                )
            }
        } else {
            StatusPill(
                label = "USB Host: $usbTargetCount",
                active = usbTargetCount > 0,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun StatusPill(
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier
) {
    val bg = if (active) {
        StatusActiveGreen.copy(alpha = 0.16f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
    }
    val fg = if (active) StatusActiveGreen else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = bg,
        modifier = modifier
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun ToolsActionStrip(
    onNavigateCreateImage: () -> Unit,
    onNavigateInspectImage: () -> Unit,
    onNavigateUsbWrite: () -> Unit
) {
    ElevatedCard(
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_tools_strip")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = onNavigateCreateImage,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("home_create_image_button"),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(Icons.Filled.AddCircleOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Create", fontSize = 12.sp, maxLines = 1)
            }
            FilledTonalButton(
                onClick = onNavigateInspectImage,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("home_inspect_image_button"),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Inspect", fontSize = 12.sp, maxLines = 1)
            }
            FilledTonalButton(
                onClick = onNavigateUsbWrite,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("home_write_usb_button"),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(Icons.Filled.Usb, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Write USB", fontSize = 12.sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun MissingRootBanner(
    onGrantRootClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("missing_root_banner"),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = StatusErrorRed.copy(alpha = 0.16f)
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = "Root Required",
                    tint = StatusErrorRed,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Root access not granted",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "USB Gadget LUN emulation requires root (su). Disk creation, inspection, and OTG USB writing work without root.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(10.dp))
            Button(
                onClick = onGrantRootClick,
                colors = ButtonDefaults.buttonColors(containerColor = StatusErrorRed),
                modifier = Modifier.testTag("grant_root_button")
            ) {
                Text("Grant Root")
            }
        }
    }
}

@Composable
private fun IdleMountSection(
    onMountImageClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("idle_mount_section"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(100.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.Album,
                contentDescription = "No Image Mounted",
                modifier = Modifier.size(54.dp),
                tint = MaterialTheme.colorScheme.primary
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "No Image Mounted",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Select an ISO or IMG file to expose over USB Mass Storage or CD-ROM emulation.",
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(
            onClick = onMountImageClick,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .testTag("mount_image_button"),
            shape = RoundedCornerShape(14.dp)
        ) {
            Icon(Icons.Filled.Usb, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Mount Image",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun PreparingMountCard(state: MountUiState.Preparing) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("preparing_mount_card"),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Text(
                text = "PREPARING USB GADGET",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = state.image.name,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(16.dp))
            LinearProgressIndicator(
                progress = { state.progress },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Step: ${state.step.label}",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun MountedDriveCard(
    state: MountUiState.Mounted,
    onEjectClick: () -> Unit,
    onRemountClick: () -> Unit
) {
    val modeLabel = if (state.emulationMode == "CD_ROM") "CD-ROM" else "USB Drive"
    val roLabel = if (state.isReadOnly) "RO" else "RW"

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("mounted_drive_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        )
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(StatusActiveGreen)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "MOUNTED TO USB LUN",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    color = StatusActiveGreen
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = state.image.name,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "${formatFileSize(state.image.fileSize)} • $modeLabel • $roLabel",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(22.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Button(
                    onClick = onEjectClick,
                    colors = ButtonDefaults.buttonColors(containerColor = StatusErrorRed),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("eject_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Filled.Eject, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Eject", fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onRemountClick,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("remount_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Remount", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun ImageLibrarySheet(
    images: List<DiskImage>,
    onDismiss: () -> Unit,
    onAddImageClick: () -> Unit,
    onSelectForMount: (DiskImage) -> Unit,
    onInspectImage: (DiskImage) -> Unit,
    onWriteToUsb: (DiskImage) -> Unit,
    onExportImage: (DiskImage) -> Unit,
    onRenameImage: (DiskImage, String) -> Unit,
    onDeleteImage: (DiskImage) -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var searchQuery by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<DiskImage?>(null) }
    var renameDraft by remember { mutableStateOf("") }

    val filtered = remember(images, searchQuery) {
        if (searchQuery.isBlank()) images
        else images.filter { it.name.contains(searchQuery, ignoreCase = true) }
    }

    if (renameTarget != null) {
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Image") },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    singleLine = true,
                    label = { Text("Image Name") }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        renameTarget?.let { onRenameImage(it, renameDraft) }
                        renameTarget = null
                    },
                    enabled = renameDraft.isNotBlank()
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 320.dp, max = 560.dp)
                .testTag("image_library_sheet")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            ) {
                Text(
                    text = "Image Library",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("library_search_bar"),
                    placeholder = { Text("Search ISO / IMG files...") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "Search") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(modifier = Modifier.height(12.dp))

                if (filtered.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No images in library. Tap Add Image to import or Create from Home.",
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(filtered, key = { it.id }) { image ->
                            var showMenu by remember { mutableStateOf(false) }

                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .combinedClickable(
                                        onClick = { onSelectForMount(image) },
                                        onLongClick = { showMenu = true }
                                    )
                                    .testTag("library_item_${image.id}"),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = image.name,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val prefix = if (image.isBundledDefault) "Default Info • " else ""
                                        Text(
                                            text = "$prefix${formatFileSize(image.fileSize)} • ${image.partitionScheme} • ${image.filesystemSummary}",
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                    FilledTonalButton(
                                        onClick = { onSelectForMount(image) },
                                        modifier = Modifier.testTag("library_mount_${image.id}")
                                    ) {
                                        Text("Mount")
                                    }
                                    IconButton(onClick = { showMenu = true }) {
                                        Icon(Icons.Filled.MoreVert, contentDescription = "More actions for ${image.name}")
                                    }

                                    DropdownMenu(
                                        expanded = showMenu,
                                        onDismissRequest = { showMenu = false }
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("Inspect Structure") },
                                            onClick = {
                                                showMenu = false
                                                onInspectImage(image)
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Write to USB Drive") },
                                            onClick = {
                                                showMenu = false
                                                onWriteToUsb(image)
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Export .img") },
                                            onClick = {
                                                showMenu = false
                                                onExportImage(image)
                                            }
                                        )
                                        if (!image.isBundledDefault) {
                                            DropdownMenuItem(
                                                text = { Text("Rename") },
                                                onClick = {
                                                    showMenu = false
                                                    renameDraft = image.name
                                                    renameTarget = image
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Delete") },
                                                onClick = {
                                                    showMenu = false
                                                    onDeleteImage(image)
                                                }
                                            )
                                        }
                                        DropdownMenuItem(
                                            text = { Text("Show in files") },
                                            onClick = {
                                                showMenu = false
                                                Toast.makeText(
                                                    context,
                                                    "Stored privately in app storage (${image.name})",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        )
                                    }
                                }
                            }
                        }
                        item { Spacer(modifier = Modifier.height(80.dp)) }
                    }
                }
            }

            ExtendedFloatingActionButton(
                onClick = onAddImageClick,
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text("Add Image") },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp)
                    .testTag("fab_add_image")
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MountControlSheet(
    image: DiskImage,
    defaultCdRom: Boolean,
    defaultReadOnly: Boolean,
    onDismiss: () -> Unit,
    onConfirmMount: (isCdRom: Boolean, isReadOnly: Boolean) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var isCdRom by remember { mutableStateOf(defaultCdRom || image.emulationMode == "CD_ROM") }
    var isReadOnly by remember { mutableStateOf(defaultReadOnly || image.isBundledDefault) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .testTag("mount_control_sheet")
        ) {
            Text(
                text = "Mount Control",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = image.name,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "Emulation Mode",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(
                        selected = !isCdRom,
                        onClick = { isCdRom = false },
                        role = Role.RadioButton
                    )
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = !isCdRom, onClick = null)
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text("USB Drive", fontWeight = FontWeight.Medium)
                    Text(
                        "Universal Mass Storage mode (cdrom=0)",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(
                        selected = isCdRom,
                        onClick = { isCdRom = true },
                        role = Role.RadioButton
                    )
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = isCdRom, onClick = null)
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text("CD-ROM", fontWeight = FontWeight.Medium)
                    Text(
                        "Optical ATAPI emulation (cdrom=1, requires kernel patch)",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text("Read-only", fontWeight = FontWeight.Medium)
                        Text(
                            "Set ro=1 to prevent host PC writes",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = isReadOnly || isCdRom,
                    onCheckedChange = { isReadOnly = it },
                    enabled = !isCdRom,
                    modifier = Modifier.testTag("read_only_switch")
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            Button(
                onClick = { onConfirmMount(isCdRom, isReadOnly || isCdRom) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("prepare_and_mount_button"),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Prepare and mount", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}

private fun formatFileSize(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) {
        String.format(Locale.US, "%.2f GB", mb / 1024.0)
    } else if (mb >= 1.0) {
        String.format(Locale.US, "%.1f MB", mb)
    } else {
        "${bytes / 1024} KB"
    }
}
