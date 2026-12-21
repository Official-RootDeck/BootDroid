package com.rootdeck.bootdroid.data

import kotlinx.coroutines.flow.Flow

class DiskImageRepository(private val dao: DiskImageDao) {
    val allImages: Flow<List<DiskImage>> = dao.getAllImages()
    val mountedImage: Flow<DiskImage?> = dao.getMountedImage()

    suspend fun getImageById(id: Long): DiskImage? = dao.getImageById(id)

    suspend fun getImageByPath(path: String): DiskImage? = dao.getImageByPath(path)

    suspend fun getImagesBySource(source: String): List<DiskImage> = dao.getImagesBySource(source)

    suspend fun insert(image: DiskImage): Long = dao.insertImage(image)

    suspend fun update(image: DiskImage) = dao.updateImage(image)

    suspend fun delete(image: DiskImage) = dao.deleteImage(image)

    suspend fun setMounted(id: Long) = dao.setMounted(id)

    suspend fun unmountAll() = dao.unmountAll()

    fun getPartitionsForImage(imageId: Long): Flow<List<DiskPartition>> =
        dao.getPartitionsForImage(imageId)

    suspend fun getPartitionsForImageSync(imageId: Long): List<DiskPartition> =
        dao.getPartitionsForImageSync(imageId)

    suspend fun replacePartitions(imageId: Long, partitions: List<DiskPartition>) =
        dao.replacePartitionsForImage(imageId, partitions)
}
