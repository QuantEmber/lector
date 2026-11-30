package app.lector

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.lector.core.Document
import app.lector.core.Segmenter
import app.lector.data.LibraryEntry
import app.lector.data.LibraryStore
import app.lector.data.LibrarySort
import app.lector.data.LibraryView
import app.lector.io.DocumentImporter
import app.lector.io.ImportResult
import app.lector.speech.EngineStatus
import app.lector.speech.SpeechEngine
import app.lector.speech.SpeechPosition
import app.lector.speech.SystemTtsEngine
import app.lector.speech.VoiceOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Screen { HOME, LIBRARY, READER }

data class ReaderUiState(
    val screen: Screen = Screen.HOME,
    val document: Document? = null,
    val title: String? = null,
    val engineStatus: EngineStatus = EngineStatus.INITIALIZING,
    val isPlaying: Boolean = false,
    val currentSentence: Int = 0,
    val wordStart: Int = -1,
    val wordEnd: Int = -1,
    val speed: Float = 1.0f,
    val voices: List<VoiceOption> = emptyList(),
    val selectedVoiceId: String? = null,
    val library: List<LibraryEntry> = emptyList(),
    val recents: List<LibraryEntry> = emptyList(),
    val scanning: Boolean = false,
    val scanMessage: String? = null,
    val busy: Boolean = false,
    val importError: String? = null,
    val sleepMinutes: Int = 0, // 0 = off
    val librarySort: LibrarySort = LibrarySort.TITLE,
    val libraryQuery: String = "",
) {
    val engineReady: Boolean get() = engineStatus == EngineStatus.READY

    /** The Library list as shown: searched, then sorted by the user's choice. */
    val shownLibrary: List<LibraryEntry> get() = LibraryView.arrange(library, librarySort, libraryQuery)
}

