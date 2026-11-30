package com.lectorlibros.es

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var repository: BookRepository
    private lateinit var adapter: SentenceAdapter
    private lateinit var layoutManager: LinearLayoutManager

    private lateinit var tvBookTitle: TextView
    private lateinit var tvBookProgress: TextView
    private lateinit var tvEmptyState: TextView
    private lateinit var tvVoiceInfo: TextView
    private lateinit var tvSpeedLabel: TextView
    private lateinit var progressLoading: ProgressBar
    private lateinit var rvSentences: RecyclerView
    private lateinit var seekSpeed: SeekBar
    private lateinit var btnPlayPause: Button
    private lateinit var btnPrev: Button
    private lateinit var btnNext: Button
    private lateinit var btnAddBook: Button
    private lateinit var btnLibrary: Button
    private lateinit var btnTimer: Button
    private lateinit var btnVoiceSettings: Button

    private val uiScope = CoroutineScope(Dispatchers.Main + Job())
    private var loadedBookIdInUi: String? = null

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    private val pickBookLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            importBook(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        repository = BookRepository(this)
        bindViews()
        setupRecyclerView()
        setupControls()
        requestNotificationPermissionIfNeeded()
        observePlaybackState()
        loadInitialBook()
    }

    private fun bindViews() {
        tvBookTitle = findViewById(R.id.tvBookTitle)
        tvBookProgress = findViewById(R.id.tvBookProgress)
        tvEmptyState = findViewById(R.id.tvEmptyState)
        tvVoiceInfo = findViewById(R.id.tvVoiceInfo)
        tvSpeedLabel = findViewById(R.id.tvSpeedLabel)
        progressLoading = findViewById(R.id.progressLoading)
        rvSentences = findViewById(R.id.rvSentences)
        seekSpeed = findViewById(R.id.seekSpeed)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnPrev = findViewById(R.id.btnPrev)
        btnNext = findViewById(R.id.btnNext)
        btnAddBook = findViewById(R.id.btnAddBook)
        btnLibrary = findViewById(R.id.btnLibrary)
        btnTimer = findViewById(R.id.btnTimer)
        btnVoiceSettings = findViewById(R.id.btnVoiceSettings)
    }

    private fun setupRecyclerView() {
        layoutManager = LinearLayoutManager(this)
        rvSentences.layoutManager = layoutManager
        adapter = SentenceAdapter { clickedIndex ->
            sendServiceCommand(TtsPlaybackService.ACTION_JUMP_TO) {
                putExtra(TtsPlaybackService.EXTRA_INDEX, clickedIndex)
            }
        }
        rvSentences.adapter = adapter
    }

    private fun setupControls() {
        val savedSpeed = repository.getSavedSpeed()
        seekSpeed.progress = ((savedSpeed - 0.75f) * 100).toInt().coerceIn(0, 125)
        tvSpeedLabel.text = String.format(Locale.US, "Vel: %.2fx", savedSpeed)

        seekSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val speed = 0.75f + (progress / 100f)
                tvSpeedLabel.text = String.format(Locale.US, "Vel: %.2fx", speed)
                if (fromUser) {
                    sendServiceCommand(TtsPlaybackService.ACTION_SET_SPEED) {
                        putExtra(TtsPlaybackService.EXTRA_SPEED, speed)
                    }
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        btnPlayPause.setOnClickListener {
            sendServiceCommand(TtsPlaybackService.ACTION_TOGGLE_PLAY)
        }

        btnPrev.setOnClickListener {
            sendServiceCommand(TtsPlaybackService.ACTION_PREV)
        }

        btnNext.setOnClickListener {
            sendServiceCommand(TtsPlaybackService.ACTION_NEXT)
        }

        btnAddBook.setOnClickListener {
            pickBookLauncher.launch(
                arrayOf(
                    "application/epub+zip",
                    "application/pdf",
                    "text/plain",
                    "application/octet-stream"
                )
            )
        }

        btnLibrary.setOnClickListener {
            showLibraryDialog()
        }

        btnTimer.setOnClickListener {
            showTimerDialog()
        }

        btnVoiceSettings.setOnClickListener {
            try {
                startActivity(Intent("com.android.settings.TTS_SETTINGS"))
            } catch (e: Exception) {
                Toast.makeText(this, "Abre Ajustes > Idioma y texto a voz", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun observePlaybackState() {
        uiScope.launch {
            TtsPlaybackService.playbackState.collectLatest { state ->
                tvVoiceInfo.text = "Voz: ${state.voiceName}"

                if (state.sleepTimerRemainingSec > 0) {
                    val m = state.sleepTimerRemainingSec / 60
                    val s = state.sleepTimerRemainingSec % 60
                    btnTimer.text = String.format(Locale.US, "⏱ %02d:%02d", m, s)
                } else {
                    btnTimer.text = "Temporizador: Off"
                }

                btnPlayPause.text = if (state.isPlaying) "⏸ Pausar" else "▶ Reproducir"

                if (state.bookId != null) {
                    tvBookTitle.text = state.bookTitle
                    val percent = if (state.totalSentences > 0) {
                        ((state.currentIndex + 1) * 100) / state.totalSentences
                    } else 0
                    tvBookProgress.text = "Frase ${state.currentIndex + 1} de ${state.totalSentences} · $percent%"
                    tvEmptyState.visibility = View.GONE

                    if (loadedBookIdInUi != state.bookId) {
                        loadedBookIdInUi = state.bookId
                        val sentences = withContext(Dispatchers.IO) {
                            repository.loadSentences(state.bookId)
                        }
                        adapter.submitList(sentences, state.currentIndex)
                        layoutManager.scrollToPositionWithOffset(state.currentIndex, 180)
                    } else {
                        adapter.updateActiveIndex(state.currentIndex)
                        if (state.isPlaying) {
                            layoutManager.scrollToPositionWithOffset(state.currentIndex, 180)
                        }
                    }
                } else {
                    tvBookTitle.text = "Lector Libros ES"
                    tvBookProgress.text = "Añade un EPUB, PDF o TXT para empezar"
                    tvEmptyState.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun loadInitialBook() {
        val lastId = repository.getLastBookId() ?: repository.getAllBooks().firstOrNull()?.id
        if (lastId != null) {
            sendServiceCommand(TtsPlaybackService.ACTION_LOAD_BOOK) {
                putExtra(TtsPlaybackService.EXTRA_BOOK_ID, lastId)
            }
        }
    }

    private fun importBook(uri: Uri) {
        progressLoading.visibility = View.VISIBLE
        Toast.makeText(this, "Procesando libro...", Toast.LENGTH_SHORT).show()

        uiScope.launch {
            try {
                val meta = withContext(Dispatchers.IO) {
                    val parsed = BookParser.parseUri(this@MainActivity, uri)
                    if (parsed.sentences.isEmpty()) {
                        throw IllegalStateException("No se encontró texto legible en el archivo.")
                    }
                    repository.saveBook(parsed.title, parsed.format, parsed.sentences)
                }

                progressLoading.visibility = View.GONE
                Toast.makeText(
                    this@MainActivity,
                    "Libro añadido: ${meta.title} (${meta.totalSentences} frases)",
                    Toast.LENGTH_LONG
                ).show()

                sendServiceCommand(TtsPlaybackService.ACTION_LOAD_BOOK) {
                    putExtra(TtsPlaybackService.EXTRA_BOOK_ID, meta.id)
                }
            } catch (e: Exception) {
                progressLoading.visibility = View.GONE
                Toast.makeText(
                    this@MainActivity,
                    "Error al leer libro: ${e.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun showLibraryDialog() {
        val books = repository.getAllBooks()
        if (books.isEmpty()) {
            Toast.makeText(this, "Aún no tienes libros guardados", Toast.LENGTH_SHORT).show()
            return
        }

        val labels = books.map { b ->
            val pct = if (b.totalSentences > 0) ((b.currentIndex + 1) * 100) / b.totalSentences else 0
            "${b.title} [${b.format}] · $pct%"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Tu Biblioteca (${books.size})")
            .setItems(labels) { _, which ->
                val chosen = books[which]
                sendServiceCommand(TtsPlaybackService.ACTION_LOAD_BOOK) {
                    putExtra(TtsPlaybackService.EXTRA_BOOK_ID, chosen.id)
                }
            }
            .setNeutralButton("Borrar libro") { _, _ ->
                showDeleteBookDialog(books)
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun showDeleteBookDialog(books: List<BookMeta>) {
        val titles = books.map { it.title }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Elige libro para eliminar")
            .setItems(titles) { _, which ->
                val target = books[which]
                repository.deleteBook(target.id)
                Toast.makeText(this, "Eliminado: ${target.title}", Toast.LENGTH_SHORT).show()
                if (loadedBookIdInUi == target.id) {
                    loadedBookIdInUi = null
                    adapter.submitList(emptyList(), -1)
                    sendServiceCommand(TtsPlaybackService.ACTION_PAUSE)
                    loadInitialBook()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showTimerDialog() {
        val options = arrayOf("Desactivar", "15 minutos", "30 minutos", "60 minutos")
        val values = intArrayOf(0, 15, 30, 60)

        AlertDialog.Builder(this)
            .setTitle("Temporizador de apagado")
            .setItems(options) { _, which ->
                sendServiceCommand(TtsPlaybackService.ACTION_SET_TIMER) {
                    putExtra(TtsPlaybackService.EXTRA_TIMER_MINUTES, values[which])
                }
            }
            .show()
    }

    private fun sendServiceCommand(action: String, extras: (Intent.() -> Unit)? = null) {
        val intent = Intent(this, TtsPlaybackService::class.java).apply {
            this.action = action
            extras?.invoke(this)
        }
        if (action == TtsPlaybackService.ACTION_PLAY || action == TtsPlaybackService.ACTION_TOGGLE_PLAY) {
            ContextCompat.startForegroundService(this, intent)
        } else {
            startService(intent)
        }
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }
}
