package com.bacabuku.tts.data

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.IBinder
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.bacabuku.tts.pdf.DocumentLoader
import com.bacabuku.tts.service.TtsReaderService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ReaderUiState(
    val isLoading: Boolean = false,
    val fileName: String? = null,
    val pages: List<String> = emptyList(),
    val totalPages: Int = 0,
    val currentPageIndex: Int = 0,
    val isPlaying: Boolean = false,
    val speechRate: Float = 1.0f,
    val skipHeaders: Boolean = true,
    val error: String? = null,
    val statusMessage: String = "",
    val usedOcr: Boolean = false,
    val ocrProgress: String = "",
    val history: List<ReadingHistoryEntry> = emptyList(),
    val isHistoryVisible: Boolean = false
)

class ReaderViewModel(application: Application) : AndroidViewModel(application) {

    private val preferences =
        application.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val historyStore = ReadingHistoryStore(application)
    private val databaseDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val _uiState = MutableStateFlow(ReaderUiState())
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    private var service: TtsReaderService? = null
    private var bound = false
    private var loadJob: Job? = null
    private var activeDocumentUri: String? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val local = binder as TtsReaderService.LocalBinder
            service = local.getService()
            bound = true
            val state = _uiState.value
            if (state.pages.isNotEmpty()) {
                service?.setContent(state.pages, state.currentPageIndex, state.speechRate)
            }
            service?.onProgress = { index, total ->
                val uri = activeDocumentUri
                preferences.edit().putInt(KEY_LAST_PAGE, index).apply()
                _uiState.update { it.copy(currentPageIndex = index, totalPages = total) }
                if (uri != null) persistProgress(uri, index)
            }
            service?.onStateChanged = { playing ->
                _uiState.update { it.copy(isPlaying = playing) }
            }
            service?.onFinished = {
                _uiState.update { it.copy(isPlaying = false, statusMessage = "Selesai membaca") }
            }
            service?.onError = { message ->
                _uiState.update {
                    it.copy(isPlaying = false, error = message, statusMessage = "")
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            bound = false
        }
    }

    init {
        bindService()
        refreshHistory()
        preferences.getString(KEY_LAST_URI, null)?.let { savedUri ->
            val uri = Uri.parse(savedUri)
            loadDocument(
                uri = uri,
                displayName = preferences.getString(KEY_LAST_FILE_NAME, null),
                mimeType = getApplication<Application>().contentResolver.getType(uri),
                resumeAtLastPage = true
            )
        }
    }

