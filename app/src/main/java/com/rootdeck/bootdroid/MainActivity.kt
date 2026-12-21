package com.rootdeck.bootdroid

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.rootdeck.bootdroid.ui.screens.AboutScreen
import com.rootdeck.bootdroid.ui.screens.CreateImageScreen
import com.rootdeck.bootdroid.ui.screens.HomeScreen
import com.rootdeck.bootdroid.ui.screens.ImageInspectorScreen
import com.rootdeck.bootdroid.ui.screens.ImageWritingScreen
import com.rootdeck.bootdroid.ui.screens.LogBufferScreen
import com.rootdeck.bootdroid.ui.screens.PartitionEditorScreen
import com.rootdeck.bootdroid.ui.screens.SettingsScreen
import com.rootdeck.bootdroid.ui.screens.UsbTargetSelectionScreen
import com.rootdeck.bootdroid.ui.screens.WritingResultScreen
import com.rootdeck.bootdroid.ui.theme.BootDroidTheme
import com.rootdeck.bootdroid.usb.host.UsbWriteJobState

private const val ROUTE_HOME = "home"
private const val ROUTE_SETTINGS = "settings"
private const val ROUTE_LOG_BUFFER = "log_buffer"
private const val ROUTE_ABOUT = "about"
private const val ROUTE_CREATE_IMAGE = "create_image"
private const val ROUTE_PARTITION_EDITOR = "partition_editor"
private const val ROUTE_IMAGE_INSPECTOR = "image_inspector"
private const val ROUTE_USB_TARGETS = "usb_targets"
private const val ROUTE_USB_WRITING = "usb_writing"
private const val ROUTE_USB_RESULT = "usb_result"

class MainActivity : ComponentActivity() {

    private val viewModel: BootDroidViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            BootDroidTheme {
                val navController = rememberNavController()
                val backStackEntry by navController.currentBackStackEntryAsState()
                val currentRoute = backStackEntry?.destination?.route

                val mountUiState by viewModel.mountUiState.collectAsStateWithLifecycle()
                val images by viewModel.images.collectAsStateWithLifecycle()
                val isRootAvailable by viewModel.isRootAvailable.collectAsStateWithLifecycle()
                val settings by viewModel.settingsState.collectAsStateWithLifecycle()
                val statusBannerMessage by viewModel.statusBannerMessage.collectAsStateWithLifecycle()
                val updateState by viewModel.updateState.collectAsStateWithLifecycle()
                val logEntries by viewModel.logEntries.collectAsStateWithLifecycle()

                val creationDraft by viewModel.creationDraft.collectAsStateWithLifecycle()
                val creationStage by viewModel.creationStage.collectAsStateWithLifecycle()
                val creationError by viewModel.creationError.collectAsStateWithLifecycle()
                val lastCreatedImage by viewModel.lastCreatedImage.collectAsStateWithLifecycle()
                val inspectionState by viewModel.inspectionState.collectAsStateWithLifecycle()
                val usbTargets by viewModel.usbTargets.collectAsStateWithLifecycle()
                val selectedWriteSource by viewModel.selectedWriteSource.collectAsStateWithLifecycle()
                val selectedUsbTargetKey by viewModel.selectedUsbTargetKey.collectAsStateWithLifecycle()
                val verifyReadbackEnabled by viewModel.verifyReadbackEnabled.collectAsStateWithLifecycle()
                val usbWriteJobState by viewModel.usbWriteJobState.collectAsStateWithLifecycle()

                val safPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri: Uri? ->
                    uri?.let { viewModel.addImageFromUri(it) }
                }

