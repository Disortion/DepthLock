package com.depthlock.xposed.ui

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.depthlock.xposed.R
import com.depthlock.xposed.data.DepthContentProvider
import com.depthlock.xposed.data.DepthContract
import com.depthlock.xposed.data.SubjectSegmenterHelper
import com.depthlock.xposed.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val segmenterHelper = SubjectSegmenterHelper()

    private var selectedBackground: Bitmap? = null
    private var generatedForeground: Bitmap? = null

    private var offsetX = 0f
    private var offsetY = 0f
    private var objectScale = 1f

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            processSelectedImage(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        loadSavedState()
        setupListeners()
    }

    private fun loadSavedState() {
        val prefs = DepthContract.storage(this).getSharedPreferences(DepthContract.PREFS_NAME, Context.MODE_PRIVATE)
        binding.switchEnabled.isChecked = prefs.getBoolean(DepthContract.KEY_ENABLED, true)
        binding.switchHideAod.isChecked = prefs.getBoolean(DepthContract.KEY_HIDE_ON_AOD, true)
        offsetX = prefs.getFloat(DepthContract.KEY_OFFSET_X, 0f)
        offsetY = prefs.getFloat(DepthContract.KEY_OFFSET_Y, 0f)
        objectScale = prefs.getFloat(DepthContract.KEY_SCALE, 1f)

        // Give the preview the same shape as the screen so positions match
        val screen = windowManager.maximumWindowMetrics.bounds
        val card = binding.previewContainer.parent as View
        card.layoutParams.width = card.layoutParams.height * screen.width() / screen.height()
        binding.previewContainer.post { updatePreviewTransforms() }
        binding.sliderOpacity.value = prefs.getInt(DepthContract.KEY_OPACITY, 100).toFloat()

        val bgFile = File(DepthContract.storage(this@MainActivity).filesDir, DepthContract.BG_FILE_NAME)
        val maskFile = File(DepthContract.storage(this@MainActivity).filesDir, DepthContract.MASK_FILE_NAME)
        if (bgFile.exists() && maskFile.exists()) {
            selectedBackground = BitmapFactory.decodeFile(bgFile.absolutePath)
            generatedForeground = BitmapFactory.decodeFile(maskFile.absolutePath)
            binding.previewBackground.setImageBitmap(selectedBackground)
            binding.previewForeground.setImageBitmap(generatedForeground)
            binding.btnApply.isEnabled = true
            updatePreviewTransforms()
        }
    }

    private fun setupListeners() {
        setupGestures()
        binding.btnRestart.setOnClickListener { restartSystemUi() }
        binding.btnReset.setOnClickListener {
            offsetX = 0f
            offsetY = 0f
            objectScale = 1f
            updatePreviewTransforms()
            savePrefsOnly()
        }
        binding.btnPick.setOnClickListener {
            pickImage.launch("image/*")
        }

        binding.btnApply.setOnClickListener {
            applyAndSave()
        }

        val liveUpdate = {
            updatePreviewTransforms()
            savePrefsOnly()
        }

        binding.switchEnabled.setOnCheckedChangeListener { _, _ -> liveUpdate() }
        binding.switchHideAod.setOnCheckedChangeListener { _, _ -> liveUpdate() }

        binding.sliderOpacity.addOnChangeListener { _, value, _ ->
            binding.opacityLabel.text = "${getString(R.string.overlay_opacity_label)}: ${value.toInt()}"
            liveUpdate()
        }
    }

    private fun setupGestures() {
        var lastX = 0f
        var lastY = 0f
        val pinch = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                objectScale = (objectScale * detector.scaleFactor).coerceIn(0.3f, 3f)
                return true
            }
        })
        binding.previewContainer.setOnTouchListener { view, event ->
            view.parent.requestDisallowInterceptTouchEvent(true)
            pinch.onTouchEvent(event)
            // Track the centre of all fingers, skipping one that is lifting, to avoid jumps
            val lifting = if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) event.actionIndex else -1
            val pointers = (0 until event.pointerCount).filter { it != lifting }
            val x = pointers.map { event.getX(it) }.average().toFloat()
            val y = pointers.map { event.getY(it) }.average().toFloat()
            if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                offsetX = (offsetX + (x - lastX) / view.width).coerceIn(-1f, 1f)
                offsetY = (offsetY + (y - lastY) / view.height).coerceIn(-1f, 1f)
                updatePreviewTransforms()
            }
            lastX = x
            lastY = y
            if (event.actionMasked == MotionEvent.ACTION_UP) savePrefsOnly()
            true
        }
    }

    private fun restartSystemUi() {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    ProcessBuilder("su", "-c", "killall com.android.systemui").start().waitFor() == 0
                }.getOrDefault(false)
            }
            if (!ok) Toast.makeText(this@MainActivity, "Restart failed. Allow root for DepthLock.", Toast.LENGTH_LONG).show()
        }
    }

    private fun updatePreviewTransforms() {
        val enabled = binding.switchEnabled.isChecked
        binding.previewForeground.visibility = if (enabled) View.VISIBLE else View.INVISIBLE
        binding.previewForeground.translationX = offsetX * binding.previewContainer.width
        binding.previewForeground.translationY = offsetY * binding.previewContainer.height
        binding.previewForeground.scaleX = objectScale
        binding.previewForeground.scaleY = objectScale
        binding.previewForeground.alpha = binding.sliderOpacity.value / 100f
    }

    private fun savePrefsOnly() {
        val prefs = DepthContract.storage(this).getSharedPreferences(DepthContract.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(DepthContract.KEY_ENABLED, binding.switchEnabled.isChecked)
            .putBoolean(DepthContract.KEY_HIDE_ON_AOD, binding.switchHideAod.isChecked)
            .putFloat(DepthContract.KEY_OFFSET_X, offsetX)
            .putFloat(DepthContract.KEY_OFFSET_Y, offsetY)
            .putFloat(DepthContract.KEY_SCALE, objectScale)
            .putInt(DepthContract.KEY_OPACITY, binding.sliderOpacity.value.toInt())
            .putLong(DepthContract.KEY_UPDATED_AT, System.currentTimeMillis())
            .apply()

        contentResolver.notifyChange(DepthContract.CONFIG_URI, null)
    }

    private fun processSelectedImage(uri: Uri) {
        binding.progressBar.visibility = View.VISIBLE
        binding.btnPick.isEnabled = false
        binding.btnApply.isEnabled = false
        binding.statusText.setText(R.string.status_segmenting)

        lifecycleScope.launch {
            try {
                val bitmap = withContext(Dispatchers.IO) {
                    cropToScreen(ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val screen = windowManager.maximumWindowMetrics.bounds
                        val sample = minOf(info.size.width / screen.width(), info.size.height / screen.height())
                        decoder.setTargetSampleSize(maxOf(1, sample))
                    })
                }

                val fg = segmenterHelper.extractForeground(bitmap)
                    ?: error("No foreground subject detected")

                selectedBackground = bitmap
                generatedForeground = fg
                binding.previewBackground.setImageBitmap(bitmap)
                binding.previewForeground.setImageBitmap(fg)
                binding.btnApply.isEnabled = true
                binding.statusText.setText(R.string.status_ready)
                updatePreviewTransforms()
            } catch (t: Throwable) {
                binding.statusText.text = "Segmentation failed: ${t.message}"
                Toast.makeText(this@MainActivity, t.message ?: "Error", Toast.LENGTH_LONG).show()
            } finally {
                binding.progressBar.visibility = View.GONE
                binding.btnPick.isEnabled = true
            }
        }
    }

    private fun cropToScreen(source: Bitmap): Bitmap {
        val screen = windowManager.maximumWindowMetrics.bounds
        val ratio = screen.width().toFloat() / screen.height()
        val w = minOf(source.width, (source.height * ratio).toInt())
        val h = minOf(source.height, (source.width / ratio).toInt())
        val cropped = Bitmap.createBitmap(source, (source.width - w) / 2, (source.height - h) / 2, w, h)
        return Bitmap.createScaledBitmap(cropped, screen.width(), screen.height(), true)
    }

    private fun applyAndSave() {
        val bg = selectedBackground ?: return
        val fg = generatedForeground ?: return

        binding.progressBar.visibility = View.VISIBLE
        binding.btnApply.isEnabled = false

        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    FileOutputStream(File(DepthContract.storage(this@MainActivity).filesDir, DepthContract.BG_FILE_NAME)).use { out ->
                        bg.compress(Bitmap.CompressFormat.JPEG, 92, out)
                    }
                    FileOutputStream(File(DepthContract.storage(this@MainActivity).filesDir, DepthContract.MASK_FILE_NAME)).use { out ->
                        fg.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                    val wm = WallpaperManager.getInstance(applicationContext)
                    wm.setBitmap(bg, null, true, WallpaperManager.FLAG_LOCK)
                }

                savePrefsOnly()
                contentResolver.notifyChange(DepthContract.MASK_URI, null)
                binding.statusText.setText(R.string.status_applied)
            } catch (t: Throwable) {
                binding.statusText.text = "Apply failed: ${t.message}"
            } finally {
                binding.progressBar.visibility = View.GONE
                binding.btnApply.isEnabled = true
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        segmenterHelper.close()
    }
}
