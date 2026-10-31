package dev.emili.landrop.core.db

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import java.io.File

fun createDatabase(file: File): LanDropDatabase {
    file.parentFile?.mkdirs()
    return Room.databaseBuilder<LanDropDatabase>(file.absolutePath)
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .build()
}

fun createInMemoryDatabase(): LanDropDatabase =
    Room.inMemoryDatabaseBuilder<LanDropDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .build()
