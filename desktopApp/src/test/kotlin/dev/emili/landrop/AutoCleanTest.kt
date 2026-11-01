package dev.emili.landrop

import dev.emili.landrop.core.Kind
import dev.emili.landrop.core.db.AUTO_CLEAN_DAYS
import dev.emili.landrop.core.db.Direction
import dev.emili.landrop.core.db.ItemEntity
import dev.emili.landrop.core.db.autoClean
import dev.emili.landrop.core.db.createInMemoryDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class AutoCleanTest {
    @Test fun removesOnlyOldFinishedItems() = runBlocking {
        val db = createInMemoryDatabase()
        val day = 24L * 60 * 60 * 1000
        val now = 100 * day
        val old = now - (AUTO_CLEAN_DAYS + 1) * day
        fun item(id: String, at: Long, dir: Direction, delivered: Boolean) =
            ItemEntity(id, at, dir, Kind.TEXT, "p", text = id, delivered = delivered)
        db.items().insert(item("old-in", old, Direction.IN, true))
        db.items().insert(item("old-sent", old, Direction.OUT, true))
        db.items().insert(item("old-waiting", old, Direction.OUT, false))
        db.items().insert(item("new", now - day, Direction.IN, true))
        assertEquals(setOf("old-in", "old-sent"), db.items().autoClean(now).toSet())
        assertEquals(setOf("old-waiting", "new"), db.items().observeAll().first().map { it.id }.toSet())
    }
}
