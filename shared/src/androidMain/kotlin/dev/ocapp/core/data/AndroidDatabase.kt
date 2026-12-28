package dev.ocapp.core.data

import android.content.Context
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import dev.ocapp.core.db.OcappDatabase

fun androidChatRepository(context: Context): SqlChatRepository =
    SqlChatRepository(AndroidSqliteDriver(OcappDatabase.Schema, context, "ocapp.db"))
