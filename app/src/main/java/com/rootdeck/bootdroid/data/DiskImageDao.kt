package com.rootdeck.bootdroid.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DiskImageDao {
    @Query("SELECT * FROM disk_images ORDER BY CASE WHEN source = 'BUNDLED_DEFAULT' THEN 0 ELSE 1 END, dateAdded DESC")
    fun getAllImages(): Flow<List<DiskImage>>

    @Query("SELECT * FROM disk_images WHERE isMounted = 1 LIMIT 1")
    fun getMountedImage(): Flow<DiskImage?>

    @Query("SELECT * FROM disk_images WHERE id = :id")
    suspend fun getImageById(id: Long): DiskImage?

    @Query("SELECT * FROM disk_images WHERE filePath = :path LIMIT 1")
    suspend fun getImageByPath(path: String): DiskImage?

    @Query("SELECT * FROM disk_images WHERE source = :source ORDER BY id ASC")
    suspend fun getImagesBySource(source: String): List<DiskImage>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertImage(image: DiskImage): Long

    @Update
    suspend fun updateImage(image: DiskImage)

    @Delete
    suspend fun deleteImage(image: DiskImage)

    @Query("UPDATE disk_images SET isMounted = 0")
    suspend fun unmountAll()

    @Query("UPDATE disk_images SET isMounted = CASE WHEN id = :id THEN 1 ELSE 0 END")
    suspend fun setMounted(id: Long)

    @Query("SELECT * FROM disk_partitions WHERE imageId = :imageId ORDER BY partitionNumber ASC")
    fun getPartitionsForImage(imageId: Long): Flow<List<DiskPartition>>

    @Query("SELECT * FROM disk_partitions WHERE imageId = :imageId ORDER BY partitionNumber ASC")
    suspend fun getPartitionsForImageSync(imageId: Long): List<DiskPartition>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPartitions(partitions: List<DiskPartition>)

    @Query("DELETE FROM disk_partitions WHERE imageId = :imageId")
    suspend fun deletePartitionsForImage(imageId: Long)

    @Transaction
    suspend fun replacePartitionsForImage(imageId: Long, partitions: List<DiskPartition>) {
        deletePartitionsForImage(imageId)
        if (partitions.isNotEmpty()) {
            insertPartitions(partitions.map { it.copy(imageId = imageId) })
        }
    }
}
