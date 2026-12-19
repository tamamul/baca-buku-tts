package com.bacabuku.tts

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bacabuku.tts.data.ReaderViewModel
import com.bacabuku.tts.ui.theme.BacaBukuTTSTheme

class MainActivity : ComponentActivity() {

    private val viewModel: ReaderViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)

        setContent {
            BacaBukuTTSTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    ReaderScreen(viewModel = viewModel)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_VIEW, Intent.ACTION_SEND -> {
                val uri = intent.data
                    ?: intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    ?: intent.getParcelableExtra(Intent.EXTRA_STREAM)
                uri?.let { loadFromUri(it, intent.type) }
            }
        }
    }

    private fun loadFromUri(uri: Uri, mime: String?) {
        val name = queryDisplayName(uri)
        viewModel.loadDocument(uri, name, mime)
    }

    private fun queryDisplayName(uri: Uri): String? {
        return contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(viewModel: ReaderViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scroll = rememberScrollState()

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            try {
                context.contentResolver.takePersistableUriPermission(
                    it, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {}
            val name = context.contentResolver.query(it, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) c.getString(idx) else "document"
            }
            val mime = context.contentResolver.getType(it)
            viewModel.loadDocument(it, name, mime)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name), fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = {
                        try {
                            context.startActivity(Intent("com.android.settings.TTS_SETTINGS"))
                        } catch (_: Exception) {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }
                    }) {
                        Icon(Icons.Outlined.VolumeUp, contentDescription = "TTS Settings")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // File selector — PDF + TXT
            Button(
                onClick = {
                    picker.launch(arrayOf(
                        "application/pdf",
                        "text/plain",
                        "text/*"
                    ))
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Pilih PDF / TXT")
            }

            if (state.fileName != null) {
                Text(
                    text = state.fileName ?: "",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (state.isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(state.statusMessage, style = MaterialTheme.typography.bodyMedium)
                if (state.ocrProgress.isNotBlank()) {
                    Text(
                        "OCR sedang berjalan… ${state.ocrProgress}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            } else if (state.error != null) {
                Text(
                    text = state.error ?: "",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium
                )
            } else if (state.pages.isNotEmpty()) {
                Text(
                    text = state.statusMessage.ifBlank { "Siap dibaca" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                if (state.usedOcr) {
                    AssistChip(
                        onClick = {},
                        label = { Text("Diproses dengan OCR") },
                        leadingIcon = {
                            Icon(Icons.Default.DocumentScanner, null, Modifier.size(18.dp))
                        }
                    )
                }
            }

            // Skip headers (only useful for text-layer PDF)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Switch(
                    checked = state.skipHeaders,
                    onCheckedChange = { viewModel.setSkipHeaders(it) }
                )
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.skip_headers))
            }

            Text("${stringResource(R.string.speed)}: ${"%.1f".format(state.speechRate)}x")
            Slider(
                value = state.speechRate,
                onValueChange = { viewModel.setSpeechRate(it) },
                valueRange = 0.5f..2.0f,
                steps = 5,
                modifier = Modifier.fillMaxWidth()
            )

            if (state.pages.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { viewModel.prevPage() }) {
                        Icon(Icons.Default.SkipPrevious, contentDescription = "Prev")
                    }
                    FilledIconButton(
                        onClick = { viewModel.togglePlayPause() },
                        modifier = Modifier.size(64.dp)
                    ) {
                        Icon(
                            if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (state.isPlaying) "Pause" else "Play",
                            modifier = Modifier.size(36.dp)
                        )
                    }
                    IconButton(onClick = { viewModel.nextPage() }) {
                        Icon(Icons.Default.SkipNext, contentDescription = "Next")
                    }
                    IconButton(onClick = { viewModel.stop() }) {
                        Icon(Icons.Default.Stop, contentDescription = "Stop")
                    }
                }

                Text(
                    text = "${stringResource(R.string.page)} ${state.currentPageIndex + 1} ${stringResource(R.string.of)} ${state.pages.size}",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    Text(
                        text = state.pages.getOrNull(state.currentPageIndex) ?: "",
                        modifier = Modifier
                            .padding(12.dp)
                            .verticalScroll(scroll),
                        style = MaterialTheme.typography.bodyLarge
                    )
                }
            } else if (!state.isLoading && state.error == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.MenuBook,
                            contentDescription = null,
                            modifier = Modifier.size(72.dp),
                            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "Pilih PDF (teks / scanned) atau file TXT\n" +
                                    "OCR otomatis untuk PDF gambar\n" +
                                    "TTS bawaan Android • Offline",
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                }
            }
        }
    }
}
