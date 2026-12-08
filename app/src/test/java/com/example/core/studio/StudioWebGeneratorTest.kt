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
        assertEquals("", StudioWebGenerator.extractCleanHtml("compare a < b and c > d"))
    }

    @Test
    fun extractCleanHtml_stripsIntroProseUnclosedFenceHtmFenceAndFragmentOutro() {
        // 1) Thai intro + ```htm + complete HTML + ``` + Thai outro
        val htmFenced = """
            รับทราบครับนายท่าน นี่คือหน้าเว็บที่สร้างให้ครับ:
            ```htm
            <!DOCTYPE html>
            <html><body><main>HTM App</main></body></html>
            ```
            หากต้องการปรับสีแจ้งได้ทันทีครับ
        """.trimIndent()
        val extractedHtm = StudioWebGenerator.extractCleanHtml(htmFenced)
        assertEquals("<!DOCTYPE html>\n<html><body><main>HTM App</main></body></html>", extractedHtm)
        assertFalse(extractedHtm.contains("```"))
        assertFalse(extractedHtm.contains("รับทราบครับนายท่าน"))
        assertFalse(extractedHtm.contains("หากต้องการปรับสี"))

        // 2) Thai intro + unclosed ```html fence (truncated without closing ``` or </html>)
        val unclosedTruncated = """
            แน่นอนครับนายท่าน กำลังสร้างหน้า Dashboard ให้ครับ:
            ```html
            <!DOCTYPE html>
            <html lang="th">
            <body><div id="app"><h1>ATHENS</h1></div>
        """.trimIndent()
        val extractedUnclosed = StudioWebGenerator.extractCleanHtml(unclosedTruncated)
        assertTrue(extractedUnclosed.startsWith("<!DOCTYPE html>"))
        assertTrue(extractedUnclosed.endsWith("</html>"))
        assertTrue(extractedUnclosed.contains("<h1>ATHENS</h1>"))
        assertFalse(extractedUnclosed.contains("```"))
        assertFalse(extractedUnclosed.contains("แน่นอนครับนายท่าน"))

        // 3) Prose before and after raw HTML fragment (<style> + <div> + <script>) with no <html> shell
        val proseAroundFragment = """
            นี่คือโค้ดส่วนหน้าเว็บครับนายท่าน:
            <style>.card{color:#E6C687;}</style>
            <div class="card">Obsidian Gold</div>
            <script>console.log('ready');</script>
            สามารถนำไปทดสอบบน WebView ได้ทันทีครับ
        """.trimIndent()
        val extractedFragment = StudioWebGenerator.extractCleanHtml(proseAroundFragment)
        assertTrue(extractedFragment.startsWith("<!DOCTYPE html>"))
        assertTrue(extractedFragment.endsWith("</html>"))
        assertTrue(extractedFragment.contains("<style>.card{color:#E6C687;}</style>"))
        assertTrue(extractedFragment.contains("<div class=\"card\">Obsidian Gold</div>"))
        assertFalse(extractedFragment.contains("นี่คือโค้ดส่วนหน้าเว็บ"))
        assertFalse(extractedFragment.contains("สามารถนำไปทดสอบ"))
        assertFalse(extractedFragment.contains("```"))

        // 4) <body> fragment without <html> must not double-wrap <body>
        val bodyOnly = "Intro text\n<body><h1>Clean Body</h1></body>\nOutro text"
        val extractedBody = StudioWebGenerator.extractCleanHtml(bodyOnly)
        assertTrue(extractedBody.startsWith("<!DOCTYPE html>"))
        assertTrue(extractedBody.contains("<body><h1>Clean Body</h1></body>"))
        assertEquals(1, Regex("<body\\b", RegexOption.IGNORE_CASE).findAll(extractedBody).count())
        assertFalse(extractedBody.contains("Intro text"))
        assertFalse(extractedBody.contains("Outro text"))
    }

    @Test
    fun saveAndLoadProject_sanitizesPollutedHtmlWithIntroAndCodeFences() = runBlocking {
        val rootDir = tempFolder.newFolder("athens_studio_sanitize")
        val generator = StudioWebGenerator(storageRootDir = rootDir)

        // Save raw response containing intro prose and ```html fences directly
        val dirtyHtml = """
            สวัสดีครับนายท่าน นี่คือหน้าเว็บครับ:
            ```html
            <!DOCTYPE html>
            <html><body><h1>Clean Saved</h1></body></html>
            ```
            เรียบร้อยครับ
        """.trimIndent()

        val saved = generator.saveProjectVersion(projectId = "sanitize_test", htmlCode = dirtyHtml)
        assertTrue(saved.htmlCode.startsWith("<!DOCTYPE html>"))
        assertFalse(saved.htmlCode.contains("```"))
        assertFalse(saved.htmlCode.contains("สวัสดีครับนายท่าน"))
        val diskText = saved.savedFile.readText()
        assertFalse(diskText.contains("```"))
        assertFalse(diskText.contains("สวัสดีครับนายท่าน"))

        // Simulate a legacy dirty file already existing on disk and verify loadProject cleans it
        saved.savedFile.writeText(dirtyHtml)
        val loaded = generator.loadProject("sanitize_test")
        assertNotNull(loaded)
        assertEquals("<!DOCTYPE html>\n<html><body><h1>Clean Saved</h1></body></html>", loaded!!.htmlCode)
        assertFalse(saved.savedFile.readText().contains("```"))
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
    @Test
    fun coldStartCapture_waitsForProjectLoad_andPreservesUndoHistory() = runBlocking {
        val rootDir = tempFolder.newFolder("studio_cold_start_capture")
        val generator = StudioWebGenerator(storageRootDir = rootDir, multimodalExecutor = {
            "<!DOCTYPE html><html><body><h1>Captured Version</h1></body></html>"
        })
        val v1 = "<!DOCTYPE html><html><body><h1>Version 1</h1></body></html>"
        val v2 = "<!DOCTYPE html><html><body><h1>Version 2</h1></body></html>"
        generator.saveProjectVersion("cold_start", v1)
        generator.saveProjectVersion("cold_start", v2, listOf(v1))

        StudioCaptureBus.clear()
        val capture = StudioIncomingCapture("SCREEN", "ZmFrZQ==", prompt = "Rebuild this screen")
        StudioCaptureBus.emitCapture(capture)

        val gate = StudioProjectLoadGate { generator.loadProjectResult("cold_start") }
        val loaded = gate.ensureLoaded() as StudioProjectLoadResult.Loaded
        assertEquals(v2, loaded.snapshot.htmlCode)
        assertEquals(listOf(v1), loaded.snapshot.versionHistory)

        val consumed = StudioCaptureBus.consumeCapture(capture.capturedAtMs)
        assertNotNull(consumed)
        val generated = generator.generateFromVisionOrPrompt(
            projectId = loaded.snapshot.projectId,
            userPrompt = consumed!!.prompt,
            visualAttachment = VisualContextAttachment(consumed.sourceType, consumed.imageBase64, consumed.mimeType),
            existingHistory = loaded.snapshot.versionHistory,
            previousHtml = loaded.snapshot.htmlCode
        )
        assertTrue(generated.success)
        assertEquals(3, generated.project!!.versionNumber)
        assertEquals(v2, generator.undoVersion("cold_start")!!.htmlCode)
        assertEquals(v1, generator.undoVersion("cold_start")!!.htmlCode)
        StudioCaptureBus.clear()
    }

    @Test
    fun loadProjectIoFailure_isNotCached_andNextCallRetriesSuccessfully() = runBlocking {
        val rootDir = tempFolder.newFolder("studio_load_retry")
        val projectDir = java.io.File(rootDir, "retry_project")
        assertTrue(projectDir.mkdirs())
        java.io.File(projectDir, "index.html").writeText(
            "<!DOCTYPE html><html><body><h1>Retry</h1></body></html>"
        )
        val historyPath = java.io.File(projectDir, "history")
        historyPath.writeText("not a directory")

        val generator = StudioWebGenerator(storageRootDir = rootDir)
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        val gate = StudioProjectLoadGate {
            attempts.incrementAndGet()
            generator.loadProjectResult("retry_project")
        }

        assertTrue(gate.ensureLoaded() is StudioProjectLoadResult.LoadFailed)
        assertEquals(1, attempts.get())
        assertTrue(historyPath.delete())
        assertTrue(historyPath.mkdir())
        java.io.File(historyPath, "v001.html").writeText(
            "<!DOCTYPE html><html><body><h1>Older</h1></body></html>"
        )

        val retried = gate.ensureLoaded()
        assertTrue(retried is StudioProjectLoadResult.Loaded)
        assertEquals(2, attempts.get())
        assertEquals(1, (retried as StudioProjectLoadResult.Loaded).snapshot.versionHistory.size)
    }

}
