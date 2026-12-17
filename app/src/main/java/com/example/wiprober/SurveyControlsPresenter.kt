package com.example.wiprober

/** Each state occupies the same single row. The route action always stays at the end. */
enum class SurveyControlsPresentation(
    val statusTextRes: Int? = null,
    val actionTextRes: Int? = null,
    val actionIconRes: Int? = null
) {
    STOP_AND_GO,
    CONTINUOUS_READY(actionTextRes = R.string.start_route, actionIconRes = R.drawable.ic_route_start),
    SELECT_START(R.string.select_route_start, R.string.action_cancel_start),
    RECORDING(R.string.continuous_tracking_status, R.string.stop_route, R.drawable.ic_stop),
    PLACE_NOTE(R.string.survey_place_note, R.string.action_cancel),
    SCALE_FIRST(R.string.survey_scale_first, R.string.action_cancel),
    SCALE_SECOND(R.string.survey_scale_second, R.string.action_cancel);

    val showMode: Boolean get() = statusTextRes == null
    val showQuickTools: Boolean get() = this == STOP_AND_GO
    val showToolsMenu: Boolean get() = this == CONTINUOUS_READY
}

fun presentSurveyControls(state: SurveyScreenState): SurveyControlsPresentation = when (val step = state.interaction) {
    SurveyInteraction.AwaitingContinuousStart -> SurveyControlsPresentation.SELECT_START
    is SurveyInteraction.ContinuousTracking -> SurveyControlsPresentation.RECORDING
    SurveyInteraction.NotePlacement -> SurveyControlsPresentation.PLACE_NOTE
    is SurveyInteraction.Calibration -> if (step.points.isEmpty()) {
        SurveyControlsPresentation.SCALE_FIRST
    } else {
        SurveyControlsPresentation.SCALE_SECOND
    }
    is SurveyInteraction.AwaitingScanAccess -> when (step.request) {
        is PendingScanRequest.ContinuousStart -> SurveyControlsPresentation.SELECT_START
        is PendingScanRequest.StopAndGo -> SurveyControlsPresentation.STOP_AND_GO
    }
    SurveyInteraction.Idle, is SurveyInteraction.ProjectBusy, is SurveyInteraction.StopAndGoScanning ->
        if (state.scanMode == SurveyScanMode.CONTINUOUS) SurveyControlsPresentation.CONTINUOUS_READY
        else SurveyControlsPresentation.STOP_AND_GO
}
