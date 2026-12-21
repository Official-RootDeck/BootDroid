package com.rootdeck.bootdroid.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [DiskImage::class, DiskPartition::class], version = 3, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun diskImageDao(): DiskImageDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Ensure baseline v1 columns exist and rebuild cleanly without losing v1 library rows.
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS disk_images_v2 (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        filePath TEXT NOT NULL,
                        fileSize INTEGER NOT NULL,
                        emulationMode TEXT NOT NULL DEFAULT 'MASS_STORAGE',
                        isReadOnly INTEGER NOT NULL DEFAULT 1,
                        dateAdded INTEGER NOT NULL DEFAULT 0,
                        isMounted INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO disk_images_v2 (id, name, filePath, fileSize, emulationMode, isReadOnly, dateAdded, isMounted)
                    SELECT id, name, filePath, fileSize, emulationMode, isReadOnly, dateAdded, isMounted FROM disk_images
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE disk_images")
                db.execSQL("ALTER TABLE disk_images_v2 RENAME TO disk_images")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE disk_images ADD COLUMN source TEXT NOT NULL DEFAULT 'IMPORTED'")
                db.execSQL("ALTER TABLE disk_images ADD COLUMN category TEXT NOT NULL DEFAULT 'OS_IMAGE'")
                db.execSQL("ALTER TABLE disk_images ADD COLUMN imageType TEXT NOT NULL DEFAULT 'IMG'")
                db.execSQL("ALTER TABLE disk_images ADD COLUMN partitionScheme TEXT NOT NULL DEFAULT 'UNKNOWN'")
                db.execSQL("ALTER TABLE disk_images ADD COLUMN filesystemSummary TEXT NOT NULL DEFAULT 'Uninspected'")
                db.execSQL("ALTER TABLE disk_images ADD COLUMN sha256 TEXT")
                db.execSQL("ALTER TABLE disk_images ADD COLUMN createdAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE disk_images ADD COLUMN bootCompatibility TEXT NOT NULL DEFAULT 'UNKNOWN'")
                db.execSQL("UPDATE disk_images SET createdAt = dateAdded WHERE createdAt = 0")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS disk_partitions (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        imageId INTEGER NOT NULL,
                        partitionNumber INTEGER NOT NULL,
                        startSector INTEGER NOT NULL,
                        endSector INTEGER NOT NULL,
                        sizeBytes INTEGER NOT NULL,
                        partitionType TEXT NOT NULL,
                        filesystem TEXT NOT NULL,
                        volumeLabel TEXT NOT NULL DEFAULT '',
                        bootable INTEGER NOT NULL DEFAULT 0,
                        notes TEXT NOT NULL DEFAULT '',
                        FOREIGN KEY(imageId) REFERENCES disk_images(id) ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_disk_partitions_imageId ON disk_partitions(imageId)")
            }
        }

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "bootdroid_database"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
