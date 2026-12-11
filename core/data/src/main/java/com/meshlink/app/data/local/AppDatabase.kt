package com.meshlink.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.meshlink.app.data.local.dao.AssignmentDao
import com.meshlink.app.data.local.dao.DeviceDao
import com.meshlink.app.data.local.dao.MessageDao
import com.meshlink.app.data.local.dao.OfflineMapRegionDao
import com.meshlink.app.data.local.dao.PendingMessageDao
import com.meshlink.app.data.local.entity.AssignmentEntity
import com.meshlink.app.data.local.entity.KnownDeviceEntity
import com.meshlink.app.data.local.entity.LocationEventEntity
import com.meshlink.app.data.local.entity.LocationSyncQueueEntity
import com.meshlink.app.data.local.entity.MessageEntity
import com.meshlink.app.data.local.entity.OfflineMapRegionEntity
import com.meshlink.app.data.local.entity.PendingMessageEntity
import com.meshlink.app.data.local.entity.ProcessedEventEntity
import com.meshlink.app.data.local.entity.SosPacketEntity

@Database(
    entities = [
        KnownDeviceEntity::class,
        MessageEntity::class,
        PendingMessageEntity::class,
        LocationEventEntity::class,
        LocationSyncQueueEntity::class,
        ProcessedEventEntity::class,
        SosPacketEntity::class,
        AssignmentEntity::class,
        OfflineMapRegionEntity::class
    ],
    version = 18,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun messageDao(): MessageDao
    abstract fun deviceDao(): DeviceDao
    abstract fun pendingMessageDao(): PendingMessageDao
    abstract fun locationEventDao(): com.meshlink.app.data.local.dao.LocationEventDao
    abstract fun locationSyncQueueDao(): com.meshlink.app.data.local.dao.LocationSyncQueueDao
    abstract fun processedEventDao(): com.meshlink.app.data.local.dao.ProcessedEventDao
    abstract fun sosPacketDao(): com.meshlink.app.data.local.dao.SosPacketDao
    abstract fun assignmentDao(): AssignmentDao
    abstract fun offlineMapRegionDao(): OfflineMapRegionDao

    companion object {
        /**
         * v1 → v2: adds [pending_messages] table for store-and-forward queuing.
         * Pure additive migration — no existing data is affected.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS pending_messages (
                        id              TEXT    NOT NULL PRIMARY KEY,
                        packetJson      TEXT    NOT NULL,
                        targetDeviceId  TEXT    NOT NULL,
                        enqueuedAt      INTEGER NOT NULL,
                        expiresAt       INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_pending_messages_targetDeviceId " +
                        "ON pending_messages (targetDeviceId)"
                )
            }
        }

        /**
         * v2 → v3: adds senderName column to messages table for user identity display.
         * Pure additive migration — existing messages get empty string as default.
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE messages ADD COLUMN senderName TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        /**
         * v3 → v4: adds routeHistory column to messages table for multi-hop UI path display.
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE messages ADD COLUMN routeHistory TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        /**
         * v4 → v5: adds priority to pending_messages and status to messages table.
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pending_messages ADD COLUMN priority INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE messages ADD COLUMN status INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v5 → v6: Empty migration to sync Room's internal schema hash after fixing
         * the missing @ColumnInfo(defaultValue="0") on priority.
         */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // No schema changes required
            }
        }

        /**
         * v6 → v7: Empty migration to fix the missing migration gap.
         */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // No schema changes required
            }
        }

        /**
         * v7 → v8: Empty migration to fix the missing migration gap.
         */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // No schema changes required
            }
        }

        /**
         * v8 → v9: adds lastLatitude and lastLongitude to known_devices.
         */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE known_devices ADD COLUMN lastLatitude REAL")
                db.execSQL("ALTER TABLE known_devices ADD COLUMN lastLongitude REAL")
            }
        }

        /**
         * v9 → v10: adds location_events and location_sync_queue tables
         */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS location_events (
                        eventId TEXT NOT NULL PRIMARY KEY,
                        peerId TEXT NOT NULL,
                        latitude REAL NOT NULL,
                        longitude REAL NOT NULL,
                        accuracy REAL NOT NULL,
                        timestamp INTEGER NOT NULL,
                        sequenceNumber INTEGER NOT NULL,
                        signature TEXT NOT NULL,
                        syncStatus INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS location_sync_queue (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        eventId TEXT NOT NULL,
                        targetPeerId TEXT NOT NULL,
                        ttl INTEGER NOT NULL,
                        status INTEGER NOT NULL DEFAULT 0,
                        FOREIGN KEY(eventId) REFERENCES location_events(eventId) ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * v10 → v11: adds processed_events table for deduplication
         */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS processed_events (
                        eventId TEXT NOT NULL PRIMARY KEY,
                        timestamp INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * v11 → v12: adds publicKey column to location_events for cryptographic verification
         */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE location_events ADD COLUMN publicKey TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_location_sync_queue_eventId` ON `location_sync_queue` (`eventId`)")
            }
        }

        /**
         * v12 → v13: adds sos_packets table for structured SOS persistence
         */
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS sos_packets (
                        uuid          TEXT    NOT NULL PRIMARY KEY,
                        senderId      TEXT    NOT NULL,
                        senderName    TEXT    NOT NULL DEFAULT '',
                        emergencyType TEXT    NOT NULL,
                        severity      INTEGER NOT NULL DEFAULT 3,
                        latitude      REAL    NOT NULL DEFAULT 0.0,
                        longitude     REAL    NOT NULL DEFAULT 0.0,
                        message       TEXT    NOT NULL DEFAULT '',
                        timestamp     INTEGER NOT NULL,
                        hopCount      INTEGER NOT NULL DEFAULT 0,
                        status        TEXT    NOT NULL DEFAULT 'PENDING'
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * v13 → v14: adds isVerified flag to known_devices for SAS verification status
         */
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE known_devices ADD COLUMN isVerified INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v14 → v15: adds assignments table for server-to-device downlink dispatching
         */
        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS assignments (
                        id           TEXT    NOT NULL PRIMARY KEY,
                        incidentId   TEXT    NOT NULL,
                        responderId  TEXT    NOT NULL DEFAULT '',
                        role         TEXT    NOT NULL DEFAULT 'SAR',
                        status       TEXT    NOT NULL DEFAULT 'DISPATCHED',
                        notes        TEXT    NOT NULL DEFAULT '',
                        description  TEXT    NOT NULL DEFAULT '',
                        latitude     REAL,
                        longitude    REAL,
                        priority     INTEGER NOT NULL DEFAULT 3,
                        severity     INTEGER NOT NULL DEFAULT 5,
                        offeredAt    INTEGER NOT NULL DEFAULT 0,
                        respondedAt  INTEGER,
                        synced       INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_assignments_incidentId ON assignments (incidentId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_assignments_status ON assignments (status)")
            }
        }

        /**
         * v15 → v16: adds cloudSynced flag to sos_packets so peer ACKs never block cloud gateway upload
         */
        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sos_packets ADD COLUMN cloudSynced INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v16 → v17: adds offline_map_regions table for 5-30 km per-cell map downloads & LRU eviction
         */
        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS offline_map_regions (
                        id              TEXT    NOT NULL PRIMARY KEY,
                        cellId          TEXT    NOT NULL,
                        displayName     TEXT    NOT NULL,
                        radiusKm        INTEGER NOT NULL,
                        status          TEXT    NOT NULL,
                        bboxMinLat      REAL    NOT NULL,
                        bboxMinLon      REAL    NOT NULL,
                        bboxMaxLat      REAL    NOT NULL,
                        bboxMaxLon      REAL    NOT NULL,
                        fileName        TEXT    NOT NULL,
                        sizeBytes       INTEGER NOT NULL DEFAULT 0,
                        downloadedBytes INTEGER NOT NULL DEFAULT 0,
                        sha256          TEXT,
                        etag            TEXT,
                        dataVersion     TEXT    NOT NULL,
                        createdAt       INTEGER NOT NULL,
                        updatedAt       INTEGER NOT NULL,
                        lastAccessedAt  INTEGER NOT NULL,
                        expiresAt       INTEGER,
                        errorMessage    TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_offline_map_regions_status ON offline_map_regions (status)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_offline_map_regions_lastAccessedAt ON offline_map_regions (lastAccessedAt)")
            }
        }

        /**
         * v17 -> v18: additive nullable ACK stage timestamps (`hopAckAt`, `gatewayAckAt`, `responderAckAt`)
         * on `sos_packets` to distinguish Queued, Hop-ACK, Gateway-ACK, and Responder-ACK lifecycle stages.
         */
        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sos_packets ADD COLUMN hopAckAt INTEGER")
                db.execSQL("ALTER TABLE sos_packets ADD COLUMN gatewayAckAt INTEGER")
                db.execSQL("ALTER TABLE sos_packets ADD COLUMN responderAckAt INTEGER")
            }
        }
    }
}
