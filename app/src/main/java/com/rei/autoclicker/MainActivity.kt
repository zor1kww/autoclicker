package com.rei.autoclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.*
import android.view.accessibility.AccessibilityEvent
import android.widget.*
import kotlin.math.max
import kotlin.math.min

class ClickerService : AccessibilityService() {

    companion object {
        private const val CH_ID = "clicker_fgs"
        private const val NOTIF_ID = 1
        private const val MIN_CPS = 1
        private const val MAX_CPS = 30
        private const val TARGET_VIEW_SIZE = 52 // px, размер красного маркера
    }

    private lateinit var wm: WindowManager
    private lateinit var panelView: View
    private lateinit var targetView: View
    private lateinit var panelParams: WindowManager.LayoutParams
    private lateinit var targetParams: WindowManager.LayoutParams

    // Отдельный поток для планировщика кликов — UI-поток свободен,
    // поэтому камера и остальной экран не фризят.
    private val clickThread = HandlerThread("click-loop").apply { start() }
    private val clickHandler = Handler(clickThread.looper)
    private val uiHandler = Handler(Looper.getMainLooper())

    @Volatile private var running = false
    @Volatile private var cps = 15
    @Volatile private var clickX = 0f
    @Volatile private var clickY = 0f

    private lateinit var toggleButton: TextView
    private lateinit var cpsLabel: TextView

    private val clickLoop = object : Runnable {
        override fun run() {
            if (!running) return
            dispatchClick(clickX, clickY)
            val interval = max(1L, (1000.0 / cps).toLong())
            clickHandler.postDelayed(this, interval)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        startForegroundNotification()
        buildTargetMarker()
        buildPanel()
    }

    // ---------- Уведомление FGS ----------
    private fun startForegroundNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CH_ID, "AutoClicker",
                NotificationManager.IMPORTANCE_LOW)
            nm.createNotificationChannel(ch)
        }
        val notif: Notification = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            Notification.Builder(this, CH_ID) else @Suppress("DEPRECATION") Notification.Builder(this))
            .setContentTitle("AutoClicker")
            .setContentText("Сервис запущен")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()
        startForeground(NOTIF_ID, notif)
    }

    // ---------- Красный маркер цели ----------
    private fun buildTargetMarker() {
        val marker = object : View(this) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FF3B30")
                style = Paint.Style.STROKE
                strokeWidth = 5f
            }
            private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#66FF3B30")
                style = Paint.Style.FILL
            }
            override fun onDraw(canvas: Canvas) {
                val cx = width / 2f; val cy = height / 2f
                canvas.drawCircle(cx, cy, width / 2f - 3f, fill)
                canvas.drawCircle(cx, cy, width / 2f - 3f, paint)
                canvas.drawLine(cx - 10f, cy, cx + 10f, cy, paint)
                canvas.drawLine(cx, cy - 10f, cx, cy + 10f, paint)
            }
        }

        targetParams = WindowManager.LayoutParams(
            TARGET_VIEW_SIZE, TARGET_VIEW_SIZE,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    or WindowManager.LayoutParams.FLAG_SPLIT_TOUCH
                    or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 500
            y = 700
        }

        marker.setOnTouchListener(object : View.OnTouchListener {
            private var dx = 0f; private var dy = 0f
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        dx = e.rawX - targetParams.x
                        dy = e.rawY - targetParams.y
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        targetParams.x = (e.rawX - dx).toInt()
                        targetParams.y = (e.rawY - dy).toInt()
                        wm.updateViewLayout(v, targetParams)
                        clickX = targetParams.x + TARGET_VIEW_SIZE / 2f
                        clickY = targetParams.y + TARGET_VIEW_SIZE / 2f
                        return true
                    }
                }
                return false
            }
        })

        wm.addView(marker, targetParams)
        targetView = marker
        clickX = targetParams.x + TARGET_VIEW_SIZE / 2f
        clickY = targetParams.y + TARGET_VIEW_SIZE / 2f
    }

    // ---------- Панель управления ----------
    @SuppressLint("ClickableViewAccessibility")
    private fun buildPanel() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#E6101010"))
            setPadding(24, 16, 24, 16)
            gravity = Gravity.CENTER_VERTICAL
        }

        toggleButton = TextView(this).apply {
            text = "▶"
            textSize = 22f
            setTextColor(Color.WHITE)
            setPadding(24, 8, 24, 8)
            setBackgroundColor(Color.parseColor("#2E7D32"))
            setOnClickListener { toggleRunning() }
        }

        cpsLabel = TextView(this).apply {
            text = "${cps} CPS"
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(24, 8, 12, 8)
        }

        val slider = SeekBar(this).apply {
            max = MAX_CPS - MIN_CPS
            progress = cps - MIN_CPS
            layoutParams = LinearLayout.LayoutParams(360, LinearLayout.LayoutParams.WRAP_CONTENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    cps = MIN_CPS + p
                    cpsLabel.text = "$cps CPS"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }

        panel.addView(toggleButton)
        panel.addView(cpsLabel)
        panel.addView(slider)

        panelParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    or WindowManager.LayoutParams.FLAG_SPLIT_TOUCH
                    or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 60
            y = 180
        }

        // Перетаскивание панели: только если потянули за «шапку» — за саму кнопку
        // работает обычный клик, за слайдер — обычный seek.
        var dragging = false
        var dragDx = 0f; var dragDy = 0f
        var downX = 0f; var downY = 0f
        panel.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    dragDx = e.rawX - panelParams.x
                    dragDy = e.rawY - panelParams.y
                    dragging = false
                    // Не перехватываем, пусть дочерние виджеты работают
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val moved = max(
                        kotlin.math.abs(e.rawX - downX),
                        kotlin.math.abs(e.rawY - downY)
                    )
                    if (!dragging && moved > 12f) {
                        // Потянули за левый «хват» (область кнопки) — двигаем панель.
                        // Иначе отдаём событие виджету.
                        val handleZone = e.rawX < panelParams.x + 140
                        if (handleZone) dragging = true
                    }
                    if (dragging) {
                        panelParams.x = (e.rawX - dragDx).toInt()
                        panelParams.y = (e.rawY - dragDy).toInt()
                        wm.updateViewLayout(panel, panelParams)
                        true
                    } else false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    false
                }
                else -> false
            }
        }

        wm.addView(panel, panelParams)
        panelView = panel
    }

    private fun toggleRunning() {
        running = !running
        if (running) {
            toggleButton.text = "■"
            toggleButton.setBackgroundColor(Color.parseColor("#C62828"))
            clickHandler.post(clickLoop)
        } else {
            toggleButton.text = "▶"
            toggleButton.setBackgroundColor(Color.parseColor("#2E7D32"))
            clickHandler.removeCallbacks(clickLoop)
        }
    }

    private fun dispatchClick(x: Float, y: Float) {
        if (x <= 0f || y <= 0f) return
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 1))
            .build()
        dispatchGesture(gesture, null, null)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { stopSelf() }

    override fun onDestroy() {
        running = false
        clickHandler.removeCallbacks(clickLoop)
        clickThread.quitSafely()
        runCatching { wm.removeView(panelView) }
        runCatching { wm.removeView(targetView) }
        super.onDestroy()
    }
}
