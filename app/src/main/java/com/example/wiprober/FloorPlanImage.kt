package com.example.wiprober

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.exifinterface.media.ExifInterface
import java.io.File

/** Called on the repository's I/O path. Match Coil's default EXIF-aware formats. */
internal object FloorPlanImage {
    // Keep larger plans at full resolution and map coordinates without allocating a full bitmap.
    private const val MAX_NORMALIZATION_PIXELS = 16_000_000L

    fun orientation(file: File, extension: String = file.extension): FloorPlanOrientation {
        when (extension.lowercase()) {
            "jpg", "jpeg", "webp", "heic", "heif" -> Unit
            else -> return FloorPlanOrientation.NORMAL
        }
        val exif = ExifInterface(file)
        return when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> FloorPlanOrientation.FLIP_HORIZONTAL
            ExifInterface.ORIENTATION_ROTATE_180 -> FloorPlanOrientation.ROTATE_180
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> FloorPlanOrientation.FLIP_VERTICAL
            ExifInterface.ORIENTATION_TRANSPOSE -> FloorPlanOrientation.TRANSPOSE
            ExifInterface.ORIENTATION_ROTATE_90 -> FloorPlanOrientation.ROTATE_90
            ExifInterface.ORIENTATION_TRANSVERSE -> FloorPlanOrientation.TRANSVERSE
            ExifInterface.ORIENTATION_ROTATE_270 -> FloorPlanOrientation.ROTATE_270
            else -> FloorPlanOrientation.NORMAL
        }
    }

    /** Only for a newly uploaded map in staging. Never rewrite an imported or existing plan. */
    fun normalizeUpload(file: File, extension: String, width: Int, height: Int): File {
        val pixels = width.toLong() * height
        if (pixels > MAX_NORMALIZATION_PIXELS || pixels * 8 > Runtime.getRuntime().maxMemory() / 2) {
            return file
        }
        val orientation = orientation(file, extension)
        if (orientation == FloorPlanOrientation.NORMAL) return file

        // ImageDecoder applies EXIF while decoding. PNG avoids another lossy compression
        // and carries no rotation tag that a viewer might apply again.
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            require(info.size.width == (if (orientation.swapsAxes) height else width) &&
                info.size.height == (if (orientation.swapsAxes) width else height)) {
                "Unexpected oriented floor plan dimensions"
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        try {
            val normalized = File(file.parentFile, "floor-plan.normalized")
            normalized.outputStream().buffered().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    "Cannot encode the oriented floor plan"
                }
            }
            return normalized
        } finally {
            bitmap.recycle()
        }
    }
}
