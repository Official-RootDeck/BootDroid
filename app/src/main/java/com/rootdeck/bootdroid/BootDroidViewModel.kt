package com.rootdeck.bootdroid

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rootdeck.bootdroid.data.AppDatabase
import com.rootdeck.bootdroid.data.DiskImage
import com.rootdeck.bootdroid.data.DiskImageRepository
import com.rootdeck.bootdroid.data.DiskPartition
import com.rootdeck.bootdroid.data.ImageCategories
import com.rootdeck.bootdroid.data.ImageSources
import com.rootdeck.bootdroid.disk.creator.CapacityUnit
import com.rootdeck.bootdroid.disk.creator.DiskImageCreator
import com.rootdeck.bootdroid.disk.creator.FilesystemBackendId
import com.rootdeck.bootdroid.disk.creator.ImageCreationConfig
import com.rootdeck.bootdroid.disk.creator.ImageCreationStage
import com.rootdeck.bootdroid.disk.creator.PartitionSpec
import com.rootdeck.bootdroid.disk.creator.PartitionTableScheme
import com.rootdeck.bootdroid.disk.creator.PopulateFileSpec
import com.rootdeck.bootdroid.disk.inspector.ImageInspectionReport
import com.rootdeck.bootdroid.disk.inspector.ImageInspector
import com.rootdeck.bootdroid.disk.inspector.PartitionSchemeType
import com.rootdeck.bootdroid.logging.LogEntry
import com.rootdeck.bootdroid.logging.LogLevel
import com.rootdeck.bootdroid.logging.RedactedLogBuffer
import com.rootdeck.bootdroid.root.RealRootShell
import com.rootdeck.bootdroid.storage.BundledImageManager
import com.rootdeck.bootdroid.storage.BundledImageStatus
import com.rootdeck.bootdroid.storage.SafUriResolver
import com.rootdeck.bootdroid.update.ReleaseInfo
import com.rootdeck.bootdroid.update.UpdateChannel
import com.rootdeck.bootdroid.update.UpdateCheckResult
import com.rootdeck.bootdroid.update.UpdateDownloadManager
import com.rootdeck.bootdroid.usb.ConfigFsGadgetController
import com.rootdeck.bootdroid.usb.MountStep
import com.rootdeck.bootdroid.usb.host.FileRawImageSource
import com.rootdeck.bootdroid.usb.host.SafUriRawImageSource
import com.rootdeck.bootdroid.usb.host.UsbMassStorageEnumerator
import com.rootdeck.bootdroid.usb.host.UsbStorageTarget
import com.rootdeck.bootdroid.usb.host.UsbWriteCoordinator
import com.rootdeck.bootdroid.usb.host.UsbWriteJobRequest
import com.rootdeck.bootdroid.usb.host.UsbWriteJobState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed class MountUiState {
    data object Idle : MountUiState()
    data class Preparing(
        val image: DiskImage,
        val step: MountStep,
        val progress: Float
    ) : MountUiState()

    data class Mounted(
        val image: DiskImage,
        val emulationMode: String,
        val isReadOnly: Boolean
    ) : MountUiState()
}

data class AppSettingsState(
    val autoCheckUpdates: Boolean = true,
    val updateChannel: UpdateChannel = UpdateChannel.STABLE,
    val defaultEmulationMode: String = "MASS_STORAGE",
    val defaultReadOnly: Boolean = true
)

data class PopulatedDraftFile(
    val id: Long,
    val uri: Uri,
    val relativePath: String,
    val sizeBytes: Long
)

data class ImageCreationDraft(
    val fileName: String = "bootdroid_disk.img",
    val capacityValueText: String = "256",
    val capacityUnit: CapacityUnit = CapacityUnit.MIB,
    val scheme: PartitionTableScheme = PartitionTableScheme.MBR,
    val sectorSize: Int = 512,
    val partitions: List<PartitionSpec> = listOf(
        PartitionSpec(
            id = 1L,
            sizeMiB = 252L,
            filesystem = FilesystemBackendId.FAT32,
            volumeLabel = "BOOTDROID",
            bootable = false,
            isEfiSystem = false
        )
    ),
    val populatePartitionIndex: Int = 0,
    val populateFiles: List<PopulatedDraftFile> = emptyList(),
    val computeSha256: Boolean = true
) {
    fun totalCapacityMiB(): Long? {
        val raw = capacityValueText.trim().toLongOrNull() ?: return null
        if (raw <= 0L) return null
        return when (capacityUnit) {
            CapacityUnit.MIB -> raw
            CapacityUnit.GIB -> raw * 1024L
            CapacityUnit.TIB -> raw * 1024L * 1024L
        }
    }
}

sealed class InspectionUiState {
    data object Idle : InspectionUiState()
    data class Loading(val label: String) : InspectionUiState()
    data class Ready(
        val report: ImageInspectionReport,
        val filePath: String? = null,
        val libraryImageId: Long? = null,
        val isHashing: Boolean = false
    ) : InspectionUiState()

    data class Error(val message: String) : InspectionUiState()
}

sealed class WriteSourceSelection {
    abstract val displayName: String
    abstract val sizeBytes: Long?
    abstract val inspection: ImageInspectionReport?

