package com.example.docreader

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.speech.tts.Voice
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private var readerService by mutableStateOf<ReaderService?>(null)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            readerService = (binder as ReaderService.LocalBinder).getService()
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            readerService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        val serviceIntent = Intent(this, ReaderService::class.java)
        startService(serviceIntent)
        bindService(serviceIntent, connection, Context.BIND_AUTO_CREATE)

        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    ReaderScreen(service = readerService, context = this)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        unbindService(connection)
    }
}

@Composable
fun ReaderScreen(service: ReaderService?, context: Context) {
    val scope = rememberCoroutineScope()
    var isLoading by remember { mutableStateOf(false) }

    val isPlaying by service?.isPlaying?.collectAsState() ?: remember { mutableStateOf(false) }
    val speechRate by service?.speechRate?.collectAsState() ?: remember { mutableStateOf(1.0f) }
    val title by service?.currentTitle?.collectAsState() ?: remember { mutableStateOf("No document loaded") }
    val progressText by service?.progressText?.collectAsState() ?: remember { mutableStateOf("") }
    val availableVoices by service?.availableVoices?.collectAsState() ?: remember { mutableStateOf<List<Voice>>(emptyList()) }
    val selectedVoice by service?.selectedVoice?.collectAsState() ?: remember { mutableStateOf<Voice?>(null) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null && service != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
            }
            isLoading = true
            scope.launch {
                val chunks = withContext(Dispatchers.IO) {
                    DocumentParser.extractText(context, uri)
                }
                val fileName = uri.lastPathSegment?.substringAfterLast("/") ?: "Document"
                service.loadDocument(docId = uri.toString(), title = fileName, textChunks = chunks)
                isLoading = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(text = title, style = MaterialTheme.typography.titleLarge)

        if (progressText.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(text = progressText, style = MaterialTheme.typography.bodyMedium)
        }

        Spacer(modifier = Modifier.height(24.dp))

        Button(onClick = { filePicker.launch(arrayOf("*/*")) }) {
            Text("Select Document (PDF, EPUB, TXT)")
        }

        Spacer(modifier = Modifier.height(24.dp))

        if (isLoading) {
            CircularProgressIndicator()
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { service?.skipSeconds(-15) },
                    enabled = service != null
                ) {
                    Text("-15s")
                }

                Button(
                    onClick = { if (isPlaying) service?.pause() else service?.play() },
                    enabled = service != null
                ) {
                    Text(if (isPlaying) "Pause" else "Play")
                }

                OutlinedButton(
                    onClick = { service?.skipSeconds(15) },
                    enabled = service != null
                ) {
                    Text("+15s")
                }
            }
        }

        Spacer(modifier = Modifier.height(32.dp))

        Text(text = "Reading Speed: ${"%.1f".format(speechRate)}x")
        Slider(
            value = speechRate,
            onValueChange = { service?.setSpeed(it) },
            valueRange = 0.5f..3.0f,
            steps = 24,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(24.dp))

        VoicePickerDropdown(
            voices = availableVoices,
            selectedVoice = selectedVoice,
            onVoiceSelected = { service?.setVoice(it) }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoicePickerDropdown(
    voices: List<Voice>,
    selectedVoice: Voice?,
    onVoiceSelected: (Voice) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    fun formatVoiceLabel(voice: Voice?): String {
        if (voice == null) return "Default Voice"
        return "${voice.locale.displayName} (${voice.name.substringAfterLast("-")})"
    }

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { if (voices.isNotEmpty()) expanded = !expanded },
        modifier = Modifier.fillMaxWidth()
    ) {
        OutlinedTextField(
            value = formatVoiceLabel(selectedVoice),
            onValueChange = {},
            readOnly = true,
            label = { Text("Voice") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .menuAnchor()
                .fillMaxWidth()
        )

        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            voices.forEach { voice ->
                DropdownMenuItem(
                    text = { Text(formatVoiceLabel(voice)) },
                    onClick = {
                        onVoiceSelected(voice)
                        expanded = false
                    }
                )
            }
        }
    }
}
