package com.example.wiprober

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isPlatformPopup
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(AndroidJUnit4::class)
class StageZeroUxInstrumentedTest {
    private lateinit var context: Context
    private val createdProjectIds = mutableSetOf<String>()

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        cleanupTrackedTestProjects()
        context.getSharedPreferences("WiProberPrefs", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("has_shown_english_warning", true)
            .commit()
    }

    @After
    fun tearDown() {
        cleanupTrackedTestProjects()
    }

    @Test
    fun createProjectFormUsesClearLabelsAndDistinctDefaults() {
        val imageFile = File(context.cacheDir, "stage-zero-create.png")
        imageFile.writeBytes(pngBytes())
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", imageFile)
        val intent = Intent(context, CreateProjectActivity::class.java)
            .setData(uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

        ActivityScenario.launch<CreateProjectActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                assertEquals(
                    activity.getString(R.string.default_project_name),
                    activity.findViewById<android.widget.EditText>(R.id.projectNameInput).text.toString()
                )
                assertEquals(
                    activity.getString(R.string.default_first_floor_name),
                    activity.findViewById<android.widget.EditText>(R.id.firstFloorNameInput).text.toString()
                )
                assertEquals(
                    activity.getString(R.string.project_name_label),
                    activity.findViewById<com.google.android.material.textfield.TextInputLayout>(
                        R.id.projectNameLayout
                    ).hint
                )
                assertEquals(
                    activity.getString(R.string.first_floor_name_label),
                    activity.findViewById<com.google.android.material.textfield.TextInputLayout>(
                        R.id.firstFloorNameLayout
                    ).hint
                )
                assertTrue(
                    activity.findViewById<android.widget.TextView>(R.id.floorPlanFileName)
                        .text.toString().contains("stage-zero-create")
                )
            }
        }
        imageFile.delete()
    }

    @Test
    fun surveyScreenGroupsProjectFloorAndSurveyControls() {
        val repository = ProjectRepository(context)
        val summary = repository.createNewProject(
            ByteArrayInputStream(pngBytes()),
            "fixture.png",
            projectName = "UI project",
            floorName = "Floor 1"
        )
        trackTestProject(summary.id)
        repository.addFloor(
            summary.id,
            ByteArrayInputStream(pngBytes()),
            "second-floor.png",
            "Floor 2"
        )
        val intent = Intent(context, SurveyActivity::class.java)
            .putExtra(SurveyActivity.EXTRA_PROJECT_ID, summary.id)

        ActivityScenario.launch<SurveyActivity>(intent).use { scenario ->
            waitForFloor(scenario, "Floor 2")
            scenario.onActivity { activity ->
                val toolbar = activity.findViewById<View>(R.id.surveyToolbar)
                val dock = activity.findViewById<View>(R.id.surveyDock)
                val map = activity.findViewById<View>(R.id.mapImageView)
                val overlay = activity.findViewById<View>(R.id.pointsOverlay)
                val density = activity.resources.displayMetrics.density
                assertEquals("UI project", activity.findViewById<TextView>(R.id.surveyProjectTitle).text.toString())
                if (activity.resources.configuration.fontScale <= 1f) {
                    assertEquals(56f, toolbar.height / density, 1f)
                }
                assertEquals(56f, dock.height / density, 1f)
                assertEquals(toolbar.bottom, map.top)
                assertEquals(dock.top, map.bottom)
                assertEquals(map.top, overlay.top)
                assertEquals(map.height, overlay.height)
                assertTrue(map.contentDescription.contains("Floor 2"))
                assertEquals(View.GONE, activity.findViewById<View>(R.id.surveyStatusText).visibility)
                assertEquals(View.GONE, activity.findViewById<View>(R.id.continuousActionButton).visibility)
                assertEquals(View.GONE, activity.findViewById<View>(R.id.surveyToolsButton).visibility)
                for (id in listOf(R.id.scanModeButton, R.id.undoButton, R.id.addNoteButton, R.id.scaleButton)) {
                    val button = activity.findViewById<View>(id)
                    assertTrue(button.isShown)
                    assertTrue(button.width / density >= 47.5f && button.height / density >= 47.5f)
                }
            }
            onView(withId(R.id.floorDropdown)).perform(click())
            onView(withText(R.string.add_floor_dropdown_item)).inRoot(isPlatformPopup()).check(matches(isDisplayed()))
            onView(withText("Floor 2")).inRoot(isPlatformPopup()).check(matches(isDisplayed()))
            onView(withText("Floor 1")).inRoot(isPlatformPopup()).perform(click())
            waitForFloor(scenario, "Floor 1")
        }
    }

    @Test
    fun routeActionStaysInPlaceThroughCancelRecreationAndRecording() {
        val summary = ProjectRepository(context).createNewProject(
            ByteArrayInputStream(pngBytes()), "route.png", "Route project", "Test floor"
        )
        trackTestProject(summary.id)
        val intent = Intent(context, SurveyActivity::class.java)
            .putExtra(SurveyActivity.EXTRA_PROJECT_ID, summary.id)
        ActivityScenario.launch<SurveyActivity>(intent).use { scenario ->
            waitForFloor(scenario, "Test floor")
            var height = 0
            var actionLeft = 0
            fun checkAction(label: Int, status: Boolean) {
                onView(withId(R.id.continuousActionButton)).check(matches(withText(label)))
                scenario.onActivity { activity ->
                    val action = activity.findViewById<View>(R.id.continuousActionButton)
                    assertTrue(action.isShown && action.isEnabled)
                    assertEquals(label == R.string.stop_route, action.isActivated)
                    if (label == R.string.stop_route) {
                        val timer = activity.findViewById<TextView>(R.id.surveyStatusText)
                        assertTrue(timer.text.contains(":"))
                        assertTrue(timer.compoundDrawablesRelative[0] != null)
                    }
                    assertEquals(height, activity.findViewById<View>(R.id.mapImageView).height)
                    assertEquals(status, activity.findViewById<View>(R.id.surveyStatusText).isShown)
                    assertEquals(!status, activity.findViewById<View>(R.id.scanModeButton).isShown)
                    assertEquals(!status, activity.findViewById<View>(R.id.surveyToolsButton).isShown)
                    assertEquals(!status, activity.findViewById<View>(R.id.floorDropdown).isEnabled)
                    if (actionLeft == 0) actionLeft = action.left
                    assertEquals(actionLeft, action.left)
                    assertTrue(actionLeft > activity.findViewById<View>(R.id.surveyDock).width / 2)
                }
            }
            scenario.onActivity {
                height = it.findViewById<View>(R.id.mapImageView).height
                // Exercise rendering independently of the phone's Wi-Fi and permission settings.
                ViewModelProvider(it)[MainViewModel::class.java].setScanMode(SurveyScanMode.CONTINUOUS)
            }
            checkAction(R.string.start_route, false)
            onView(withId(R.id.surveyToolsButton)).perform(click())
            onView(withText(R.string.action_note)).inRoot(isPlatformPopup()).perform(click())
            checkAction(R.string.action_cancel, true)
            onView(withId(R.id.continuousActionButton)).perform(click())
            checkAction(R.string.start_route, false)
            onView(withId(R.id.continuousActionButton)).perform(click())
            checkAction(R.string.action_cancel_start, true)
            onView(withId(R.id.continuousActionButton)).perform(click())
            checkAction(R.string.start_route, false)
            onView(withId(R.id.continuousActionButton)).perform(click())
            scenario.recreate()
            waitForFloor(scenario, "Test floor")
            checkAction(R.string.action_cancel_start, true)
            scenario.onActivity {
                val model = ViewModelProvider(it)[MainViewModel::class.java]
                assertTrue(model.requestContinuousStart(1f, 1f))
                assertEquals(StartedScanAction.Continuous, model.grantPendingScanAccess())
            }
            checkAction(R.string.stop_route, true)
            onView(withId(R.id.mapImageView)).perform(click())
            onView(withId(R.id.continuousActionButton)).perform(click())
            checkAction(R.string.start_route, false)
            onView(withId(R.id.scanModeButton)).perform(click())
            onView(withText(R.string.scan_mode_stop_and_go)).inRoot(isPlatformPopup()).perform(click())
            onView(withId(R.id.surveyQuickTools)).check(matches(isDisplayed()))
            scenario.onActivity {
                val state = ViewModelProvider(it)[MainViewModel::class.java].screenState.value
                assertEquals(SurveyScanMode.STOP_AND_GO, state.scanMode)
                assertTrue(state.continuousScanSessions.single().waypoints.size >= 3)
            }
        }
    }

    private fun waitForFloor(scenario: ActivityScenario<SurveyActivity>, name: String) {
        repeat(80) {
            var loaded = false
            scenario.onActivity {
                loaded = it.findViewById<TextView>(R.id.surveyFloorName).text.toString() == name &&
                    it.findViewById<View>(R.id.projectOperationOverlay).visibility == View.GONE &&
                    it.findViewById<View>(R.id.surveyDock).height > 0
            }
            if (loaded) return
            SystemClock.sleep(100)
        }
        error("Survey did not load floor $name")
    }

    @Test
    fun surveyRemainsUsableAfterLandscapeRecreation() {
        val repository = ProjectRepository(context)
        val summary = repository.createNewProject(
            ByteArrayInputStream(pngBytes()),
            "landscape.png",
            projectName = "Landscape project",
            floorName = "Floor"
        )
        trackTestProject(summary.id)
        val intent = Intent(context, SurveyActivity::class.java)
            .putExtra(SurveyActivity.EXTRA_PROJECT_ID, summary.id)

        ActivityScenario.launch<SurveyActivity>(intent).use { scenario ->
            waitForFloor(scenario, "Floor")

            scenario.onActivity { activity ->
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }

            var landscapeReady = false
            repeat(80) {
                scenario.onActivity { activity ->
                    val dock = activity.findViewById<android.view.View>(R.id.surveyDock)
                    landscapeReady = activity.resources.configuration.orientation ==
                        Configuration.ORIENTATION_LANDSCAPE &&
                        dock.height > 0 &&
                        activity.findViewById<android.view.View>(R.id.projectOperationOverlay)
                            .visibility == android.view.View.GONE
                }
                if (!landscapeReady) SystemClock.sleep(100)
            }
            assertTrue("Survey screen did not recover in landscape", landscapeReady)
            scenario.onActivity { activity ->
                val dock = activity.findViewById<android.view.View>(R.id.surveyDock)
                val undo = activity.findViewById<android.view.View>(R.id.undoButton)
                val scale = activity.findViewById<android.view.View>(R.id.scaleButton)
                assertTrue(dock.width > 0)
                assertTrue(undo.left >= 0)
                assertTrue(scale.right <= dock.width)
                assertTrue(activity.findViewById<android.view.View>(R.id.mapImageView).height > 0)
            }
        }
    }

    private fun pngBytes(): ByteArray {
        val output = ByteArrayOutputStream()
        val bitmap = Bitmap.createBitmap(20, 12, Bitmap.Config.ARGB_8888)
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        bitmap.recycle()
        return output.toByteArray()
    }

    private fun trackTestProject(projectId: String) {
        createdProjectIds += projectId
        context.getSharedPreferences(TEST_STATE_PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(TEST_PROJECT_IDS, createdProjectIds.toSet())
            .commit()
    }

    private fun cleanupTrackedTestProjects() {
        val preferences = context.getSharedPreferences(TEST_STATE_PREFERENCES, Context.MODE_PRIVATE)
        val projectIds = createdProjectIds + preferences.getStringSet(TEST_PROJECT_IDS, emptySet()).orEmpty()
        val repository = ProjectRepository(context)
        projectIds.forEach { projectId ->
            // SurveyActivity.onStop can still be saving. Use the same storage lock as the save.
            val workspace = File(context.filesDir, "projects/$projectId")
            if (workspace.isDirectory) repository.deleteProject(projectId)
            check(!workspace.exists()) { "Test workspace still exists after cleanup: $projectId" }
        }
        createdProjectIds.clear()
        preferences.edit().remove(TEST_PROJECT_IDS).commit()
    }

    private companion object {
        const val TEST_STATE_PREFERENCES = "stage_zero_test_state"
        const val TEST_PROJECT_IDS = "project_ids"
    }
}
