package com.depthlock.xposed.ui

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
        val prefs = getSharedPreferences(DepthContract.PREFS_NAME, Context.MODE_PRIVATE)
        binding.switchEnabled.isChecked = prefs.getBoolean(DepthContract.KEY_ENABLED, true)
        binding.switchHideAod.isChecked = prefs.getBoolean(DepthContract.KEY_HIDE_ON_AOD, true)
        binding.switchFadeShade.isChecked = prefs.getBoolean(DepthContract.KEY_FADE_ON_SHADE, true)
        binding.sliderOffset.value = prefs.getInt(DepthContract.KEY_OFFSET_PX, 0).toFloat()
        binding.sliderOpacity.value = prefs.getInt(DepthContract.KEY_OPACITY, 100).toFloat()

        val bgFile = File(filesDir, DepthContract.BG_FILE_NAME)
        val maskFile = File(filesDir, DepthContract.MASK_FILE_NAME)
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
        binding.switchFadeShade.setOnCheckedChangeListener { _, _ -> liveUpdate() }

        binding.sliderOffset.addOnChangeListener { _, value, _ ->
            binding.offsetLabel.text = "${getString(R.string.clock_offset_label)}: ${value.toInt()}"
            liveUpdate()
        }

        binding.sliderOpacity.addOnChangeListener { _, value, _ ->
            binding.opacityLabel.text = "${getString(R.string.overlay_opacity_label)}: ${value.toInt()}"
            liveUpdate()
        }
    }

    private fun updatePreviewTransforms() {
        val enabled = binding.switchEnabled.isChecked
        binding.previewForeground.visibility = if (enabled) View.VISIBLE else View.INVISIBLE
        binding.previewForeground.translationY = binding.sliderOffset.value / 3f
        binding.previewForeground.alpha = binding.sliderOpacity.value / 100f
    }

    private fun savePrefsOnly() {
        val prefs = getSharedPreferences(DepthContract.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(DepthContract.KEY_ENABLED, binding.switchEnabled.isChecked)
            .putBoolean(DepthContract.KEY_HIDE_ON_AOD, binding.switchHideAod.isChecked)
            .putBoolean(DepthContract.KEY_FADE_ON_SHADE, binding.switchFadeShade.isChecked)
            .putInt(DepthContract.KEY_OFFSET_PX, binding.sliderOffset.value.toInt())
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
                    contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream)
                    }
                } ?: error("Could not decode image")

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

    private fun applyAndSave() {
        val bg = selectedBackground ?: return
        val fg = generatedForeground ?: return

        binding.progressBar.visibility = View.VISIBLE
        binding.btnApply.isEnabled = false

        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    FileOutputStream(File(filesDir, DepthContract.BG_FILE_NAME)).use { out ->
                        bg.compress(Bitmap.CompressFormat.JPEG, 92, out)
                    }
                    FileOutputStream(File(filesDir, DepthContract.MASK_FILE_NAME)).use { out ->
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