class ReaderViewModel(
    application: Application,
    private val savedState: SavedStateHandle,
) : AndroidViewModel(application) {

    private val segmenter = Segmenter()
    private val engine: SpeechEngine = SystemTtsEngine(application)
    private val importer = DocumentImporter(application)
    private val library = LibraryStore(application)

    // Same private prefs file the voice choice already lives in. Speed used to exist only
    // in UI state, so it reset to 1.0x whenever the process died.
    private val prefs = application.getSharedPreferences("lector_prefs", Context.MODE_PRIVATE)

    private val _uiState = MutableStateFlow(
        ReaderUiState(
            currentSentence = savedState[KEY_SENTENCE] ?: 0,
            speed = prefs.getFloat(KEY_SPEED, 1.0f).coerceIn(MIN_SPEED, MAX_SPEED),
            librarySort = LibrarySort.fromSaved(prefs.getString(KEY_LIBRARY_SORT, null)),
        ),
    )
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    private var currentUri: String? = null
    private var lastSavedSentence = 0
    private var sleepJob: kotlinx.coroutines.Job? = null

    init {
        viewModelScope.launch {
            engine.status.collect { s -> _uiState.update { it.copy(engineStatus = s) } }
        }
        viewModelScope.launch {
            engine.speaking.collect { p -> _uiState.update { it.copy(isPlaying = p) } }
        }
        viewModelScope.launch {
            engine.voices.collect { v -> _uiState.update { it.copy(voices = v) } }
        }
        viewModelScope.launch {
            engine.selectedVoiceId.collect { id -> _uiState.update { it.copy(selectedVoiceId = id) } }
        }
        viewModelScope.launch {
            engine.position.collect { pos: SpeechPosition? ->
                if (pos != null) {
                    savedState[KEY_SENTENCE] = pos.sentenceIndex
                    _uiState.update {
                        it.copy(currentSentence = pos.sentenceIndex, wordStart = pos.wordStart, wordEnd = pos.wordEnd)
                    }
                    maybePersistResume(pos.sentenceIndex)
                } else {
                    _uiState.update { it.copy(wordStart = -1, wordEnd = -1) }
                }
            }
        }
        viewModelScope.launch {
            engine.finished.collect { finished ->
                if (finished) {
                    savedState[KEY_SENTENCE] = 0
                    currentUri?.let { uri -> library.saveResume(uri, 0) }
                    _uiState.update { it.copy(currentSentence = 0, wordStart = -1, wordEnd = -1) }
                }
            }
        }
        viewModelScope.launch {
            library.entries.collect {
                _uiState.update { s -> s.copy(library = library.all(), recents = library.recents()) }
            }
        }
        viewModelScope.launch { library.load() }
    }

    // ── Text / documents ──────────────────────────────────────────────────────

    private fun setText(text: String, title: String? = null, startSentence: Int = 0) {
        engine.stop()
        viewModelScope.launch {
            val doc = withContext(Dispatchers.Default) { segmenter.segment(text) }
            val start = if (doc.isEmpty) 0 else startSentence.coerceIn(0, doc.sentences.lastIndex)
            lastSavedSentence = start
            savedState[KEY_SENTENCE] = start
            _uiState.update {
                it.copy(
                    document = if (doc.isEmpty) null else doc,
                    title = title,
                    screen = if (doc.isEmpty) it.screen else Screen.READER,
                    currentSentence = start,
                    wordStart = -1, wordEnd = -1,
                )
            }
        }
    }

    /** Pasted/shared text has no backing file, so it isn't a library entry. */
    fun setPastedText(text: String) {
        currentUri = null
        setText(text, title = null, startSentence = 0)
    }

    /** Open a document from the file picker or library; resumes its saved position. */
    fun openUri(uri: Uri) {
        engine.stop()
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, importError = null) }
            when (val result = importer.import(uri)) {
                is ImportResult.Failed -> _uiState.update { it.copy(busy = false, importError = result.message) }
                is ImportResult.Ok -> {
                    _uiState.update { it.copy(busy = false) }
                    val doc = result.doc
                    val key = uri.toString()
                    currentUri = key
                    importer.rememberFile(uri) // survive reboot in Recents
                    library.markOpened(key, doc.title, doc.format, System.currentTimeMillis())
                    setText(doc.text, doc.title, startSentence = library.resumeFor(key))
                }
            }
        }
    }

    /**
     * Picker returned one or more files. One → open and read it (unchanged behaviour).
     * Several → add them all to the library and show it, like a folder scan.
     */
    fun openUris(uris: List<Uri>) {
        when (uris.size) {
            0 -> Unit
            1 -> openUri(uris[0])
            else -> viewModelScope.launch {
                engine.stop()
                val items = withContext(Dispatchers.IO) {
                    uris.mapNotNull { uri ->
                        val name = importer.nameOf(uri)
                        if (!importer.isSupported(name)) return@mapNotNull null
                        importer.rememberFile(uri) // survive reboot, like single-file opens
                        Triple(uri.toString(), name, name.substringAfterLast('.', ""))
                    }
                }
                library.addDiscovered(items, System.currentTimeMillis())
                val skipped = uris.size - items.size
                _uiState.update {
                    it.copy(
                        screen = Screen.LIBRARY,
                        document = null,
                        scanMessage = "Added ${items.size} document(s) to your library." +
                            if (skipped > 0) " Skipped $skipped unsupported file(s)." else "",
                    )
                }
            }
        }
    }

    // ── Folder library ────────────────────────────────────────────────────────

    fun chooseFolder(treeUri: Uri) {
        importer.rememberFolder(treeUri)
        viewModelScope.launch {
            _uiState.update { it.copy(scanning = true, scanMessage = "Scanning folder…", screen = Screen.LIBRARY) }
            val items = importer.scanFolderRecursive(treeUri)
            library.addDiscovered(
                items.map { Triple(it.uri.toString(), it.name, it.name.substringAfterLast('.', "")) },
                System.currentTimeMillis(),
            )
            _uiState.update {
                it.copy(scanning = false, scanMessage = "Added ${items.size} document(s) to your library.")
            }
        }
    }

    fun showLibrary() { engine.stop(); _uiState.update { it.copy(screen = Screen.LIBRARY, document = null) } }
    fun showHome() { engine.stop(); _uiState.update { it.copy(screen = Screen.HOME, document = null) } }
    fun dismissImportError() = _uiState.update { it.copy(importError = null) }

    // ── Playback ──────────────────────────────────────────────────────────────

    fun selectVoice(id: String?) = engine.selectVoice(id)

    fun playPause() {
        val state = _uiState.value
        val doc = state.document ?: return
        if (state.isPlaying) {
            engine.stop()
            persistResumeNow(state.currentSentence)
        } else {
            engine.speak(doc, state.currentSentence, state.speed)
        }
    }

    fun seekTo(sentenceIndex: Int) {
        val state = _uiState.value
        val doc = state.document ?: return
        if (doc.isEmpty) return
        val index = sentenceIndex.coerceIn(0, doc.sentences.lastIndex)
        if (state.isPlaying) engine.speak(doc, index, state.speed)
        savedState[KEY_SENTENCE] = index
        _uiState.update { it.copy(currentSentence = index, wordStart = -1, wordEnd = -1) }
        persistResumeNow(index)
    }

    fun skip(delta: Int) = seekTo(_uiState.value.currentSentence + delta)

    /** Library sort is remembered across launches; the search text is not (it is a quick filter). */
    fun setLibrarySort(sort: LibrarySort) {
        _uiState.update { it.copy(librarySort = sort) }
        prefs.edit().putString(KEY_LIBRARY_SORT, sort.name).apply()
    }

    fun setLibraryQuery(query: String) {
        _uiState.update { it.copy(libraryQuery = query) }
    }

    fun setSpeed(speed: Float) {
        val state = _uiState.value
        _uiState.update { it.copy(speed = speed) }
        prefs.edit().putFloat(KEY_SPEED, speed).apply()
        if (state.isPlaying && state.document != null) engine.speak(state.document, state.currentSentence, speed)
    }

    // ── Sleep timer ───────────────────────────────────────────────────────────

    fun setSleepTimer(minutes: Int) {
        sleepJob?.cancel()
        _uiState.update { it.copy(sleepMinutes = minutes) }
        if (minutes <= 0) return
        sleepJob = viewModelScope.launch {
            kotlinx.coroutines.delay(minutes * 60_000L)
            engine.stop()
            persistResumeNow(_uiState.value.currentSentence)
            _uiState.update { it.copy(sleepMinutes = 0) }
        }
    }

    // ── Resume persistence ────────────────────────────────────────────────────

    private fun maybePersistResume(sentence: Int) {
        // Throttle disk writes: save at most every RESUME_STEP sentences during playback.
        if (kotlin.math.abs(sentence - lastSavedSentence) >= RESUME_STEP) persistResumeNow(sentence)
    }

    private fun persistResumeNow(sentence: Int, flush: Boolean = false) {
        lastSavedSentence = sentence
        val uri = currentUri ?: return
        library.saveResume(uri, sentence, flush) // per-key, synchronous — no coroutine needed
    }

    override fun onCleared() {
        // flush=true (commit) because viewModelScope is already cancelled here.
        persistResumeNow(_uiState.value.currentSentence, flush = true)
        engine.shutdown()
    }

    private companion object {
        const val KEY_SENTENCE = "lector.currentSentence"
        const val RESUME_STEP = 10
        const val KEY_SPEED = "lector.speed"
        const val KEY_LIBRARY_SORT = "lector.librarySort"
        // Clamp a stored value so a corrupt/edited pref can't produce silent or absurd speech.
        const val MIN_SPEED = 0.5f
        const val MAX_SPEED = 3.0f
    }
}
