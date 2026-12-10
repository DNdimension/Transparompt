package com.example.transparompt

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.edit
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Draws the transparent, draggable teleprompter on top of other apps and
 * scrolls its text either automatically or by touch.
 */
class TeleprompterService : Service() {

    companion object {
        const val ACTION_SHOW = "com.example.transparompt.action.SHOW"
        const val ACTION_STOP = "com.example.transparompt.action.STOP"
        const val ACTION_STATE_CHANGED = "com.example.transparompt.action.STATE_CHANGED"

        private const val CHANNEL_ID = "teleprompter"
        private const val NOTIFICATION_ID = 41

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private lateinit var windowManager: WindowManager
    private lateinit var prefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())

    private var overlay: View? = null
    private var rootView: LinearLayout? = null
    private var scrollView: ScrollView? = null
    private var textView: TextView? = null
    private var playButton: ImageButton? = null
    private var params: WindowManager.LayoutParams? = null

    private var editWindow: View? = null

    private var isPlaying = false
    private var pausedByTouch = false
    private var userTouching = false
    private var resumeAfterEdit = false
    private var scrollAccumulator = 0f
    private var lastTick = 0L
    private var bgOpacity = AppSettings.DEFAULT_BG_OPACITY

    private val prefListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when (key) {
                AppSettings.KEY_FONT_SIZE,
                AppSettings.KEY_TEXT_COLOR,
                AppSettings.KEY_BG_OPACITY,
                AppSettings.KEY_MIRROR,
                -> applyStyle()

                AppSettings.KEY_SPEED -> updatePlayButtonState()
            }
        }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        prefs = AppSettings.prefs(this)
        createNotificationChannel()
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            closeOverlay()
            return START_NOT_STICKY
        }

        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                } else {
                    0
                },
            )
        } catch (_: Exception) {
            Toast.makeText(this, R.string.error_overlay_failed, Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, R.string.error_no_overlay, Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }

        showOverlay()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val layoutParams = params ?: return
        val metrics = resources.displayMetrics

        val width = (metrics.widthPixels * 0.92f).roundToInt()
            .coerceAtMost((metrics.widthPixels - dp(16)).coerceAtLeast(dp(200)))
            .coerceAtLeast(dp(200))
        val maxHeight = (metrics.heightPixels - dp(96)).coerceAtLeast(dp(220))
        val height = (metrics.heightPixels * 0.52f).roundToInt()
            .coerceIn(dp(220), maxHeight)

        layoutParams.width = width
        layoutParams.height = height
        layoutParams.x = layoutParams.x.coerceIn(0, (metrics.widthPixels - width).coerceAtLeast(0))
        layoutParams.y = layoutParams.y.coerceIn(0, (metrics.heightPixels - height).coerceAtLeast(0))

        overlay?.let { view ->
            runCatching { windowManager.updateViewLayout(view, layoutParams) }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (this::prefs.isInitialized) {
            prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        }
        resumeAfterEdit = false
        closeEditor(resume = false)
        overlay?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        overlay = null
        isRunning = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        sendState()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- overlay

    private fun showOverlay() {
        if (overlay != null) {
            syncContent()
            scrollView?.post {
                if (prefs.getInt(AppSettings.KEY_SPEED, AppSettings.DEFAULT_SPEED) > 0) {
                    setPlaying(true)
                }
            }
            return
        }

        val metrics = resources.displayMetrics
        val width = (metrics.widthPixels * 0.92f).roundToInt()
            .coerceAtMost((metrics.widthPixels - dp(16)).coerceAtLeast(dp(200)))
            .coerceAtLeast(dp(200))
        val maxHeight = (metrics.heightPixels - dp(96)).coerceAtLeast(dp(220))
        val height = (metrics.heightPixels * 0.52f).roundToInt()
            .coerceIn(dp(220), maxHeight)

        val view = createOverlayView()
        val layoutParams = WindowManager.LayoutParams(
            width,
            height,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt(AppSettings.KEY_POS_X, (metrics.widthPixels - width) / 2)
                .coerceIn(0, (metrics.widthPixels - width).coerceAtLeast(0))
            y = prefs.getInt(AppSettings.KEY_POS_Y, dp(72))
                .coerceIn(0, (metrics.heightPixels - height).coerceAtLeast(0))
        }

        try {
            windowManager.addView(view, layoutParams)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.error_overlay_failed, Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }

        overlay = view
        params = layoutParams
        isRunning = true
        applyStyle()
        syncContent()
        sendState()

        scrollView?.post {
            if (prefs.getInt(AppSettings.KEY_SPEED, AppSettings.DEFAULT_SPEED) > 0) {
                setPlaying(true)
            }
        }
    }

    private fun createOverlayView(): View {
        bgOpacity = prefs.getInt(AppSettings.KEY_BG_OPACITY, AppSettings.DEFAULT_BG_OPACITY)
            .coerceIn(0, 90)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = overlayBackground(bgOpacity)
            elevation = dp(10).toFloat()
        }
        rootView = root

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }

        val handle = ImageView(this).apply {
            setImageResource(R.drawable.ic_drag)
            imageTintList = ColorStateList.valueOf(0xB3FFFFFF.toInt())
            contentDescription = getString(R.string.overlay_drag)
            background = ripple()
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        }
        attachDrag(handle)
        toolbar.addView(handle)

        toolbar.addView(
            View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            },
        )

        val play = iconButton(R.drawable.ic_play, R.string.overlay_play) { togglePlay() }
        playButton = play
        val edit = iconButton(R.drawable.ic_edit, R.string.overlay_edit) { showEditor() }
        val close = iconButton(R.drawable.ic_close, R.string.overlay_close) { closeOverlay() }

        toolbar.addView(play)
        toolbar.addView(edit)
        toolbar.addView(close)
        root.addView(toolbar)

        root.addView(
            View(this).apply {
                setBackgroundColor(0x1AFFFFFF)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(1),
                )
            },
        )

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(26))
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_ALWAYS
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        scrollView = scroll

        val body = TextView(this).apply {
            setPadding(dp(20), dp(12), dp(20), dp(26))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, AppSettings.DEFAULT_FONT_SIZE.toFloat())
            setTextColor(Color.WHITE)
            setLineSpacing(dp(4).toFloat(), 1.25f)
            includeFontPadding = false
            letterSpacing = 0.02f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            gravity = Gravity.START
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        textView = body
        scroll.addView(body)

        scroll.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    userTouching = true
                    if (isPlaying) {
                        pausedByTouch = true
                        setPlaying(false)
                    }
                }

                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL,
                -> {
                    userTouching = false
                    if (pausedByTouch) {
                        pausedByTouch = false
                        handler.removeCallbacks(resumeAfterTouch)
                        handler.postDelayed(resumeAfterTouch, 1200L)
                    }
                }
            }
            false
        }

        root.addView(scroll)
        return root
    }

    private fun attachDrag(view: View) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var startX = 0
        var startY = 0
        var downX = 0f
        var downY = 0f
        var dragging = false

        view.setOnTouchListener { _, event ->
            val layoutParams = params ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = layoutParams.x
                    startY = layoutParams.y
                    downX = event.rawX
                    downY = event.rawY
                    dragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        val metrics = resources.displayMetrics
                        layoutParams.x = (startX + dx).coerceIn(
                            0,
                            (metrics.widthPixels - layoutParams.width).coerceAtLeast(0),
                        )
                        layoutParams.y = (startY + dy).coerceIn(
                            0,
                            (metrics.heightPixels - layoutParams.height).coerceAtLeast(0),
                        )
                        overlay?.let { root ->
                            runCatching { windowManager.updateViewLayout(root, layoutParams) }
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL,
                -> {
                    if (dragging) {
                        prefs.edit {
                            putInt(AppSettings.KEY_POS_X, layoutParams.x)
                            putInt(AppSettings.KEY_POS_Y, layoutParams.y)
                        }
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun iconButton(
        iconRes: Int,
        descriptionRes: Int,
        onClick: () -> Unit,
    ): ImageButton = ImageButton(this).apply {
        setImageResource(iconRes)
        imageTintList = ColorStateList.valueOf(0xE6FFFFFF.toInt())
        contentDescription = getString(descriptionRes)
        background = ripple()
        setPadding(dp(10), dp(10), dp(10), dp(10))
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply {
            marginStart = dp(2)
        }
        setOnClickListener { onClick() }
    }

    private fun ripple(): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, null)

    private fun overlayBackground(opacity: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(22).toFloat()
            setColor(Color.argb((opacity.coerceIn(0, 90) * 255) / 100, 9, 13, 19))
            setStroke(dp(1), 0x2EFFFFFF)
        }

    private fun applyStyle() {
        val body = textView ?: return
        val size = prefs.getInt(AppSettings.KEY_FONT_SIZE, AppSettings.DEFAULT_FONT_SIZE)
            .coerceIn(14, 80)
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, size.toFloat())
        body.setTextColor(prefs.getInt(AppSettings.KEY_TEXT_COLOR, AppSettings.DEFAULT_TEXT_COLOR))
        body.scaleX = if (prefs.getBoolean(AppSettings.KEY_MIRROR, false)) -1f else 1f

        val opacity = prefs.getInt(AppSettings.KEY_BG_OPACITY, AppSettings.DEFAULT_BG_OPACITY)
            .coerceIn(0, 90)
        if (opacity != bgOpacity) {
            bgOpacity = opacity
            rootView?.background = overlayBackground(opacity)
        }
        updatePlayButtonState()
    }

    private fun syncContent() {
        val content = prefs.getString(AppSettings.KEY_CONTENT, "").orEmpty()
        textView?.text = content.ifBlank { getString(R.string.overlay_empty) }
        scrollView?.scrollTo(0, 0)
    }

    // ---------------------------------------------------------------- scrolling

    private val autoScroll = object : Runnable {
        override fun run() {
            if (!isPlaying) return
            val scroll = scrollView ?: return
            val now = SystemClock.uptimeMillis()
            if (lastTick == 0L) lastTick = now
            val delta = (now - lastTick).coerceIn(0L, 64L)
            lastTick = now

            scrollAccumulator += speedPxPerSecond() * delta / 1000f
            val dy = scrollAccumulator.toInt()
            if (dy > 0) {
                scrollAccumulator -= dy
                scroll.scrollBy(0, dy)
            }

            if (!scroll.canScrollVertically(1)) {
                setPlaying(false)
                return
            }
            handler.postDelayed(this, 16L)
        }
    }

    private val resumeAfterTouch = Runnable {
        if (!userTouching && !isPlaying && scrollView?.canScrollVertically(1) == true) {
            setPlaying(true)
        }
    }

    private fun speedPxPerSecond(): Float {
        val value = prefs.getInt(AppSettings.KEY_SPEED, AppSettings.DEFAULT_SPEED).coerceIn(0, 100)
        if (value == 0) return 0f
        return AppSettings.speedDpPerSecond(value) * resources.displayMetrics.density
    }

    private fun togglePlay() {
        if (isPlaying) {
            setPlaying(false)
            return
        }
        if (prefs.getInt(AppSettings.KEY_SPEED, AppSettings.DEFAULT_SPEED) <= 0) {
            Toast.makeText(this, R.string.overlay_speed_zero, Toast.LENGTH_SHORT).show()
            return
        }
        val scroll = scrollView ?: return
        val child = scroll.getChildAt(0)
        if (child != null && child.height <= scroll.height) {
            Toast.makeText(this, R.string.overlay_nothing_to_scroll, Toast.LENGTH_SHORT).show()
            return
        }
        if (!scroll.canScrollVertically(1)) {
            scroll.scrollTo(0, 0)
        }
        setPlaying(true)
    }

    private fun setPlaying(playing: Boolean) {
        if (playing && prefs.getInt(AppSettings.KEY_SPEED, AppSettings.DEFAULT_SPEED) <= 0) return
        isPlaying = playing
        handler.removeCallbacks(autoScroll)
        handler.removeCallbacks(resumeAfterTouch)
        scrollAccumulator = 0f
        lastTick = 0L
        updatePlayButtonState()
        if (playing) handler.post(autoScroll)
    }

    private fun updatePlayButtonState() {
        val enabled = prefs.getInt(AppSettings.KEY_SPEED, AppSettings.DEFAULT_SPEED) > 0
        if (!enabled && isPlaying) {
            isPlaying = false
            handler.removeCallbacks(autoScroll)
        }
        playButton?.apply {
            alpha = if (enabled) 1f else 0.4f
            setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
            contentDescription = getString(
                if (isPlaying) R.string.overlay_pause else R.string.overlay_play,
            )
        }
    }

    // ---------------------------------------------------------------- editor

    private fun showEditor() {
        if (editWindow != null) return
        resumeAfterEdit = isPlaying
        setPlaying(false)

        val scrim = FrameLayout(this).apply {
            isClickable = true
            isFocusableInTouchMode = true
            setOnClickListener { /* keep taps from reaching the app below */ }
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(16))
            isClickable = true
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(0xFF141A22.toInt())
                setStroke(dp(1), 0x33FFFFFF)
            }
        }

        val title = TextView(this).apply {
            text = getString(R.string.editor_title)
            setTextColor(0xFFF4F6FA.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        card.addView(title)

        val input = EditText(this).apply {
            setText(prefs.getString(AppSettings.KEY_CONTENT, "").orEmpty())
            setSelection(text.length)
            hint = getString(R.string.editor_hint)
            setHintTextColor(0xFF7D8899.toInt())
            setTextColor(0xFFF4F6FA.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            minLines = 6
            maxLines = 12
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(0xFF0F141B.toInt())
                setStroke(dp(1), 0xFF2B3444.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) }
        }
        card.addView(input)

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16) }
        }
        val cancel = dialogButton(getString(R.string.editor_cancel), filled = false) {
            closeEditor()
        }
        val save = dialogButton(getString(R.string.editor_save), filled = true) {
            saveEdited(input.text.toString())
        }
        buttonRow.addView(cancel)
        buttonRow.addView(
            save,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(8) },
        )
        card.addView(buttonRow)

        scrim.addView(
            card,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ).apply {
                leftMargin = dp(20)
                rightMargin = dp(20)
            },
        )

        scrim.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                closeEditor()
                true
            } else {
                false
            }
        }
        input.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                closeEditor()
                true
            } else {
                false
            }
        }

        val layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_DIM_BEHIND,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            dimAmount = 0.6f
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
        }

        try {
            windowManager.addView(scrim, layoutParams)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.error_overlay_failed, Toast.LENGTH_SHORT).show()
            if (resumeAfterEdit) {
                resumeAfterEdit = false
                setPlaying(true)
            }
            return
        }

        editWindow = scrim
        input.requestFocus()
        input.postDelayed({
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }, 220L)
    }

    private fun dialogButton(label: String, filled: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(12), dp(20), dp(12))
            if (filled) {
                setTextColor(0xFF1B1400.toInt())
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(getColor(R.color.amber))
                }
            } else {
                setTextColor(0xFF97A3B6.toInt())
                background = ripple()
            }
            setOnClickListener { onClick() }
        }

    private fun saveEdited(content: String) {
        prefs.edit { putString(AppSettings.KEY_CONTENT, content) }
        textView?.text = content.ifBlank { getString(R.string.overlay_empty) }
        scrollView?.scrollTo(0, 0)
        closeEditor()
    }

    private fun closeEditor(resume: Boolean = true) {
        val view = editWindow ?: return
        editWindow = null
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        view.findFocus()?.let { focused ->
            imm?.hideSoftInputFromWindow(focused.windowToken, 0)
        }
        runCatching { windowManager.removeView(view) }

        if (resume && resumeAfterEdit) {
            resumeAfterEdit = false
            scrollView?.post { setPlaying(true) }
        } else {
            resumeAfterEdit = false
        }
    }

    // ---------------------------------------------------------------- lifecycle

    private fun closeOverlay() {
        resumeAfterEdit = false
        closeEditor(resume = false)
        setPlaying(false)
        overlay?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        overlay = null
        rootView = null
        scrollView = null
        textView = null
        playButton = null
        params = null
        isRunning = false
        handler.removeCallbacksAndMessages(null)
        sendState()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun sendState() {
        sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(packageName))
    }

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, TeleprompterService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(openIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(0, getString(R.string.notification_stop), stopIntent)
            .build()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()
}
