package com.example.service

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
    companion object {
        @Volatile private var instance: AthensAccessibilityService? = null
        private val mutableState = MutableStateFlow(AthensAccessibilityState())
        val state: StateFlow<AthensAccessibilityState> = mutableState.asStateFlow()
        internal fun current(): AthensAccessibilityService? = instance
    }
}
