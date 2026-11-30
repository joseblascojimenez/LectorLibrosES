package com.lectorlibros.es

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

class TtsPlaybackService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val CHANNEL_ID = "lector_libros_channel"
        const val NOTIFICATION_ID = 1001

        const val ACTION_LOAD_BOOK = "com.lectorlibros.es.ACTION_LOAD_BOOK"
        const val ACTION_TOGGLE_PLAY = "com.lectorlibros.es.ACTION_TOGGLE_PLAY"
        const val ACTION_PLAY = "com.lectorlibros.es.ACTION_PLAY"
        const val ACTION_PAUSE = "com.lectorlibros.es.ACTION_PAUSE"
        const val ACTION_NEXT = "com.lectorlibros.es.ACTION_NEXT"
        const val ACTION_PREV = "com.lectorlibros.es.ACTION_PREV"
        const val ACTION_JUMP_TO = "com.lectorlibros.es.ACTION_JUMP_TO"
        const val ACTION_SET_SPEED = "com.lectorlibros.es.ACTION_SET_SPEED"
        const val ACTION_SET_TIMER = "com.lectorlibros.es.ACTION_SET_TIMER"
        const val ACTION_STOP = "com.lectorlibros.es.ACTION_STOP"

        const val EXTRA_BOOK_ID = "extra_book_id"
        const val EXTRA_INDEX = "extra_index"
        const val EXTRA_SPEED = "extra_speed"
        const val EXTRA_TIMER_MINUTES = "extra_timer_minutes"

        private val _playbackState = MutableStateFlow(PlaybackState())
        val playbackState: StateFlow<PlaybackState> = _playbackState
    }

    private lateinit var repository: BookRepository
    private lateinit var audioManager: AudioManager
    private lateinit var mediaSession: MediaSessionCompat
    private var wakeLock: PowerManager.WakeLock? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private var tts: TextToSpeech? = null
    private var isTtsReady = false
    private var pendingPlayAfterInit = false

    private var currentBookId: String? = null
    private var currentBookTitle: String = "Lector Libros ES"
    private var sentences: List<String> = emptyList()
    private var currentIndex: Int = 0
    private var isPlaying: Boolean = false
    private var speechRate: Float = 1.0f
    private var selectedVoiceLabel: String = "Español (España)"

    private val mainHandler = Handler(Looper.getMainLooper())
    private var sleepTimerRemainingSec: Int = 0

    private val sleepTimerRunnable = object : Runnable {
        override fun run() {
            if (sleepTimerRemainingSec > 0) {
                sleepTimerRemainingSec--
                publishState()
                if (sleepTimerRemainingSec == 0) {
                    pausePlayback()
                } else {
                    mainHandler.postDelayed(this, 1000L)
                }
            }
        }
    }

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (isPlaying) pausePlayback()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        repository = BookRepository(this)
        speechRate = repository.getSavedSpeed()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        createNotificationChannel()
        initMediaSession()

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "LectorLibrosES::TtsWakeLock"
        )

        tts = TextToSpeech(this, this)
    }

    private fun initMediaSession() {
        mediaSession = MediaSessionCompat(this, "LectorLibrosESSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() { startPlayback() }
                override fun onPause() { pausePlayback() }
                override fun onSkipToNext() { nextSentence() }
                override fun onSkipToPrevious() { prevSentence() }
                override fun onStop() { pausePlayback() }
            })
            isActive = true
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            isTtsReady = true
            configureSpanishSpainVoice()
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}

                override fun onDone(utteranceId: String?) {
                    mainHandler.post {
                        if (!isPlaying) return@post
                        val expectedId = "utt_$currentIndex"
                        if (utteranceId == expectedId) {
                            if (currentIndex + 1 < sentences.size) {
                                currentIndex++
                                saveCurrentProgress()
                                speakCurrentSentence()
                            } else {
                                isPlaying = false
                                releaseWakeLock()
                                abandonAudioFocus()
                                publishState()
                                updateNotification()
                            }
                        }
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    mainHandler.post {
                        if (isPlaying && currentIndex + 1 < sentences.size) {
                            currentIndex++
                            speakCurrentSentence()
                        } else {
                            pausePlayback()
                        }
                    }
                }
            })

            publishState()
            if (pendingPlayAfterInit) {
                pendingPlayAfterInit = false
                startPlayback()
            }
        }
    }

    private fun configureSpanishSpainVoice() {
        val engine = tts ?: return
        val localeEs = Locale("es", "ES")
        engine.language = localeEs

        val voices = try {
            engine.voices?.toList().orEmpty()
        } catch (e: Exception) {
            emptyList()
        }

        val spainVoices = voices.filter { v ->
            v.locale.language.equals("es", ignoreCase = true) &&
                v.locale.country.equals("ES", ignoreCase = true)
        }

        val bestVoice: Voice? = spainVoices
            .sortedWith(
                compareByDescending<Voice> { it.quality }
                    .thenBy { it.isNetworkConnectionRequired }
                    .thenByDescending { it.name.contains("local", ignoreCase = true) }
            )
            .firstOrNull()

        if (bestVoice != null) {
            engine.voice = bestVoice
            selectedVoiceLabel = "Español (España) · ${bestVoice.name.takeLast(14)}"
        } else {
            selectedVoiceLabel = "Español (España)"
        }

        engine.setSpeechRate(speechRate)
        engine.setPitch(1.0f)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_LOAD_BOOK -> {
                val bookId = intent.getStringExtra(EXTRA_BOOK_ID)
                if (bookId != null) {
                    loadBook(bookId)
                }
            }
            ACTION_TOGGLE_PLAY -> {
                if (isPlaying) pausePlayback() else startPlayback()
            }
            ACTION_PLAY -> startPlayback()
            ACTION_PAUSE -> pausePlayback()
            ACTION_NEXT -> nextSentence()
            ACTION_PREV -> prevSentence()
            ACTION_JUMP_TO -> {
                val index = intent.getIntExtra(EXTRA_INDEX, 0)
                jumpToSentence(index)
            }
            ACTION_SET_SPEED -> {
                val newSpeed = intent.getFloatExtra(EXTRA_SPEED, 1.0f).coerceIn(0.75f, 2.0f)
                speechRate = newSpeed
                repository.saveSpeed(speechRate)
                tts?.setSpeechRate(speechRate)
                publishState()
                if (isPlaying) {
                    speakCurrentSentence()
                }
            }
            ACTION_SET_TIMER -> {
                val mins = intent.getIntExtra(EXTRA_TIMER_MINUTES, 0)
                setSleepTimer(mins)
            }
            ACTION_STOP -> {
                pausePlayback()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun loadBook(bookId: String) {
        val meta = repository.getBookMeta(bookId) ?: return
        val loaded = repository.loadSentences(bookId)
        if (loaded.isEmpty()) return

        pausePlayback()
        currentBookId = meta.id
        currentBookTitle = meta.title
        sentences = loaded
        currentIndex = meta.currentIndex.coerceIn(0, sentences.lastIndex)
        repository.setLastBookId(meta.id)
        publishState()
    }

    private fun startPlayback() {
        if (sentences.isEmpty()) {
            val lastId = repository.getLastBookId()
            if (lastId != null) {
                loadBook(lastId)
            }
            if (sentences.isEmpty()) return
        }

        if (!isTtsReady) {
            pendingPlayAfterInit = true
            return
        }

        if (!requestAudioFocus()) return

        isPlaying = true
        acquireWakeLock()
        startForegroundWithNotification()
        speakCurrentSentence()
        publishState()
    }

    private fun pausePlayback() {
        isPlaying = false
        tts?.stop()
        saveCurrentProgress()
        releaseWakeLock()
        abandonAudioFocus()
        publishState()
        if (currentBookId != null) {
            updateNotification()
        }
    }

    private fun nextSentence() {
        if (sentences.isEmpty()) return
        if (currentIndex + 1 < sentences.size) {
            currentIndex++
            saveCurrentProgress()
            publishState()
            if (isPlaying) {
                speakCurrentSentence()
            } else {
                updateNotification()
            }
        }
    }

    private fun prevSentence() {
        if (sentences.isEmpty()) return
        if (currentIndex > 0) {
            currentIndex--
            saveCurrentProgress()
            publishState()
            if (isPlaying) {
                speakCurrentSentence()
            } else {
                updateNotification()
            }
        }
    }

    private fun jumpToSentence(index: Int) {
        if (sentences.isEmpty()) return
        currentIndex = index.coerceIn(0, sentences.lastIndex)
        saveCurrentProgress()
        publishState()
        if (isPlaying) {
            speakCurrentSentence()
        } else {
            startPlayback()
        }
    }

    private fun speakCurrentSentence() {
        val engine = tts ?: return
        if (sentences.isEmpty() || currentIndex !in sentences.indices) return

        val text = sentences[currentIndex]
        engine.setSpeechRate(speechRate)
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "utt_$currentIndex")
        publishState()
        updateNotification()
    }

    private fun setSleepTimer(minutes: Int) {
        mainHandler.removeCallbacks(sleepTimerRunnable)
        sleepTimerRemainingSec = minutes * 60
        if (sleepTimerRemainingSec > 0) {
            mainHandler.postDelayed(sleepTimerRunnable, 1000L)
        }
        publishState()
    }

    private fun saveCurrentProgress() {
        val id = currentBookId ?: return
        repository.updateProgress(id, currentIndex)
    }

    private fun publishState() {
        _playbackState.value = PlaybackState(
            bookId = currentBookId,
            bookTitle = currentBookTitle,
            currentIndex = currentIndex,
            totalSentences = sentences.size,
            isPlaying = isPlaying,
            speed = speechRate,
            voiceName = selectedVoiceLabel,
            sleepTimerRemainingSec = sleepTimerRemainingSec
        )
        updateMediaSessionState()
    }

    private fun updateMediaSessionState() {
        val state = if (isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED
        mediaSession.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY or
                        PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_PLAY_PAUSE or
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                        PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackStateCompat.ACTION_STOP
                )
                .setState(state, currentIndex.toLong(), speechRate)
                .build()
        )
        mediaSession.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentBookTitle)
                .putString(
                    MediaMetadataCompat.METADATA_KEY_ARTIST,
                    if (sentences.isNotEmpty()) "Frase ${currentIndex + 1} de ${sentences.size}" else "Lector Libros ES"
                )
                .build()
        )
    }

    private fun startForegroundWithNotification() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val contentPendingIntent = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val prevPending = serviceActionPendingIntent(ACTION_PREV, 1)
        val playPausePending = serviceActionPendingIntent(ACTION_TOGGLE_PLAY, 2)
        val nextPending = serviceActionPendingIntent(ACTION_NEXT, 3)

        val currentPreview = if (sentences.isNotEmpty() && currentIndex in sentences.indices) {
            sentences[currentIndex]
        } else {
            "Listo para leer"
        }

        val playPauseIcon = if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        val playPauseTitle = if (isPlaying) "Pausar" else "Reproducir"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_app_book)
            .setContentTitle(currentBookTitle)
            .setContentText(currentPreview)
            .setSubText(if (sentences.isNotEmpty()) "${currentIndex + 1}/${sentences.size}" else "")
            .setContentIntent(contentPendingIntent)
            .setOngoing(isPlaying)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(R.drawable.ic_prev, "Anterior", prevPending)
            .addAction(playPauseIcon, playPauseTitle, playPausePending)
            .addAction(R.drawable.ic_next, "Siguiente", nextPending)
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    private fun serviceActionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, TtsPlaybackService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Reproducción de Audiolibros",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Controles para escuchar libros con la pantalla apagada"
            setShowBadge(false)
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(channel)
    }

    private fun requestAudioFocus(): Boolean {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(audioFocusListener)
            .build()
        audioFocusRequest = req
        return audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
    }

    private fun acquireWakeLock() {
        wakeLock?.let {
            if (!it.isHeld) it.acquire(4 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(sleepTimerRunnable)
        saveCurrentProgress()
        tts?.stop()
        tts?.shutdown()
        mediaSession.release()
        releaseWakeLock()
        abandonAudioFocus()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
