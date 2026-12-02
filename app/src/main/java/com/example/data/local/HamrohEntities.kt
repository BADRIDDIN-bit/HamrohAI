package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "command_logs")
data class CommandLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val rawCommand: String,
    val inputSource: String, // "VOICE" or "TEXT"
    val intent: String,
    val recipientName: String,
    val chatId: Long?,
    val messageText: String,
    val status: String, // "EXECUTED", "CANCELLED", "FAILED"
    val statusNote: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "assistant_messages")
data class AssistantMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val role: String, // "USER" or "ASSISTANT"
    val text: String,
    val source: String = "TEXT", // "VOICE" or "TEXT"
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "telegram_contacts_cache")
data class TelegramContactCacheEntity(
    @PrimaryKey val chatId: Long,
    val title: String,
    val username: String? = null,
    val phoneNumber: String? = null,
    val lastMessagePreview: String? = null,
    val isPrivate: Boolean = true,
    val updatedAt: Long = System.currentTimeMillis()
)
