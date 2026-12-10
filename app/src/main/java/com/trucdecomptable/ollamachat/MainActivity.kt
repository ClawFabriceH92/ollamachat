package com.trucdecomptable.ollamachat

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.trucdecomptable.ollamachat.auth.AuthManager
import com.trucdecomptable.ollamachat.auth.BiometricHelper
import com.trucdecomptable.ollamachat.ui.chat.ChatScreen
import com.trucdecomptable.ollamachat.ui.conversations.ConversationsScreen
import com.trucdecomptable.ollamachat.ui.phone.PhoneScreen
import com.trucdecomptable.ollamachat.ui.lock.LockScreen
import com.trucdecomptable.ollamachat.ui.settings.SettingsScreen
import com.trucdecomptable.ollamachat.ui.theme.OllamaChatTheme
import com.trucdecomptable.ollamachat.ui.update.UpdateDialog
import com.trucdecomptable.ollamachat.ui.welcome.WelcomeScreen
import com.trucdecomptable.ollamachat.update.UpdateManager
import com.trucdecomptable.ollamachat.util.PinUnlock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val container = (application as OllamaChatApp).container
        val settings = container.settings



        setContent {
            val dbState by container.dbState.collectAsState()
            val themePref by settings.theme.collectAsState(initial = "system")
            val firstLaunchDone by settings.firstLaunchDone.collectAsState(initial = false)
            val lockConfig by settings.lockConfig.collectAsState(initial = null)
            val dynamicColor by settings.dynamicColor.collectAsState(initial = false)
            val updateState by UpdateManager.state.collectAsState()

            // Checked once per launch, and never re-offering a version the
            // user already put off.
            LaunchedEffect(Unit) {
                UpdateManager.checkAtLaunch(settings.skippedUpdate.first())
            }
            val unlocked by AuthManager.unlocked.collectAsState()

            val darkTheme = when (themePref) {
                "light" -> false
                "dark" -> true
                else -> isSystemInDarkTheme()
            }

            // Ask once for notifications: without it the update notice and the
            // "generating" foreground notice are silently dropped on Android 13+.
            val notificationLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { }
            LaunchedEffect(Unit) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.POST_NOTIFICATIONS,
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            // Keep conversations out of the recent-apps preview while the
            // lock is on — a lock that only covers the running app is theatre.
            val lockEnabled = lockConfig?.active == true
            LaunchedEffect(lockEnabled) {
                if (lockEnabled) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }

            OllamaChatTheme(darkTheme = darkTheme, dynamicColor = dynamicColor) {
                // Nothing that touches the database may compose before it is
                // open: the screens build their repositories on creation.
                if (dbState !is AppContainer.DbState.Ready) {
                    StartupGate(
                        state = dbState,
                        onRetry = { container.retryDatabaseOpen() },
                    )
                    return@OllamaChatTheme
                }

                val navController = rememberNavController()
                val biometricAvailable = remember {
                    mutableStateOf(BiometricHelper.isAvailable(this@MainActivity))
                }

                NavHost(
                    navController = navController,
                    startDestination = if (firstLaunchDone) "conversations" else "welcome",
                ) {
                    composable("welcome") {
                        WelcomeScreen(
                            onDone = {
                                navController.navigate("conversations") {
                                    popUpTo("welcome") { inclusive = true }
                                }
                            },
                        )
                    }
                    composable("conversations") {
                        ConversationsScreen(
                            onOpenConversation = { id -> navController.navigate("chat/$id") },
                            onOpenSettings = { navController.navigate("settings") },
                            onOpenPhone = { navController.navigate("phone") },
                        )
                    }
                    composable("phone") {
                        PhoneScreen(
                            onOpenConversations = {
                                navController.navigate("conversations") {
                                    popUpTo("conversations") { inclusive = true }
                                    launchSingleTop = true
                                }
                            },
                            onOpenSettings = { navController.navigate("settings") },
                        )
                    }
                    composable(
                        route = "chat/{conversationId}",
                        arguments = listOf(navArgument("conversationId") { type = NavType.LongType }),
                    ) { entry ->
                        val conversationId = entry.arguments?.getLong("conversationId") ?: 0L
                        ChatScreen(
                            conversationId = conversationId,
                            onBack = { navController.popBackStack() },
                            onOpenSettings = { navController.navigate("settings") },
                        )
                    }
                    composable("settings") {
                        SettingsScreen(onBack = { navController.popBackStack() })
                    }
                }

                UpdateDialog(
                    state = updateState,
                    context = this@MainActivity,
                    onSkip = { version ->
                        lifecycleScope.launch { settings.setSkippedUpdate(version) }
                        UpdateManager.dismiss()
                    },
                    onDismiss = { UpdateManager.dismiss() },
                )

                // Lock gate: full-screen PIN/biometric overlay when enabled & locked.
                val lock = lockConfig
                if (lock != null && lock.active && !unlocked) {
                    LockScreen(
                        biometricAvailable = biometricAvailable.value,
                        lockedUntil = lock.lockedUntil,
                        pinLength = lock.pinLength,
                        onSubmit = { pin ->
                            val ok = PinUnlock.verifyAndRecord(settings, lock, pin)
                            if (ok) AuthManager.unlock()
                            ok
                        },
                        onBiometric = {
                            // The delay applies to the biometric path too: it
                            // cleared the failure counter without looking.
                            if (System.currentTimeMillis() >= lock.lockedUntil) {
                                BiometricHelper.authenticate(
                                    activity = this@MainActivity,
                                    onSuccess = {
                                        lifecycleScope.launch { settings.clearFailedUnlocks() }
                                        AuthManager.unlock()
                                    },
                                )
                            }
                        },
                    )
                }
            }
        }

        // A cold start is not the only moment an update matters: check again
        // when the app comes back, throttled to once an hour by UpdateManager.
        lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                lifecycleScope.launch {
                    UpdateManager.checkAtLaunch(settings.skippedUpdate.first())
                }
            }
        })

        // Re-lock when the app goes to background (if enabled).
        lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && !isChangingConfigurations) {
                lifecycleScope.launch {
                    val lock = settings.lockConfig.first()
                    if (lock.active && lock.lockOnBackground) AuthManager.lock()
                }
            }
        })
    }
}

/**
 * Shown while the encrypted database opens, and when it refuses to. The gate
 * exists so the conversation list never composes against a database that is
 * not there yet — and so a refused open is a visible fact, not a plaintext
 * fallback nobody notices.
 */
@Composable
private fun StartupGate(state: AppContainer.DbState, onRetry: () -> Unit) {
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (state) {
                is AppContainer.DbState.Failed -> {
                    Text(
                        text = stringResource(R.string.startup_db_failed_title),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.startup_db_failed_body, state.detail),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(20.dp))
                    Button(onClick = onRetry) {
                        Text(stringResource(R.string.action_retry))
                    }
                }

                else -> {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = stringResource(R.string.startup_opening),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}
