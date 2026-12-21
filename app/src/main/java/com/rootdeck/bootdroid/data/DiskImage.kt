package com.rootdeck.bootdroid.data

import androidx.room.Entity
import androidx.room.PrimaryKey

object ImageSources {
    const val BUNDLED_DEFAULT = "BUNDLED_DEFAULT"
    const val IMPORTED = "IMPORTED"
    const val GENERATED_BLANK = "GENERATED_BLANK"
    const val GENERATED_PARTITIONED = "GENERATED_PARTITIONED"
    const val DOWNLOADED = "DOWNLOADED"
}

object ImageCategories {
    const val BUNDLED_INFO = "BUNDLED_INFO"
    const val OS_IMAGE = "OS_IMAGE"
    const val BLANK_IMAGE = "BLANK_IMAGE"
    const val CUSTOM_DISK = "CUSTOM_DISK"
    const val DOWNLOADED = "DOWNLOADED"
}

@Entity(tableName = "disk_images")
data class DiskImage(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val filePath: String,
    val fileSize: Long,
    val emulationMode: String = "MASS_STORAGE",
    val isReadOnly: Boolean = true,
    val dateAdded: Long = System.currentTimeMillis(),
    val isMounted: Boolean = false,
    val source: String = ImageSources.IMPORTED,
    val category: String = ImageCategories.OS_IMAGE,
    val imageType: String = "IMG",
    val partitionScheme: String = "UNKNOWN",
    val filesystemSummary: String = "Uninspected",
    val sha256: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val bootCompatibility: String = "UNKNOWN"
) {
    val isBundledDefault: Boolean
        get() = source == ImageSources.BUNDLED_DEFAULT
}
