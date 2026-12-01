package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

data class AthensAccessibilityState(val connected: Boolean = false, val activePackageName: String? = null)

class AthensAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        mutableState.value = AthensAccessibilityState(connected = true)
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString()
        if (pkg != null && pkg != applicationContext.packageName) {
            mutableState.value = mutableState.value.copy(activePackageName = pkg)
        }
    }
    override fun onInterrupt() = Unit
    override fun onUnbind(intent: android.content.Intent?): Boolean {
        clearInstance()
        return super.onUnbind(intent)
    }
    override fun onDestroy() {
        clearInstance()
        super.onDestroy()
    }
    private fun clearInstance() {
        if (instance === this) {
            instance = null
            mutableState.value = AthensAccessibilityState()
        }
    }

    suspend fun dispatchTap(x: Float, y: Float, durationMs: Long = 80L): Boolean {
        val safeX = x.coerceAtLeast(0f)
        val safeY = y.coerceAtLeast(0f)
        val path = Path().apply { moveTo(safeX, safeY) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(20L, 1_500L))
        return dispatchPathGesture(GestureDescription.Builder().addStroke(stroke).build(), durationMs + 1_500L)
    }

    suspend fun dispatchSwipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 320L
    ): Boolean {
        val path = Path().apply {
            moveTo(startX.coerceAtLeast(0f), startY.coerceAtLeast(0f))
            lineTo(endX.coerceAtLeast(0f), endY.coerceAtLeast(0f))
        }
        val clampedDuration = durationMs.coerceIn(50L, 2_500L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, clampedDuration)
        return dispatchPathGesture(GestureDescription.Builder().addStroke(stroke).build(), clampedDuration + 1_500L)
    }

    private suspend fun dispatchPathGesture(gesture: GestureDescription, timeoutMs: Long): Boolean {
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val handler = Handler(Looper.getMainLooper())
                val dispatched = runCatching {
                    dispatchGesture(
                        gesture,
                        object : GestureResultCallback() {
                            override fun onCompleted(gestureDescription: GestureDescription?) {
                                if (cont.isActive) cont.resume(true)
                            }

                            override fun onCancelled(gestureDescription: GestureDescription?) {
                                if (cont.isActive) cont.resume(false)
                            }
                        },
                        handler
                    )
                }.getOrDefault(false)
                if (!dispatched && cont.isActive) {
                    cont.resume(false)
                }
            }
        } ?: false
    }

    companion object {
        @Volatile private var instance: AthensAccessibilityService? = null
        private val mutableState = MutableStateFlow(AthensAccessibilityState())
        val state: StateFlow<AthensAccessibilityState> = mutableState.asStateFlow()
        internal fun current(): AthensAccessibilityService? = instance
    }
}
