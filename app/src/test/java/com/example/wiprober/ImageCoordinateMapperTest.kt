package com.example.wiprober

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageCoordinateMapperTest {
    @Test
    fun allExifOrientationsMatchKnownPositionsInBothDirections() {
        // A point at (1/4, 1/8) on the raw image. Expected positions are independent
        // of the inverse transform: an erroneous but reversible mapping must fail here.
        val expected = mapOf(
            FloorPlanOrientation.NORMAL to floatArrayOf(100f, 25f),
            FloorPlanOrientation.FLIP_HORIZONTAL to floatArrayOf(300f, 25f),
            FloorPlanOrientation.ROTATE_180 to floatArrayOf(300f, 175f),
            FloorPlanOrientation.FLIP_VERTICAL to floatArrayOf(100f, 175f),
            FloorPlanOrientation.TRANSPOSE to floatArrayOf(25f, 100f),
            FloorPlanOrientation.ROTATE_90 to floatArrayOf(175f, 100f),
            FloorPlanOrientation.TRANSVERSE to floatArrayOf(175f, 300f),
            FloorPlanOrientation.ROTATE_270 to floatArrayOf(25f, 300f)
        )
        for ((orientation, position) in expected) {
            val mapper = if (orientation.swapsAxes) ImageCoordinateMapper(1600, 800, 200, 400, orientation)
                else ImageCoordinateMapper(1600, 800, 400, 200, orientation)
            assertArrayEquals(orientation.name, position, mapper.sourceToDrawable(400f, 100f), 0.001f)
            assertArrayEquals(floatArrayOf(400f, 100f), mapper.drawableToSource(position[0], position[1]), 0.001f)
            for (x in listOf(0f, 1600f)) for (y in listOf(0f, 800f)) {
                val (dx, dy) = mapper.sourceToDrawable(x, y)
                assertTrue(mapper.containsDrawablePoint(dx, dy))
                assertArrayEquals(floatArrayOf(x, y), mapper.drawableToSource(dx, dy), 0f)
            }
        }
    }

    @Test
    fun portraitDisplayOfLandscapePhotoPreservesScaleAlongBothAxes() {
        val mapper = ImageCoordinateMapper(4000, 1848, 924, 2000, FloorPlanOrientation.ROTATE_90)
        // Simulate independent rounding in a downsampled drawable.
        val rounded = mapper.copy(drawableHeight = 1999)
        val (x, y) = rounded.drawableToSource(231f, 1999f / 2)
        assertEquals(2000f, x, 0.001f)
        assertEquals(1386f, y, 0.001f)
        val model = MainViewModel()
        model.loadProject(MapInfo("test.jpg", 4000, 1848, mapper.orientation), null, emptyList(), emptyList(), emptyList())
        for ((endX, endY) in listOf(200f to 100f, 100f to 200f)) {
            assertTrue(model.enterCalibrationMode())
            for ((dx, dy) in listOf(100f to 100f, endX to endY)) {
                val (px, py) = mapper.drawableToSource(dx, dy)
                model.addCalibrationPoint(SurveyCoordinate(px, py))
            }
            assertTrue(model.applyCalibration(5.0))
            assertEquals(0.025, model.screenState.value.metersPerUnit!!, 0.000001)
        }
    }

    @Test
    fun mapsOriginalPixelsToDownsampledDrawableAndBack() {
        val mapper = ImageCoordinateMapper(
            sourceWidth = 3_072,
            sourceHeight = 1_253,
            drawableWidth = 1_080,
            drawableHeight = 441
        )

        val drawablePoint = mapper.sourceToDrawable(2_922.2651f, 1_200.5339f)
        val restoredPoint = mapper.drawableToSource(drawablePoint[0], drawablePoint[1])

        assertArrayEquals(floatArrayOf(2_922.2651f, 1_200.5339f), restoredPoint, 0.001f)
        assertTrue(mapper.containsDrawablePoint(drawablePoint[0], drawablePoint[1]))
        assertFalse(mapper.containsDrawablePoint(1_081f, 100f))
    }
}
