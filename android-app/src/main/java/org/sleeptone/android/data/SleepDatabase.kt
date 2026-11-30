package org.sleeptone.android.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [NightEntity::class],
    version = 2,
    exportSchema = false
)
abstract class SleepDatabase : RoomDatabase() {

    abstract fun nightDao(): NightDao

    companion object {
        @Volatile
        private var instance: SleepDatabase? = null

        /**
         * v1 → v2：给 nights 表加上 `appVersion` 列。
         *
         * 加列而不是改表，是因为老用户的记录不能丢——
         * 那些记录里也有「当时用的是哪个 App 版本」的信息，
         * 丢了就没法复现了。
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE nights ADD COLUMN appVersion TEXT NOT NULL DEFAULT ''")
            }
        }

        fun get(context: Context): SleepDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    SleepDatabase::class.java,
                    "sleeptone.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build().also { instance = it }
            }
    }
}
