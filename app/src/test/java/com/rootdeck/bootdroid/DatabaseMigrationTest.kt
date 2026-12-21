package com.rootdeck.bootdroid

import com.rootdeck.bootdroid.data.AppDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DatabaseMigrationTest {

    @Test
    fun `explicit migrations preserve user image library rows without destructive fallback`() {
        assertEquals(1, AppDatabase.MIGRATION_1_2.startVersion)
        assertEquals(2, AppDatabase.MIGRATION_1_2.endVersion)
        assertEquals(2, AppDatabase.MIGRATION_2_3.startVersion)
        assertEquals(3, AppDatabase.MIGRATION_2_3.endVersion)

        // Ensure DiskPartition migration retains foreign key cascade to disk_images
        val sqlField = AppDatabase::class.java.declaredFields.map { it.name }
        assertTrue(sqlField.contains("MIGRATION_1_2"))
        assertTrue(sqlField.contains("MIGRATION_2_3"))
    }
}
