package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.security.configureAppCheck
import com.example.ui.HamrohViewModel
import com.example.ui.screens.AssistantScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.TelegramConnectScreen
import com.example.ui.theme.HamrohTheme

private const val ROUTE_ASSISTANT = "assistant"
private const val ROUTE_TELEGRAM = "telegram"
private const val ROUTE_HISTORY = "history"

private data class NavDestinationItem(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val navItems = listOf(
    NavDestinationItem(
        route = ROUTE_ASSISTANT,
        label = "Yordamchi",
        selectedIcon = Icons.Filled.GraphicEq,
        unselectedIcon = Icons.Outlined.GraphicEq,
        testTag = "nav_assistant_tab"
    ),
    NavDestinationItem(
        route = ROUTE_TELEGRAM,
        label = "Telegram",
        selectedIcon = Icons.AutoMirrored.Filled.Chat,
        unselectedIcon = Icons.AutoMirrored.Outlined.Chat,
        testTag = "nav_telegram_tab"
    ),
    NavDestinationItem(
        route = ROUTE_HISTORY,
        label = "Tarix",
        selectedIcon = Icons.Filled.History,
        unselectedIcon = Icons.Outlined.History,
        testTag = "nav_history_tab"
    )
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure Firebase App Check before UI, ViewModels, or Firebase operations.
        configureAppCheck(this, intent)

        enableEdgeToEdge()
        setContent {
            HamrohTheme {
                HamrohRootApp()
            }
        }
    }
}

@Composable
fun HamrohRootApp(
    viewModel: HamrohViewModel = viewModel()
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: ROUTE_ASSISTANT

    val authState by viewModel.authState.collectAsStateWithLifecycle()
    val assistantState by viewModel.assistantState.collectAsStateWithLifecycle()
    val telegramFormState by viewModel.telegramFormState.collectAsStateWithLifecycle()
    val messages by viewModel.assistantMessages.collectAsStateWithLifecycle()
    val logs by viewModel.commandLogs.collectAsStateWithLifecycle()
    val chats by viewModel.availableChats.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceListeningState.collectAsStateWithLifecycle()

    val navigateTo: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (!useNavigationRail) {
                    NavigationBar(
                        windowInsets = WindowInsets.navigationBars,
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        navItems.forEach { item ->
                            val selected = currentRoute == item.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTo(item.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = item.label
                                    )
                                },
                                label = { Text(item.label) },
                                modifier = Modifier.testTag(item.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavigationRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        navItems.forEach { item ->
                            val selected = currentRoute == item.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTo(item.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = item.label
                                    )
                                },
                                label = { Text(item.label) },
                                modifier = Modifier.testTag(item.testTag)
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = ROUTE_ASSISTANT,
                    modifier = Modifier.weight(1f)
                ) {
                    composable(ROUTE_ASSISTANT) {
                        AssistantScreen(
                            uiState = assistantState,
                            authState = authState,
                            messages = messages,
                            availableChats = chats,
                            voiceState = voiceState,
                            onCommandInputChange = viewModel::updateCommandInput,
                            onSubmitTextCommand = viewModel::submitTextCommand,
                            onQuickPromptClick = viewModel::submitQuickPrompt,
                            onStartVoice = viewModel::startVoiceListening,
                            onStopVoice = viewModel::stopVoiceListening,
                            onSelectLanguage = viewModel::selectLanguage,
                            onToggleTts = viewModel::toggleTts,
                            onSelectPendingChat = viewModel::selectPendingChat,
                            onUpdatePendingMessage = viewModel::updatePendingMessageText,
                            onConfirmPending = viewModel::confirmPendingCommand,
                            onCancelPending = viewModel::cancelPendingCommand,
                            onDismissError = viewModel::dismissAssistantError,
                            onClearConversation = viewModel::clearConversation,
                            onNavigateToTelegram = { navigateTo(ROUTE_TELEGRAM) }
                        )
                    }

                    composable(ROUTE_TELEGRAM) {
                        TelegramConnectScreen(
                            authState = authState,
                            formState = telegramFormState,
                            chats = chats,
                            onPhoneChange = viewModel::updatePhoneInput,
                            onSubmitPhone = viewModel::submitPhoneNumber,
                            onCodeChange = viewModel::updateCodeInput,
                            onSubmitCode = viewModel::submitAuthCode,
                            onResendCode = viewModel::resendAuthCode,
                            onPasswordChange = viewModel::updatePasswordInput,
                            onSubmitPassword = viewModel::submitTwoFactorPassword,
                            onRefreshChats = viewModel::refreshTelegramChats,
                            onLogout = viewModel::logoutTelegram,
                            onRetryClient = viewModel::retryTelegramClient,
                            onSelectChatForCommand = { chat ->
                                viewModel.prepareCommandForContact(chat)
                                navigateTo(ROUTE_ASSISTANT)
                            }
                        )
                    }

                    composable(ROUTE_HISTORY) {
                        HistoryScreen(
                            logs = logs,
                            onClearHistory = viewModel::clearCommandHistory
                        )
                    }
                }
            }
        }
    }
}
