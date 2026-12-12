package com.udnahc.immichgallery.data.local

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

internal val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(connection: SQLiteConnection) = Unit
}

// Version 3 added the section manifest, grouping zone, and ordered bucket snapshot.
internal val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            """
            CREATE TABLE timeline_bucket_geometry_v3 (
                timeBucket TEXT NOT NULL,
                groupMode TEXT NOT NULL,
                columnCount INTEGER NOT NULL,
                familiesKey TEXT NOT NULL,
                assetFingerprint TEXT NOT NULL,
                availableWidthKey INTEGER NOT NULL,
                geometryVersion INTEGER NOT NULL,
                placeholderHeight REAL NOT NULL,
                displayItemCount INTEGER NOT NULL,
                maxRowHeightKey INTEGER NOT NULL,
                spacingKey INTEGER NOT NULL,
                sectionManifestJson TEXT NOT NULL,
                groupingZoneId TEXT NOT NULL,
                updatedAt INTEGER NOT NULL,
                PRIMARY KEY (timeBucket, groupMode, columnCount, familiesKey, assetFingerprint, availableWidthKey, geometryVersion)
            )
            """.trimIndent()
        )
        // Supply legacy values while copying rows so the new columns have no SQL defaults.
        connection.execSQL(
            """
            INSERT INTO timeline_bucket_geometry_v3
            SELECT timeBucket, groupMode, columnCount, familiesKey, assetFingerprint, availableWidthKey,
                geometryVersion, placeholderHeight, displayItemCount, maxRowHeightKey, spacingKey,
                '[]', '', updatedAt
            FROM timeline_bucket_geometry
            """.trimIndent()
        )
        connection.execSQL("DROP TABLE timeline_bucket_geometry")
        connection.execSQL("ALTER TABLE timeline_bucket_geometry_v3 RENAME TO timeline_bucket_geometry")
        connection.execSQL(
            "CREATE INDEX index_timeline_bucket_geometry_timeBucket ON timeline_bucket_geometry (timeBucket)"
        )
        connection.execSQL(
            "CREATE INDEX index_timeline_bucket_geometry_groupMode_columnCount_familiesKey_availableWidthKey_geometryVersion_timeBucket " +
                "ON timeline_bucket_geometry (groupMode, columnCount, familiesKey, availableWidthKey, geometryVersion, timeBucket)"
        )
        connection.execSQL(
            """
            CREATE TABLE IF NOT EXISTS timeline_bucket_snapshots (
                timeBucket TEXT NOT NULL PRIMARY KEY,
                assetCount INTEGER NOT NULL,
                fingerprintHash TEXT NOT NULL,
                updatedAt INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }
}

internal val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(connection: SQLiteConnection) {
        // Legacy Timeline membership and day geometry predate visibility and UTC verification.
        connection.execSQL("DELETE FROM timeline_asset_refs")
        connection.execSQL("DELETE FROM timeline_buckets")
        connection.execSQL("DELETE FROM timeline_bucket_snapshots")
        connection.execSQL("DELETE FROM timeline_mosaic_assignments")
        connection.execSQL("DELETE FROM timeline_mosaic_display_cache")
        connection.execSQL("DELETE FROM timeline_mosaic_geometry")
        connection.execSQL("DELETE FROM timeline_bucket_geometry")
        connection.execSQL(
            "DELETE FROM sync_metadata WHERE scope IN ('timeline_buckets', 'timeline_cold_complete')"
        )
        connection.execSQL("ALTER TABLE timeline_asset_refs ADD COLUMN captureTime TEXT")
    }
}

internal val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            """
            CREATE TABLE asset_edit_revisions (
                assetId TEXT NOT NULL PRIMARY KEY,
                revision TEXT NOT NULL,
                needsRefresh INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }
}
