package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.HamrohAiEngine
import com.example.ai.HamrohIntent
import com.example.data.local.AssistantMessageEntity
import com.example.data.local.CommandLogEntity
import com.example.data.local.HamrohDatabase
import com.example.data.local.HamrohRepository
import com.example.data.local.TelegramContactCacheEntity
import com.example.telegram.TelegramAuthState
import com.example.telegram.TelegramChatSummary
import com.example.telegram.TelegramClientManager
import com.example.voice.VoiceController
import com.example.voice.VoiceLanguage
import com.example.voice.VoiceListeningState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PendingCommandConfirmation(
    val rawCommand: String,
    val inputSource: String, // "VOICE" or "TEXT"
    val recipientQuery: String,
    val candidateChats: List<TelegramChatSummary>,
    val selectedChat: TelegramChatSummary?,
    val messageText: String
)

data class TelegramUiFormState(
    val phoneInput: String = "+998",
    val codeInput: String = "",
    val passwordInput: String = "",
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val infoMessage: String? = null
)

data class AssistantUiState(
    val commandInput: String = "",
    val isProcessing: Boolean = false,
    val isSendingMessage: Boolean = false,
    val pendingConfirmation: PendingCommandConfirmation? = null,
    val selectedLanguage: VoiceLanguage = VoiceLanguage.UZBEK,
    val ttsEnabled: Boolean = false,
    val errorBanner: String? = null
)

class HamrohViewModel(application: Application) : AndroidViewModel(application) {

    private val database = HamrohDatabase.getInstance(application)
    private val repository = HamrohRepository(database)
    private val telegramManager = TelegramClientManager(application)
    private val aiEngine = HamrohAiEngine()
    val voiceController = VoiceController(application)

    val authState: StateFlow<TelegramAuthState> = telegramManager.authState

    val voiceListeningState: StateFlow<VoiceListeningState> = voiceController.listeningState