    data class LibraryImage(
        val image: DiskImage,
        override val inspection: ImageInspectionReport? = null
    ) : WriteSourceSelection() {
        override val displayName: String get() = image.name
        override val sizeBytes: Long get() = image.fileSize
    }

    data class ExternalUri(
        val uri: Uri,
        override val displayName: String,
        override val sizeBytes: Long?,
        override val inspection: ImageInspectionReport? = null
    ) : WriteSourceSelection()
}

class BootDroidViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences("bootdroid_prefs", Context.MODE_PRIVATE)
    private val database = AppDatabase.getDatabase(application)
    private val repository = DiskImageRepository(database.diskImageDao())

    private val realRootShell = RealRootShell()
    private val gadgetController = ConfigFsGadgetController()
    private val safUriResolver = SafUriResolver(application)
    private val bundledImageManager = BundledImageManager(application)
    private val updateManager = UpdateDownloadManager(application)
    private val imageInspector = ImageInspector()
    private val generatedImagesDir = File(application.filesDir, "generated_images").apply {
        if (!exists()) mkdirs()
    }
    private val diskImageCreator = DiskImageCreator(generatedImagesDir, imageInspector)
    private val usbEnumerator = UsbMassStorageEnumerator(application)

    private var usbReceiver: BroadcastReceiver? = null
    private var nextPartitionSpecId = 2L
    private var nextPopulateFileId = 1L

    private val initialSettings = loadSettings()

    private val _isRootAvailable = MutableStateFlow(false)
    val isRootAvailable: StateFlow<Boolean> = _isRootAvailable.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = false
    )

    private val _settingsState = MutableStateFlow(initialSettings)
    val settingsState: StateFlow<AppSettingsState> = _settingsState.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = initialSettings
    )

    val images: StateFlow<List<DiskImage>> = repository.allImages.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    private val _mountUiState = MutableStateFlow<MountUiState>(MountUiState.Idle)
    val mountUiState: StateFlow<MountUiState> = _mountUiState.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MountUiState.Idle
    )

    private val _statusBannerMessage = MutableStateFlow<String?>(null)
    val statusBannerMessage: StateFlow<String?> = _statusBannerMessage.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = null
    )

    private val _updateState = MutableStateFlow<UpdateCheckResult>(UpdateCheckResult.Idle)
    val updateState: StateFlow<UpdateCheckResult> = _updateState.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = UpdateCheckResult.Idle
    )

    private val _logEntries = MutableStateFlow<List<LogEntry>>(emptyList())
    val logEntries: StateFlow<List<LogEntry>> = _logEntries.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    private val _creationDraft = MutableStateFlow(ImageCreationDraft())
    val creationDraft: StateFlow<ImageCreationDraft> = _creationDraft.asStateFlow()

    private val _creationStage = MutableStateFlow<ImageCreationStage?>(null)
    val creationStage: StateFlow<ImageCreationStage?> = _creationStage.asStateFlow()

    private val _creationError = MutableStateFlow<String?>(null)
    val creationError: StateFlow<String?> = _creationError.asStateFlow()

    private val _lastCreatedImage = MutableStateFlow<DiskImage?>(null)
    val lastCreatedImage: StateFlow<DiskImage?> = _lastCreatedImage.asStateFlow()

    private val _pendingExportImage = MutableStateFlow<DiskImage?>(null)
    val pendingExportImage: StateFlow<DiskImage?> = _pendingExportImage.asStateFlow()

    private val _inspectionState = MutableStateFlow<InspectionUiState>(InspectionUiState.Idle)
    val inspectionState: StateFlow<InspectionUiState> = _inspectionState.asStateFlow()

    private val _usbTargets = MutableStateFlow<List<UsbStorageTarget>>(emptyList())
    val usbTargets: StateFlow<List<UsbStorageTarget>> = _usbTargets.asStateFlow()

    private val _selectedWriteSource = MutableStateFlow<WriteSourceSelection?>(null)
    val selectedWriteSource: StateFlow<WriteSourceSelection?> = _selectedWriteSource.asStateFlow()

    private val _selectedUsbTargetKey = MutableStateFlow<String?>(null)
    val selectedUsbTargetKey: StateFlow<String?> = _selectedUsbTargetKey.asStateFlow()

    private val _verifyReadbackEnabled = MutableStateFlow(true)
    val verifyReadbackEnabled: StateFlow<Boolean> = _verifyReadbackEnabled.asStateFlow()

    val usbWriteJobState: StateFlow<UsbWriteJobState> = UsbWriteCoordinator.jobState

    private val _bundledImageStatus = MutableStateFlow<BundledImageStatus>(BundledImageStatus.Pending)
    val bundledImageStatus: StateFlow<BundledImageStatus> = _bundledImageStatus.asStateFlow()

    init {
        RedactedLogBuffer.minLevel = LogLevel.DEBUG
        usbReceiver = usbEnumerator.registerUsbEventsReceiver(
            onPermissionResult = { deviceKey, granted ->
                RedactedLogBuffer.i("UsbHost", "USB permission result granted=$granted")
                if (granted && deviceKey != null) {
                    _selectedUsbTargetKey.value = deviceKey
                }
                refreshUsbTargets()
                refreshLogs()
            },
            onDeviceTopologyChanged = { detachedKey ->
                if (detachedKey != null && _selectedUsbTargetKey.value == detachedKey) {
                    _selectedUsbTargetKey.value = null
                }
                refreshUsbTargets()
            }
        )

        viewModelScope.launch {
            repository.unmountAll()
            ensureBundledDefaultImage()
            val hasRoot = realRootShell.isRootAvailable()
            _isRootAvailable.value = hasRoot
            refreshUsbTargets()
            if (initialSettings.autoCheckUpdates) {
                checkForUpdates()
            }
            refreshLogs()
        }
    }

    override fun onCleared() {
        usbReceiver?.let { receiver ->
            runCatching { getApplication<Application>().unregisterReceiver(receiver) }
        }
        usbReceiver = null
        super.onCleared()
    }

    fun grantRoot() {
        viewModelScope.launch {
            val granted = realRootShell.isRootAvailable()
            _isRootAvailable.value = granted
            _statusBannerMessage.value = if (granted) {
                "Root access granted (uid=0)"
            } else {
                "Root access denied or su binary not found."
            }
            refreshLogs()
        }
    }

    fun addImageFromUri(uri: Uri) {
        viewModelScope.launch {
            val stagedResult = safUriResolver.resolveAndStage(uri)
            stagedResult.onSuccess { staged ->
                val inspection = imageInspector.inspectFile(staged.stagedFile, computeSha256 = false).getOrNull()
                val recommendedMode = when {
                    inspection?.partitionScheme == PartitionSchemeType.ISO9660 ||
                        inspection?.partitionScheme == PartitionSchemeType.UDF -> "CD_ROM"
                    staged.displayName.endsWith(".iso", ignoreCase = true) &&
                        inspection?.isHybridIso == false -> "CD_ROM"
                    else -> _settingsState.value.defaultEmulationMode
                }
                val imgType = if (staged.displayName.endsWith(".iso", ignoreCase = true) ||
                    inspection?.hasIso9660 == true
                ) "ISO" else "IMG"

                val entity = DiskImage(
                    name = staged.displayName,
                    filePath = staged.stagedFile.absolutePath,
                    fileSize = staged.sizeBytes,
                    emulationMode = recommendedMode,
                    isReadOnly = _settingsState.value.defaultReadOnly || recommendedMode == "CD_ROM",
                    source = ImageSources.IMPORTED,
                    category = ImageCategories.OS_IMAGE,
                    imageType = imgType,
                    partitionScheme = inspection?.partitionScheme?.name ?: "UNKNOWN",
                    filesystemSummary = inspection?.summaryFilesystem() ?: "Unknown",
                    bootCompatibility = inspection?.bootCompatibility?.name ?: "UNKNOWN"
                )
                val insertedId = repository.insert(entity)
                if (inspection != null && inspection.partitions.isNotEmpty()) {
                    repository.replacePartitions(
                        insertedId,
                        inspection.partitions.map { p ->
                            DiskPartition(
                                imageId = insertedId,
                                partitionNumber = p.partitionNumber,
                                startSector = p.startSector,
                                endSector = p.endSector,
                                sizeBytes = p.sizeBytes,
                                partitionType = p.partitionType,
                                filesystem = p.filesystem.label,
                                volumeLabel = p.volumeLabel,
                                bootable = p.bootableFlag,
                                notes = p.notes
                            )
                        }
                    )
                }
                _statusBannerMessage.value = "Added ${staged.displayName} (${entity.filesystemSummary})"
                refreshLogs()
            }.onFailure { err ->
                _statusBannerMessage.value = "Import failed: ${err.message ?: "Unknown error"}"
                refreshLogs()
            }
        }
    }

    fun renameImage(image: DiskImage, newName: String) {
        if (image.isBundledDefault) {
            _statusBannerMessage.value = "BOOTDROID_INFO.img is the bundled default image and cannot be renamed."
            return
        }
        val trimmed = newName.trim()
        if (trimmed.isBlank()) return
        viewModelScope.launch {
            val updated = image.copy(name = trimmed)
            repository.update(updated)
            val current = _mountUiState.value
            if (current is MountUiState.Mounted && current.image.id == image.id) {
                _mountUiState.value = current.copy(image = updated)
            }
            RedactedLogBuffer.i("Library", "Renamed disk image entry id=${image.id}")
            refreshLogs()
        }
    }

    fun deleteImage(image: DiskImage) {
        if (image.isBundledDefault) {
            _statusBannerMessage.value = "BOOTDROID_INFO.img is the bundled default information image and cannot be deleted."
            RedactedLogBuffer.w("Library", "Blocked deletion attempt on bundled default image")
            refreshLogs()
            return
        }
        viewModelScope.launch {
            val current = _mountUiState.value
            if (current is MountUiState.Mounted && current.image.id == image.id) {
                if (_isRootAvailable.value) {
                    gadgetController.eject(realRootShell)
                }
                repository.unmountAll()
                _mountUiState.value = MountUiState.Idle
            }
            deleteOwnedStagingFile(image.filePath)
            repository.delete(image)
            RedactedLogBuffer.i("Library", "Deleted image entry id=${image.id}")
            refreshLogs()
        }
    }

    fun setPendingExportImage(image: DiskImage?) {
        _pendingExportImage.value = image
    }

    fun exportPendingImageToUri(destUri: Uri) {
        val target = _pendingExportImage.value ?: return
        _pendingExportImage.value = null
        viewModelScope.launch {
            val res = safUriResolver.exportFileToUri(File(target.filePath), destUri)
            res.onSuccess { bytes ->
                _statusBannerMessage.value = "Exported ${target.name} (${bytes / (1024 * 1024)} MiB)"
            }.onFailure { err ->
                _statusBannerMessage.value = "Export failed: ${err.message ?: "Unknown error"}"
            }
            refreshLogs()
        }
    }

    fun prepareAndMount(image: DiskImage, isCdRom: Boolean, isReadOnly: Boolean) {
        if (_mountUiState.value is MountUiState.Preparing) return

        if (UsbWriteCoordinator.isWriteActive) {
            _statusBannerMessage.value = "Cannot mount USB Gadget while a physical USB write is running."
            return
        }

        if (!_isRootAvailable.value) {
            _statusBannerMessage.value = "Root access is required to mount disk images."
            return
        }

        val mode = if (isCdRom) "CD_ROM" else "MASS_STORAGE"
        val effectiveRo = isReadOnly || isCdRom

        viewModelScope.launch {
            val result = gadgetController.mount(
                shell = realRootShell,
                imagePath = image.filePath,
                isCdRom = isCdRom,
                isReadOnly = effectiveRo,
                onStep = { step ->
                    _mountUiState.value = MountUiState.Preparing(
                        image = image,
                        step = step,
                        progress = step.progress
                    )
                }
            )

            result.onSuccess {
                val updated = image.copy(
                    emulationMode = mode,
                    isReadOnly = effectiveRo,
                    isMounted = true
                )
                repository.update(updated)
                repository.setMounted(image.id)
                _mountUiState.value = MountUiState.Mounted(
                    image = updated,
                    emulationMode = mode,
                    isReadOnly = effectiveRo
                )
                _statusBannerMessage.value = null
                refreshLogs()
            }.onFailure { err ->
                _mountUiState.value = MountUiState.Idle
                _statusBannerMessage.value = err.message ?: "Mount failed"
                refreshLogs()
            }
        }
    }

    fun ejectImage() {
        viewModelScope.launch {
            if (!_isRootAvailable.value) {
                repository.unmountAll()
                _mountUiState.value = MountUiState.Idle
                _statusBannerMessage.value = "Root access required to clear kernel USB LUN."
                refreshLogs()
                return@launch
            }

            val result = gadgetController.eject(realRootShell)
            repository.unmountAll()
            _mountUiState.value = MountUiState.Idle
            result.onSuccess {
                _statusBannerMessage.value = "Drive ejected & ADB/MTP restored"
            }.onFailure { err ->
                _statusBannerMessage.value = err.message ?: "Eject encountered an error"
            }
            refreshLogs()
        }
    }

    fun remountActiveImage() {
        val current = _mountUiState.value
        if (current is MountUiState.Mounted) {
            prepareAndMount(
                image = current.image,
                isCdRom = current.emulationMode == "CD_ROM",
                isReadOnly = current.isReadOnly
            )
        }
    }

    // --- Image Creator & Custom Partition Editor ---

    fun updateCreationFilename(name: String) {
        _creationDraft.value = _creationDraft.value.copy(fileName = name)
    }

    fun updateCreationCapacity(valueText: String, unit: CapacityUnit = _creationDraft.value.capacityUnit) {
        val draft = _creationDraft.value
        val nextDraft = draft.copy(capacityValueText = valueText, capacityUnit = unit)
        val totalMiB = nextDraft.totalCapacityMiB()
        val updatedPartitions = if (totalMiB != null && draft.partitions.size == 1 && draft.scheme != PartitionTableScheme.NONE) {
            val usableMiB = (totalMiB - 4L).coerceAtLeast(1L)
            val part = draft.partitions.first()
            val adjustedFs = if (part.filesystem == FilesystemBackendId.FAT32 && usableMiB < 33L) {
                FilesystemBackendId.FAT16
            } else if (part.filesystem == FilesystemBackendId.FAT16 && usableMiB > 2048L) {
                FilesystemBackendId.FAT32
            } else {
                part.filesystem
            }
            listOf(part.copy(sizeMiB = usableMiB, filesystem = adjustedFs))
        } else {
            draft.partitions
        }
        _creationDraft.value = nextDraft.copy(partitions = updatedPartitions)
    }

    fun updateCreationScheme(scheme: PartitionTableScheme) {
        val draft = _creationDraft.value
        val nextParts = if (scheme != PartitionTableScheme.NONE && draft.partitions.isEmpty()) {
            val totalMiB = (draft.totalCapacityMiB() ?: 256L)
            val usableMiB = (totalMiB - 4L).coerceAtLeast(4L)
            listOf(
                PartitionSpec(
                    id = nextPartitionSpecId++,
                    sizeMiB = usableMiB,
                    filesystem = if (usableMiB >= 33L) FilesystemBackendId.FAT32 else FilesystemBackendId.FAT16,
                    volumeLabel = "BOOTDROID"
                )
            )
        } else {
            draft.partitions
        }
        _creationDraft.value = draft.copy(scheme = scheme, partitions = nextParts)
    }

    fun updateCreationSectorSize(sectorSize: Int) {
        if (sectorSize == 512 || sectorSize == 4096) {
            _creationDraft.value = _creationDraft.value.copy(sectorSize = sectorSize)
        }
    }

    fun updateCreationComputeSha(enabled: Boolean) {
        _creationDraft.value = _creationDraft.value.copy(computeSha256 = enabled)
    }

    fun updateQuickPartitionOptions(filesystem: FilesystemBackendId, label: String) {
        val draft = _creationDraft.value
        if (draft.partitions.isEmpty()) return
        val first = draft.partitions.first().copy(filesystem = filesystem, volumeLabel = label)
        _creationDraft.value = draft.copy(
            partitions = listOf(first) + draft.partitions.drop(1)
        )
    }

    fun addPartitionToDraft(
        sizeMiB: Long,
        filesystem: FilesystemBackendId,
        volumeLabel: String,
        bootable: Boolean,
        isEfiSystem: Boolean
    ) {
        val spec = PartitionSpec(
            id = nextPartitionSpecId++,
            sizeMiB = sizeMiB,
            filesystem = filesystem,
            volumeLabel = volumeLabel.ifBlank { "PART${_creationDraft.value.partitions.size + 1}" },
            bootable = bootable,
            isEfiSystem = isEfiSystem
        )
        _creationDraft.value = _creationDraft.value.copy(
            partitions = _creationDraft.value.partitions + spec
        )
    }

    fun updatePartitionInDraft(updated: PartitionSpec) {
        _creationDraft.value = _creationDraft.value.copy(
            partitions = _creationDraft.value.partitions.map {
                if (it.id == updated.id) updated else it
            }
        )
    }

    fun removePartitionFromDraft(partitionId: Long) {
        val draft = _creationDraft.value
        val remaining = draft.partitions.filterNot { it.id == partitionId }
        val nextPopIdx = draft.populatePartitionIndex.coerceIn(0, (remaining.size - 1).coerceAtLeast(0))
        _creationDraft.value = draft.copy(
            partitions = remaining,
            populatePartitionIndex = nextPopIdx
        )
    }

    fun setPopulatePartitionIndex(index: Int) {
        _creationDraft.value = _creationDraft.value.copy(populatePartitionIndex = index)
    }

    fun addPopulateUrisToDraft(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val added = mutableListOf<PopulatedDraftFile>()
            for (uri in uris) {
                val meta = safUriResolver.queryMetadata(uri)
                val size = meta.sizeBytes ?: 0L
                if (size > SafUriResolver.MAX_POPULATE_FILE_BYTES) {
                    _creationError.value = "${meta.displayName} exceeds 64 MiB limit for FAT file population."
                    continue
                }
                added += PopulatedDraftFile(
                    id = nextPopulateFileId++,
                    uri = uri,
                    relativePath = meta.displayName,
                    sizeBytes = size
                )
            }
            if (added.isNotEmpty()) {
                _creationDraft.value = _creationDraft.value.copy(
                    populateFiles = _creationDraft.value.populateFiles + added
                )
            }
        }
    }

    fun removePopulateFileFromDraft(fileId: Long) {
        _creationDraft.value = _creationDraft.value.copy(
            populateFiles = _creationDraft.value.populateFiles.filterNot { it.id == fileId }
        )
    }

    fun clearCreationError() {
        _creationError.value = null
    }

    fun clearLastCreatedImage() {
        _lastCreatedImage.value = null
    }

    fun createCustomImage() {
        if (_creationStage.value != null) return
        val draft = _creationDraft.value
        val totalMiB = draft.totalCapacityMiB()
        if (totalMiB == null) {
            _creationError.value = "Enter a valid positive disk capacity."
            return
        }

        _creationError.value = null
        _lastCreatedImage.value = null

        viewModelScope.launch {
            val popSpecs = draft.populateFiles.map { item ->
                PopulateFileSpec(
                    relativePath = item.relativePath,
                    sizeBytes = item.sizeBytes,
                    openBytes = { safUriResolver.readBytesBlocking(item.uri) }
                )
            }
            val config = ImageCreationConfig(
                fileName = draft.fileName,
                totalCapacityMiB = totalMiB,
                scheme = draft.scheme,
                sectorSize = draft.sectorSize,
                partitions = if (draft.scheme == PartitionTableScheme.NONE) emptyList() else draft.partitions,
                populatePartitionIndex = draft.populatePartitionIndex,
                populateFiles = popSpecs,
                computeSha256 = draft.computeSha256
            )

            val result = diskImageCreator.createImage(config) { stage ->
                _creationStage.value = stage
            }
            _creationStage.value = null

            result.onSuccess { created ->
                val isBlank = draft.scheme == PartitionTableScheme.NONE
                val entity = DiskImage(
                    name = created.fileName,
                    filePath = created.filePath,
                    fileSize = created.fileSizeBytes,
                    emulationMode = "MASS_STORAGE",
                    isReadOnly = false,
                    source = if (isBlank) ImageSources.GENERATED_BLANK else ImageSources.GENERATED_PARTITIONED,
                    category = if (isBlank) ImageCategories.BLANK_IMAGE else ImageCategories.CUSTOM_DISK,
                    imageType = "IMG",
                    partitionScheme = created.inspectionReport.partitionScheme.name,
                    filesystemSummary = created.inspectionReport.summaryFilesystem(),
                    sha256 = created.sha256,
                    bootCompatibility = created.inspectionReport.bootCompatibility.name
                )
                val insertedId = repository.insert(entity)
                val persisted = entity.copy(id = insertedId)
                if (created.inspectionReport.partitions.isNotEmpty()) {
                    repository.replacePartitions(
                        insertedId,
                        created.inspectionReport.partitions.map { p ->
                            DiskPartition(
                                imageId = insertedId,
                                partitionNumber = p.partitionNumber,
                                startSector = p.startSector,
                                endSector = p.endSector,
                                sizeBytes = p.sizeBytes,
                                partitionType = p.partitionType,
                                filesystem = p.filesystem.label,
                                volumeLabel = p.volumeLabel,
                                bootable = p.bootableFlag,
                                notes = p.notes
                            )
                        }
                    )
                }
                _lastCreatedImage.value = persisted
                _statusBannerMessage.value = "Created ${created.fileName} (${created.inspectionReport.summaryFilesystem()})"
                refreshLogs()
            }.onFailure { err ->
                _creationError.value = err.message ?: "Disk image creation failed"
                refreshLogs()
            }
        }
    }

    // --- Image Inspector ---

    fun inspectLibraryImage(image: DiskImage) {
        viewModelScope.launch {
            _inspectionState.value = InspectionUiState.Loading(image.name)
            val file = File(image.filePath)
            val result = imageInspector.inspectFile(file, computeSha256 = false)
            result.onSuccess { report ->
                val withExistingHash = report.copy(sha256 = image.sha256)
                _inspectionState.value = InspectionUiState.Ready(
                    report = withExistingHash,
                    filePath = image.filePath,
                    libraryImageId = image.id
                )
            }.onFailure { err ->
                _inspectionState.value = InspectionUiState.Error(err.message ?: "Failed to inspect image")
            }
        }
    }

    fun inspectExternalUri(uri: Uri) {
        viewModelScope.launch {
            val meta = safUriResolver.queryMetadata(uri)
            _inspectionState.value = InspectionUiState.Loading(meta.displayName)
            val result = imageInspector.inspectUri(getApplication(), uri, meta.displayName)
            result.onSuccess { report ->
                _inspectionState.value = InspectionUiState.Ready(report = report)
            }.onFailure { err ->
                _inspectionState.value = InspectionUiState.Error(err.message ?: "Failed to inspect selected URI")
            }
        }
    }

    fun computeSha256ForInspectedFile() {
        val current = _inspectionState.value
        if (current !is InspectionUiState.Ready || current.filePath == null || current.isHashing) return
        viewModelScope.launch {
            _inspectionState.value = current.copy(isHashing = true)
            val hash = runCatching { imageInspector.computeSha256(File(current.filePath)) }.getOrNull()
            val updatedReport = current.report.copy(sha256 = hash)
            _inspectionState.value = current.copy(report = updatedReport, isHashing = false)
            val imgId = current.libraryImageId
            if (hash != null && imgId != null) {
                repository.getImageById(imgId)?.let { existing ->
                    repository.update(existing.copy(sha256 = hash))
                }
            }
        }
    }

    fun clearInspection() {
        _inspectionState.value = InspectionUiState.Idle
    }

    // --- USB Host Enumerator & Physical Raw Image Writer ---

    fun refreshUsbTargets() {
        viewModelScope.launch {
            val initial = withContext(Dispatchers.IO) { usbEnumerator.enumerateTargets() }
            _usbTargets.value = initial

            val activeKey = _selectedUsbTargetKey.value
            if (activeKey != null && initial.none { it.deviceKey == activeKey }) {
                _selectedUsbTargetKey.value = null
            }

            // Probe SCSI capacities on IO for targets that already have USB permission
            val probed = initial.map { target ->
                if (target.isSupported && target.hasPermission) {
                    usbEnumerator.probeCapacityIfPermitted(target)
                } else {
                    target
                }
            }
            _usbTargets.value = probed
        }
    }

    fun requestUsbPermission(target: UsbStorageTarget) {
        usbEnumerator.requestPermission(target)
    }

    fun selectUsbTarget(deviceKey: String) {
        _selectedUsbTargetKey.value = deviceKey
    }

    fun setVerifyReadback(enabled: Boolean) {
        _verifyReadbackEnabled.value = enabled
    }

    fun selectWriteSourceFromLibrary(image: DiskImage) {
        _selectedWriteSource.value = WriteSourceSelection.LibraryImage(image)
        viewModelScope.launch {
            val inspection = imageInspector.inspectFile(File(image.filePath), computeSha256 = false).getOrNull()
            val current = _selectedWriteSource.value
            if (current is WriteSourceSelection.LibraryImage && current.image.id == image.id) {
                _selectedWriteSource.value = current.copy(inspection = inspection)
            }
        }
    }

    fun selectWriteSourceFromUri(uri: Uri) {
        viewModelScope.launch {
            val meta = safUriResolver.queryMetadata(uri)
            val initial = WriteSourceSelection.ExternalUri(
                uri = uri,
                displayName = meta.displayName,
                sizeBytes = meta.sizeBytes,
                inspection = null
            )
            _selectedWriteSource.value = initial
            val inspection = imageInspector.inspectUri(getApplication(), uri, meta.displayName).getOrNull()
            val current = _selectedWriteSource.value
            if (current is WriteSourceSelection.ExternalUri && current.uri == uri) {
                _selectedWriteSource.value = current.copy(inspection = inspection)
            }
        }
    }

    fun startPhysicalUsbWrite(): Boolean {
        if (_mountUiState.value !is MountUiState.Idle) {
            _statusBannerMessage.value = "Eject the active USB Gadget image before writing to physical USB storage."
            return false
        }
        val sourceSel = _selectedWriteSource.value
        val targetKey = _selectedUsbTargetKey.value
        val target = _usbTargets.value.firstOrNull { it.deviceKey == targetKey }

        if (sourceSel == null || target == null) {
            _statusBannerMessage.value = "Select both a source image and a USB target drive."
            return false
        }
        if (!target.isSupported) {
            _statusBannerMessage.value = target.unsupportedReason ?: "Selected USB target uses an unsupported protocol."
            return false
        }
        if (!target.hasPermission) {
            _statusBannerMessage.value = "Grant USB host permission for ${target.displayTitle} first."
            return false
        }

        val cap = target.capacityBytes
        val srcSize = sourceSel.sizeBytes
        if (cap != null && srcSize != null && srcSize > cap) {
            _statusBannerMessage.value = "Source image is larger than target USB drive capacity."
            return false
        }

        val rawSource = when (sourceSel) {
            is WriteSourceSelection.LibraryImage -> FileRawImageSource(File(sourceSel.image.filePath))
            is WriteSourceSelection.ExternalUri -> SafUriRawImageSource(
                context = getApplication(),
                uri = sourceSel.uri,
                displayName = sourceSel.displayName,
                knownSizeBytes = sourceSel.sizeBytes
            )
        }

        return UsbWriteCoordinator.stageAndStart(
            context = getApplication(),
            request = UsbWriteJobRequest(
                source = rawSource,
                target = target,
                verifyReadback = _verifyReadbackEnabled.value
            )
        )
    }

    fun cancelPhysicalUsbWrite() {
        UsbWriteCoordinator.requestCancel()
    }

    fun resetUsbWriterState() {
        UsbWriteCoordinator.resetToIdle()
    }

    // --- Updates, Settings & Logs ---

    fun checkForUpdates() {
        if (_updateState.value is UpdateCheckResult.Checking ||
            _updateState.value is UpdateCheckResult.Downloading
        ) {
            return
        }
        viewModelScope.launch {
            _updateState.value = UpdateCheckResult.Checking
            _updateState.value = updateManager.checkForUpdates(_settingsState.value.updateChannel)
            refreshLogs()
        }
    }

    fun downloadAndInstallUpdate(release: ReleaseInfo) {
        if (_updateState.value is UpdateCheckResult.Downloading) return
        viewModelScope.launch {
            _updateState.value = UpdateCheckResult.Downloading(release.tagName, 0)
            _updateState.value = updateManager.downloadAndVerify(release) { pct ->
                _updateState.value = UpdateCheckResult.Downloading(release.tagName, pct)
            }
            refreshLogs()
        }
    }

    fun setAutoCheckUpdates(enabled: Boolean) {
        updateSettings { it.copy(autoCheckUpdates = enabled) }
    }

    fun setUpdateChannel(channel: UpdateChannel) {
        updateSettings { it.copy(updateChannel = channel) }
    }

    fun setDefaultUsbMode(mode: String) {
        updateSettings { it.copy(defaultEmulationMode = mode) }
    }

    fun setDefaultReadOnly(readOnly: Boolean) {
        updateSettings { it.copy(defaultReadOnly = readOnly) }
    }

    fun refreshLogs() {
        _logEntries.value = RedactedLogBuffer.snapshot()
    }

    fun clearLogs() {
        RedactedLogBuffer.clear()
        refreshLogs()
    }

    fun clearStatusBanner() {
        _statusBannerMessage.value = null
    }

    private fun deleteOwnedStagingFile(path: String) {
        try {
            val filesDir = getApplication<Application>().filesDir
            val stagingRoot = File(filesDir, "staged_images").canonicalPath
            val generatedRoot = File(filesDir, "generated_images").canonicalPath
            val targetCanonical = File(path).canonicalPath
            if (targetCanonical.startsWith(stagingRoot + File.separator) ||
                targetCanonical.startsWith(generatedRoot + File.separator)
            ) {
                File(targetCanonical).delete()
            }
        } catch (e: Exception) {
            RedactedLogBuffer.w("Library", "Failed to delete image file: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun loadSettings(): AppSettingsState {
        val channelName = prefs.getString("update_channel", UpdateChannel.STABLE.name)
        val channel = runCatching { UpdateChannel.valueOf(channelName ?: UpdateChannel.STABLE.name) }
            .getOrDefault(UpdateChannel.STABLE)

        return AppSettingsState(
            autoCheckUpdates = prefs.getBoolean("auto_check_updates", true),
            updateChannel = channel,
            defaultEmulationMode = prefs.getString("default_usb_mode", "MASS_STORAGE") ?: "MASS_STORAGE",
            defaultReadOnly = prefs.getBoolean("default_read_only", true)
        )
    }

    private suspend fun ensureBundledDefaultImage() {
        val status = bundledImageManager.ensureExtracted()
        _bundledImageStatus.value = status

        when (status) {
            is BundledImageStatus.Ready -> {
                registerOrUpdateBundledImage(status.file, status.sizeBytes, status.sha256)
            }
            is BundledImageStatus.AssetMissing -> {
                val preserved = status.preservedExistingFile
                val preservedSize = status.preservedSizeBytes
                if (preserved != null && preservedSize != null) {
                    registerOrUpdateBundledImage(preserved, preservedSize, status.preservedSha256)
                }
            }
            is BundledImageStatus.Error -> {
                val preserved = status.preservedExistingFile
                if (preserved != null && preserved.exists() && preserved.length() > 0L) {
                    val existing = repository.getImagesBySource(ImageSources.BUNDLED_DEFAULT).firstOrNull()
                    if (existing == null) {
                        registerOrUpdateBundledImage(preserved, preserved.length(), null)
                    }
                }
            }
            BundledImageStatus.Pending -> Unit
        }
    }

    private suspend fun registerOrUpdateBundledImage(
        file: File,
        sizeBytes: Long,
        sha256: String?
    ) {
        val inspection = imageInspector.inspectFile(file, computeSha256 = false).getOrNull()
        val recommendedMode = when {
            inspection?.partitionScheme == PartitionSchemeType.ISO9660 ||
                inspection?.partitionScheme == PartitionSchemeType.UDF -> "CD_ROM"
            else -> "MASS_STORAGE"
        }
        val imageType = if (inspection?.hasIso9660 == true) "ISO" else "IMG"

        val existingBySource = repository.getImagesBySource(ImageSources.BUNDLED_DEFAULT)
        val existingByPath = repository.getImageByPath(file.absolutePath)
        val primary = existingBySource.firstOrNull() ?: existingByPath

        val imageId = if (primary != null) {
            val updated = primary.copy(
                name = BundledImageManager.ASSET_FILE_NAME,
                filePath = file.absolutePath,
                fileSize = sizeBytes,
                emulationMode = recommendedMode,
                isReadOnly = true,
                source = ImageSources.BUNDLED_DEFAULT,
                category = ImageCategories.BUNDLED_INFO,
                imageType = imageType,
                partitionScheme = inspection?.partitionScheme?.name ?: primary.partitionScheme,
                filesystemSummary = inspection?.summaryFilesystem() ?: primary.filesystemSummary,
                sha256 = sha256 ?: primary.sha256,
                bootCompatibility = inspection?.bootCompatibility?.name ?: primary.bootCompatibility
            )
            repository.update(updated)
            // Deduplicate any stale duplicate bundled rows left across prior upgrades
            existingBySource.drop(1).forEach { duplicate ->
                if (duplicate.id != primary.id) {
                    repository.delete(duplicate)
                }
            }
            if (existingByPath != null && existingByPath.id != primary.id) {
                repository.delete(existingByPath)
            }
            primary.id
        } else {
            repository.insert(
                DiskImage(
                    name = BundledImageManager.ASSET_FILE_NAME,
                    filePath = file.absolutePath,
                    fileSize = sizeBytes,
                    emulationMode = recommendedMode,
                    isReadOnly = true,
                    source = ImageSources.BUNDLED_DEFAULT,
                    category = ImageCategories.BUNDLED_INFO,
                    imageType = imageType,
                    partitionScheme = inspection?.partitionScheme?.name ?: "UNKNOWN",
                    filesystemSummary = inspection?.summaryFilesystem() ?: "Bundled Info",
                    sha256 = sha256,
                    bootCompatibility = inspection?.bootCompatibility?.name ?: "UNKNOWN"
                )
            )
        }

        if (inspection != null && inspection.partitions.isNotEmpty()) {
            repository.replacePartitions(
                imageId,
                inspection.partitions.map { p ->
                    DiskPartition(
                        imageId = imageId,
                        partitionNumber = p.partitionNumber,
                        startSector = p.startSector,
                        endSector = p.endSector,
                        sizeBytes = p.sizeBytes,
                        partitionType = p.partitionType,
                        filesystem = p.filesystem.label,
                        volumeLabel = p.volumeLabel,
                        bootable = p.bootableFlag,
                        notes = p.notes
                    )
                }
            )
        }
    }

    private fun updateSettings(transform: (AppSettingsState) -> AppSettingsState) {
        val next = transform(_settingsState.value)
        _settingsState.value = next
        prefs.edit {
            putBoolean("auto_check_updates", next.autoCheckUpdates)
            putString("update_channel", next.updateChannel.name)
            putString("default_usb_mode", next.defaultEmulationMode)
            putBoolean("default_read_only", next.defaultReadOnly)
        }
    }
}
