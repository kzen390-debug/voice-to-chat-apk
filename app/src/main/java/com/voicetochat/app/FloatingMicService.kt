package com.voicetochat.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.util.Locale

class FloatingMicService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val CHANNEL_ID = "voicetochat_overlay"
        const val NOTIFICATION_ID = 1001
        @Volatile
        var isRunning = false
            private set
    }

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: View
    private lateinit var btnMic: ImageButton
    private lateinit var tvTranscript: TextView
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var isSpeakingReply = false
    private var pendingUtterances = 0
    private var replyStreamFinished = false
    private var wantListening = false
    private var isListening = false

    private var bridgeTurnCount = 0
    private var pendingBridgeReply: String? = null
    private var pendingBridgeFromPkg: String? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        tts = TextToSpeech(this, this)
        setupOverlay()

        ChatAutoSendAccessibilityService.replyChunkListener = { chunk, isFirst ->
            mainHandler.post {
                speakChunk(chunk, isFirst)
            }
        }

        ChatAutoSendAccessibilityService.replyCompleteListener = { fullReply, sourcePkg ->
            mainHandler.post {
                replyStreamFinished = true
                if (Prefs.isBridgeMode(this) && fullReply.isNotEmpty()) {
                    pendingBridgeReply = fullReply
                    pendingBridgeFromPkg = sourcePkg
                }
                checkIfReplyFinished()
            }
        }

        ChatAutoSendAccessibilityService.statusListener = { status ->
            mainHandler.post {
                tvTranscript.text = status
                tvTranscript.visibility = View.VISIBLE
            }
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true
            tts?.setSpeechRate(1.15f)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    mainHandler.post {
                        isSpeakingReply = true
                        pauseRecognizerForTts()
                        tvTranscript.text = "Speaking reply..."
                        tvTranscript.visibility = View.VISIBLE
                    }
                }

                override fun onDone(utteranceId: String?) {
                    mainHandler.post {
                        pendingUtterances = (pendingUtterances - 1).coerceAtLeast(0)
                        checkIfReplyFinished()
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    mainHandler.post {
                        pendingUtterances = (pendingUtterances - 1).coerceAtLeast(0)
                        checkIfReplyFinished()
                    }
                }
            })
        }
    }

    private fun checkIfReplyFinished() {
        if (!replyStreamFinished || pendingUtterances > 0) return

        isSpeakingReply = false
        val relayText = pendingBridgeReply
        val fromPkg = pendingBridgeFromPkg
        pendingBridgeReply = null
        pendingBridgeFromPkg = null

        if (Prefs.isBridgeMode(this) && !relayText.isNullOrEmpty() && !fromPkg.isNullOrEmpty()) {
            val maxTurns = Prefs.getBridgeMaxTurns(this)
            if (bridgeTurnCount < maxTurns) {
                bridgeTurnCount++
                val service = ChatAutoSendAccessibilityService.instance
                if (service != null) {
                    val ok = service.relayToOtherApp(relayText, fromPkg)
                    if (ok) return
                }
            } else {
                Toast.makeText(this, "Bridge finished ($maxTurns turns)", Toast.LENGTH_SHORT).show()
                bridgeTurnCount = 0
            }
        }

        tvTranscript.visibility = View.GONE
        if (wantListening && Prefs.isContinuous(this)) {
            startListening()
        }
    }

    private fun speakChunk(text: String, isFirst: Boolean) {
        val shouldSpeak = if (Prefs.isBridgeMode(this)) Prefs.isBridgeSpeak(this) else Prefs.isReadReplies(this)
        if (!ttsReady || !shouldSpeak) return
        if (isFirst) {
            val langTag = Prefs.getLanguage(this)
            tts?.language = Locale.forLanguageTag(langTag)
            pauseRecognizerForTts()
            replyStreamFinished = false
            pendingUtterances = 0
        }

        isSpeakingReply = true
        pendingUtterances++
        tvTranscript.text = "Speaking reply..."
        tvTranscript.visibility = View.VISIBLE

        val queueMode = if (isFirst) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val utteranceId = "reply_${System.currentTimeMillis()}_$pendingUtterances"
        tts?.speak(text, queueMode, null, utteranceId)
    }

    private fun stopSpeaking() {
        isSpeakingReply = false
        pendingUtterances = 0
        replyStreamFinished = true
        pendingBridgeReply = null
        pendingBridgeFromPkg = null
        tts?.stop()
        tvTranscript.visibility = View.GONE
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "VoiceToChat Floating Mic",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("VoiceToChat Active")
            .setContentText("Tap the floating mic bubble in Gemini or ChatGPT.")
            .setSmallIcon(R.drawable.ic_mic_launcher)
            .setOngoing(true)
            .build()
    }

    private fun setupOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        overlayView = LayoutInflater.from(this).inflate(R.layout.overlay_floating_mic, null)
        btnMic = overlayView.findViewById(R.id.btnFloatingMic)
        tvTranscript = overlayView.findViewById(R.id.tvLiveTranscript)

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 24
            y = 300
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false

        btnMic.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (initialTouchX - event.rawX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (kotlin.math.abs(dx) > 10 || kotlin.math.abs(dy) > 10) {
                        moved = true
                    }
                    params.x = initialX + dx
                    params.y = initialY + dy
                    windowManager.updateViewLayout(overlayView, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        toggleListening()
                    }
                    true
                }
                else -> false
            }
        }

        windowManager.addView(overlayView, params)
    }

    private fun toggleListening() {
        if (isSpeakingReply || pendingBridgeReply != null) {
            stopSpeaking()
            bridgeTurnCount = 0
            ChatAutoSendAccessibilityService.instance?.stopReplyMonitoring()
            wantListening = true
            startListening()
            return
        }
        if (wantListening || isListening) {
            bridgeTurnCount = 0
            stopListening()
        } else {
            bridgeTurnCount = 0
            wantListening = true
            startListening()
        }
    }

    private fun pauseRecognizerForTts() {
        isListening = false
        speechRecognizer?.stopListening()
        speechRecognizer?.destroy()
        speechRecognizer = null
        btnMic.setBackgroundResource(R.drawable.bg_floating_mic_idle)
    }

    private fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "Speech recognition not available on this device", Toast.LENGTH_SHORT).show()
            return
        }
        if (isSpeakingReply) return

        mainHandler.post {
            speechRecognizer?.destroy()
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
            speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListening = true
                    btnMic.setBackgroundResource(R.drawable.bg_floating_mic_active)
                    tvTranscript.text = "Listening..."
                    tvTranscript.visibility = View.VISIBLE
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    tvTranscript.text = "Sending..."
                }

                override fun onError(error: Int) {
                    isListening = false
                    if (wantListening && !isSpeakingReply && Prefs.isContinuous(this@FloatingMicService) &&
                        (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                    ) {
                        restartListeningSoon()
                    } else if (!isSpeakingReply) {
                        wantListening = false
                        btnMic.setBackgroundResource(R.drawable.bg_floating_mic_idle)
                        tvTranscript.visibility = View.GONE
                    }
                }

                override fun onResults(results: Bundle?) {
                    isListening = false
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val spokenText = matches?.firstOrNull()?.trim().orEmpty()

                    if (spokenText.isNotEmpty()) {
                        tvTranscript.text = spokenText
                        val service = ChatAutoSendAccessibilityService.instance
                        if (service != null) {
                            bridgeTurnCount = 0
                            val ok = service.insertTextAndSend(
                                spokenText,
                                Prefs.isAutoSend(this@FloatingMicService)
                            )
                            if (!ok) {
                                Toast.makeText(
                                    this@FloatingMicService,
                                    "Tap inside a chat box first",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        } else {
                            Toast.makeText(
                                this@FloatingMicService,
                                "Enable VoiceToChat Accessibility Service",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }

                    val waitReply = Prefs.isReadReplies(this@FloatingMicService) || Prefs.isBridgeMode(this@FloatingMicService)
                    if (wantListening && Prefs.isContinuous(this@FloatingMicService) && !waitReply) {
                        restartListeningSoon()
                    } else if (!waitReply) {
                        stopListening()
                    } else {
                        replyStreamFinished = false
                        btnMic.setBackgroundResource(R.drawable.bg_floating_mic_idle)
                        tvTranscript.text = "Waiting for reply..."
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (partial.isNotEmpty()) {
                        tvTranscript.text = partial
                        tvTranscript.visibility = View.VISIBLE
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Prefs.getLanguage(this@FloatingMicService))
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 600L)
            }
            speechRecognizer?.startListening(intent)
        }
    }

    private fun restartListeningSoon() {
        mainHandler.postDelayed({
            if (wantListening && !isSpeakingReply) {
                startListening()
            }
        }, 250)
    }

    private fun stopListening() {
        wantListening = false
        isListening = false
        bridgeTurnCount = 0
        ChatAutoSendAccessibilityService.instance?.stopReplyMonitoring()
        mainHandler.post {
            speechRecognizer?.stopListening()
            speechRecognizer?.destroy()
            speechRecognizer = null
            btnMic.setBackgroundResource(R.drawable.bg_floating_mic_idle)
            tvTranscript.visibility = View.GONE
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        ChatAutoSendAccessibilityService.replyChunkListener = null
        ChatAutoSendAccessibilityService.replyCompleteListener = null
        ChatAutoSendAccessibilityService.statusListener = null
        stopListening()
        stopSpeaking()
        tts?.shutdown()
        if (::overlayView.isInitialized) {
            windowManager.removeView(overlayView)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
