package com.example.docreader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.media.app.NotificationCompat.MediaStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Locale

private val Context.progressDataStore by preferencesDataStore(name = "reading_progress")

class ReaderService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val CHANNEL_ID = "doc_reader_channel"
        const val NOTIFICATION_ID = 101
        const val ACTION_PLAY_PAUSE = "com.example.docreader.PLAY_PAUSE"
        const val ACTION_SKIP_BACK = "com.example.docreader.SKIP_BACK"
        const val ACTION_SKIP_FORWARD = "com.example.docreader.SKIP_FORWARD"
        private const val BASE_WORDS_PER_SECOND = 2.5f
        private val KEY_SELECTED_VOICE = stringPreferencesKey("selected_voice_name")
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var tts: TextToSpeech
    private lateinit var mediaSession: MediaSessionCompat

    private var currentDocId: String? = null
    private var chunks: List<String> = emptyList()
    private var currentIndex = 0
    private var isTtsReady = false

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying

    private val _speechRate = MutableStateFlow(1.0f)
    val speechRate: StateFlow<Float> = _speechRate

    private val _currentTitle = MutableStateFlow("No document loaded")
    val currentTitle: StateFlow<String> = _currentTitle

    private val _progressText = MutableStateFlow("")
    val progressText: StateFlow<String> = _progressText

    private val _availableVoices = MutableStateFlow<List<Voice>>(emptyList())
    val availableVoices: StateFlow<List<Voice>> = _availableVoices

    private val _selectedVoice = MutableStateFlow<Voice?>(null)
    val selectedVoice: StateFlow<Voice?> = _selectedVoice

    inner class LocalBinder : Binder() {
        fun getService(): ReaderService = this@ReaderService
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        tts = TextToSpeech(this, this)

        mediaSession = MediaSessionCompat(this, "DocReaderSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = play()
                override fun onPause() = pause()
                override fun onRewind() = skipSeconds(-15)
                override fun onFastForward() = skipSeconds(15)
                override fun onSkipToPrevious() = skipSeconds(-15)
                override fun onSkipToNext() = skipSeconds(15)
            })
            isActive = true
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale.US
            isTtsReady = true

            val installedVoices = tts.voices
                ?.filter { !it.isNetworkConnectionRequired }
                ?.sortedWith(compareBy({ it.locale.displayName }, { it.name }))
                .orEmpty()
            _availableVoices.value = installedVoices

            serviceScope.launch {
                val savedVoiceName = progressDataStore.data.first()[KEY_SELECTED_VOICE]
                val restored = installedVoices.find { it.name == savedVoiceName } ?: tts.voice
                if (restored != null) {
                    tts.voice = restored
                    _selectedVoice.value = restored
                }
            }

            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (_isPlaying.value) {
                        currentIndex++
                        if (currentIndex < chunks.size) {
                            saveProgress()
                            updateProgressText()
                            speakCurrentChunk()
                        } else {
                            currentIndex = 0
                            saveProgress()
                            updateProgressText()
                            pause()
                        }
                    }
                }
                override fun onError(utteranceId: String?) {}
            })
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_PAUSE -> if (_isPlaying.value) pause() else play()
            ACTION_SKIP_BACK -> skipSeconds(-15)
            ACTION_SKIP_FORWARD -> skipSeconds(15)
        }
        return START_NOT_STICKY
    }

    fun setVoice(voice: Voice) {
        if (!isTtsReady) return
        tts.voice = voice
        _selectedVoice.value = voice

        serviceScope.launch {
            progressDataStore.edit { prefs ->
                prefs[KEY_SELECTED_VOICE] = voice.name
            }
        }

        if (_isPlaying.value) {
            speakCurrentChunk()
        }
    }

    fun loadDocument(docId: String, title: String, textChunks: List<String>) {
        pause()
        currentDocId = docId
        _currentTitle.value = title
        chunks = textChunks

        serviceScope.launch {
            val savedIndex = progressDataStore.data.first()[intPreferencesKey(docId)] ?: 0
            currentIndex = savedIndex.coerceIn(0, (chunks.size - 1).coerceAtLeast(0))
            updateProgressText()
            updateMediaSessionMetadata()
        }
    }

    fun skipSeconds(seconds: Int) {
        if (chunks.isEmpty()) return

        val targetWords = (kotlin.math.abs(seconds) * BASE_WORDS_PER_SECOND * _speechRate.value)
            .toInt()
            .coerceAtLeast(10)

        var accumulatedWords = 0
        var newIndex = currentIndex

        if (seconds > 0) {
            while (newIndex < chunks.lastIndex && accumulatedWords < targetWords) {
                accumulatedWords += chunks[newIndex].split(Regex("\\s+")).size
                newIndex++
            }
        } else {
            while (newIndex > 0 && accumulatedWords < targetWords) {
                newIndex--
                accumulatedWords += chunks[newIndex].split(Regex("\\s+")).size
            }
        }

        currentIndex = newIndex
        saveProgress()
        updateProgressText()

        if (_isPlaying.value) {
            speakCurrentChunk()
        } else {
            refreshNotification()
        }
    }

    fun setSpeed(rate: Float) {
        val clamped = rate.coerceIn(0.5f, 3.0f)
        _speechRate.value = clamped
        if (isTtsReady) {
            tts.setSpeechRate(clamped)
            if (_isPlaying.value) {
                speakCurrentChunk()
                refreshNotification()
            }
        }
    }

    fun play() {
        if (!isTtsReady || chunks.isEmpty()) return
        _isPlaying.value = true
        updatePlaybackState(PlaybackStateCompat.STATE_PLAYING)
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), serviceType)
        speakCurrentChunk()
    }

    fun pause() {
        _isPlaying.value = false
        if (isTtsReady) tts.stop()
        saveProgress()
        updatePlaybackState(PlaybackStateCompat.STATE_PAUSED)
        if (chunks.isNotEmpty()) {
            refreshNotification()
        }
    }

    private fun saveProgress() {
        val docId = currentDocId ?: return
        val indexToSave = currentIndex
        serviceScope.launch {
            progressDataStore.edit { prefs ->
                prefs[intPreferencesKey(docId)] = indexToSave
            }
        }
    }

    private fun updateProgressText() {
        if (chunks.isEmpty()) {
            _progressText.value = ""
        } else {
            val percent = ((currentIndex.toFloat() / chunks.size) * 100).toInt()
            _progressText.value = "Section ${currentIndex + 1} of ${chunks.size} ($percent%)"
        }
    }

    private fun speakCurrentChunk() {
        if (currentIndex in chunks.indices) {
            tts.setSpeechRate(_speechRate.value)
            tts.speak(chunks[currentIndex], TextToSpeech.QUEUE_FLUSH, null, "chunk_$currentIndex")
        }
    }

    private fun updateMediaSessionMetadata() {
        mediaSession.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, _currentTitle.value)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "DocReader")
                .build()
        )
    }

    private fun updatePlaybackState(state: Int) {
        val actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_REWIND or
            PlaybackStateCompat.ACTION_FAST_FORWARD or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT

        val playbackState = PlaybackStateCompat.Builder()
            .setActions(actions)
            .setState(state, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, _speechRate.value)
            .build()
        mediaSession.setPlaybackState(playbackState)
    }

    private fun refreshNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun pendingServiceAction(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, ReaderService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun buildNotification(): Notification {
        val playPauseIcon = if (_isPlaying.value) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val playPauseLabel = if (_isPlaying.value) "Pause" else "Play"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(_currentTitle.value)
            .setContentText("Speed: ${"%.1f".format(_speechRate.value)}x • ${_progressText.value}")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.ic_media_rew, "-15s", pendingServiceAction(ACTION_SKIP_BACK, 1))
            .addAction(playPauseIcon, playPauseLabel, pendingServiceAction(ACTION_PLAY_PAUSE, 2))
            .addAction(android.R.drawable.ic_media_ff, "+15s", pendingServiceAction(ACTION_SKIP_FORWARD, 3))
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .setOngoing(_isPlaying.value)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Document Reader Playback", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        saveProgress()
        tts.stop()
        tts.shutdown()
        mediaSession.release()
        serviceScope.cancel()
        super.onDestroy()
    }
}
