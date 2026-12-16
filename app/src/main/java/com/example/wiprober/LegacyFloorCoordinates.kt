package com.example.wiprober

/**
 * Older builds scaled the upright drawable into the encoded width and height without
 * undoing EXIF. These two dimensions therefore also describe the old coordinate space.
 * The imported index is already in source coordinates and must stay untouched.
 */
internal fun LocalSurveyFloor.restoreOriginalPixels(sourceMetersPerUnit: Double?): LocalSurveyFloor {
    val (_, width, height, orientation) = mapInfo
    if (orientation == FloorPlanOrientation.NORMAL) return this
    val mapper = ImageCoordinateMapper(width, height, width, height, orientation)

    // Only a non-square axis swap distorted distances. The two calibration taps were
    // never persisted, so require a fresh calibration, preserving a known source scale.
    val distorted = orientation.swapsAxes && width != height && metersPerUnit != sourceMetersPerUnit
    return copy(
        metersPerUnit = if (distorted) null else metersPerUnit,
        scanPoints = scanPoints.map { point ->
            if (point.importedFromEsx) return@map point
            val (x, y) = mapper.drawableToSource(point.x, point.y)
            point.copy(x = x, y = y)
        },
        continuousScanSessions = continuousScanSessions.map { session ->
            if (session.importedFromEsx) return@map session
            session.copy(waypoints = session.waypoints.map { point ->
                val (x, y) = mapper.drawableToSource(point.x, point.y)
                point.copy(x = x, y = y)
            })
        },
        notes = notes.map { note ->
            if (note.importedFromEsx) return@map note
            val (x, y) = mapper.drawableToSource(note.x, note.y)
            note.copy(x = x, y = y)
        }
    )
}
