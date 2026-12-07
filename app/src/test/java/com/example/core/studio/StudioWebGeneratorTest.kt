package com.example.core.studio

import com.example.core.vision.VisualContextAttachment
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StudioWebGeneratorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun extractCleanHtml_stripsMarkdownFencesAndProse() {
        val raw = """
            เรียบร้อยครับนายท่าน นี่คือโค้ด HTML5 ฉบับสมบูรณ์:
            ```html
            <!DOCTYPE html>
            <html lang="th">
            <head><meta charset="UTF-8"><title>Athens App</title></head>
            <body><button id="btn">Tap</button></body>
            </html>
            ```
            สามารถทดสอบได้ทันทีครับ
        """.trimIndent()

        val extracted = StudioWebGenerator.extractCleanHtml(raw)
        assertTrue(extracted.startsWith("<!DOCTYPE html>"))
        assertTrue(extracted.endsWith("</html>"))
        assertFalse(extracted.contains("```"))
        assertFalse(extracted.contains("เรียบร้อยครับนายท่าน"))
    }

    @Test
    fun extractCleanHtml_extractsFullDocWithoutFencesAndWrapsFragments() {
        val proseWrapped = "Here is your page:\n<!DOCTYPE html><html><body><h1>Live</h1></body></html>\nDone."
        val extracted = StudioWebGenerator.extractCleanHtml(proseWrapped)
        assertEquals("<!DOCTYPE html><html><body><h1>Live</h1></body></html>", extracted)

        val fragment = "<main><h2>Widget</h2></main>"
        val wrapped = StudioWebGenerator.extractCleanHtml(fragment)
        assertTrue(wrapped.contains("<!DOCTYPE html>"))
        assertTrue(wrapped.contains("viewport"))
        assertTrue(wrapped.contains("<main><h2>Widget</h2></main>"))

        assertEquals("", StudioWebGenerator.extractCleanHtml("plain text without html"))
    }

    @Test
    fun generateRefineSaveLoadAndUndo_persistsHtmlAndVersionHistory() = runBlocking {
        val rootDir = tempFolder.newFolder("athens_studio")
        val seenRequests = mutableListOf<StudioGenerationRequest>()
        var callCount = 0

        val generator = StudioWebGenerator(
            storageRootDir = rootDir,
            multimodalExecutor = { req ->
                seenRequests += req
                callCount++
                when (callCount) {
                    1 -> """
                        ```html
                        <!DOCTYPE html>
                        <html><body><h1>Version 1</h1></body></html>
                        ```
                    """.trimIndent()
                    2 -> """
                        ```html
                        <!DOCTYPE html>
                        <html><body><h1>Version 2</h1><button>Dark Mode</button></body></html>
                        ```
                    """.trimIndent()
                    else -> """
                        ```html
                        <!DOCTYPE html>
                        <html><body><h1>Version 3</h1></body></html>
                        ```
                    """.trimIndent()
                }
            }
        )

        val steps = mutableListOf<String>()
        val fakeVisual = VisualContextAttachment(
            sourceType = "SCREEN",
            imageBase64 = "ZmFrZQ==",
            mimeType = "image/jpeg"
        )

        val v1Result = generator.generateFromVisionOrPrompt(
            projectId = "demo_app",
            userPrompt = "สร้างหน้า Dashboard จากภาพนี้",
            visualAttachment = fakeVisual,
            onStatusStep = { steps += it }
        )
        assertTrue(v1Result.success)
        val v1 = v1Result.project
        assertNotNull(v1)
        assertEquals(1, v1!!.versionNumber)
        assertTrue(v1.htmlCode.contains("Version 1"))
        assertTrue(v1.savedFile.exists())
        assertEquals("index.html", v1.savedFile.name)
        assertFalse(v1.canUndo)
        assertTrue(steps.contains("กำลังวิเคราะห์ภาพ..."))
        assertTrue(steps.contains("กำลังสร้างเว็บ..."))
        assertNotNull(seenRequests.first().visualAttachment)

        val v2Result = generator.refineWebProject(
            projectId = "demo_app",
            currentHtml = v1.htmlCode,
            refineInstruction = "เพิ่มปุ่ม Dark Mode",
            existingHistory = v1.versionHistory,
            onStatusStep = { steps += it }
        )
        assertTrue(v2Result.success)
        val v2 = v2Result.project!!
        assertEquals(2, v2.versionNumber)
        assertTrue(v2.htmlCode.contains("Version 2"))
        assertTrue(v2.canUndo)
        assertEquals(1, v2.versionHistory.size)
        assertTrue(seenRequests[1].userPrompt.contains("Version 1"))
        assertTrue(steps.contains("กำลังปรับแก้หน้าเว็บ..."))

        // Reload from disk and verify persistence
        val reloaded = generator.loadProject("demo_app")
        assertNotNull(reloaded)
        assertEquals(2, reloaded!!.versionNumber)
        assertTrue(reloaded.htmlCode.contains("Version 2"))
        assertEquals(1, reloaded.versionHistory.size)

        // Undo back to v1
        val undone = generator.undoVersion("demo_app")
        assertNotNull(undone)
        assertEquals(1, undone!!.versionNumber)
        assertTrue(undone.htmlCode.contains("Version 1"))
        assertFalse(undone.canUndo)
        assertNull(generator.undoVersion("demo_app"))
    }

    @Test
    fun studioCaptureBus_consumesPendingCaptureExactlyOnce() {
        val capture = StudioIncomingCapture(
            sourceType = "SCREEN",
            imageBase64 = "abc123",
            prompt = "Clone screen",
            capturedAtMs = 99887766L
        )
        assertTrue(StudioCaptureBus.emitCapture(capture))
        val first = StudioCaptureBus.consumeCapture(99887766L)
        assertNotNull(first)
        assertEquals("SCREEN", first!!.sourceType)
        assertNull(StudioCaptureBus.consumeCapture(99887766L))
    }
}
