package com.example.telegram

import android.content.Context
import android.os.Build
import android.util.Log
import com.example.BuildConfig
import dev.g000sha256.tdl.TdlClient
import dev.g000sha256.tdl.TdlResult
import dev.g000sha256.tdl.dto.AuthenticationCodeTypeCall
import dev.g000sha256.tdl.dto.AuthenticationCodeTypeFirebaseAndroid
import dev.g000sha256.tdl.dto.AuthenticationCodeTypeFlashCall
import dev.g000sha256.tdl.dto.AuthenticationCodeTypeMissedCall
import dev.g000sha256.tdl.dto.AuthenticationCodeTypeSms
import dev.g000sha256.tdl.dto.AuthenticationCodeTypeTelegramMessage
import dev.g000sha256.tdl.dto.AuthorizationState
import dev.g000sha256.tdl.dto.AuthorizationStateClosed
import dev.g000sha256.tdl.dto.AuthorizationStateClosing
import dev.g000sha256.tdl.dto.AuthorizationStateLoggingOut
import dev.g000sha256.tdl.dto.AuthorizationStateReady
import dev.g000sha256.tdl.dto.AuthorizationStateWaitCode
import dev.g000sha256.tdl.dto.AuthorizationStateWaitPassword
import dev.g000sha256.tdl.dto.AuthorizationStateWaitPhoneNumber
import dev.g000sha256.tdl.dto.AuthorizationStateWaitTdlibParameters
import dev.g000sha256.tdl.dto.Chat
import dev.g000sha256.tdl.dto.ChatListMain
import dev.g000sha256.tdl.dto.ChatTypePrivate
import dev.g000sha256.tdl.dto.FormattedText
import dev.g000sha256.tdl.dto.InputMessageText
import dev.g000sha256.tdl.dto.Message
import dev.g000sha256.tdl.dto.MessageSenderUser
import dev.g000sha256.tdl.dto.MessageText
import dev.g000sha256.tdl.dto.UpdateAuthorizationState
import dev.g000sha256.tdl.dto.UpdateNewChat
import dev.g000sha256.tdl.dto.User
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

private const val TAG = "TelegramClientManager"