                val safPopulateLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenMultipleDocuments()
                ) { uris: List<Uri> ->
                    if (uris.isNotEmpty()) {
                        viewModel.addPopulateUrisToDraft(uris)
                    }
                }

                val safInspectLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri: Uri? ->
                    uri?.let { viewModel.inspectExternalUri(it) }
                }

                val safWriteSourceLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri: Uri? ->
                    uri?.let { viewModel.selectWriteSourceFromUri(it) }
                }

                val safExportLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.CreateDocument("application/octet-stream")
                ) { destUri: Uri? ->
                    if (destUri != null) {
                        viewModel.exportPendingImageToUri(destUri)
                    } else {
                        viewModel.setPendingExportImage(null)
                    }
                }

                val notificationPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { _ ->
                    // Proceed with foreground service write even if notification permission is declined
                    viewModel.startPhysicalUsbWrite()
                }

                val launchUsbWriteWithNotifications = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.POST_NOTIFICATIONS
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        viewModel.startPhysicalUsbWrite()
                    }
                }

                LaunchedEffect(usbWriteJobState, currentRoute) {
                    when (usbWriteJobState) {
                        is UsbWriteJobState.Running -> {
                            if (currentRoute != ROUTE_USB_WRITING) {
                                navController.navigate(ROUTE_USB_WRITING) {
                                    launchSingleTop = true
                                }
                            }
                        }
                        is UsbWriteJobState.Finished -> {
                            if (currentRoute == ROUTE_USB_WRITING) {
                                navController.navigate(ROUTE_USB_RESULT) {
                                    popUpTo(ROUTE_USB_WRITING) { inclusive = true }
                                    launchSingleTop = true
                                }
                            }
                        }
                        UsbWriteJobState.Idle -> Unit
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = ROUTE_HOME
                ) {
                    composable(ROUTE_HOME) {
                        HomeScreen(
                            mountUiState = mountUiState,
                            images = images,
                            isRootAvailable = isRootAvailable,
                            usbTargetCount = usbTargets.count { it.isSupported },
                            usbWriteJobState = usbWriteJobState,
                            defaultEmulationMode = settings.defaultEmulationMode,
                            defaultReadOnly = settings.defaultReadOnly,
                            statusBannerMessage = statusBannerMessage,
                            onDismissStatusBanner = { viewModel.clearStatusBanner() },
                            onGrantRootClick = { viewModel.grantRoot() },
                            onAddImageClick = { safPickerLauncher.launch(arrayOf("*/*")) },
                            onPrepareAndMount = { image, isCdRom, isReadOnly ->
                                viewModel.prepareAndMount(image, isCdRom, isReadOnly)
                            },
                            onEjectClick = { viewModel.ejectImage() },
                            onRemountClick = { viewModel.remountActiveImage() },
                            onRenameImage = { image, newName ->
                                viewModel.renameImage(image, newName)
                            },
                            onDeleteImage = { image ->
                                viewModel.deleteImage(image)
                            },
                            onInspectImage = { image ->
                                viewModel.inspectLibraryImage(image)
                                navController.navigate(ROUTE_IMAGE_INSPECTOR)
                            },
                            onExportImage = { image ->
                                viewModel.setPendingExportImage(image)
                                safExportLauncher.launch(image.name)
                            },
                            onWriteImageToUsb = { image ->
                                viewModel.selectWriteSourceFromLibrary(image)
                                viewModel.refreshUsbTargets()
                                navController.navigate(ROUTE_USB_TARGETS)
                            },
                            onNavigateCreateImage = {
                                viewModel.clearLastCreatedImage()
                                viewModel.clearCreationError()
                                navController.navigate(ROUTE_CREATE_IMAGE)
                            },
                            onNavigateInspectImage = {
                                viewModel.clearInspection()
                                navController.navigate(ROUTE_IMAGE_INSPECTOR)
                            },
                            onNavigateUsbWrite = {
                                viewModel.refreshUsbTargets()
                                navController.navigate(ROUTE_USB_TARGETS)
                            },
                            onNavigateActiveWrite = {
                                navController.navigate(ROUTE_USB_WRITING)
                            },
                            onNavigateSettings = {
                                navController.navigate(ROUTE_SETTINGS)
                            },
                            onNavigateAbout = {
                                navController.navigate(ROUTE_ABOUT)
                            }
                        )
                    }

                    composable(ROUTE_CREATE_IMAGE) {
                        CreateImageScreen(
                            draft = creationDraft,
                            creationStage = creationStage,
                            creationError = creationError,
                            lastCreatedImage = lastCreatedImage,
                            onFilenameChanged = { viewModel.updateCreationFilename(it) },
                            onCapacityChanged = { v, u -> viewModel.updateCreationCapacity(v, u) },
                            onSchemeChanged = { viewModel.updateCreationScheme(it) },
                            onSectorSizeChanged = { viewModel.updateCreationSectorSize(it) },
                            onQuickFsChanged = { fs, lbl -> viewModel.updateQuickPartitionOptions(fs, lbl) },
                            onComputeShaChanged = { viewModel.updateCreationComputeSha(it) },
                            onOpenPartitionEditor = { navController.navigate(ROUTE_PARTITION_EDITOR) },
                            onPickPopulateFiles = { safPopulateLauncher.launch(arrayOf("*/*")) },
                            onRemovePopulateFile = { viewModel.removePopulateFileFromDraft(it) },
                            onPopulatePartitionSelected = { viewModel.setPopulatePartitionIndex(it) },
                            onCreateClick = { viewModel.createCustomImage() },
                            onInspectCreated = { img ->
                                viewModel.inspectLibraryImage(img)
                                navController.navigate(ROUTE_IMAGE_INSPECTOR)
                            },
                            onExportCreated = { img ->
                                viewModel.setPendingExportImage(img)
                                safExportLauncher.launch(img.name)
                            },
                            onClearError = { viewModel.clearCreationError() },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable(ROUTE_PARTITION_EDITOR) {
                        PartitionEditorScreen(
                            draft = creationDraft,
                            onAddPartition = { sizeMiB, fs, label, bootable, isEfi ->
                                viewModel.addPartitionToDraft(sizeMiB, fs, label, bootable, isEfi)
                            },
                            onUpdatePartition = { viewModel.updatePartitionInDraft(it) },
                            onRemovePartition = { viewModel.removePartitionFromDraft(it) },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable(ROUTE_IMAGE_INSPECTOR) {
                        ImageInspectorScreen(
                            state = inspectionState,
                            onPickExternalFile = { safInspectLauncher.launch(arrayOf("*/*")) },
                            onComputeSha256 = { viewModel.computeSha256ForInspectedFile() },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable(ROUTE_USB_TARGETS) {
                        UsbTargetSelectionScreen(
                            mountUiState = mountUiState,
                            libraryImages = images,
                            usbTargets = usbTargets,
                            selectedSource = selectedWriteSource,
                            selectedTargetKey = selectedUsbTargetKey,
                            verifyReadback = verifyReadbackEnabled,
                            onRefreshTargets = { viewModel.refreshUsbTargets() },
                            onRequestUsbPermission = { viewModel.requestUsbPermission(it) },
                            onSelectTarget = { viewModel.selectUsbTarget(it) },
                            onSelectLibrarySource = { viewModel.selectWriteSourceFromLibrary(it) },
                            onPickExternalSource = { safWriteSourceLauncher.launch(arrayOf("*/*")) },
                            onVerifyReadbackChanged = { viewModel.setVerifyReadback(it) },
                            onConfirmStartWrite = { launchUsbWriteWithNotifications() },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable(ROUTE_USB_WRITING) {
                        ImageWritingScreen(
                            jobState = usbWriteJobState,
                            onCancelWrite = { viewModel.cancelPhysicalUsbWrite() }
                        )
                    }

                    composable(ROUTE_USB_RESULT) {
                        val summary = (usbWriteJobState as? UsbWriteJobState.Finished)?.summary
                        if (summary != null) {
                            WritingResultScreen(
                                summary = summary,
                                onDoneHome = {
                                    viewModel.resetUsbWriterState()
                                    navController.popBackStack(ROUTE_HOME, inclusive = false)
                                },
                                onWriteAnother = {
                                    viewModel.resetUsbWriterState()
                                    viewModel.refreshUsbTargets()
                                    navController.navigate(ROUTE_USB_TARGETS) {
                                        popUpTo(ROUTE_HOME) { inclusive = false }
                                    }
                                }
                            )
                        }
                    }

                    composable(ROUTE_SETTINGS) {
                        SettingsScreen(
                            settings = settings,
                            updateState = updateState,
                            onAutoCheckChanged = { viewModel.setAutoCheckUpdates(it) },
                            onChannelSelected = { viewModel.setUpdateChannel(it) },
                            onCheckUpdatesClick = { viewModel.checkForUpdates() },
                            onInstallUpdateClick = { viewModel.downloadAndInstallUpdate(it) },
                            onDefaultModeSelected = { viewModel.setDefaultUsbMode(it) },
                            onDefaultReadOnlyChanged = { viewModel.setDefaultReadOnly(it) },
                            onOpenLogBuffer = {
                                viewModel.refreshLogs()
                                navController.navigate(ROUTE_LOG_BUFFER)
                            },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable(ROUTE_LOG_BUFFER) {
                        LogBufferScreen(
                            entries = logEntries,
                            onClearLogs = { viewModel.clearLogs() },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable(ROUTE_ABOUT) {
                        AboutScreen(
                            onBack = { navController.popBackStack() }
                        )
                    }
                }
            }
        }
    }
}
