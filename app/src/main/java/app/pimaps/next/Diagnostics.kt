package app.pimaps.next

import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Debug
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import java.io.File
import java.io.OutputStream
import java.util.concurrent.Executors

class PiMapsApp : Application() {
    internal val journey by lazy { Journey(this) }
    internal val legacy by lazy { Legacy(this, journey) }
    override fun onCreate() {
        super.onCreate()
        Texts.init(this)
        Diagnostics.init(this)
        Diagnostics.onEnabled = { legacy.logCounts() }
        legacy.start()
    }
}

internal object Diagnostics {
    private lateinit var app: Application
    private lateinit var log: EventLog
    private val queue = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + queue)
    private val prefs get() = app.getSharedPreferences("diagnostics", 0)
    private val exports get() = File(app.cacheDir, "diagnostics")
    var enabled by mutableStateOf(false)
        private set
    /** Called when the user turns diagnostics on, to write counts kept from earlier starts. */
    var onEnabled: (() -> Unit)? = null

    fun init(context: Application) {
        app = context
        log = EventLog(app.noBackupFilesDir)
        enabled = prefs.getBoolean("enabled", false)
        val next = Thread.getDefaultUncaughtExceptionHandler() ?: return
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                if (enabled) runCatching { log.crash(error) }
            } finally {
                next.uncaughtException(thread, error)
            }
        }
        event(EventLog.Event.START)
    }

    fun toggle(on: Boolean) {
        enabled = on
        prefs.edit().putBoolean("enabled", on).apply()
        if (on) {
            event(EventLog.Event.ENABLED)
            network()
            onEnabled?.invoke()
        }
    }

    fun event(type: EventLog.Event, value: Long = 0) {
        if (!enabled) return
        scope.launch {
            if (!enabled) return@launch
            runCatching {
                val runtime = Runtime.getRuntime()
                log.record(type, value, (runtime.totalMemory() - runtime.freeMemory()) shr 20,
                    Debug.getNativeHeapAllocatedSize() shr 20)
            }.onFailure {
                withContext(Dispatchers.Main) {
                    if (enabled) {
                        toggle(false)
                        Toast.makeText(app, res(R.string.log_stopped), Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    fun network() {
        if (!enabled) return
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        val online = cm.getNetworkCapabilities(cm.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        event(if (online) EventLog.Event.ONLINE else EventLog.Event.OFFLINE)
    }

    private fun write(output: OutputStream) = output.buffered().use {
        it.write("PiMaps ${BuildConfig.VERSION_NAME} build ${BuildConfig.BUILD_NUMBER} | Android API ${Build.VERSION.SDK_INT}\n".toByteArray())
        log.exportTo(it)
    }

    suspend fun save(uri: android.net.Uri) = withContext(Dispatchers.IO) {
        write(checkNotNull(app.contentResolver.openOutputStream(uri, "wt")))
    }

    suspend fun share() = withContext(queue) {
        exports.mkdirs()
        val file = File(exports, "PiMaps-log.txt")
        write(file.outputStream())
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.logs", file)
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("PiMaps", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    suspend fun clear() = withContext(queue) {
        log.clear()
        exports.listFiles()?.forEach { check(it.delete()) }
    }
}

@Composable
internal fun DiagnosticsDialog(close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(Diagnostics.enabled) }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    fun notify(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { notify(res(R.string.log_failed)) }
            finally { busy = false }
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) perform { Diagnostics.save(uri); notify(res(R.string.log_saved)) }
    }
    AlertDialog(onDismissRequest = close, title = { Text("Diagnostica") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Registra log", Modifier.weight(1f))
                    Switch(checked = enabled, onCheckedChange = { enabled = it; Diagnostics.toggle(it) })
                }
                Text("Registra sul telefono precisione GPS, tempi di caricamento, memoria, stato della rete ed errori. Nessuna coordinata o invio automatico.")
                Text("La scelta resta attiva fino alla disattivazione. I log precedenti restano disponibili fino alla cancellazione o alla rotazione.")
                Button(onClick = { perform {
                    context.startActivity(Intent.createChooser(Diagnostics.share(), "Condividi log"))
                } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Condividi log") }
                OutlinedButton(onClick = { save.launch("PiMaps-log.txt") }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth()) { Text("Salva file .txt") }
                if (confirm) {
                    Text("Cancellare i log locali? Le copie già esportate restano disponibili.")
                    TextButton(onClick = { perform {
                        Diagnostics.clear()
                        confirm = false
                        notify(res(R.string.log_cleared))
                    } }, enabled = !busy) { Text("Conferma cancellazione") }
                    TextButton(onClick = { confirm = false }) { Text("Annulla") }
                } else {
                    TextButton(onClick = { confirm = true }, enabled = !busy) { Text("Cancella log") }
                }
            }
        }, confirmButton = { TextButton(onClick = close) { Text("Chiudi") } })
}
