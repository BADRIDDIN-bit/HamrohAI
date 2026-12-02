package com.example.telegram

sealed interface TelegramAuthState {
    data object NotConfigured : TelegramAuthState
    data object Initializing : TelegramAuthState
    data object WaitPhoneNumber : TelegramAuthState
    data class WaitCode(
        val phoneNumber: String,
        val deliveryDescription: String
    ) : TelegramAuthState
    data class WaitPassword(val passwordHint: String) : TelegramAuthState
    data class Connected(
        val userId: Long,
        val fullName: String,
        val username: String?,
        val phoneNumber: String?
    ) : TelegramAuthState
    data object LoggingOut : TelegramAuthState
    data object Closed : TelegramAuthState
    data class Error(val message: String) : TelegramAuthState
}

data class TelegramChatSummary(
    val chatId: Long,
    val title: String,
    val username: String? = null,
    val phoneNumber: String? = null,
    val lastMessage: String? = null,
    val unreadCount: Int = 0,
    val isPrivate: Boolean = true
)

data class TelegramMessageItem(
    val id: Long,
    val senderName: String,
    val text: String,
    val isOutgoing: Boolean,
    val timestampSeconds: Int
)
