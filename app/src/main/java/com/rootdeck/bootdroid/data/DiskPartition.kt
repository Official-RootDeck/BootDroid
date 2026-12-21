package com.rootdeck.bootdroid.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "disk_partitions",
    foreignKeys = [
        ForeignKey(
            entity = DiskImage::class,
            parentColumns = ["id"],
            childColumns = ["imageId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["imageId"])]
)
data class DiskPartition(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val imageId: Long,
    val partitionNumber: Int,
    val startSector: Long,
    val endSector: Long,
    val sizeBytes: Long,
    val partitionType: String,
    val filesystem: String,
    val volumeLabel: String = "",
    val bootable: Boolean = false,
    val notes: String = ""
)
