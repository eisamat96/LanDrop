package dev.emili.landrop.core.db

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

fun createDatabase(context: Context): LanDropDatabase =
    Room.databaseBuilder<LanDropDatabase>(context, context.getDatabasePath("landrop.db").absolutePath)
        .setDriver(AndroidSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .build()
