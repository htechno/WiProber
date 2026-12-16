package com.example.wiprober

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.BitmapDrawable
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil.imageLoader
import coil.request.ImageRequest
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class FloorPlanOrientationInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.cacheDir, "orientation-${UUID.randomUUID()}").apply { mkdirs() }
    private val projects = File(root, "projects")
    private val repository = ProjectRepository(context, projectsRoot = projects)

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun plansHaveUprightPixelsForAllEightExifValuesAndCorrectMetadataOnExport() {
        val source = jpeg(1)
        val id = repository.createNewProject(source.inputStream(), "test.jpg").id
        assertArrayEquals(source.readBytes(), repository.openProject(id).activeFloor.mapFile.readBytes())
        // Expected position of the red top-left quadrant in an EXIF-aware viewer.
        val quadrants = listOf(0, 1, 3, 2, 0, 1, 3, 2)
        for (tag in 1..8) {
            val floor = if (tag == 1) repository.openProject(id).activeFloor else {
                repository.addFloor(id, jpeg(tag).inputStream(), "misleading.png", "Floor $tag").activeFloor
            }
            val bitmap = BitmapFactory.decodeFile(floor.mapFile.path)
            assertEquals(if (tag >= 5) 40 else 80, bitmap.width)
            assertEquals(if (tag >= 5) 80 else 40, bitmap.height)
            assertEquals(bitmap.width, floor.mapInfo.width)
            assertEquals(bitmap.height, floor.mapInfo.height)
            assertEquals(FloorPlanOrientation.NORMAL, floor.mapInfo.orientation)
            for (q in 0..3) {
                val color = bitmap.getPixel(bitmap.width * (1 + 2 * (q % 2)) / 4, bitmap.height * (1 + 2 * (q / 2)) / 4)
                assertEquals("EXIF $tag quadrant $q", quadrants[tag - 1] == q, Color.red(color) > 160)
            }
            bitmap.recycle()
        }
        ZipFile(export(id)).use { zip ->
            fun catalogue(name: String) = zip.getInputStream(zip.getEntry("$name.json")).bufferedReader().use {
                JsonParser.parseReader(it).asJsonObject.getAsJsonArray(name)
            }
            val floor = catalogue("floorPlans")[5].asJsonObject
            val imageId = floor["imageId"].asString
            val image = catalogue("images").single { it.asJsonObject["id"].asString == imageId }.asJsonObject
            assertEquals("PNG", image["imageFormat"].asString)
            assertEquals(40, image["resolutionWidth"].asInt)
            assertEquals(80, image["resolutionHeight"].asInt)
            assertEquals(40, floor["cropMaxX"].asInt)
            assertEquals(80, floor["cropMaxY"].asInt)
            val pixels = zip.getInputStream(zip.getEntry("image-$imageId")).use { BitmapFactory.decodeStream(it) }
            assertTrue(Color.red(pixels.getPixel(30, 20)) > 160)
            pixels.recycle()
        }
    }

    @Test
    fun originalPhotoMarkersMatchCoilAfterZoomAndPan() = runBlocking {
        for (tag in 1..8) {
            val source = jpeg(tag)
            val request = ImageRequest.Builder(context).data(source).allowHardware(false).size(40, 40).build()
            val bitmap = (context.imageLoader.execute(request).drawable as BitmapDrawable).bitmap
            val mapper = ImageCoordinateMapper(80, 40, bitmap.width, bitmap.height, FloorPlanImage.orientation(source))
            val screen = mapper.sourceToDrawable(20f, 10f)
            assertTrue("EXIF $tag", Color.red(bitmap.getPixel(screen[0].toInt(), screen[1].toInt())) > 160)

            val matrix = Matrix().apply { setScale(2.5f, 2.5f); postTranslate(-7f, 11f) }
            matrix.mapPoints(screen)
            val inverse = Matrix()
            assertTrue(matrix.invert(inverse))
            inverse.mapPoints(screen)
            assertArrayEquals(floatArrayOf(20f, 10f), mapper.drawableToSource(screen[0], screen[1]), 0.001f)
        }
    }

    @Test
    fun legacyGeometryMigratesOnceAndExportsInOriginalPixelsWithoutRewritingImportedMaps() {
        val project = repository.createNewProject(jpeg(1).inputStream(), "plan.jpg")
        val id = project.id
        // Simulate a pre-fix workspace, with the original 80 x 40 JPEG and unversioned taps.
        jpeg(6).copyTo(project.mapFile, overwrite = true)
        val survey = File(projects, "$id/floors/floor-1/survey.json")
        survey.writeText("""
            {"metersPerUnit":0.1,"scanPoints":[{"x":60,"y":20,"timestamp":1000,"wifiNetworks":[]}],
             "continuousScanSessions":[{"id":"${UUID.randomUUID()}","startTime":2000,"endTime":3000,
             "waypoints":[{"timestamp":0,"x":60,"y":20},{"timestamp":1000,"x":20,"y":30}],"scanResults":[]}],
             "notes":[{"id":"${UUID.randomUUID()}","pictureNoteId":"${UUID.randomUUID()}","text":"test","x":20,"y":30}]}
        """.trimIndent())

        val beforeSave = repository.snapshotProject(id).floors.single().survey
        assertNull(beforeSave.metersPerUnit)
        assertEquals(FloorPlanOrientation.ROTATE_90, beforeSave.mapInfo.orientation)
        assertEquals(ScanPoint(1000L, 40f, 10f, emptyList()), beforeSave.scanPoints.single())
        assertEquals(60f, beforeSave.notes.single().x)
        assertEquals(30f, beforeSave.notes.single().y)
        val recalibrated = beforeSave.copy(metersPerUnit = 0.025)
        repository.saveProject(id, recalibrated)
        assertEquals(recalibrated, repository.snapshotProject(id).floors.single().survey)
        val file = export(id)
        val imported = EsxProjectImporter().import(file, File(root, "extracted"))
        val importedId = repository.importProject(imported, file).id
        val floor = repository.openProject(importedId).activeFloor
        assertEquals(0.025, floor.metersPerUnit)
        assertEquals(FloorPlanOrientation.ROTATE_90, floor.mapInfo.orientation)
        assertEquals(40f, floor.scanPoints.single().x)
        assertEquals(10f, floor.scanPoints.single().y)
        assertEquals(listOf(RoutePointWrapper(0L, 40f, 10f), RoutePointWrapper(1000L, 60f, 30f)),
            floor.continuousScanSessions.single().waypoints)
        assertEquals(60f, floor.notes.single().x)
        assertEquals(30f, floor.notes.single().y)
        assertArrayEquals(project.mapFile.readBytes(), floor.mapFile.readBytes())
        assertArrayEquals(file.readBytes(), export(importedId).readBytes())

        val mapper = ImageCoordinateMapper(80, 40, 20, 40, floor.mapInfo.orientation)
        val (x, y) = mapper.drawableToSource(5f, 10f)
        val importedSurvey = repository.snapshotProject(importedId).floors.single().survey
        repository.saveProject(importedId, importedSurvey.copy(
            scanPoints = importedSurvey.scanPoints + ScanPoint(5000L, x, y, emptyList())
        ))
        val overlay = export(importedId)
        ZipFile(file).use { base ->
            ZipFile(overlay).use { merged ->
                for (entry in base.entries().asSequence()) {
                    if (entry.name.startsWith("image-") || entry.name.startsWith("survey-") ||
                        entry.name.startsWith("track-") || entry.name == "floorPlans.json") {
                        assertArrayEquals(entry.name, base.getInputStream(entry).use { it.readBytes() },
                            merged.getInputStream(merged.getEntry(entry.name)).use { it.readBytes() })
                    }
                }
            }
        }
        val merged = EsxProjectImporter().import(overlay, File(root, "overlay")).single()
        assertEquals(setOf(40f to 10f, 20f to 30f), merged.scanPoints.map { it.x to it.y }.toSet())
    }

    private fun export(id: String): File {
        val output = File(root, "$id.esx").apply { createNewFile() }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", output)
        EsxExportService(context).export(uri, repository.snapshotProject(id))
        return output
    }

    private fun jpeg(tag: Int): File {
        val file = File(root, "source-$tag.jpg")
        val bitmap = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.BLUE)
        for (x in 0 until 40) for (y in 0 until 20) bitmap.setPixel(x, y, Color.RED)
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 98, it)) }
        bitmap.recycle()
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, tag.toString())
            saveAttributes()
        }
        return file
    }
}
