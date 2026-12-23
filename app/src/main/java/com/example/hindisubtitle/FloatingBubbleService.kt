package com.example.hindisubtitle

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

class FloatingBubbleService : Service() {

    private lateinit var windowManager: WindowManager
    private var bubbleView: TextView? = null
    private var subtitleContainer: LinearLayout? = null
    private var subtitleText: TextView? = null

    private var isSubtitleVisible = true
    private var subtitleFontSp = 14f
    private var bubbleSizeIndex = 1 // 0 = छोटा, 1 = मीडियम, 2 = बड़ा
    private val bubbleSizesDp = intArrayOf(44, 56, 70)

    override fun onCreate() {
        super.onCreate()
        startInForeground()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        showSubtitleBar()
        showBubble()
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

    private fun startInForeground() {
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
        startForeground(1, notification)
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
            dp(320),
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
                ).apply {
                    marginStart = dp(4)
                }
                setOnClickListener { onClick() }
            }
        }

        val textView = TextView(this).apply {
            text = "यहाँ हिंदी सबटाइटल दिखेगा (ड्रैग और रीसाइज़ करें)"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, subtitleFontSp)
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }

        val smallerTextBtn = miniBtn("A-") {
            subtitleFontSp = (subtitleFontSp - 2f).coerceAtLeast(10f)
            textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, subtitleFontSp)
        }
        val biggerTextBtn = miniBtn("A+") {
            subtitleFontSp = (subtitleFontSp + 2f).coerceAtMost(28f)
            textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, subtitleFontSp)
        }
        val narrowerBtn = miniBtn("↔-") {
            params.width = (params.width - dp(40)).coerceAtLeast(dp(160))
            windowManager.updateViewLayout(container, params)
        }
        val widerBtn = miniBtn("↔+") {
            params.width = (params.width + dp(40)).coerceAtMost(resources.displayMetrics.widthPixels - dp(16))
            windowManager.updateViewLayout(container, params)
        }
        val hideBtn = miniBtn("✕") {
            isSubtitleVisible = false
            container.visibility = View.GONE
        }

        controls.addView(smallerTextBtn)
        controls.addView(biggerTextBtn)
        controls.addView(narrowerBtn)
        controls.addView(widerBtn)
        controls.addView(hideBtn)

        // पट्टी को पूरी स्क्रीन पर खींचने (drag) के लिए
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
        val sizePx = dp(bubbleSizesDp[bubbleSizeIndex])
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
        super.onDestroy()
        bubbleView?.let { windowManager.removeView(it) }
        subtitleContainer?.let { windowManager.removeView(it) }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
