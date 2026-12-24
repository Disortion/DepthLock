package com.depthlock.xposed.data

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import kotlinx.coroutines.tasks.await

/**
 * Generates a transparent PNG foreground cutout from a wallpaper bitmap using
 * on-device ML Kit Subject Segmentation (works on people, pets, landmarks, and objects).
 */
class SubjectSegmenterHelper {

    private val options = SubjectSegmenterOptions.Builder()
        .enableForegroundBitmap()
        .build()

    private val segmenter by lazy { SubjectSegmentation.getClient(options) }

    suspend fun extractForeground(source: Bitmap): Bitmap? {
        val inputImage = InputImage.fromBitmap(source, 0)
        val result = segmenter.process(inputImage).await()
        return result.foregroundBitmap
    }

    fun close() {
        segmenter.close()
    }
}