class TelegramClientManager(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val authMutex = Mutex()

    private var client: TdlClient? = null
    private var updatesJob: Job? = null
    private var parametersAppliedForCurrentClient = false
    private var restartAfterClose = false

    private val _authState = MutableStateFlow<TelegramAuthState>(TelegramAuthState.Initializing)
    val authState: StateFlow<TelegramAuthState> = _authState.asStateFlow()

    private val _chats = MutableStateFlow<List<TelegramChatSummary>>(emptyList())
    val chats: StateFlow<List<TelegramChatSummary>> = _chats.asStateFlow()

    private val apiId: Int
        get() = BuildConfig.TELEGRAM_API_ID.trim().toIntOrNull() ?: 0

    private val apiHash: String
        get() = BuildConfig.TELEGRAM_API_HASH.trim()

    val hasValidApiCredentials: Boolean
        get() = apiId > 0 && apiHash.isNotBlank() && apiHash != "MY_TELEGRAM_API_HASH"

    init {
        startClient()
    }

    fun startClient() {
        if (!hasValidApiCredentials) {
            _authState.value = TelegramAuthState.NotConfigured
            return
        }

        updatesJob?.cancel()
        val previousClient = client
        client = null
        parametersAppliedForCurrentClient = false
        restartAfterClose = false
        _authState.value = TelegramAuthState.Initializing

        scope.launch {
            if (previousClient != null) {
                runCatching { previousClient.close() }
            }

            try {
                val tdlClient = TdlClient.create()
                client = tdlClient

                updatesJob = scope.launch {
                    tdlClient.allUpdates.collect { update ->
                        when (update) {
                            is UpdateAuthorizationState -> {
                                handleAuthorizationState(tdlClient, update.authorizationState)
                            }
                            is UpdateNewChat -> {
                                val summary = chatToSummary(tdlClient, update.chat)
                                val current = _chats.value.toMutableList()
                                val existingIdx = current.indexOfFirst { it.chatId == summary.chatId }
                                if (existingIdx >= 0) {
                                    current[existingIdx] = summary
                                } else {
                                    current.add(summary)
                                }
                                _chats.value = current
                            }
                            else -> Unit
                        }
                    }
                }

                when (val result = tdlClient.getAuthorizationState()) {
                    is TdlResult.Success -> handleAuthorizationState(tdlClient, result.result)
                    is TdlResult.Failure -> {
                        Log.e(TAG, "getAuthorizationState failed: ${result.code} ${result.message}")
                        _authState.value = TelegramAuthState.Error(result.message)
                    }
                }
            } catch (e: UnsatisfiedLinkError) {
                Log.e(TAG, "TDLib native library load error", e)
                _authState.value = TelegramAuthState.Error(
                    "TDLib kutubxonasini yuklab bo'lmadi: ${e.localizedMessage}"
                )
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize TDLib client", e)
                _authState.value = TelegramAuthState.Error(
                    e.localizedMessage ?: "Telegram mijozini ishga tushirishda xatolik."
                )
            }
        }
    }

    private suspend fun handleAuthorizationState(
        tdlClient: TdlClient,
        state: AuthorizationState
    ) {
        authMutex.withLock {
            if (client !== tdlClient) return

            when (state) {
                is AuthorizationStateWaitTdlibParameters -> {
                    if (parametersAppliedForCurrentClient) {
                        return
                    }

                    // Re-verify latest TDLib state inside the mutex to avoid 400 Unexpected setTdlibParameters
                    val latestResult = tdlClient.getAuthorizationState()
                    if (latestResult is TdlResult.Success &&
                        latestResult.result !is AuthorizationStateWaitTdlibParameters
                    ) {
                        applyNonParamState(tdlClient, latestResult.result)
                        return
                    }

                    parametersAppliedForCurrentClient = true
                    val dbDir = File(appContext.filesDir, "tdlib_db").apply { mkdirs() }.absolutePath
                    val filesDir = File(appContext.filesDir, "tdlib_files").apply { mkdirs() }.absolutePath
                    val result = tdlClient.setTdlibParameters(
                        useTestDc = false,
                        databaseDirectory = dbDir,
                        filesDirectory = filesDir,
                        databaseEncryptionKey = byteArrayOf(),
                        useFileDatabase = true,
                        useChatInfoDatabase = true,
                        useMessageDatabase = true,
                        useSecretChats = false,
                        apiId = apiId,
                        apiHash = apiHash,
                        systemLanguageCode = "uz",
                        deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                        systemVersion = "Android ${Build.VERSION.RELEASE}",
                        applicationVersion = "1.0"
                    )
                    if (result is TdlResult.Failure) {
                        if (result.code == 400 && result.message.contains("Unexpected setTdlibParameters", ignoreCase = true)) {
                            Log.w(TAG, "Ignoring duplicate setTdlibParameters; refreshing current auth state.")
                            val refreshed = tdlClient.getAuthorizationState()
                            if (refreshed is TdlResult.Success && refreshed.result !is AuthorizationStateWaitTdlibParameters) {
                                applyNonParamState(tdlClient, refreshed.result)
                            }
                        } else {
                            parametersAppliedForCurrentClient = false
                            Log.e(TAG, "setTdlibParameters failed: ${result.code} ${result.message}")
                            _authState.value = TelegramAuthState.Error(
                                "TDLib sozlash xatosi (${result.code}): ${result.message}"
                            )
                        }
                    }
                }

                else -> applyNonParamState(tdlClient, state)
            }
        }
    }

    private suspend fun applyNonParamState(
        tdlClient: TdlClient,
        state: AuthorizationState
    ) {
        when (state) {
            is AuthorizationStateWaitPhoneNumber -> {
                _authState.value = TelegramAuthState.WaitPhoneNumber
            }

            is AuthorizationStateWaitCode -> {
                val info = state.codeInfo
                val deliveryText = when (info.type) {
                    is AuthenticationCodeTypeTelegramMessage ->
                        "Kod Telegram ilovasiga (rasmiy Telegram chatiga) yuborildi."
                    is AuthenticationCodeTypeSms ->
                        "Tasdiqlash kodi SMS orqali yuborildi."
                    is AuthenticationCodeTypeCall, is AuthenticationCodeTypeFlashCall,
                    is AuthenticationCodeTypeMissedCall ->
                        "Tasdiqlash kodi telefon qo'ng'irog'i orqali keladi."
                    is AuthenticationCodeTypeFirebaseAndroid ->
                        "Tasdiqlash kodi Firebase orqali yuborildi."
                    else ->
                        "Tasdiqlash kodi yuborildi."
                }
                _authState.value = TelegramAuthState.WaitCode(
                    phoneNumber = info.phoneNumber,
                    deliveryDescription = deliveryText
                )
            }

            is AuthorizationStateWaitPassword -> {
                _authState.value = TelegramAuthState.WaitPassword(
                    passwordHint = state.passwordHint
                )
            }

            is AuthorizationStateReady -> {
                loadProfileAndChats(tdlClient)
            }

            is AuthorizationStateLoggingOut -> {
                restartAfterClose = true
                _authState.value = TelegramAuthState.LoggingOut
            }

            is AuthorizationStateClosing -> {
                _authState.value = TelegramAuthState.Initializing
            }

            is AuthorizationStateClosed -> {
                _chats.value = emptyList()
                if (restartAfterClose) {
                    restartAfterClose = false
                    scope.launch { startClient() }
                } else {
                    _authState.value = TelegramAuthState.Closed
                }
            }

            else -> {
                Log.d(TAG, "Unhandled authorization state: $state")
            }
        }
    }

    private suspend fun loadProfileAndChats(tdlClient: TdlClient) {
        when (val meResult = tdlClient.getMe()) {
            is TdlResult.Success -> {
                val me = meResult.result
                val fullName = listOf(me.firstName, me.lastName)
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
                    .ifBlank { "Telegram Foydalanuvchi" }
                val username = me.usernames?.activeUsernames?.firstOrNull()
                _authState.value = TelegramAuthState.Connected(
                    userId = me.id,
                    fullName = fullName,
                    username = username,
                    phoneNumber = me.phoneNumber.takeIf { it.isNotBlank() }
                )
            }
            is TdlResult.Failure -> {
                _authState.value = TelegramAuthState.Connected(
                    userId = 0L,
                    fullName = "Telegram Hisob",
                    username = null,
                    phoneNumber = null
                )
            }
        }
        refreshChatsAndContacts()
    }

    suspend fun submitPhoneNumber(phone: String): Result<Unit> {
        val tdlClient = client ?: return Result.failure(
            IllegalStateException("Telegram mijozi ishga tushmagan.")
        )
        val normalized = phone.replace(" ", "").replace("-", "").trim()
        return when (val result = tdlClient.setAuthenticationPhoneNumber(normalized, null)) {
            is TdlResult.Success -> Result.success(Unit)
            is TdlResult.Failure -> Result.failure(
                IllegalStateException(translateTdError(result.code, result.message))
            )
        }
    }

    suspend fun submitAuthCode(code: String): Result<Unit> {
        val tdlClient = client ?: return Result.failure(
            IllegalStateException("Telegram mijozi ishga tushmagan.")
        )
        return when (val result = tdlClient.checkAuthenticationCode(code.trim())) {
            is TdlResult.Success -> Result.success(Unit)
            is TdlResult.Failure -> Result.failure(
                IllegalStateException(translateTdError(result.code, result.message))
            )
        }
    }

    suspend fun resendAuthCode(): Result<Unit> {
        val tdlClient = client ?: return Result.failure(
            IllegalStateException("Telegram mijozi ishga tushmagan.")
        )
        return when (val result = tdlClient.resendAuthenticationCode(null)) {
            is TdlResult.Success -> Result.success(Unit)
            is TdlResult.Failure -> Result.failure(
                IllegalStateException(translateTdError(result.code, result.message))
            )
        }
    }

    suspend fun submitTwoFactorPassword(password: String): Result<Unit> {
        val tdlClient = client ?: return Result.failure(
            IllegalStateException("Telegram mijozi ishga tushmagan.")
        )
        return when (val result = tdlClient.checkAuthenticationPassword(password)) {
            is TdlResult.Success -> Result.success(Unit)
            is TdlResult.Failure -> Result.failure(
                IllegalStateException(translateTdError(result.code, result.message))
            )
        }
    }

    suspend fun refreshChatsAndContacts(): Result<List<TelegramChatSummary>> {
        val tdlClient = client ?: return Result.failure(
            IllegalStateException("Telegram ulanmagan.")
        )
        tdlClient.loadChats(ChatListMain(), 40)

        val collected = LinkedHashMap<Long, TelegramChatSummary>()

        val chatsResult = tdlClient.getChats(ChatListMain(), 40)
        if (chatsResult is TdlResult.Success) {
            for (chatId in chatsResult.result.chatIds) {
                val chatRes = tdlClient.getChat(chatId)
                if (chatRes is TdlResult.Success) {
                    val summary = chatToSummary(tdlClient, chatRes.result)
                    collected[summary.chatId] = summary
                }
            }
        }

        val contactsResult = tdlClient.getContacts()
        if (contactsResult is TdlResult.Success) {
            for (userId in contactsResult.result.userIds.take(40)) {
                val userRes = tdlClient.getUser(userId)
                val chatRes = tdlClient.createPrivateChat(userId, true)
                if (userRes is TdlResult.Success && chatRes is TdlResult.Success) {
                    val user = userRes.result
                    val chat = chatRes.result
                    if (!collected.containsKey(chat.id)) {
                        collected[chat.id] = TelegramChatSummary(
                            chatId = chat.id,
                            title = formatUserName(user),
                            username = user.usernames?.activeUsernames?.firstOrNull(),
                            phoneNumber = user.phoneNumber.takeIf { it.isNotBlank() },
                            lastMessage = extractMessagePreview(chat.lastMessage),
                            unreadCount = chat.unreadCount,
                            isPrivate = true
                        )
                    }
                }
            }
        }

        val list = collected.values.toList()
        _chats.value = list
        return Result.success(list)
    }

    suspend fun searchChatsAndContacts(query: String): List<TelegramChatSummary> {
        if (_chats.value.isEmpty() && _authState.value is TelegramAuthState.Connected) {
            refreshChatsAndContacts()
        }

        val clean = query.trim()
        if (clean.isBlank()) return _chats.value

        val localMatches = _chats.value.filter {
            it.title.contains(clean, ignoreCase = true) ||
                (it.username?.contains(clean.removePrefix("@"), ignoreCase = true) == true) ||
                (it.phoneNumber?.contains(clean) == true)
        }

        val tdlClient = client ?: return localMatches
        if (_authState.value !is TelegramAuthState.Connected) return localMatches

        val results = LinkedHashMap<Long, TelegramChatSummary>()
        localMatches.forEach { results[it.chatId] = it }

        val chatSearch = tdlClient.searchChats(clean, null, 15)
        if (chatSearch is TdlResult.Success) {
            for (chatId in chatSearch.result.chatIds) {
                if (!results.containsKey(chatId)) {
                    val chatRes = tdlClient.getChat(chatId)
                    if (chatRes is TdlResult.Success) {
                        results[chatId] = chatToSummary(tdlClient, chatRes.result)
                    }
                }
            }
        }

        val serverSearch = tdlClient.searchChatsOnServer(clean, null, 15)
        if (serverSearch is TdlResult.Success) {
            for (chatId in serverSearch.result.chatIds) {
                if (!results.containsKey(chatId)) {
                    val chatRes = tdlClient.getChat(chatId)
                    if (chatRes is TdlResult.Success) {
                        results[chatId] = chatToSummary(tdlClient, chatRes.result)
                    }
                }
            }
        }

        val contactSearch = tdlClient.searchContacts(clean, 15)
        if (contactSearch is TdlResult.Success) {
            for (userId in contactSearch.result.userIds) {
                val chatRes = tdlClient.createPrivateChat(userId, true)
                val userRes = tdlClient.getUser(userId)
                if (chatRes is TdlResult.Success) {
                    val chat = chatRes.result
                    if (!results.containsKey(chat.id)) {
                        val user = (userRes as? TdlResult.Success)?.result
                        results[chat.id] = TelegramChatSummary(
                            chatId = chat.id,
                            title = user?.let { formatUserName(it) } ?: chat.title,
                            username = user?.usernames?.activeUsernames?.firstOrNull(),
                            phoneNumber = user?.phoneNumber?.takeIf { it.isNotBlank() },
                            lastMessage = extractMessagePreview(chat.lastMessage),
                            unreadCount = chat.unreadCount,
                            isPrivate = true
                        )
                    }
                }
            }
        }

        if (clean.startsWith("@") && clean.length > 3) {
            val publicChat = tdlClient.searchPublicChat(clean.removePrefix("@"))
            if (publicChat is TdlResult.Success) {
                val chat = publicChat.result
                if (!results.containsKey(chat.id)) {
                    results[chat.id] = chatToSummary(tdlClient, chat)
                }
            }
        }

        return results.values.toList()
    }

    suspend fun sendMessage(chatId: Long, text: String): Result<Long> {
        val tdlClient = client ?: return Result.failure(
            IllegalStateException("Telegram mijozi ulanmagan.")
        )
        if (_authState.value !is TelegramAuthState.Connected) {
            return Result.failure(
                IllegalStateException("Xabar yuborish uchun avval Telegram hisobingizni ulang.")
            )
        }
        val content = InputMessageText(
            text = FormattedText(text = text, entities = emptyArray()),
            linkPreviewOptions = null,
            clearDraft = true
        )
        return when (
            val result = tdlClient.sendMessage(
                chatId = chatId,
                topicId = null,
                replyTo = null,
                options = null,
                replyMarkup = null,
                inputMessageContent = content
            )
        ) {
            is TdlResult.Success -> Result.success(result.result.id)
            is TdlResult.Failure -> Result.failure(
                IllegalStateException(translateTdError(result.code, result.message))
            )
        }
    }

    suspend fun getRecentMessages(chatId: Long, limit: Int = 10): Result<List<TelegramMessageItem>> {
        val tdlClient = client ?: return Result.failure(
            IllegalStateException("Telegram ulanmagan.")
        )
        val history = tdlClient.getChatHistory(
            chatId = chatId,
            fromMessageId = 0L,
            offset = 0,
            limit = limit,
            onlyLocal = false
        )
        return when (history) {
            is TdlResult.Success -> {
                val items = history.result.messages.filterNotNull().map { msg ->
                    val senderLabel = when (val sender = msg.senderId) {
                        is MessageSenderUser -> {
                            if (msg.isOutgoing) "Siz"
                            else {
                                val u = tdlClient.getUser(sender.userId)
                                (u as? TdlResult.Success)?.result?.let { formatUserName(it) } ?: "Foydalanuvchi"
                            }
                        }
                        else -> if (msg.isOutgoing) "Siz" else "Chat"
                    }
                    TelegramMessageItem(
                        id = msg.id,
                        senderName = senderLabel,
                        text = extractMessagePreview(msg) ?: "[Media xabar]",
                        isOutgoing = msg.isOutgoing,
                        timestampSeconds = msg.date
                    )
                }.reversed()
                Result.success(items)
            }
            is TdlResult.Failure -> Result.failure(
                IllegalStateException(translateTdError(history.code, history.message))
            )
        }
    }

    suspend fun logout(): Result<Unit> {
        val tdlClient = client ?: return Result.success(Unit)
        return when (val res = tdlClient.logOut()) {
            is TdlResult.Success -> {
                _chats.value = emptyList()
                Result.success(Unit)
            }
            is TdlResult.Failure -> Result.failure(
                IllegalStateException(translateTdError(res.code, res.message))
            )
        }
    }

    private suspend fun chatToSummary(tdlClient: TdlClient, chat: Chat): TelegramChatSummary {
        var username: String? = null
        var phone: String? = null
        val type = chat.type
        if (type is ChatTypePrivate) {
            val userRes = tdlClient.getUser(type.userId)
            if (userRes is TdlResult.Success) {
                username = userRes.result.usernames?.activeUsernames?.firstOrNull()
                phone = userRes.result.phoneNumber.takeIf { it.isNotBlank() }
            }
        }
        return TelegramChatSummary(
            chatId = chat.id,
            title = chat.title.ifBlank { "Nomsiz chat" },
            username = username,
            phoneNumber = phone,
            lastMessage = extractMessagePreview(chat.lastMessage),
            unreadCount = chat.unreadCount,
            isPrivate = type is ChatTypePrivate
        )
    }

    private fun formatUserName(user: User): String {
        return listOf(user.firstName, user.lastName)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .ifBlank { user.usernames?.activeUsernames?.firstOrNull()?.let { "@$it" } ?: "Foydalanuvchi" }
    }

    private fun extractMessagePreview(message: Message?): String? {
        if (message == null) return null
        return when (val content = message.content) {
            is MessageText -> content.text.text
            else -> "[Media / Xabar]"
        }
    }

    private fun translateTdError(code: Int, message: String): String {
        return when {
            message.contains("PHONE_NUMBER_INVALID", ignoreCase = true) ->
                "Telefon raqam formati noto'g'ri. Masalan: +998901234567"
            message.contains("PHONE_CODE_INVALID", ignoreCase = true) ->
                "Tasdiqlash kodi noto'g'ri kiritildi."
            message.contains("PHONE_CODE_EXPIRED", ignoreCase = true) ->
                "Tasdiqlash kodining muddati tugagan. Yangi kod so'rang."
            message.contains("PASSWORD_HASH_INVALID", ignoreCase = true) ->
                "2FA bulutli parol noto'g'ri."
            message.contains("FLOOD_WAIT", ignoreCase = true) ->
                "Juda ko'p urinish bo'ldi. Biroz kutib qayta urining."
            else -> "Telegram xatosi ($code): $message"
        }
    }
}
