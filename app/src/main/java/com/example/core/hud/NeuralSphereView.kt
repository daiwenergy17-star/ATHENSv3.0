package com.example.core.hud

import android.annotation.SuppressLint
import android.graphics.Color
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONArray
import org.json.JSONObject

private const val NEURAL_SPHERE_ASSET_URL = "file:///android_asset/hud/neural_sphere.html"

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun NeuralSphereView(
    audioRmsNormalized: Float = 0f,
    activeSubAgentRole: String = "System Ops",
    activeSubAgentStatus: String = "Active",
    isShutdownAlerting: Boolean = false,
    shutdownAlertMessage: String = "",
    userTranscript: String = "",
    assistantSummary: String = "",
    isSpeaking: Boolean = false,
    heroMetricValue: String = "",
    heroMetricUnit: String = "",
    statLines: List<Pair<String, String>> = emptyList(),
    modifier: Modifier = Modifier
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var isPageReady by remember { mutableStateOf(false) }

    LaunchedEffect(audioRmsNormalized, isPageReady) {
        if (isPageReady) {
            val clamped = audioRmsNormalized.coerceIn(0f, 1f)
            webViewRef?.evaluateJavascript("window.updateAudioPulse($clamped);", null)
        }
    }

    LaunchedEffect(activeSubAgentRole, activeSubAgentStatus, isPageReady) {
        if (isPageReady) {
            val escapedRole = JSONObject.quote(activeSubAgentRole)
            val escapedStatus = JSONObject.quote(activeSubAgentStatus)
            webViewRef?.evaluateJavascript(
                "window.setActiveSubAgent($escapedRole, $escapedStatus);",
                null
            )
        }
    }

    LaunchedEffect(isShutdownAlerting, shutdownAlertMessage, isPageReady) {
        if (isPageReady) {
            val escapedMsg = JSONObject.quote(shutdownAlertMessage)
            webViewRef?.evaluateJavascript(
                "window.triggerShutdownAlert($isShutdownAlerting, $escapedMsg);",
                null
            )
        }
    }

    LaunchedEffect(userTranscript, isPageReady) {
        if (isPageReady) {
            webViewRef?.evaluateJavascript(
                "window.setUserTranscript(" + JSONObject.quote(userTranscript) + ");",
                null
            )
        }
    }

    LaunchedEffect(isSpeaking, isPageReady) {
        if (isPageReady) {
            webViewRef?.evaluateJavascript("window.setHudSpeaking($isSpeaking);", null)
        }
    }

    LaunchedEffect(isSpeaking, assistantSummary, userTranscript, isPageReady) {
        if (isPageReady && isSpeaking) {
            val statsArray = JSONArray()
            statLines.forEach { (label, value) ->
                statsArray.put(JSONObject().put("label", label).put("value", value))
            }
            val payload = JSONObject()
                .put("heroLabel", "NEURAL SYNC")
                .put("heroValue", heroMetricValue.ifBlank { "—" })
                .put("heroUnit", heroMetricUnit)
                .put("stats", statsArray)
                .put(
                    "summary",
                    assistantSummary.trim().take(160).ifBlank { "Neural sync in progress…" }
                )
            val json = JSONObject.quote(payload.toString())
            webViewRef?.evaluateJavascript("window.spawnSyncedCards($json);", null)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.let { view ->
                runCatching {
                    view.stopLoading()
                    view.destroy()
                }
            }
            webViewRef = null
            isPageReady = false
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                setBackgroundColor(Color.BLACK)
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = false
                    allowFileAccess = true
                    cacheMode = WebSettings.LOAD_NO_CACHE
                }
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        isPageReady = true
                    }
                }
                loadUrl(NEURAL_SPHERE_ASSET_URL)
                webViewRef = this
            }
        }
    )
}
