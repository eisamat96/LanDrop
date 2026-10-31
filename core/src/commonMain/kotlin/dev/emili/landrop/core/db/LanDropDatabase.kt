package dev.emili.landrop.core.db

import androidx.room3.ConstructedBy
import androidx.room3.Database
import androidx.room3.RoomDatabase
import androidx.room3.RoomDatabaseConstructor

@Database(version = 1, entities = [ItemEntity::class, PeerEntity::class])
@ConstructedBy(LanDropDatabaseConstructor::class)
abstract class LanDropDatabase : RoomDatabase() {
    abstract fun items(): ItemDao
    abstract fun peers(): PeerDao
}

@Suppress("KotlinNoActualForExpect")
expect object LanDropDatabaseConstructor : RoomDatabaseConstructor<LanDropDatabase> {
    override fun initialize(): LanDropDatabase
}
