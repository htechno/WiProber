package com.example.wiprober

/** EXIF transforms on continuous image edges, including mirrored and square plans. */
enum class FloorPlanOrientation(
    val swapsAxes: Boolean = false,
    private val flipX: Boolean = false,
    private val flipY: Boolean = false
) {
    NORMAL,
    FLIP_HORIZONTAL(flipX = true),
    ROTATE_180(flipX = true, flipY = true),
    FLIP_VERTICAL(flipY = true),
    TRANSPOSE(swapsAxes = true),
    ROTATE_90(swapsAxes = true, flipX = true),
    TRANSVERSE(swapsAxes = true, flipX = true, flipY = true),
    ROTATE_270(swapsAxes = true, flipY = true);

    internal val inverse: FloorPlanOrientation
        get() = when (this) {
            ROTATE_90 -> ROTATE_270
            ROTATE_270 -> ROTATE_90
            else -> this
        }

    internal fun project(u: Float, v: Float, width: Int, height: Int): FloatArray {
        val x = if (swapsAxes) v else u
        val y = if (swapsAxes) u else v
        return floatArrayOf(
            (if (flipX) 1f - x else x) * width,
            (if (flipY) 1f - y else y) * height
        )
    }
}

internal data class ImageCoordinateMapper(
    val sourceWidth: Int,
    val sourceHeight: Int,
    val drawableWidth: Int,
    val drawableHeight: Int,
    val orientation: FloorPlanOrientation = FloorPlanOrientation.NORMAL
) {
    init {
        require(sourceWidth > 0 && sourceHeight > 0) { "Invalid source image dimensions" }
        require(drawableWidth > 0 && drawableHeight > 0) { "Invalid drawable dimensions" }
    }

    fun sourceToDrawable(x: Float, y: Float): FloatArray =
        orientation.project(x / sourceWidth, y / sourceHeight, drawableWidth, drawableHeight)

    fun drawableToSource(x: Float, y: Float): FloatArray =
        orientation.inverse.project(x / drawableWidth, y / drawableHeight, sourceWidth, sourceHeight)

    fun containsDrawablePoint(x: Float, y: Float): Boolean =
        x in 0f..drawableWidth.toFloat() && y in 0f..drawableHeight.toFloat()
}
