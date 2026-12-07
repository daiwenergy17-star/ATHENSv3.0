package com.example.core.vision

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.example.service.AthensAmbientService

class ScreenCaptureConsentActivity : ComponentActivity() {

    private var autoAnalyzeAfterCapture: Boolean = true
    private var promptAfterCapture: String = DEFAULT_SCREEN_PROMPT
    private var targetStudioAfterCapture: Boolean = false

    private val consentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            AthensAmbientService.attachMediaProjection(
                context = applicationContext,
                resultCode = result.resultCode,
                projectionData = data,
                autoAnalyze = autoAnalyzeAfterCapture,
                prompt = promptAfterCapture,
                targetStudio = targetStudioAfterCapture
            )
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        autoAnalyzeAfterCapture = intent?.getBooleanExtra(EXTRA_AUTO_ANALYZE, true) ?: true
        promptAfterCapture = intent?.getStringExtra(EXTRA_PROMPT) ?: DEFAULT_SCREEN_PROMPT
        targetStudioAfterCapture = intent?.getBooleanExtra(EXTRA_TARGET_STUDIO, false) ?: false

        val projectionMgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (projectionMgr == null) {
            finish()
            return
        }
        consentLauncher.launch(projectionMgr.createScreenCaptureIntent())
    }

    companion object {
        const val EXTRA_AUTO_ANALYZE = "extra_auto_analyze"
        const val EXTRA_PROMPT = "extra_prompt"
        const val EXTRA_TARGET_STUDIO = "extra_target_studio"
        const val DEFAULT_SCREEN_PROMPT = "ช่วยวิเคราะห์สิ่งที่อยู่บนหน้าจอตอนนี้แบบกระชับ และจดจำบริบทสำคัญลง Total Recall Memory ให้ด้วยครับ"

        fun createIntent(
            context: Context,
            autoAnalyze: Boolean = true,
            prompt: String = DEFAULT_SCREEN_PROMPT,
            targetStudio: Boolean = false
        ): Intent {
            return Intent(context, ScreenCaptureConsentActivity::class.java).apply {
                putExtra(EXTRA_AUTO_ANALYZE, autoAnalyze)
                putExtra(EXTRA_PROMPT, prompt)
                putExtra(EXTRA_TARGET_STUDIO, targetStudio)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }
}
