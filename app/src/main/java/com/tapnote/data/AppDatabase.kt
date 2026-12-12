package com.tapnote.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [Recording::class, Chunk::class], version = 2, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): RecordingDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        fun get(ctx: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(ctx.applicationContext, AppDatabase::class.java, "tapnote.db")
                .addMigrations(MIGRATION_1_2)
                .build().also { instance = it }
        }

        /** v2 adds AI notes; existing recordings keep everything and just have none yet. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE recordings ADD COLUMN title TEXT")
                db.execSQL("ALTER TABLE recordings ADD COLUMN summary TEXT")
                db.execSQL("ALTER TABLE recordings ADD COLUMN todos TEXT")
            }
        }
    }
}