    private fun bindService() {
        val intent = Intent(getApplication(), TtsReaderService::class.java)
        getApplication<Application>().bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    fun loadDocument(
        uri: Uri,
        displayName: String?,
        mimeType: String?,
        resumeAtLastPage: Boolean = false
    ) {
        loadJob?.cancel()
        service?.stopReading()
        activeDocumentUri = uri.toString()
        _uiState.update { it.copy(isHistoryVisible = false) }
        val editor = preferences.edit()
            .putString(KEY_LAST_URI, uri.toString())
            .putString(KEY_LAST_FILE_NAME, displayName)
        if (!resumeAtLastPage) editor.putInt(KEY_LAST_PAGE, 0)
        editor.apply()
        loadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    error = null,
                    statusMessage = "Membaca dokumen…",
                    fileName = displayName,
                    usedOcr = false,
                    ocrProgress = "",
                    pages = emptyList(),
                    currentPageIndex = 0,
                    totalPages = 0
                )
            }
            try {
                val cached = withContext(databaseDispatcher) {
                    historyStore.getDocument(uri.toString())
                }
                if (cached != null) {
                    displayDocument(
                        uri = uri,
                        fileName = cached.entry.fileName,
                        pages = cached.pages,
                        usedOcr = cached.entry.usedOcr,
                        sourceType = cached.sourceType,
                        resumeAtLastPage = resumeAtLastPage,
                        cachedPageIndex = cached.entry.currentPageIndex
                    )
                    return@launch
                }

                val result = DocumentLoader.load(
                    context = getApplication(),
                    uri = uri,
                    mimeType = mimeType,
                    displayName = displayName,
                    skipHeadersFooters = _uiState.value.skipHeaders,
                    onProgress = { current, total ->
                        _uiState.update {
                            it.copy(
                                statusMessage = "OCR halaman $current / $total…",
                                ocrProgress = "$current/$total"
                            )
                        }
                    }
                )

                val bodyPages = result.pages.map { it.bodyText }.filter { it.isNotBlank() }

                if (bodyPages.isEmpty()) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            error = "Tidak ada teks yang bisa dibaca.\n" +
                                    "• PDF scanned → pastikan kualitas gambar bagus\n" +
                                    "• Coba file TXT biasa",
                            statusMessage = ""
                        )
                    }
                    return@launch
                }

                val startIndex = if (resumeAtLastPage) {
                    preferences.getInt(KEY_LAST_PAGE, 0).coerceIn(0, bodyPages.lastIndex)
                } else {
                    0
                }

                val savedName = displayName ?: uri.lastPathSegment ?: "Dokumen"
                withContext(databaseDispatcher) {
                    historyStore.saveDocument(
                        uri = uri.toString(),
                        fileName = savedName,
                        mimeType = mimeType,
                        pages = bodyPages,
                        currentPageIndex = startIndex,
                        usedOcr = result.usedOcr,
                        sourceType = result.sourceType
                    )
                }
                displayDocument(
                    uri = uri,
                    fileName = savedName,
                    pages = bodyPages,
                    usedOcr = result.usedOcr,
                    sourceType = result.sourceType,
                    resumeAtLastPage = resumeAtLastPage,
                    cachedPageIndex = startIndex
                )
                preferences.edit().putInt(KEY_LAST_PAGE, startIndex).apply()
                refreshHistory()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        error = "Gagal: ${e.message}",
                        statusMessage = ""
                    )
                }
            }
        }
    }

    private suspend fun displayDocument(
        uri: Uri,
        fileName: String,
        pages: List<String>,
        usedOcr: Boolean,
        sourceType: String,
        resumeAtLastPage: Boolean,
        cachedPageIndex: Int
    ) {
        val startIndex = if (resumeAtLastPage) {
            cachedPageIndex.coerceIn(0, pages.lastIndex)
        } else {
            0
        }
        val typeLabel = when (sourceType) {
            "txt" -> "TXT"
            "pdf-text" -> "PDF (teks)"
            "pdf-ocr" -> "PDF (OCR)"
            else -> sourceType
        }

        withContext(databaseDispatcher) {
            historyStore.updateProgress(uri.toString(), startIndex)
        }
        _uiState.update {
            it.copy(
                isLoading = false,
                fileName = fileName,
                pages = pages,
                totalPages = pages.size,
                currentPageIndex = startIndex,
                usedOcr = usedOcr,
                statusMessage = "Siap • $typeLabel • ${pages.size} bagian",
                ocrProgress = ""
            )
        }
        preferences.edit()
            .putString(KEY_LAST_URI, uri.toString())
            .putString(KEY_LAST_FILE_NAME, fileName)
            .putInt(KEY_LAST_PAGE, startIndex)
            .apply()
        service?.setContent(pages, startIndex, _uiState.value.speechRate)
    }

    fun showHistory() {
        refreshHistory()
        _uiState.update { it.copy(isHistoryVisible = true) }
    }

    fun hideHistory() {
        _uiState.update { it.copy(isHistoryVisible = false) }
    }

    fun openHistoryEntry(entry: ReadingHistoryEntry) {
        loadDocument(
            uri = Uri.parse(entry.uri),
            displayName = entry.fileName,
            mimeType = entry.mimeType,
            resumeAtLastPage = true
        )
    }

    private fun refreshHistory() {
        viewModelScope.launch {
            val entries = withContext(databaseDispatcher) { historyStore.getHistory() }
            _uiState.update { it.copy(history = entries) }
        }
    }

    private fun persistProgress(uri: String, index: Int) {
        viewModelScope.launch {
            withContext(databaseDispatcher) {
                historyStore.updateProgress(uri, index)
            }
            val now = System.currentTimeMillis()
            _uiState.update { state ->
                state.copy(
                    history = state.history
                        .map { entry ->
                            if (entry.uri == uri) {
                                entry.copy(currentPageIndex = index, updatedAt = now)
                            } else entry
                        }
                        .sortedByDescending { it.updatedAt }
                )
            }
        }
    }

    fun togglePlayPause() {
        val state = _uiState.value
        if (state.pages.isEmpty()) return
        if (state.isPlaying) {
            service?.pause()
        } else {
            _uiState.update { it.copy(error = null) }
            service?.setContent(state.pages, state.currentPageIndex, state.speechRate)
            val intent = Intent(getApplication(), TtsReaderService::class.java)
            getApplication<Application>().startForegroundService(intent)
            service?.play()
        }
    }

    fun stop() {
        service?.stopReading()
        _uiState.update { it.copy(isPlaying = false) }
    }

    fun nextPage() {
        val currentService = service
        if (currentService != null) {
            currentService.nextPage()
        } else {
            _uiState.update {
                val next = (it.currentPageIndex + 1).coerceAtMost(it.pages.lastIndex.coerceAtLeast(0))
                preferences.edit().putInt(KEY_LAST_PAGE, next).apply()
                activeDocumentUri?.let { uri -> persistProgress(uri, next) }
                it.copy(currentPageIndex = next)
            }
        }
    }

    fun prevPage() {
        val currentService = service
        if (currentService != null) {
            currentService.prevPage()
        } else {
            _uiState.update {
                val prev = (it.currentPageIndex - 1).coerceAtLeast(0)
                preferences.edit().putInt(KEY_LAST_PAGE, prev).apply()
                activeDocumentUri?.let { uri -> persistProgress(uri, prev) }
                it.copy(currentPageIndex = prev)
            }
        }
    }

    fun setSpeechRate(rate: Float) {
        _uiState.update { it.copy(speechRate = rate) }
        service?.setSpeechRate(rate)
    }

    fun setSkipHeaders(skip: Boolean) {
        _uiState.update { it.copy(skipHeaders = skip) }
    }

    override fun onCleared() {
        if (bound) {
            getApplication<Application>().unbindService(connection)
            bound = false
        }
        historyStore.close()
        super.onCleared()
    }

    private companion object {
        const val PREFERENCES_NAME = "reader_preferences"
        const val KEY_LAST_URI = "last_document_uri"
        const val KEY_LAST_FILE_NAME = "last_document_name"
        const val KEY_LAST_PAGE = "last_page_index"
    }
}
