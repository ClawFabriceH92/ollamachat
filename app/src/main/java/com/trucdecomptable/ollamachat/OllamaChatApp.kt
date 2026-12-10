package com.trucdecomptable.ollamachat

import android.app.Application
import com.trucdecomptable.ollamachat.data.backup.BackupManager
import com.trucdecomptable.ollamachat.data.db.AppDatabase
import com.trucdecomptable.ollamachat.data.db.ImageStore
import com.trucdecomptable.ollamachat.data.ollama.OllamaClient
import com.trucdecomptable.ollamachat.data.prefs.SettingsRepository
import com.trucdecomptable.ollamachat.data.repo.ChatRepository
import com.trucdecomptable.ollamachat.service.GenerationService
import com.trucdecomptable.ollamachat.util.DiagnosticLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private const val PURGE_INTERVAL_MS = 30_000L

class OllamaChatApp : Application() {

    lateinit var container: AppContainer
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)

        // One-time maintenance: pull pre-v1.3 inline images out of the database.
        scope.launch {
            runCatching {
                ImageStore.migrateLegacyImages(this@OllamaChatApp, container.awaitDatabase())
            }.onFailure { DiagnosticLog.record("db/images", it) }
        }

        // Ephemeral conversations are swept at start and then on a ticker.
        // Deletion therefore happens as long as the process is alive, including
        // while the app is in the background — stated plainly in the settings
        // rather than implied.
        scope.launch {
            val repo = runCatching {
                container.awaitDatabase()
                container.chatRepository
            }
                .onFailure { DiagnosticLog.record("ephemeral", it) }
                .getOrNull() ?: return@launch
            while (true) {
                // A sweep that never runs (locked database, full disk) is a
                // broken confidentiality promise: it has to leave a trace.
                runCatching { repo.purgeExpired() }
                    .onFailure { DiagnosticLog.record("ephemeral", it) }
                delay(PURGE_INTERVAL_MS)
            }
        }

        // Hold a foreground service for as long as a model is generating, so
        // backgrounding the app does not cost the user their answer.
        scope.launch {
            val repo = runCatching {
                container.awaitDatabase()
                container.chatRepository
            }.getOrNull() ?: return@launch
            repo.isSendingFlow.collect { sending ->
                if (sending) GenerationService.start(this@OllamaChatApp)
                else GenerationService.stop(this@OllamaChatApp)
            }
        }
    }
}

/** Simple manual DI container — no Hilt, keeps the build light. */
class AppContainer(app: Application) {

    /** For the few data-layer calls that need the system (routes, for the scanner). */
    val appContext: android.content.Context = app
    val settings: SettingsRepository = SettingsRepository(app)
    val ollamaClient: OllamaClient = OllamaClient()

    /** Opening the database: what the UI shows until it is ready or refused. */
    sealed interface DbState {
        data object Opening : DbState
        data object Ready : DbState
        data class Failed(val detail: String) : DbState
    }

    private val _dbState = MutableStateFlow<DbState>(DbState.Opening)
    val dbState: StateFlow<DbState> = _dbState.asStateFlow()

    @Volatile
    private var dbInstance: AppDatabase? = null

    private val dbScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var dbFuture = CompletableDeferred<AppDatabase>()

    init {
        openDatabase()
    }

    /**
     * System.loadLibrary, the Keystore read and a possible copy of the whole
     * database used to run in onCreate on the main thread: a cold start could
     * take seconds, precisely on the day of the migration.
     */
    private fun openDatabase() {
        dbScope.launch {
            runCatching { AppDatabase.get(appContext) }
                .onSuccess {
                    dbInstance = it
                    dbFuture.complete(it)
                    _dbState.value = DbState.Ready
                }
                .onFailure {
                    DiagnosticLog.record("db/open", it)
                    dbFuture.completeExceptionally(it)
                    _dbState.value = DbState.Failed(it.message ?: it.javaClass.simpleName)
                }
        }
    }

    /** Retries after a refusal (a Keystore that recovered, a library reloaded). */
    fun retryDatabaseOpen() {
        if (dbInstance != null) return
        dbFuture = CompletableDeferred()
        _dbState.value = DbState.Opening
        openDatabase()
    }

    /** Suspends until the database is open; safe from any dispatcher. */
    suspend fun awaitDatabase(): AppDatabase =
        dbInstance ?: dbFuture.await().also { dbInstance = it }

    /**
     * Synchronous access, only valid once [dbState] is [DbState.Ready] — the UI
     * gates on it before any screen creates a repository.
     */
    val database: AppDatabase
        get() = dbInstance ?: error("base non ouverte : attendre AppContainer.databaseReady")

    val chatRepository: ChatRepository by lazy { ChatRepository(database, settings, ollamaClient) }
    val backupManager: BackupManager by lazy { BackupManager(app, database, BuildConfig.VERSION_NAME) }
}
