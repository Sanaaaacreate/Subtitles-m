package com.example.hindisubtitle

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt

class FloatingBubbleService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA_INTENT = "data_intent"
    }

    private lateinit var windowManager: WindowManager
    private var bubbleView: TextView? = null
    private var subtitleContainer: LinearLayout? = null
    private var subtitleText: TextView? = null
    private var translateBtn: Button? = null

    private var isSubtitleVisible = true
    private var isOcrRunning = false
    private var subtitleFontSp = 14f
    private var barWidthDp = 320

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val languageIdentifier = LanguageIdentification.getClient()
    private val translators = HashMap<String, Translator>()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val busy = AtomicBoolean(false)
    private var lastSourceText = ""

    private val ocrRunnable = object : Runnable {
        override fun run() {
            if (isOcrRunning) {
                captureAndTranslateOnce()
                mainHandler.postDelayed(this, 2400L)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        showSubtitleBar()
        showBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val code = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_DATA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_DATA_INTENT)
        }

        startInForeground(hasProjection = (code == Activity.RESULT_OK && data != null))
        if (code == Activity.RESULT_OK && data != null) {
            setupMediaProjection(code, data)
        }
        return START_STICKY
    }

    private fun startInForeground(hasProjection: Boolean) {
        val channelId = "overlay_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Hindi Subtitle Overlay",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification: Notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
                .setContentTitle("Hindi Subtitle चालू है")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("Hindi Subtitle चालू है")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasProjection) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, notification)
        }
    }

    private fun setupMediaProjection(resultCode: Int, data: Intent) {
        val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection?.stop()
        mediaProjection = mgr.getMediaProjection(resultCode, data)

        val metrics = resources.displayMetrics
        val width = (metrics.widthPixels / 2).coerceAtLeast(360)
        val height = (metrics.heightPixels / 2).coerceAtLeast(640)
        val density = metrics.densityDpi

        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "SubtitleCapture",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            null
        )
    }

    private fun translateAnyToHindi(text: String, onDone: (String) -> Unit) {
        languageIdentifier.identifyLanguage(text)
            .addOnSuccessListener { langTag ->
                if (langTag == "und" || langTag == "hi") {
                    onDone(text)
                    return@addOnSuccessListener
                }
                val mlKitLang = TranslateLanguage.fromLanguageTag(langTag)
                if (mlKitLang == null) {
                    onDone("[$langTag] $text")
                    return@addOnSuccessListener
                }

                val translator = translators.getOrPut(mlKitLang) {
                    val options = TranslatorOptions.Builder()
                        .setSourceLanguage(mlKitLang)
                        .setTargetLanguage(TranslateLanguage.HINDI)
                        .build()
                    Translation.getClient(options)
                }

                translator.downloadModelIfNeeded(DownloadConditions.Builder().build())
                    .addOnSuccessListener {
                        translator.translate(text)
                            .addOnSuccessListener { translated ->
                                onDone(translated.ifBlank { text })
                            }
                            .addOnFailureListener { onDone(text) }
                    }
                    .addOnFailureListener { onDone("[$langTag] $text") }
            }
            .addOnFailureListener { onDone(text) }
    }

    private fun captureAndTranslateOnce() {
        val reader = imageReader ?: return
        if (!busy.compareAndSet(false, true)) return

        val image = reader.acquireLatestImage()
        if (image == null) {
            busy.set(false)
            return
        }

        try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width

            val rawBitmap = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            rawBitmap.copyPixelsFromBuffer(buffer)
            val bitmap = Bitmap.createBitmap(rawBitmap, 0, 0, image.width, image.height)
            rawBitmap.recycle()
            image.close()

            val cropY = (bitmap.height * 0.55f).toInt().coerceAtLeast(0)
            val cropH = (bitmap.height * 0.32f).toInt().coerceAtLeast(1).coerceAtMost(bitmap.height - cropY)
            val cropped = Bitmap.createBitmap(bitmap, 0, cropY, bitmap.width, cropH)
            bitmap.recycle()

            val inputImage = InputImage.fromBitmap(cropped, 0)
            recognizer.process(inputImage)
                .addOnSuccessListener { visionText ->
                    cropped.recycle()
                    val detected = visionText.text.trim().replace("\n", " ")
                    if (detected.isBlank() || detected == lastSourceText) {
                        busy.set(false)
                        return@addOnSuccessListener
                    }
                    lastSourceText = detected

                    translateAnyToHindi(detected) { hindi ->
                        subtitleText?.text = hindi
                        busy.set(false)
                    }
                }
                .addOnFailureListener {
                    cropped.recycle()
                    busy.set(false)
                }
        } catch (_: Exception) {
            try { image.close() } catch (_: Exception) {}
            busy.set(false)
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).roundToInt()
    }

    private fun overlayType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun makeCircleBubbleDrawable(): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#E6111111"))
            setStroke(dp(2), Color.parseColor("#66FFFFFF"))
        }
    }

    private fun makeBarDrawable(): GradientDrawable {
        return GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(Color.parseColor("#D9000000"))
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showSubtitleBar() {
        val params = WindowManager.LayoutParams(
            dp(barWidthDp),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(20)
            y = dp(520)
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = makeBarDrawable()
            setPadding(dp(10), dp(6), dp(10), dp(8))
        }

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }

        fun miniBtn(label: String, onClick: () -> Unit): Button {
            return Button(this).apply {
                text = label
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#33FFFFFF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                minimumWidth = 0
                minWidth = 0
                minimumHeight = 0
                minHeight = 0
                setPadding(dp(8), dp(2), dp(8), dp(2))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(4) }
                setOnClickListener { onClick() }
            }
        }

        val textView = TextView(this).apply {
            text = "अनुवाद बटन दबाएं (ऑटो भाषा → हिंदी)"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, subtitleFontSp)
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }

        val toggleOcr = miniBtn("अनुवाद") {
            isOcrRunning = !isOcrRunning
            translateBtn?.text = if (isOcrRunning) "रोकें" else "अनुवाद"
            mainHandler.removeCallbacks(ocrRunnable)
            if (isOcrRunning) {
                mainHandler.post(ocrRunnable)
            }
        }
        translateBtn = toggleOcr

        val smallerTextBtn = miniBtn("A-") {
            subtitleFontSp = (subtitleFontSp - 2f).coerceAtLeast(10f)
            textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, subtitleFontSp)
        }
        val biggerTextBtn = miniBtn("A+") {
            subtitleFontSp = (subtitleFontSp + 2f).coerceAtMost(28f)
            textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, subtitleFontSp)
        }
        val narrowerBtn = miniBtn("↔-") {
            barWidthDp = (barWidthDp - 40).coerceAtLeast(180)
            params.width = dp(barWidthDp)
            windowManager.updateViewLayout(container, params)
        }
        val widerBtn = miniBtn("↔+") {
            val maxDp = (resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt() - 16
            barWidthDp = (barWidthDp + 40).coerceAtMost(maxDp.coerceAtLeast(220))
            params.width = dp(barWidthDp)
            windowManager.updateViewLayout(container, params)
        }
        val hideBtn = miniBtn("✕") {
            isSubtitleVisible = false
            container.visibility = View.GONE
        }

        controls.addView(toggleOcr)
        controls.addView(smallerTextBtn)
        controls.addView(biggerTextBtn)
        controls.addView(narrowerBtn)
        controls.addView(widerBtn)
        controls.addView(hideBtn)

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        controls.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = (initialX + (event.rawX - touchX)).roundToInt().coerceAtLeast(0)
                    params.y = (initialY + (event.rawY - touchY)).roundToInt().coerceAtLeast(0)
                    windowManager.updateViewLayout(container, params)
                    true
                }
                else -> false
            }
        }

        container.addView(controls)
        container.addView(textView)

        subtitleContainer = container
        subtitleText = textView
        windowManager.addView(container, params)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        val sizePx = dp(56)
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - sizePx - dp(16)
            y = dp(220)
        }

        val bubble = TextView(this).apply {
            text = "हि"
            setTextColor(Color.WHITE)
            background = makeCircleBubbleDrawable()
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
        }

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        bubble.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    params.x = (initialX + dx).roundToInt().coerceAtLeast(0)
                    params.y = (initialY + dy).roundToInt().coerceAtLeast(0)
                    windowManager.updateViewLayout(bubble, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        isSubtitleVisible = !isSubtitleVisible
                        subtitleContainer?.visibility = if (isSubtitleVisible) View.VISIBLE else View.GONE
                    }
                    true
                }
                else -> false
            }
        }

        bubbleView = bubble
        windowManager.addView(bubble, params)
    }

    override fun onDestroy() {
        isOcrRunning = false
        mainHandler.removeCallbacks(ocrRunnable)
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        translators.values.forEach { it.close() }
        languageIdentifier.close()
        recognizer.close()
        super.onDestroy()
        bubbleView?.let { windowManager.removeView(it) }
        subtitleContainer?.let { windowManager.removeView(it) }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
