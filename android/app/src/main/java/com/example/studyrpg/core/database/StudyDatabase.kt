package com.example.studyrpg.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [TaskListEntity::class, TaskNodeEntity::class, RecurrenceTemplateEntity::class,
    TaskOccurrenceEntity::class, TaskDraftEntity::class, QueuedTaskEntity::class, MetadataEntity::class,
    DeviceBindingEntity::class, FocusSessionEntity::class, FocusSegmentEntity::class, DeviceEventEntity::class,
    WorldSnapshotEntity::class, CompletionAwardEntity::class, OutboxCommandEntity::class,
    PendingPreviewEntity::class, SyncCursorEntity::class], version = 3, exportSchema = true)
abstract class StudyDatabase : RoomDatabase() {
    abstract fun dao(): StudyDao
    companion object {
        /** Old tasks keep their prior ordinary-learning preference; new task defaults live in the editor. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE task_nodes ADD COLUMN lockRequired INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE task_nodes ADD COLUMN projectId TEXT")
                db.execSQL("ALTER TABLE task_nodes ADD COLUMN companionId TEXT")
                db.execSQL("ALTER TABLE task_nodes ADD COLUMN sendToDevice INTEGER NOT NULL DEFAULT 1")
            }
        }
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE task_nodes ADD COLUMN voyageGoalId TEXT")
                db.execSQL("ALTER TABLE task_nodes ADD COLUMN plannedMinutes INTEGER NOT NULL DEFAULT 25")
            }
        }
        private val instances = mutableMapOf<String, StudyDatabase>()
        /** Separate namespaces also apply inside the debug package; never fall back to destructive migration. */
        @Synchronized fun open(context: Context, profile: String = "real"): StudyDatabase {
            require(profile in setOf("real", "simulator", "demo", "expedition-simulator", "expedition-first") ||
                (com.example.studyrpg.BuildConfig.DEBUG && profile == "expedition-demo"))
            return instances.getOrPut("${context.packageName}:$profile") {
                Room.databaseBuilder(context.applicationContext, StudyDatabase::class.java, "studypal_v2_$profile.db")
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3).build()
            }
        }
    }
}
