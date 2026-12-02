package com.example.data.local

import kotlinx.coroutines.flow.Flow

class HamrohRepository(private val database: HamrohDatabase) {
    private val commandLogDao = database.commandLogDao()
    private val assistantMessageDao = database.assistantMessageDao()
    private val contactCacheDao = database.telegramContactCacheDao()

    val commandLogs: Flow<List<CommandLogEntity>> = commandLogDao.observeAll()
    val assistantMessages: Flow<List<AssistantMessageEntity>> = assistantMessageDao.observeAll()
    val cachedContacts: Flow<List<TelegramContactCacheEntity>> = contactCacheDao.observeAll()

    suspend fun logCommand(log: CommandLogEntity): Long = commandLogDao.insert(log)

    suspend fun clearCommandLogs() = commandLogDao.clearAll()

    suspend fun addAssistantMessage(
        role: String,
        text: String,
        source: String = "TEXT"
    ): Long {
        return assistantMessageDao.insert(
            AssistantMessageEntity(
                role = role,
                text = text,
                source = source
            )
        )
    }

    suspend fun clearAssistantMessages() = assistantMessageDao.clearAll()

    suspend fun replaceCachedContacts(contacts: List<TelegramContactCacheEntity>) {
        contactCacheDao.clearAll()
        if (contacts.isNotEmpty()) {
            contactCacheDao.upsertAll(contacts)
        }
    }

    suspend fun clearCachedContacts() = contactCacheDao.clearAll()
}
