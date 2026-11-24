package dev.emili.landrop.core.db

import androidx.room3.AutoMigration
import androidx.room3.ConstructedBy
import androidx.room3.Database
import androidx.room3.RoomDatabase
import androidx.room3.RoomDatabaseConstructor

@Database(
    version = 2,
    entities = [ItemEntity::class, PeerEntity::class],
    autoMigrations = [AutoMigration(from = 1, to = 2)], // peers.push_token
)
@ConstructedBy(LanDropDatabaseConstructor::class)
abstract class LanDropDatabase : RoomDatabase() {
    abstract fun items(): ItemDao
    abstract fun peers(): PeerDao
}

@Suppress("KotlinNoActualForExpect")
expect object LanDropDatabaseConstructor : RoomDatabaseConstructor<LanDropDatabase> {
    override fun initialize(): LanDropDatabase
}
