package com.trucdecomptable.ollamachat.update

import android.content.Context
import android.os.Build
import com.trucdecomptable.ollamachat.BuildConfig
import com.trucdecomptable.ollamachat.util.DiagnosticLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Update flow, driven from inside the app.
 *
 * It used to hand the download to DownloadManager and wait for a
 * DOWNLOAD_COMPLETE broadcast on a receiver declared `exported="false"` — a
 * system broadcast a non-exported receiver never receives, so the install step
 * simply never fired. Downloading here removes the receiver, the broadcast and
 * the whole class of problem, and lets the dialog show real progress.
 */
object UpdateManager {

    sealed interface State {
        data object Idle : State
        data class Available(
            val version: String,
            val notes: String,
            val apkUrl: String,
            val sha256: String? = null,
        ) : State
        data class Downloading(val version: String, val progress: Float) : State
        data class ReadyToInstall(val version: String, val file: File) : State
        data class UpToDate(val version: String) : State
        data class Failed(val detail: String?) : State
    }

    private const val DIR = "updates"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            // OkHttp follows redirects by default, including to http://. A
            // network interceptor sees every hop of the chain, so a downgrade
            // is refused instead of silently serving a cleartext APK.
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                if (!request.url.isHttps) error("redirection non HTTPS refusée")
                chain.proceed(request)
            }
            .build()
    }

    /**
     * Checks at launch. [skippedVersion] is what the user already dismissed —
     * offering it again on every start is nagging, not helping.
     */
    fun checkAtLaunch(skippedVersion: String) {
        if (BuildConfig.DEBUG) return
        check(skippedVersion = skippedVersion, manual = false)
    }

    /** Manual check from the settings; ignores the skip and reports "up to date". */
    fun checkNow() = check(skippedVersion = "", manual = true)

    /** Last check, so resuming the app does not hammer the GitHub API. */
    @Volatile
    private var lastCheckAt = UpdateSchedule.NEVER

    private fun check(skippedVersion: String, manual: Boolean) {
        if (job?.isActive == true) return
        val now = System.currentTimeMillis()
        if (!UpdateSchedule.isDue(manual, lastCheckAt, now)) return
        lastCheckAt = now
        job = scope.launch {
            // Recorded either way: "the update does not happen" has to be
            // answerable from the diagnostic log instead of by guesswork.
            _state.value = when (val result = UpdateChecker.check()) {
                is UpdateChecker.CheckResult.Available -> {
                    val info = result.info
                    if (info.version == skippedVersion) {
                        DiagnosticLog.record("update", "version ${info.version} écartée par l'utilisateur")
                        State.Idle
                    } else {
                        DiagnosticLog.record("update", "version ${info.version} disponible")
                        State.Available(info.version, info.notes, info.apkUrl, info.sha256)
                    }
                }

                UpdateChecker.CheckResult.UpToDate -> {
                    DiagnosticLog.record("update", "aucune version plus récente que ${BuildConfig.VERSION_NAME}")
                    if (manual) State.UpToDate(BuildConfig.VERSION_NAME) else State.Idle
                }

                is UpdateChecker.CheckResult.Unreachable -> {
                    DiagnosticLog.record("update", UpdateChecker.logLine(result))
                    // A check that failed must not hold the hourly slot. The
                    // network that blocked it is often gone minutes later — a
                    // tunnel coming up or down — and the next launch has to be
                    // allowed to try again instead of staying silent for an
                    // hour on the strength of a failure.
                    lastCheckAt = UpdateSchedule.NEVER
                    if (manual) State.Failed(result.reason) else State.Idle
                }
            }
        }
    }

    /** Downloads the APK, reporting progress into [state]. */
    fun download(context: Context) {
        val available = _state.value as? State.Available ?: return
        if (job?.isActive == true) return
        job = scope.launch {
            // No hash, no download: an APK the app cannot verify is not an
            // update, it is a binary from the network.
            if (available.sha256.isNullOrBlank()) {
                DiagnosticLog.record("update", "APK ${available.version} sans SHA-256, téléchargement refusé")
                _state.value = State.Failed("empreinte SHA-256 absente du manifeste")
                return@launch
            }
            _state.value = State.Downloading(available.version, 0f)
            val result = runCatching { fetch(context, available.version, available.apkUrl, available.sha256) }
            _state.value = result.fold(
                onSuccess = { State.ReadyToInstall(available.version, it) },
                onFailure = {
                    DiagnosticLog.record("update", it)
                    State.Failed(it.message)
                },
            )
        }
    }

    private suspend fun fetch(context: Context, version: String, url: String, sha256: String): File =
        withContext(Dispatchers.IO) {
            val dir = File(context.filesDir, DIR).apply { mkdirs() }
            // One update at a time: stale APKs are dead weight.
            dir.listFiles()?.forEach { it.delete() }
            val target = File(dir, "ollamachat-v$version.apk")

            val request = Request.Builder().url(url).get().build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                val body = response.body ?: error("Corps vide")
                val total = body.contentLength()
                var written = 0L

                body.byteStream().use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var read = input.read(buffer)
                        while (read != -1) {
                            output.write(buffer, 0, read)
                            written += read
                            if (total > 0) {
                                _state.value = State.Downloading(
                                    version,
                                    (written.toFloat() / total).coerceIn(0f, 1f),
                                )
                            }
                            read = input.read(buffer)
                        }
                    }
                }
            }
            if (target.length() == 0L) error("Téléchargement vide")
            // Verified before the file is offered to the installer, and the
            // file is removed on mismatch: nothing unverified reaches install().
            val actual = ApkIntegrity.sha256(target)
            if (!ApkIntegrity.matches(sha256, actual)) {
                target.delete()
                error("intégrité de l'APK refusée (SHA-256 ${actual.take(12)}… différent du manifeste)")
            }
            target
        }

    /** Hands the APK to the system installer. */
    fun install(context: Context) {
        val ready = _state.value as? State.ReadyToInstall ?: return
        AutoUpdater.install(context, ready.file)
    }

    fun canInstall(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else true

    fun openInstallSettings(context: Context) = AutoUpdater.openInstallSettings(context)

    /** Dismisses the current prompt; the caller persists the skipped version. */
    fun dismiss() {
        _state.value = State.Idle
    }
}
