package com.example.wiprober

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.File

class LegacyFloorCoordinatesTest {
    private val point = ScanPoint(123L, 3000f, 462f, emptyList())
    private val route = ContinuousScanSession(
        "walk", 123L, 1123L, listOf(RoutePointWrapper(750L, 1000f, 1386f)),
        listOf(ScanResultWrapper(550L, 500L, emptyList()))
    )
    private val note = AppNote("note", "text", null, null, null, null, 3000f, 462f, "picture")
    private val floor = LocalSurveyFloor(
        "floor", "Floor", File("plan.jpg"), MapInfo("plan.jpg", 4000, 1848, FloorPlanOrientation.ROTATE_90),
        0.05, listOf(point, point.copy(importedFromEsx = true)),
        listOf(route, route.copy(importedFromEsx = true)), listOf(note, note.copy(importedFromEsx = true))
    )

    @Test
    fun convertsOnlyLocalGeometryKeepingMeasurementsAndTime() {
        val restored = floor.restoreOriginalPixels(null)
        assertEquals(point.copy(x = 1000f, y = 462f), restored.scanPoints.first())
        assertEquals(note.copy(x = 1000f, y = 462f), restored.notes.first())
        assertEquals(
            route.copy(waypoints = listOf(RoutePointWrapper(750L, 3000f, 1386f))),
            restored.continuousScanSessions.first()
        )
        assertSame(floor.scanPoints.last(), restored.scanPoints.last())
        assertSame(floor.continuousScanSessions.last(), restored.continuousScanSessions.last())
        assertSame(floor.notes.last(), restored.notes.last())
        assertNull(restored.metersPerUnit)
    }

    @Test
    fun retainsSourceAndUndistortedScales() {
        assertEquals(0.05, floor.restoreOriginalPixels(0.05).metersPerUnit)
        assertNull(floor.restoreOriginalPixels(0.1).metersPerUnit)
        val square = floor.copy(mapInfo = floor.mapInfo.copy(height = 4000))
        assertEquals(0.05, square.restoreOriginalPixels(null).metersPerUnit)
        val mirrored = floor.copy(mapInfo = floor.mapInfo.copy(orientation = FloorPlanOrientation.FLIP_HORIZONTAL))
        assertEquals(0.05, mirrored.restoreOriginalPixels(null).metersPerUnit)
        val normal = floor.copy(mapInfo = floor.mapInfo.copy(orientation = FloorPlanOrientation.NORMAL))
        assertSame(normal, normal.restoreOriginalPixels(null))
    }
}