    val assistantMessages: StateFlow<List<AssistantMessageEntity>> =
        repository.assistantMessages.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    val commandLogs: StateFlow<List<CommandLogEntity>> =
        repository.commandLogs.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    val availableChats: StateFlow<List<TelegramChatSummary>> = combine(
        telegramManager.chats,
        repository.cachedContacts
    ) { liveChats, cached ->
        if (liveChats.isNotEmpty()) {
            liveChats
        } else {
            cached.map {
                TelegramChatSummary(
                    chatId = it.chatId,
                    title = it.title,
                    username = it.username,
                    phoneNumber = it.phoneNumber,
                    lastMessage = it.lastMessagePreview,
                    isPrivate = it.isPrivate
                )
            }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    private val _assistantState = MutableStateFlow(AssistantUiState())
    val assistantState: StateFlow<AssistantUiState> = _assistantState.asStateFlow()

    private val _telegramFormState = MutableStateFlow(TelegramUiFormState())
    val telegramFormState: StateFlow<TelegramUiFormState> = _telegramFormState.asStateFlow()

    init {
        viewModelScope.launch {
            val existing = repository.assistantMessages.first()
            if (existing.isEmpty()) {
                repository.addAssistantMessage(
                    role = "ASSISTANT",
                    text = "Assalomu alaykum! Men HamrohAI — sizning ovozli va matnli Telegram yordamchingizman. Menga «Aliga salom deb yoz» kabi buyruq bering, men tayyorlab ko'rsataman va tasdiqlashingiz bilan yuboraman.",
                    source = "TEXT"
                )
            }
        }

        viewModelScope.launch {
            telegramManager.chats.collect { chats ->
                if (chats.isNotEmpty()) {
                    repository.replaceCachedContacts(
                        chats.map {
                            TelegramContactCacheEntity(
                                chatId = it.chatId,
                                title = it.title,
                                username = it.username,
                                phoneNumber = it.phoneNumber,
                                lastMessagePreview = it.lastMessage,
                                isPrivate = it.isPrivate
                            )
                        }
                    )
                }
            }
        }
    }

    fun updateCommandInput(value: String) {
        _assistantState.update { it.copy(commandInput = value, errorBanner = null) }
    }

    fun selectLanguage(language: VoiceLanguage) {
        _assistantState.update { it.copy(selectedLanguage = language) }
    }

    fun toggleTts() {
        val next = !_assistantState.value.ttsEnabled
        _assistantState.update { it.copy(ttsEnabled = next) }
        if (!next) voiceController.stopSpeaking()
    }

    fun dismissAssistantError() {
        _assistantState.update { it.copy(errorBanner = null) }
        voiceController.clearError()
    }

    fun startVoiceListening() {
        val lang = _assistantState.value.selectedLanguage
        voiceController.startListening(lang) { recognizedText ->
            submitCommand(rawText = recognizedText, inputSource = "VOICE")
        }
    }

    fun stopVoiceListening() {
        voiceController.stopListening()
    }

    fun submitTextCommand() {
        val text = _assistantState.value.commandInput.trim()
        if (text.isBlank()) return
        _assistantState.update { it.copy(commandInput = "") }
        submitCommand(rawText = text, inputSource = "TEXT")
    }

    fun submitQuickPrompt(prompt: String) {
        submitCommand(rawText = prompt, inputSource = "TEXT")
    }

    private fun submitCommand(rawText: String, inputSource: String) {
        if (_assistantState.value.isProcessing) return

        viewModelScope.launch {
            _assistantState.update { it.copy(isProcessing = true, errorBanner = null) }
            repository.addAssistantMessage(role = "USER", text = rawText, source = inputSource)

            val currentChats = availableChats.value
            val isConnected = authState.value is TelegramAuthState.Connected
            val hasPending = _assistantState.value.pendingConfirmation != null

            val parseResult = aiEngine.parseCommand(
                userInput = rawText,
                availableChats = currentChats,
                hasPendingConfirmation = hasPending,
                isTelegramConnected = isConnected
            )

            parseResult.fold(
                onSuccess = { parsed ->
                    when (parsed.intent) {
                        HamrohIntent.CONFIRM_PENDING -> {
                            _assistantState.update { it.copy(isProcessing = false) }
                            if (_assistantState.value.pendingConfirmation != null) {
                                confirmPendingCommand()
                            } else {
                                postAssistantReply("Hozircha tasdiqlash uchun kutilayotgan buyruq yo'q.")
                            }
                        }

                        HamrohIntent.CANCEL_PENDING -> {
                            _assistantState.update { it.copy(isProcessing = false) }
                            if (_assistantState.value.pendingConfirmation != null) {
                                cancelPendingCommand()
                            } else {
                                postAssistantReply("Bekor qilinadigan faol buyruq yo'q.")
                            }
                        }

                        HamrohIntent.SEND_MESSAGE -> {
                            val query = parsed.recipientQuery.orEmpty()
                            val candidates = if (query.isNotBlank() && isConnected) {
                                telegramManager.searchChatsAndContacts(query)
                            } else {
                                currentChats.filter {
                                    query.isNotBlank() && (
                                        it.title.contains(query, ignoreCase = true) ||
                                            (it.username?.contains(query, ignoreCase = true) == true)
                                        )
                                }
                            }

                            val matchedById = parsed.matchedChatId?.let { id ->
                                candidates.firstOrNull { it.chatId == id }
                                    ?: currentChats.firstOrNull { it.chatId == id }
                            }
                            val selected = matchedById ?: candidates.firstOrNull()

                            val pending = PendingCommandConfirmation(
                                rawCommand = rawText,
                                inputSource = inputSource,
                                recipientQuery = query.ifBlank { selected?.title ?: "Noma'lum" },
                                candidateChats = candidates,
                                selectedChat = selected,
                                messageText = parsed.messageText.orEmpty()
                            )

                            _assistantState.update {
                                it.copy(
                                    isProcessing = false,
                                    pendingConfirmation = pending
                                )
                            }
                            postAssistantReply(parsed.assistantReply)
                        }

                        HamrohIntent.LIST_CHATS -> {
                            if (!isConnected) {
                                _assistantState.update { it.copy(isProcessing = false) }
                                postAssistantReply(
                                    "Chatlaringizni ko'rish uchun avval «Telegram» bo'limidan hisobingizni ulang."
                                )
                            } else {
                                val refreshed = telegramManager.refreshChatsAndContacts()
                                    .getOrDefault(currentChats)
                                _assistantState.update { it.copy(isProcessing = false) }
                                val listPreview = if (refreshed.isEmpty()) {
                                    "Telegram hisobingizda chatlar topilmadi."
                                } else {
                                    "Oxirgi Telegram chatlaringiz:\n" +
                                        refreshed.take(8).joinToString("\n") { chat ->
                                            val handle = chat.username?.let { " (@$it)" } ?: ""
                                            "• ${chat.title}$handle"
                                        }
                                }
                                postAssistantReply(listPreview)
                            }
                        }

                        HamrohIntent.READ_MESSAGES -> {
                            if (!isConnected) {
                                _assistantState.update { it.copy(isProcessing = false) }
                                postAssistantReply(
                                    "Xabarlarni o'qish uchun avval Telegram hisobingizni ulang."
                                )
                            } else {
                                val query = parsed.recipientQuery.orEmpty()
                                val targetChat = parsed.matchedChatId?.let { id ->
                                    currentChats.firstOrNull { it.chatId == id }
                                } ?: telegramManager.searchChatsAndContacts(query).firstOrNull()

                                if (targetChat == null) {
                                    _assistantState.update { it.copy(isProcessing = false) }
                                    postAssistantReply("«$query» bo'yicha Telegram chati topilmadi.")
                                } else {
                                    val msgsResult = telegramManager.getRecentMessages(targetChat.chatId, 6)
                                    _assistantState.update { it.copy(isProcessing = false) }
                                    msgsResult.fold(
                                        onSuccess = { msgs ->
                                            val formatted = if (msgs.isEmpty()) {
                                                "${targetChat.title} bilan chatda xabarlar topilmadi."
                                            } else {
                                                "${targetChat.title} bilan oxirgi xabarlar:\n" +
                                                    msgs.joinToString("\n") { "${it.senderName}: ${it.text}" }
                                            }
                                            postAssistantReply(formatted)
                                        },
                                        onFailure = { err ->
                                            postAssistantReply(
                                                err.localizedMessage ?: "Xabarlarni yuklab bo'lmadi."
                                            )
                                        }
                                    )
                                }
                            }
                        }

                        HamrohIntent.GENERAL_RESPONSE -> {
                            _assistantState.update { it.copy(isProcessing = false) }
                            postAssistantReply(parsed.assistantReply)
                        }
                    }
                },
                onFailure = { err ->
                    val errMsg = err.localizedMessage ?: "Buyruqni tahlil qilishda xatolik."
                    _assistantState.update {
                        it.copy(
                            isProcessing = false,
                            errorBanner = errMsg
                        )
                    }
                    postAssistantReply("Kechirasiz, xatolik yuz berdi: $errMsg")
                }
            )
        }
    }

    fun selectPendingChat(chat: TelegramChatSummary) {
        _assistantState.update { state ->
            val current = state.pendingConfirmation ?: return@update state
            state.copy(pendingConfirmation = current.copy(selectedChat = chat))
        }
    }

    fun updatePendingMessageText(newText: String) {
        _assistantState.update { state ->
            val current = state.pendingConfirmation ?: return@update state
            state.copy(pendingConfirmation = current.copy(messageText = newText))
        }
    }

    fun confirmPendingCommand() {
        val pending = _assistantState.value.pendingConfirmation ?: return
        val selectedChat = pending.selectedChat
        val messageText = pending.messageText.trim()

        if (authState.value !is TelegramAuthState.Connected) {
            _assistantState.update {
                it.copy(errorBanner = "Xabar yuborish uchun avval Telegram hisobingizni ulang.")
            }
            return
        }
        if (selectedChat == null) {
            _assistantState.update {
                it.copy(errorBanner = "Qabul qiluvchi Telegram kontaktini tanlang.")
            }
            return
        }
        if (messageText.isBlank()) {
            _assistantState.update {
                it.copy(errorBanner = "Yuboriladigan xabar matni bo'sh bo'lmasligi kerak.")
            }
            return
        }

        viewModelScope.launch {
            _assistantState.update { it.copy(isSendingMessage = true, errorBanner = null) }
            val result = telegramManager.sendMessage(selectedChat.chatId, messageText)
            result.fold(
                onSuccess = {
                    repository.logCommand(
                        CommandLogEntity(
                            rawCommand = pending.rawCommand,
                            inputSource = pending.inputSource,
                            intent = "SEND_MESSAGE",
                            recipientName = selectedChat.title,
                            chatId = selectedChat.chatId,
                            messageText = messageText,
                            status = "EXECUTED",
                            statusNote = "Telegram orqali yuborildi"
                        )
                    )
                    _assistantState.update {
                        it.copy(isSendingMessage = false, pendingConfirmation = null)
                    }
                    postAssistantReply(
                        "Bajarildi! ${selectedChat.title} ga «$messageText» xabari Telegram orqali yuborildi."
                    )
                },
                onFailure = { err ->
                    val msg = err.localizedMessage ?: "Xabar yuborilmadi."
                    repository.logCommand(
                        CommandLogEntity(
                            rawCommand = pending.rawCommand,
                            inputSource = pending.inputSource,
                            intent = "SEND_MESSAGE",
                            recipientName = selectedChat.title,
                            chatId = selectedChat.chatId,
                            messageText = messageText,
                            status = "FAILED",
                            statusNote = msg
                        )
                    )
                    _assistantState.update {
                        it.copy(isSendingMessage = false, errorBanner = msg)
                    }
                }
            )
        }
    }

    fun cancelPendingCommand() {
        val pending = _assistantState.value.pendingConfirmation ?: return
        viewModelScope.launch {
            repository.logCommand(
                CommandLogEntity(
                    rawCommand = pending.rawCommand,
                    inputSource = pending.inputSource,
                    intent = "SEND_MESSAGE",
                    recipientName = pending.selectedChat?.title ?: pending.recipientQuery,
                    chatId = pending.selectedChat?.chatId,
                    messageText = pending.messageText,
                    status = "CANCELLED",
                    statusNote = "Foydalanuvchi tomonidan bekor qilindi"
                )
            )
            _assistantState.update { it.copy(pendingConfirmation = null, errorBanner = null) }
            postAssistantReply("Buyruq bekor qilindi. Xabar yuborilmadi.")
        }
    }

    private suspend fun postAssistantReply(text: String) {
        repository.addAssistantMessage(role = "ASSISTANT", text = text, source = "TEXT")
        if (_assistantState.value.ttsEnabled) {
            voiceController.speak(text)
        }
    }

    fun prepareCommandForContact(chat: TelegramChatSummary) {
        _assistantState.update {
            it.copy(
                commandInput = "${chat.title}ga ",
                errorBanner = null
            )
        }
    }

    // --- Telegram Connection Form Actions ---

    fun updatePhoneInput(value: String) {
        _telegramFormState.update { it.copy(phoneInput = value, errorMessage = null) }
    }

    fun updateCodeInput(value: String) {
        _telegramFormState.update { it.copy(codeInput = value, errorMessage = null) }
    }

    fun updatePasswordInput(value: String) {
        _telegramFormState.update { it.copy(passwordInput = value, errorMessage = null) }
    }

    fun submitPhoneNumber() {
        val phone = _telegramFormState.value.phoneInput.trim()
        if (phone.length < 7) {
            _telegramFormState.update {
                it.copy(errorMessage = "To'liq telefon raqamni kiriting (masalan: +998901234567).")
            }
            return
        }
        viewModelScope.launch {
            _telegramFormState.update { it.copy(isLoading = true, errorMessage = null, infoMessage = null) }
            val result = telegramManager.submitPhoneNumber(phone)
            result.fold(
                onSuccess = {
                    _telegramFormState.update {
                        it.copy(isLoading = false, infoMessage = "Tasdiqlash kodi so'rovi yuborildi.")
                    }
                },
                onFailure = { err ->
                    _telegramFormState.update {
                        it.copy(isLoading = false, errorMessage = err.localizedMessage)
                    }
                }
            )
        }
    }

    fun submitAuthCode() {
        val code = _telegramFormState.value.codeInput.trim()
        if (code.length < 4) {
            _telegramFormState.update {
                it.copy(errorMessage = "Telegramdan kelgan tasdiqlash kodini kiriting.")
            }
            return
        }
        viewModelScope.launch {
            _telegramFormState.update { it.copy(isLoading = true, errorMessage = null, infoMessage = null) }
            val result = telegramManager.submitAuthCode(code)
            result.fold(
                onSuccess = {
                    _telegramFormState.update {
                        it.copy(isLoading = false, codeInput = "", infoMessage = null)
                    }
                },
                onFailure = { err ->
                    _telegramFormState.update {
                        it.copy(isLoading = false, errorMessage = err.localizedMessage)
                    }
                }
            )
        }
    }

    fun resendAuthCode() {
        viewModelScope.launch {
            _telegramFormState.update { it.copy(isLoading = true, errorMessage = null) }
            val result = telegramManager.resendAuthCode()
            result.fold(
                onSuccess = {
                    _telegramFormState.update {
                        it.copy(isLoading = false, infoMessage = "Yangi tasdiqlash kodi yuborildi.")
                    }
                },
                onFailure = { err ->
                    _telegramFormState.update {
                        it.copy(isLoading = false, errorMessage = err.localizedMessage)
                    }
                }
            )
        }
    }

    fun submitTwoFactorPassword() {
        val password = _telegramFormState.value.passwordInput
        if (password.isBlank()) {
            _telegramFormState.update {
                it.copy(errorMessage = "2FA bulutli parolingizni kiriting.")
            }
            return
        }
        viewModelScope.launch {
            _telegramFormState.update { it.copy(isLoading = true, errorMessage = null, infoMessage = null) }
            val result = telegramManager.submitTwoFactorPassword(password)
            result.fold(
                onSuccess = {
                    _telegramFormState.update {
                        it.copy(isLoading = false, passwordInput = "", infoMessage = null)
                    }
                },
                onFailure = { err ->
                    _telegramFormState.update {
                        it.copy(isLoading = false, errorMessage = err.localizedMessage)
                    }
                }
            )
        }
    }

    fun refreshTelegramChats() {
        viewModelScope.launch {
            _telegramFormState.update { it.copy(isLoading = true, errorMessage = null) }
            telegramManager.refreshChatsAndContacts().fold(
                onSuccess = { list ->
                    _telegramFormState.update {
                        it.copy(
                            isLoading = false,
                            infoMessage = "${list.size} ta chat va kontakt yangilandi."
                        )
                    }
                },
                onFailure = { err ->
                    _telegramFormState.update {
                        it.copy(isLoading = false, errorMessage = err.localizedMessage)
                    }
                }
            )
        }
    }

    fun logoutTelegram() {
        viewModelScope.launch {
            _telegramFormState.update { it.copy(isLoading = true, errorMessage = null) }
            telegramManager.logout().fold(
                onSuccess = {
                    repository.clearCachedContacts()
                    _telegramFormState.value = TelegramUiFormState()
                },
                onFailure = { err ->
                    _telegramFormState.update {
                        it.copy(isLoading = false, errorMessage = err.localizedMessage)
                    }
                }
            )
        }
    }

    fun retryTelegramClient() {
        telegramManager.startClient()
    }

    fun clearCommandHistory() {
        viewModelScope.launch {
            repository.clearCommandLogs()
        }
    }

    fun clearConversation() {
        viewModelScope.launch {
            repository.clearAssistantMessages()
            repository.addAssistantMessage(
                role = "ASSISTANT",
                text = "Suhbat tozalandi. Yangi ovozli yoki matnli buyruq bering.",
                source = "TEXT"
            )
            _assistantState.update { it.copy(pendingConfirmation = null, errorBanner = null) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        voiceController.release()
    }
}
