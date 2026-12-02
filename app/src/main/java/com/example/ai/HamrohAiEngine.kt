package com.example.ai

import android.util.Log
import com.example.telegram.TelegramChatSummary
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "HamrohAiEngine"

enum class HamrohIntent {
    SEND_MESSAGE,
    READ_MESSAGES,
    LIST_CHATS,
    CONFIRM_PENDING,
    CANCEL_PENDING,
    GENERAL_RESPONSE
}

data class ParsedCommand(
    val intent: HamrohIntent,
    val recipientQuery: String?,
    val matchedChatId: Long?,
    val matchedChatTitle: String?,
    val messageText: String?,
    val assistantReply: String,
    val requiresConfirmation: Boolean
)

class HamrohAiEngine {

    private val commandSchema = Schema.obj(
        properties = mapOf(
            "intent" to Schema.enumeration(
                values = listOf(
                    "SEND_MESSAGE",
                    "READ_MESSAGES",
                    "LIST_CHATS",
                    "CONFIRM_PENDING",
                    "CANCEL_PENDING",
                    "GENERAL_RESPONSE"
                ),
                description = "Detected user command intent"
            ),
            "recipientQuery" to Schema.string(
                description = "Name, username, or phone query of the Telegram recipient if specified",
                nullable = true
            ),
            "matchedChatId" to Schema.string(
                description = "Exact chatId from the provided Telegram chats list if a confident match exists, otherwise null",
                nullable = true
            ),
            "matchedChatTitle" to Schema.string(
                description = "Exact title of the matched Telegram chat if matched, otherwise null",
                nullable = true
            ),
            "messageText" to Schema.string(
                description = "Exact clean message body to send on Telegram (without 'deb yoz' or quoting wrappers)",
                nullable = true
            ),
            "assistantReply" to Schema.string(
                description = "Friendly, concise Uzbek reply from HamrohAI explaining the proposed action or answering the user"
            ),
            "requiresConfirmation" to Schema.boolean(
                description = "True whenever sending a Telegram message so the user can confirm before sending"
            )
        ),
        optionalProperties = listOf(
            "recipientQuery",
            "matchedChatId",
            "matchedChatTitle",
            "messageText"
        )
    )

    private val systemPrompt = content {
        text(
            """
            You are HamrohAI, a helpful, concise Uzbek-first personal voice and text assistant connected to the user's Telegram account.
            Your primary task is to understand natural language commands in Uzbek (as well as Russian or English) and convert them into structured Telegram actions.
            
            Rules:
            1. Always write `assistantReply` in natural, friendly Uzbek (Latin script).
            2. When the user asks to send a message (e.g., "Aliga salom deb yoz", "Onamga soat 7 da boraman deb xabar yubor", "Sardorbekka ertaga ko'rishamiz degin"):
               - Set `intent` = "SEND_MESSAGE"
               - Set `recipientQuery` to the recipient name/username (e.g., "Ali", "Onam", "Sardorbek")
               - Extract ONLY the message content into `messageText` (e.g., "Salom", "Soat 7 da boraman", "Ertaga ko'rishamiz"). Capitalize the first letter cleanly.
               - Set `requiresConfirmation` = true.
               - In `assistantReply`, clearly state who the message is for and what text will be sent, asking the user to confirm ("Tasdiqlaysizmi?").
            3. If a list of known Telegram chats is provided in the prompt, match `recipientQuery` against those chats (case-insensitive, fuzzy prefix/name match) and fill `matchedChatId` and `matchedChatTitle` if you find a clear match.
            4. When the user asks to read messages from someone (e.g., "Alidan kelgan xabarlarni o'qi"), set `intent` = "READ_MESSAGES", fill `recipientQuery`/`matchedChatId`, and set `requiresConfirmation` = false.
            5. When the user asks to list chats or contacts ("Chatlarimni ko'rsat", "Kontaktlarim kimlar"), set `intent` = "LIST_CHATS", `requiresConfirmation` = false.
            6. If there is an active pending confirmation mentioned in context and the user says "Ha", "Tasdiqlayman", "Yubor", "Jo'nat", "Ok", set `intent` = "CONFIRM_PENDING". If they say "Yo'q", "Bekor qil", "Kerak emas", set `intent` = "CANCEL_PENDING".
            7. For general questions or greetings ("Salom HamrohAI", "Nima qila olasan?"), set `intent` = "GENERAL_RESPONSE" and reply helpfully in Uzbek.
            """.trimIndent()
        )
    }

