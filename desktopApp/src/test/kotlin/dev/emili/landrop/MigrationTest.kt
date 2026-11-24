package dev.emili.landrop

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import dev.emili.landrop.core.db.createDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MigrationTest {
    /** A database exactly as 0.5.0 made it (from its exported schema), opened by the current code. */
    @Test fun version1KeepsHistoryAndPairing() = runBlocking {
        val dir = Files.createTempDirectory("landrop-mig").toFile()
        val file = File(dir, "landrop.db")
        val schema = Json.parseToJsonElement(File("../core/schemas/dev.emili.landrop.core.db.LanDropDatabase/1.json").readText())
            .jsonObject["database"]!!.jsonObject
        val c = BundledSQLiteDriver().open(file.absolutePath)
        schema["entities"]!!.jsonArray.forEach { e ->
            val table = e.jsonObject["tableName"]!!.jsonPrimitive.content
            fun sql(s: String) = c.execSQL(s.replace("\${TABLE_NAME}", table))
            sql(e.jsonObject["createSql"]!!.jsonPrimitive.content)
            e.jsonObject["indices"]?.jsonArray?.forEach { sql(it.jsonObject["createSql"]!!.jsonPrimitive.content) }
        }
        schema["setupQueries"]!!.jsonArray.forEach { c.execSQL(it.jsonPrimitive.content) }
        c.execSQL("INSERT INTO items (id, created_at, direction, kind, peer, text, delivered) VALUES ('i', 5, 'IN', 'TEXT', 'desk', 'hello', 1)")
        c.execSQL("INSERT INTO peers (id, name, fingerprint, token, hosts, port, paired_at) VALUES ('p', 'Pixel', 'fp', 'tok', 'h', 47820, 7)")
        c.execSQL("PRAGMA user_version = 1")
        c.close()

        val db = createDatabase(file)
        assertEquals("hello", db.items().get("i")?.text)
        val peer = db.peers().all().single()
        assertEquals(listOf("p", "Pixel", "fp", "tok"), listOf(peer.id, peer.name, peer.fingerprint, peer.token))
        assertNull(peer.pushToken)
        db.peers().setPushToken("p", "x")
        assertEquals("x", db.peers().all().single().pushToken)
        db.close()
        dir.deleteRecursively()
        Unit
    }
}
