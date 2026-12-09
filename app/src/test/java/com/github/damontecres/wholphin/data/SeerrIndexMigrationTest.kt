package com.github.damontecres.wholphin.data

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class SeerrIndexMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val index = "index_seerr_users_serverId"

    private fun open(name: String): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(Migrations.Migrate2to3)
            .allowMainThreadQueries()
            .build()

    private inline fun <T> withDatabase(name: String, block: (AppDatabase) -> T): T {
        val db = open(name)
        try {
            return block(db)
        } finally {
            db.close()
        }
    }

    private fun assertIndex(db: AppDatabase) {
        val sqlite = db.openHelper.writableDatabase
        sqlite.query("PRAGMA index_info($index)").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("serverId", cursor.getString(cursor.getColumnIndexOrThrow("name")))
            assertFalse(cursor.moveToNext())
        }
        assertEquals(42, sqlite.version)
    }

    @Test
    fun freshInstallCreatesServerIndex() {
        val name = "fresh-index-test.db"
        context.deleteDatabase(name)
        try {
            withDatabase(name) { assertIndex(it) }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun upgradeFrom41PreservesExistingProfilesAndSeerrCredentials() {
        val name = "upgrade-index-test.db"
        context.deleteDatabase(name)
        val schemaPath = "schemas/com.github.damontecres.wholphin.data.AppDatabase/41.json"
        val schema = listOf(File(schemaPath), File("app", schemaPath)).first { it.isFile }
        val database = Json.parseToJsonElement(schema.readText()).jsonObject.getValue("database").jsonObject
        try {
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { old ->
                for (entity in database.getValue("entities").jsonArray) {
                    val table = entity.jsonObject
                    val tableName = table.getValue("tableName").jsonPrimitive.content
                    old.execSQL(table.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", tableName))
                    for (entry in table["indices"]?.jsonArray.orEmpty()) {
                        old.execSQL(entry.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", tableName))
                    }
                }
                for (query in database.getValue("setupQueries").jsonArray) {
                    old.execSQL(query.jsonPrimitive.content)
                }
                old.execSQL("INSERT INTO servers (id,url) VALUES ('server-fixture','http://example.invalid')")
                old.execSQL("INSERT INTO users (rowId,id,serverId,accessToken) VALUES (7,'user-fixture','server-fixture','test-session')")
                old.execSQL("INSERT INTO seerr_servers (id,url) VALUES (3,'http://seerr.invalid')")
                old.execSQL("INSERT INTO seerr_users (jellyfinUserRowId,serverId,authMethod,username,credential) VALUES (7,3,'API_KEY','fixture','test-credential')")
                old.version = 41
            }
            withDatabase(name) { migrated ->
                assertIndex(migrated)
                val db = migrated.openHelper.writableDatabase
                db.query("SELECT accessToken FROM users WHERE rowId=7").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("test-session", cursor.getString(0))
                }
                db.query("SELECT username,credential FROM seerr_users WHERE jellyfinUserRowId=7 AND serverId=3").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("fixture", cursor.getString(0))
                    assertEquals("test-credential", cursor.getString(1))
                }
                db.query("PRAGMA foreign_key_check").use { cursor -> assertFalse(cursor.moveToFirst()) }
                db.execSQL("DELETE FROM seerr_servers WHERE id=3")
                db.query("SELECT COUNT(*) FROM seerr_users").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(0, cursor.getInt(0))
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