    private fun buildModel(modelName: String): GenerativeModel {
        return Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = commandSchema
                temperature = 0.2f
            },
            systemInstruction = systemPrompt
        )
    }

    private val primaryModel by lazy { buildModel("gemini-3.8-flash") }
    private val fallbackModel by lazy { buildModel("gemini-3.5-flash-lite") }

    suspend fun parseCommand(
        userInput: String,
        availableChats: List<TelegramChatSummary>,
        hasPendingConfirmation: Boolean,
        isTelegramConnected: Boolean
    ): Result<ParsedCommand> {
        val chatsSummary = if (availableChats.isEmpty()) {
            "No Telegram chats loaded yet."
        } else {
            availableChats.take(40).joinToString("\n") { chat ->
                "- chatId=${chat.chatId} | title=${chat.title} | username=${chat.username ?: "none"} | phone=${chat.phoneNumber ?: "none"}"
            }
        }

        val promptText = """
            Telegram connected: $isTelegramConnected
            Pending confirmation active right now: $hasPendingConfirmation
            Available Telegram chats:
            $chatsSummary

            User command:
            "$userInput"
        """.trimIndent()

        // Try primary model (gemini-3.8-flash), then retry once and fall back to gemini-3.5-flash-lite
        // if the primary model experiences transient high-demand (503) spikes.
        val attempts = listOf(
            "gemini-3.8-flash" to primaryModel,
            "gemini-3.5-flash-lite" to fallbackModel,
            "gemini-3.5-flash-lite (retry)" to fallbackModel
        )

        var lastError: Exception? = null

        for ((index, entry) in attempts.withIndex()) {
            val (label, model) = entry
            try {
                if (index > 0) {
                    delay(if (index == 1) 500L else 1_200L)
                }
                val response = withTimeout(45_000L) {
                    model.generateContent(promptText)
                }

                val rawJson = response.text
                    ?: throw IllegalStateException("Model bo'sh javob qaytardi.")

                return Result.success(parseStructuredJson(rawJson))
            } catch (e: TimeoutCancellationException) {
                Log.w(TAG, "Gemini model [$label] timed out", e)
                lastError = IllegalStateException("So'rov vaqti tugadi. Qayta urinib ko'ring.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Gemini model [$label] failed: ${e.message}", e)
                lastError = e
                if (!isTransientCapacityError(e)) {
                    break
                }
            }
        }

        val finalMessage = when {
            lastError != null && isTransientCapacityError(lastError) ->
                "AI serveri hozir juda band. Bir necha soniyadan keyin qayta urinib ko'ring."
            lastError?.localizedMessage?.isNotBlank() == true ->
                lastError.localizedMessage!!
            else ->
                "AI buyruqni tahlil qila olmadi."
        }
        return Result.failure(IllegalStateException(finalMessage))
    }

    private fun isTransientCapacityError(e: Throwable): Boolean {
        val msg = e.message.orEmpty()
        return msg.contains("high demand", ignoreCase = true) ||
            msg.contains("overloaded", ignoreCase = true) ||
            msg.contains("unavailable", ignoreCase = true) ||
            msg.contains("503") ||
            msg.contains("429") ||
            msg.contains("quota", ignoreCase = true) ||
            msg.contains("timeout", ignoreCase = true)
    }

    private fun parseStructuredJson(rawJson: String): ParsedCommand {
        val json = JSONObject(rawJson)
        val intentStr = json.optString("intent", "GENERAL_RESPONSE")
        val intent = runCatching { HamrohIntent.valueOf(intentStr) }
            .getOrDefault(HamrohIntent.GENERAL_RESPONSE)

        val recipientQuery = json.optString("recipientQuery")
            .takeIf { it.isNotBlank() && it != "null" }
        val matchedChatIdStr = json.optString("matchedChatId")
            .takeIf { it.isNotBlank() && it != "null" }
        val matchedChatId = matchedChatIdStr?.toLongOrNull()
        val matchedChatTitle = json.optString("matchedChatTitle")
            .takeIf { it.isNotBlank() && it != "null" }
        val messageText = json.optString("messageText")
            .takeIf { it.isNotBlank() && it != "null" }
        val assistantReply = json.optString("assistantReply")
            .ifBlank { "Buyruq qayta ishlandi." }
        val requiresConfirmation = json.optBoolean(
            "requiresConfirmation",
            intent == HamrohIntent.SEND_MESSAGE
        )

        return ParsedCommand(
            intent = intent,
            recipientQuery = recipientQuery,
            matchedChatId = matchedChatId,
            matchedChatTitle = matchedChatTitle,
            messageText = messageText,
            assistantReply = assistantReply,
            requiresConfirmation = requiresConfirmation
        )
    }
}
