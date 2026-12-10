package com.example.transparompt

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import com.example.transparompt.databinding.ActivityMainBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: SharedPreferences

    private var startRequested = false
    private var receiverRegistered = false

    private val presetColors = intArrayOf(
        0xFFFFFFFF.toInt(),
        0xFFFFE66D.toInt(),
        0xFFFFB84D.toInt(),
        0xFFFF7A66.toInt(),
        0xFFFF8FCB.toInt(),
        0xFFC792EA.toInt(),
        0xFF67E8F9.toInt(),
        0xFF7BE495.toInt(),
        0xFF6FA8FF.toInt(),
        0xFF11151C.toInt(),
    )

    private val overlayPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            updatePermissionUi()
            if (Settings.canDrawOverlays(this)) {
                if (startRequested) {
                    maybeRequestNotificationThenLaunch()
                } else {
                    snack(R.string.snack_permission_granted)
                }
            } else if (startRequested) {
                startRequested = false
                snack(R.string.snack_permission_needed)
            }
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) snack(R.string.snack_notification_denied)
            if (startRequested) {
                launchOverlay()
            }
        }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshRunningUi()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.rootScroll)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootScroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.updatePadding(
                left = maxOf(bars.left, cutout.left),
                top = bars.top,
                right = maxOf(bars.right, cutout.right),
                bottom = maxOf(bars.bottom, ime.bottom),
            )
            insets
        }

        prefs = AppSettings.prefs(this)
        setupUi()
        updatePermissionUi()
        refreshRunningUi()
    }

    override fun onStart() {
        super.onStart()
        if (!receiverRegistered) {
            ContextCompat.registerReceiver(
                this,
                stateReceiver,
                IntentFilter(TeleprompterService.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            receiverRegistered = true
        }
        refreshRunningUi()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionUi()
        refreshRunningUi()
        syncContentFromPrefs()
    }

    override fun onStop() {
        if (receiverRegistered) {
            unregisterReceiver(stateReceiver)
            receiverRegistered = false
        }
        super.onStop()
    }

    private fun setupUi() {
        binding.rootScroll.isFocusableInTouchMode = true
        binding.rootScroll.requestFocus()

        val content = prefs.getString(AppSettings.KEY_CONTENT, null)
            ?: getString(R.string.default_content).also {
                prefs.edit { putString(AppSettings.KEY_CONTENT, it) }
            }
        binding.contentInput.setText(content)
        binding.contentInput.clearFocus()

        binding.contentInput.doAfterTextChanged { editable ->
            val count = editable?.length ?: 0
            binding.contentCounter.text = getString(R.string.content_counter, count)
            prefs.edit { putString(AppSettings.KEY_CONTENT, editable?.toString().orEmpty()) }
        }
        binding.contentCounter.text = getString(R.string.content_counter, content.length)

        val fontSize = prefs.getInt(AppSettings.KEY_FONT_SIZE, AppSettings.DEFAULT_FONT_SIZE)
            .coerceIn(14, 80)
        val opacity = prefs.getInt(AppSettings.KEY_BG_OPACITY, AppSettings.DEFAULT_BG_OPACITY)
            .coerceIn(0, 90)
        val speed = prefs.getInt(AppSettings.KEY_SPEED, AppSettings.DEFAULT_SPEED)
            .coerceIn(0, 100)

        binding.fontSizeSlider.value = fontSize.toFloat()
        binding.bgOpacitySlider.value = opacity.toFloat()
        binding.speedSlider.value = speed.toFloat()
        updateFontSizeLabel(fontSize)
        updateBgOpacityLabel(opacity)
        updateSpeedLabel(speed)

        binding.fontSizeSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            val size = value.roundToInt()
            updateFontSizeLabel(size)
            prefs.edit { putInt(AppSettings.KEY_FONT_SIZE, size) }
        }

        binding.bgOpacitySlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            val alpha = value.roundToInt()
            updateBgOpacityLabel(alpha)
            prefs.edit { putInt(AppSettings.KEY_BG_OPACITY, alpha) }
        }

        binding.speedSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            val speedValue = value.roundToInt()
            updateSpeedLabel(speedValue)
            prefs.edit { putInt(AppSettings.KEY_SPEED, speedValue) }
        }

        binding.mirrorSwitch.isChecked = prefs.getBoolean(AppSettings.KEY_MIRROR, false)
        binding.mirrorSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit { putBoolean(AppSettings.KEY_MIRROR, checked) }
            applyPreview()
        }

        binding.autoMinimizeSwitch.isChecked =
            prefs.getBoolean(AppSettings.KEY_AUTO_MINIMIZE, true)
        binding.autoMinimizeSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit { putBoolean(AppSettings.KEY_AUTO_MINIMIZE, checked) }
        }

        binding.startButton.setOnClickListener { onStartClicked() }
        binding.stopButton.setOnClickListener { stopOverlay() }
        binding.grantPermissionButton.setOnClickListener {
            startRequested = false
            openOverlaySettings()
        }

        renderSwatches(prefs.getInt(AppSettings.KEY_TEXT_COLOR, AppSettings.DEFAULT_TEXT_COLOR))
        applyPreview()
    }

    /** The floating editor can change the script while this activity is stopped. */
    private fun syncContentFromPrefs() {
        val stored = prefs.getString(AppSettings.KEY_CONTENT, null) ?: return
        if (binding.contentInput.text?.toString() != stored) {
            binding.contentInput.setText(stored)
            binding.contentInput.setSelection(stored.length)
            binding.contentCounter.text = getString(R.string.content_counter, stored.length)
        }
    }

    private fun updateFontSizeLabel(size: Int) {
        binding.fontSizeValue.text = getString(R.string.value_font_size, size)
    }

    private fun updateBgOpacityLabel(value: Int) {
        binding.bgOpacityValue.text = getString(R.string.value_bg_opacity, value)
    }

    private fun updateSpeedLabel(value: Int) {
        binding.speedValue.text = if (value == 0) {
            getString(R.string.value_speed_manual)
        } else {
            getString(
                R.string.value_speed,
                AppSettings.speedDpPerSecond(value).roundToInt(),
            )
        }
    }

    private fun applyPreview() {
        binding.previewText.setTextColor(
            prefs.getInt(AppSettings.KEY_TEXT_COLOR, AppSettings.DEFAULT_TEXT_COLOR),
        )
        binding.previewText.scaleX =
            if (prefs.getBoolean(AppSettings.KEY_MIRROR, false)) -1f else 1f
    }

    private fun renderSwatches(selectedColor: Int) {
        val container = binding.colorSwatches
        container.removeAllViews()

        val swatches = mutableListOf<View>()
        presetColors.forEach { color ->
            swatches.add(makeSwatch(color, color == selectedColor) { selectColor(color) })
        }

        val customSelected = presetColors.none { it == selectedColor }
        swatches.add(
            makeCustomSwatch(
                color = if (customSelected) selectedColor else null,
                onClick = { showCustomColorDialog(selectedColor) },
            ),
        )

        swatches.chunked(5).forEachIndexed { index, rowItems ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (index > 0) topMargin = dp(8)
                }
            }
            rowItems.forEach { row.addView(it) }
            container.addView(row)
        }
    }

    private fun makeSwatch(color: Int, selected: Boolean, onClick: () -> Unit): FrameLayout {
        val size = dp(38)
        return FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = dp(8) }
            isClickable = true
            isFocusable = true
            contentDescription = String.format("#%06X", 0xFFFFFF and color)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                setStroke(
                    dp(if (selected) 3 else 1),
                    if (selected) getColor(R.color.amber) else 0x33FFFFFF,
                )
            }
            setOnClickListener { onClick() }
            if (selected) {
                addView(
                    ImageView(context).apply {
                        setImageResource(R.drawable.ic_check)
                        imageTintList = ColorStateList.valueOf(checkTint(color))
                        layoutParams = FrameLayout.LayoutParams(
                            dp(18),
                            dp(18),
                            Gravity.CENTER,
                        )
                    },
                )
            }
        }
    }

    private fun makeCustomSwatch(color: Int?, onClick: () -> Unit): FrameLayout {
        val size = dp(38)
        return FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(size, size)
            isClickable = true
            isFocusable = true
            contentDescription = getString(R.string.custom_color)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color ?: getColor(R.color.surface_high))
                setStroke(
                    dp(if (color != null) 3 else 1),
                    if (color != null) getColor(R.color.amber) else getColor(R.color.outline),
                )
            }
            setOnClickListener { onClick() }
            if (color != null) {
                addView(
                    ImageView(context).apply {
                        setImageResource(R.drawable.ic_check)
                        imageTintList = ColorStateList.valueOf(checkTint(color))
                        layoutParams = FrameLayout.LayoutParams(
                            dp(18),
                            dp(18),
                            Gravity.CENTER,
                        )
                    },
                )
            } else {
                addView(
                    TextView(context).apply {
                        text = "+"
                        setTextColor(getColor(R.color.amber))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                        gravity = Gravity.CENTER
                        layoutParams = FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT,
                        )
                    },
                )
            }
        }
    }

    private fun checkTint(color: Int): Int =
        if (ColorUtils.calculateLuminance(color) > 0.55) Color.BLACK else Color.WHITE

    private fun selectColor(color: Int) {
        prefs.edit { putInt(AppSettings.KEY_TEXT_COLOR, color) }
        renderSwatches(color)
        applyPreview()
    }

    private fun showCustomColorDialog(initialColor: Int) {
        val hsv = FloatArray(3)
        Color.colorToHSV(initialColor, hsv)
        var hue = hsv[0]
        var saturation = hsv[1] * 100f
        var brightness = hsv[2] * 100f
        var currentColor = initialColor

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
        }

        val preview = TextView(this).apply {
            text = getString(R.string.preview_text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(initialColor)
            setPadding(0, dp(16), 0, dp(16))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(0xFF0B0E13.toInt())
                setStroke(dp(1), 0x33FFFFFF)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        container.addView(preview)

        fun refreshPreview() {
            currentColor = if (brightness <= 0.001f) {
                Color.BLACK
            } else {
                Color.HSVToColor(
                    floatArrayOf(
                        hue,
                        (saturation / 100f).coerceIn(0f, 1f),
                        (brightness / 100f).coerceIn(0f, 1f),
                    ),
                )
            }
            preview.setTextColor(currentColor)
        }

        fun addSlider(label: String, max: Int, initial: Int, onChange: (Int) -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(12), 0, 0)
            }
            val labelView = TextView(this).apply {
                text = label
                setTextColor(getColor(R.color.text_secondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                layoutParams = LinearLayout.LayoutParams(dp(58), LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            val seekBar = SeekBar(this).apply {
                this.max = max
                progress = initial
                progressTintList = ColorStateList.valueOf(getColor(R.color.amber))
                thumbTintList = ColorStateList.valueOf(getColor(R.color.amber))
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                )
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(
                        seekBar: SeekBar?,
                        progress: Int,
                        fromUser: Boolean,
                    ) {
                        if (fromUser) onChange(progress)
                    }

                    override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

                    override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
                })
            }
            row.addView(labelView)
            row.addView(seekBar)
            container.addView(row)
        }

        addSlider(getString(R.string.color_hue), 360, hue.roundToInt()) {
            hue = it.toFloat()
            refreshPreview()
        }
        addSlider(getString(R.string.color_saturation), 100, saturation.roundToInt()) {
            saturation = it.toFloat()
            refreshPreview()
        }
        addSlider(getString(R.string.color_brightness), 100, brightness.roundToInt()) {
            brightness = it.toFloat()
            refreshPreview()
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.custom_color_title)
            .setView(container)
            .setPositiveButton(R.string.dialog_confirm) { _, _ -> selectColor(currentColor) }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    private fun onStartClicked() {
        val text = binding.contentInput.text?.toString().orEmpty()
        if (text.isBlank()) {
            binding.contentInput.error = getString(R.string.error_empty_content)
            binding.contentInput.requestFocus()
            return
        }
        binding.contentInput.error = null
        prefs.edit { putString(AppSettings.KEY_CONTENT, text) }
        startRequested = true

        if (!Settings.canDrawOverlays(this)) {
            openOverlaySettings()
            return
        }
        maybeRequestNotificationThenLaunch()
    }

    private fun maybeRequestNotificationThenLaunch() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launchOverlay()
        }
    }

    private fun openOverlaySettings() {
        val packageUri = Uri.parse("package:$packageName")
        try {
            overlayPermissionLauncher.launch(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri),
            )
        } catch (_: Exception) {
            try {
                overlayPermissionLauncher.launch(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
                )
            } catch (_: Exception) {
                snack(R.string.snack_permission_needed)
            }
        }
    }

    private fun launchOverlay() {
        startRequested = false
        hideKeyboard()
        prefs.edit { putString(AppSettings.KEY_CONTENT, binding.contentInput.text?.toString().orEmpty()) }
        ContextCompat.startForegroundService(
            this,
            Intent(this, TeleprompterService::class.java)
                .setAction(TeleprompterService.ACTION_SHOW),
        )
        refreshRunningUi()

        if (prefs.getBoolean(AppSettings.KEY_AUTO_MINIMIZE, true)) {
            Toast.makeText(this, R.string.snack_started, Toast.LENGTH_SHORT).show()
            binding.rootScroll.postDelayed({ moveTaskToBack(true) }, 450L)
        } else {
            Snackbar.make(binding.rootScroll, R.string.snack_started, Snackbar.LENGTH_LONG)
                .setAction(R.string.action_minimize) { moveTaskToBack(true) }
                .show()
        }
    }

    private fun stopOverlay() {
        stopService(Intent(this, TeleprompterService::class.java))
        refreshRunningUi()
        snack(R.string.snack_stopped)
    }

    private fun refreshRunningUi() {
        val running = TeleprompterService.isRunning
        binding.statusText.visibility = if (running) View.VISIBLE else View.GONE
        binding.stopButton.visibility = if (running) View.VISIBLE else View.GONE
        binding.startButton.setText(
            if (running) R.string.restart_button else R.string.start_button,
        )
    }

    private fun updatePermissionUi() {
        binding.permissionCard.visibility =
            if (Settings.canDrawOverlays(this)) View.GONE else View.VISIBLE
    }

    private fun hideKeyboard() {
        binding.contentInput.clearFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.contentInput.windowToken, 0)
    }

    private fun snack(messageRes: Int) {
        Snackbar.make(binding.rootScroll, messageRes, Snackbar.LENGTH_LONG).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}
