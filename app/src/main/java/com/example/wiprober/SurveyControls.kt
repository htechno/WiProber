package com.example.wiprober

import android.view.Menu
import androidx.annotation.StringRes
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.isVisible
import com.example.wiprober.databinding.ActivitySurveyBinding

/** Android adapter for the survey dock. Both tool layouts dispatch the same actions. */
internal class SurveyControls(private val binding: ActivitySurveyBinding) {
    private val context = binding.root.context
    private var displayed: SurveyControlsPresentation? = null

    fun bind(
        onMode: (SurveyScanMode) -> Unit,
        onUndo: () -> Unit,
        onNote: () -> Unit,
        onScale: () -> Unit
    ) = with(binding) {
        scanModeButton.setOnClickListener { anchor ->
            PopupMenu(context, anchor).apply {
                val point = menu.action(R.string.scan_mode_stop_and_go) { onMode(SurveyScanMode.STOP_AND_GO) }
                val route = menu.action(R.string.scan_mode_continuous) { onMode(SurveyScanMode.CONTINUOUS) }
                menu.setGroupCheckable(Menu.NONE, true, true)
                val selected = if (displayed == SurveyControlsPresentation.STOP_AND_GO) point else route
                selected.isChecked = true
                show()
            }
        }
        undoButton.setOnClickListener { onUndo() }
        addNoteButton.setOnClickListener { onNote() }
        scaleButton.setOnClickListener { onScale() }
        surveyToolsButton.setOnClickListener { anchor ->
            PopupMenu(context, anchor).apply {
                menu.action(R.string.action_undo, onUndo).isEnabled = undoButton.isEnabled
                menu.action(R.string.action_note, onNote)
                menu.action(R.string.action_scale, onScale)
                show()
            }
        }
    }

    private fun Menu.action(@StringRes title: Int, onClick: () -> Unit) =
        add(title).setOnMenuItemClickListener {
            onClick()
            true
        }

    fun render(state: SurveyScreenState, mapReady: Boolean) = with(binding) {
        val canEdit = mapReady && !state.isBusy
        val layout = presentSurveyControls(state)
        scanModeButton.isEnabled = canEdit
        surveyToolsButton.isEnabled = canEdit
        undoButton.isEnabled = canEdit && state.actionHistory.isNotEmpty()
        addNoteButton.isEnabled = canEdit
        scaleButton.isEnabled = canEdit
        continuousActionButton.isEnabled = mapReady && layout.actionTextRes != null &&
            state.interaction !is SurveyInteraction.AwaitingScanAccess &&
            state.interaction !is SurveyInteraction.ProjectBusy
        surveyDock.alpha = if (mapReady) 1f else 0.6f

        if (displayed == layout) return@with
        displayed = layout
        scanModeButton.isVisible = layout.showMode
        if (layout.showMode) {
            scanModeButton.setText(
                if (layout.showQuickTools) R.string.scan_mode_stop_and_go else R.string.scan_mode_continuous
            )
            scanModeButton.contentDescription = context.getString(R.string.cd_switch_mode, scanModeButton.text)
        }
        surveyQuickTools.isVisible = layout.showQuickTools
        surveyToolsButton.isVisible = layout.showToolsMenu
        surveyStatusText.isVisible = layout.statusTextRes != null
        surveyStatusText.setCompoundDrawablesRelativeWithIntrinsicBounds(
            if (state.isTracking) R.drawable.survey_recording_dot else 0, 0, 0, 0
        )
        if (!state.isTracking) layout.statusTextRes?.let(surveyStatusText::setText)
        continuousActionButton.isVisible = layout.actionTextRes != null
        continuousActionButton.isActivated = state.isTracking
        layout.actionTextRes?.let(continuousActionButton::setText)
        layout.actionIconRes?.let(continuousActionButton::setIconResource)
            ?: run { continuousActionButton.icon = null }
    }

    fun updateTimer(elapsedMillis: Long) {
        val seconds = elapsedMillis / 1_000L
        val elapsed = context.getString(R.string.continuous_elapsed, seconds / 60, seconds % 60)
        binding.surveyStatusText.text = context.getString(R.string.continuous_tracking_status, elapsed)
    }
}
