package com.example.wiprober

import org.junit.Assert.*
import org.junit.Test

class SurveyControlsPresenterTest {
    private val point = SurveyScreenState()
    private val route = point.copy(scanMode = SurveyScanMode.CONTINUOUS)
    private val position = SurveyCoordinate(12f, 20f)

    @Test
    fun stopAndGoShowsDirectToolsWithoutStatusOrRouteAction() {
        val ui = presentSurveyControls(point)
        assertTrue(ui.showMode)
        assertTrue(ui.showQuickTools)
        assertFalse(ui.showToolsMenu)
        assertNull(ui.statusTextRes)
        assertNull(ui.actionTextRes)
    }

    @Test
    fun continuousReadyMovesToolsIntoMenuAndOffersStart() {
        val ui = presentSurveyControls(route)
        assertTrue(ui.showMode)
        assertFalse(ui.showQuickTools)
        assertTrue(ui.showToolsMenu)
        assertNull(ui.statusTextRes)
        assertEquals(R.string.start_route, ui.actionTextRes)
        assertEquals(R.drawable.ic_route_start, ui.actionIconRes)
    }

    @Test
    fun awaitingStartReplacesModeAndToolsWithSelectionAndCancel() {
        val ui = presentSurveyControls(route.copy(interaction = SurveyInteraction.AwaitingContinuousStart))
        assertFalse(ui.showMode)
        assertFalse(ui.showQuickTools)
        assertFalse(ui.showToolsMenu)
        assertEquals(R.string.select_route_start, ui.statusTextRes)
        assertEquals(R.string.action_cancel_start, ui.actionTextRes)
        assertNull(ui.actionIconRes)
    }

    @Test
    fun settingsRoundTripKeepsTheRequestedLayout() {
        for (step in ScanAccessStep.entries) {
            val start = SurveyInteraction.AwaitingScanAccess(PendingScanRequest.ContinuousStart(position), step)
            val scan = SurveyInteraction.AwaitingScanAccess(PendingScanRequest.StopAndGo(position), step)
            assertEquals(SurveyControlsPresentation.SELECT_START, presentSurveyControls(route.copy(interaction = start)))
            assertEquals(SurveyControlsPresentation.STOP_AND_GO, presentSurveyControls(point.copy(interaction = scan)))
        }
    }

    @Test
    fun trackingShowsTimerAndSquareStopRegardlessOfScanCount() {
        val tracking = SurveyInteraction.ContinuousTracking(0L, listOf(position), 7)
        val ui = presentSurveyControls(route.copy(interaction = tracking))
        assertFalse(ui.showMode)
        assertFalse(ui.showQuickTools)
        assertFalse(ui.showToolsMenu)
        assertEquals(R.string.continuous_tracking_status, ui.statusTextRes)
        assertEquals(R.string.stop_route, ui.actionTextRes)
        assertEquals(R.drawable.ic_stop, ui.actionIconRes)
    }

    @Test
    fun noteAndScaleCanBeCancelledWithoutStartingARoute() {
        val note = presentSurveyControls(route.copy(interaction = SurveyInteraction.NotePlacement))
        val first = presentSurveyControls(point.copy(interaction = SurveyInteraction.Calibration(emptyList())))
        val second = presentSurveyControls(point.copy(interaction = SurveyInteraction.Calibration(listOf(position))))
        assertEquals(R.string.survey_place_note, note.statusTextRes)
        assertEquals(R.string.survey_scale_first, first.statusTextRes)
        assertEquals(R.string.survey_scale_second, second.statusTextRes)
        for (ui in listOf(note, first, second)) {
            assertFalse(ui.showMode)
            assertEquals(R.string.action_cancel, ui.actionTextRes)
        }
    }
}
