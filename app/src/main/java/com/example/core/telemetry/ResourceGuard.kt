package com.example.core.telemetry

enum class GuardSeverity {
    NOMINAL,
    CAUTION,
    BLOCKED
}

data class ResourceGuardDecision(
    val severity: GuardSeverity,
    val message: String,
    val canLoadModel: Boolean
)

class ResourceGuard(
    private val telemetryCollector: DeviceTelemetryCollector
) {
    fun evaluateModelLoad(modelFileSizeBytes: Long): ResourceGuardDecision {
        val snapshot = telemetryCollector.capture()
        val estimatedRequiredRamMb = ((modelFileSizeBytes / (1024L * 1024L)) * 1.35)
            .toLong()
            .coerceAtLeast(512L)

        if (snapshot.isLowMemory || snapshot.availableRamMb < 450L) {
            return ResourceGuardDecision(
                severity = GuardSeverity.BLOCKED,
                message = "หน่วยความจำ RAM เหลือเพียง ${snapshot.availableRamMb} MB (ต่ำกว่าเกณฑ์ปลอดภัย 450 MB) ระบบขอระงับการโหลดโมเดลเพื่อป้องกันอาการ Crash ครับนายท่าน",
                canLoadModel = false
            )
        }

        if (snapshot.batteryTempCelsius >= 45.0) {
            return ResourceGuardDecision(
                severity = GuardSeverity.BLOCKED,
                message = "อุณหภูมิแบตเตอรี่สูงถึง ${snapshot.batteryTempCelsius}°C เกินเกณฑ์ Thermal Guard (45°C) กรุณาพักเครื่องสักครู่ครับนายท่าน",
                canLoadModel = false
            )
        }

        if (modelFileSizeBytes > 0L && snapshot.availableRamMb < estimatedRequiredRamMb) {
            return ResourceGuardDecision(
                severity = GuardSeverity.CAUTION,
                message = "RAM ว่างปัจจุบัน ${snapshot.availableRamMb} MB อาจตึงตัวสำหรับโมเดลนี้ (แนะนำ ~${estimatedRequiredRamMb} MB) แต่ Sovereign Override อนุญาตให้ลองโหลดได้ครับ",
                canLoadModel = true
            )
        }

        return ResourceGuardDecision(
            severity = GuardSeverity.NOMINAL,
            message = "ทรัพยากรพร้อมสมบูรณ์ (RAM ว่าง ${snapshot.availableRamMb} MB • Temp ${snapshot.batteryTempCelsius}°C)",
            canLoadModel = true
        )
    }

    fun shouldEvictLoadedModel(): Boolean {
        val snapshot = telemetryCollector.capture()
        return snapshot.isLowMemory || snapshot.availableRamMb < CRITICAL_RAM_EVICT_MB
    }

    fun evaluateStorageForDownload(requiredBytes: Long = 1_500_000_000L): ResourceGuardDecision {
        val snapshot = telemetryCollector.capture()
        val freeBytes = (snapshot.freeStorageGb * 1024.0 * 1024.0 * 1024.0).toLong()
        return if (freeBytes < requiredBytes) {
            ResourceGuardDecision(
                severity = GuardSeverity.BLOCKED,
                message = "พื้นที่จัดเก็บไม่เพียงพอ (ว่าง ${snapshot.freeStorageGb} GB) สำหรับดาวน์โหลดโมเดลครับนายท่าน",
                canLoadModel = false
            )
        } else {
            ResourceGuardDecision(
                severity = GuardSeverity.NOMINAL,
                message = "พื้นที่จัดเก็บพร้อมใช้งาน (ว่าง ${snapshot.freeStorageGb} GB)",
                canLoadModel = true
            )
        }
    }

    fun evaluateStorageForImport(requiredBytes: Long): ResourceGuardDecision {
        if (requiredBytes <= 0L) {
            return ResourceGuardDecision(
                severity = GuardSeverity.NOMINAL,
                message = "พร้อมนำเข้าไฟล์โมเดล",
                canLoadModel = true
            )
        }
        val snapshot = telemetryCollector.capture()
        val freeBytes = (snapshot.freeStorageGb * 1024.0 * 1024.0 * 1024.0).toLong()
        return if (freeBytes > 0L && freeBytes < requiredBytes + 128_000_000L) {
            val requiredGb = String.format(java.util.Locale.US, "%.2f", requiredBytes / (1024.0 * 1024.0 * 1024.0))
            ResourceGuardDecision(
                severity = GuardSeverity.BLOCKED,
                message = "พื้นที่จัดเก็บว่าง ${snapshot.freeStorageGb} GB ไม่พอคัดลอกไฟล์ขนาด $requiredGb GB ครับนายท่าน",
                canLoadModel = false
            )
        } else {
            ResourceGuardDecision(
                severity = GuardSeverity.NOMINAL,
                message = "พื้นที่จัดเก็บเพียงพอสำหรับนำเข้าโมเดล (${snapshot.freeStorageGb} GB ว่าง)",
                canLoadModel = true
            )
        }
    }

    companion object {
        const val CRITICAL_RAM_EVICT_MB = 450L
    }
}
