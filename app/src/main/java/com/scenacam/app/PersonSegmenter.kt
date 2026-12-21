package com.scenacam.app

import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.util.concurrent.TimeUnit

/** Ce s-a întâmplat cu estomparea fundalului la o fotografie. */
enum class BlurResult { OFF, DONE, NO_PERSON, FAILED }

/**
 * Separă persoanele de fundal cu un model AI inclus în aplicație (ML Kit), fără internet.
 * Se folosește doar de pe firul de salvare; modelul se încarcă la prima folosire.
 */
class PersonSegmenter {

    private var client: Segmenter? = null

    /** Masca are dimensiunea imaginii: 1 = persoană, 0 = fundal. */
    fun mask(bitmap: Bitmap): FloatArray? {
        val segmenter = client ?: Segmentation.getClient(
            SelfieSegmenterOptions.Builder()
                .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
                .build()
        ).also { client = it }
        val result = Tasks.await(segmenter.process(InputImage.fromBitmap(bitmap, 0)), 15, TimeUnit.SECONDS)
        if (result.width != bitmap.width || result.height != bitmap.height) return null
        val values = FloatArray(result.width * result.height)
        val buffer = result.buffer
        buffer.rewind()
        buffer.asFloatBuffer().get(values)
        return values
    }

    fun close() {
        try {
            client?.close()
        } catch (ignored: Exception) {
        }
        client = null
    }
}
