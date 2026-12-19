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
    val ocrProgress: String = ""
)

class ReaderViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(ReaderUiState())
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    private var service: TtsReaderService? = null
    private var bound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val local = binder as TtsReaderService.LocalBinder
            service = local.getService()
            bound = true
            service?.onProgress = { index, total ->
                _uiState.update { it.copy(currentPageIndex = index, totalPages = total) }
            }
            service?.onStateChanged = { playing ->
                _uiState.update { it.copy(isPlaying = playing) }
            }
            service?.onFinished = {
                _uiState.update { it.copy(isPlaying = false, statusMessage = "Selesai membaca") }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            bound = false
        }
    }

    init {
        bindService()
    }

    private fun bindService() {
        val intent = Intent(getApplication(), TtsReaderService::class.java)
        getApplication<Application>().bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    fun loadDocument(uri: Uri, displayName: String?, mimeType: String?) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    error = null,
                    statusMessage = "Membaca dokumen…",
                    fileName = displayName,
                    usedOcr = false,
                    ocrProgress = "",
                    pages = emptyList()
                )
            }
            try {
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

                val typeLabel = when (result.sourceType) {
                    "txt" -> "TXT"
                    "pdf-text" -> "PDF (teks)"
                    "pdf-ocr" -> "PDF (OCR)"
                    else -> result.sourceType
                }

                _uiState.update {
                    it.copy(
                        isLoading = false,
                        pages = bodyPages,
                        totalPages = bodyPages.size,
                        currentPageIndex = 0,
                        usedOcr = result.usedOcr,
                        statusMessage = "Siap • $typeLabel • ${bodyPages.size} bagian",
                        ocrProgress = ""
                    )
                }
                service?.setContent(bodyPages, 0, _uiState.value.speechRate)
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

    fun togglePlayPause() {
        val state = _uiState.value
        if (state.pages.isEmpty()) return
        if (state.isPlaying) {
            service?.pause()
        } else {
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
        service?.nextPage()
        _uiState.update {
            val next = (it.currentPageIndex + 1).coerceAtMost(it.pages.lastIndex.coerceAtLeast(0))
            it.copy(currentPageIndex = next)
        }
    }

    fun prevPage() {
        service?.prevPage()
        _uiState.update {
            val prev = (it.currentPageIndex - 1).coerceAtLeast(0)
            it.copy(currentPageIndex = prev)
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
        super.onCleared()
    }
}
