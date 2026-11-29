package com.example.core.memory

import android.app.Notification
import java.security.MessageDigest
import java.util.Locale

data class NotificationCandidate(
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val subText: String = "",
    val category: String? = null,
    val flags: Int = 0,
    val isGroupSummary: Boolean = false
)

sealed interface NotificationFilterDecision {
    data class Accept(
        val cleanTitle: String,
        val cleanContent: String,
        val cleanAppLabel: String,
        val tags: String,
        val importance: Int,
        val contentHash: String
    ) : NotificationFilterDecision

    data class Reject(val reason: String, val isSensitive: Boolean = false) : NotificationFilterDecision
}

object NotificationFilter {

    private val ignoredPackages = setOf(
        "android",
        "com.android.systemui",
        "com.android.providers.downloads",
        "com.google.android.gms",
        "com.android.vending"
    )

    private val noisyCategories = setOf(
        Notification.CATEGORY_PROGRESS,
        Notification.CATEGORY_TRANSPORT,
        Notification.CATEGORY_SERVICE,
        Notification.CATEGORY_SYSTEM,
        Notification.CATEGORY_NAVIGATION
    )

    private val sensitiveKeywordRegex = Regex(
        """(?i)(\botp\b|one[- ]?time[- ]?(?:pass|code|pin)|verification\s*code|security\s*code|passcode|\bpin\s*(?:code|number)?\b|\bpassword\b|\bcvv\b|\bcvc\b|\b2fa\b|\bmfa\b|secret\s*key|private\s*key|recovery\s*code|รหัส\s*otp|รหัสยืนยัน|รหัสผ่าน|รหัส\s*pin|เลขหลังบัตร|รหัสเข้าสู่ระบบ)"""
    )

    private val sensitiveOtpWithDigitsRegex = Regex(
        """(?i)(?:code|otp|pin|verify|verification|auth|login|รหัส|ยืนยัน|เข้าสู่ระบบ)[^\n\r]{0,36}\b\d{4,8}\b|\b\d{4,8}\b[^\n\r]{0,36}(?:code|otp|pin|verify|verification|รหัส|ยืนยัน)"""
    )

    private val credentialPatternRegex = Regex(
        """(?i)(AIza[0-9A-Za-z\-_]{20,}|sk-[0-9A-Za-z]{16,}|Bearer\s+[0-9A-Za-z._\-]{16,}|\b(?:\d[ -]*?){13,19}\b)"""
    )

    private val whitespaceRegex = Regex("""\s+""")

    fun evaluate(
        candidate: NotificationCandidate,
        selfPackageName: String
    ): NotificationFilterDecision {
        val pkg = candidate.packageName.trim()
        if (pkg.isEmpty() || pkg == selfPackageName || pkg in ignoredPackages) {
            return NotificationFilterDecision.Reject("Ignored package: $pkg")
        }

        if (candidate.isGroupSummary || (candidate.flags and Notification.FLAG_GROUP_SUMMARY) != 0) {
            return NotificationFilterDecision.Reject("Group summary notification")
        }

        if ((candidate.flags and Notification.FLAG_ONGOING_EVENT) != 0 ||
            (candidate.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0
        ) {
            return NotificationFilterDecision.Reject("Ongoing/foreground service notification")
        }

        if (candidate.category != null && candidate.category in noisyCategories) {
            return NotificationFilterDecision.Reject("Noisy category: ${candidate.category}")
        }

        val cleanTitle = normalizeWhitespace(candidate.title).take(120)
        val rawBody = buildString {
            val main = normalizeWhitespace(candidate.text)
            val sub = normalizeWhitespace(candidate.subText)
            if (main.isNotEmpty()) append(main)
            if (sub.isNotEmpty() && !main.contains(sub, ignoreCase = true)) {
                if (isNotEmpty()) append(" • ")
                append(sub)
            }
        }.take(450)

        if (cleanTitle.isBlank() && rawBody.isBlank()) {
            return NotificationFilterDecision.Reject("Empty notification content")
        }

        val combined = "$cleanTitle $rawBody"
        if (containsSensitiveData(combined)) {
            return NotificationFilterDecision.Reject(
                reason = "Filtered sensitive OTP/password/credential content",
                isSensitive = true
            )
        }

        val cleanAppLabel = normalizeWhitespace(candidate.appLabel)
            .ifBlank { pkg.substringAfterLast('.') }
            .take(48)

        val finalTitle = cleanTitle.ifBlank { cleanAppLabel }
        val finalContent = rawBody.ifBlank { finalTitle }
        val importance = resolveImportance(candidate.category)
        val tags = buildTags(cleanAppLabel, candidate.category, "$finalTitle $finalContent")
        val contentHash = computeContentHash(pkg, finalTitle, finalContent)

        return NotificationFilterDecision.Accept(
            cleanTitle = finalTitle,
            cleanContent = finalContent,
            cleanAppLabel = cleanAppLabel,
            tags = tags,
            importance = importance,
            contentHash = contentHash
        )
    }

    fun containsSensitiveData(text: String): Boolean {
        if (text.isBlank()) return false
        return sensitiveKeywordRegex.containsMatchIn(text) ||
            sensitiveOtpWithDigitsRegex.containsMatchIn(text) ||
            credentialPatternRegex.containsMatchIn(text)
    }

    fun computeContentHash(source: String, title: String, content: String): String {
        val canonical = "${source.lowercase(Locale.US)}|${normalizeWhitespace(title).lowercase(Locale.US)}|${normalizeWhitespace(content).lowercase(Locale.US)}"
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    private fun resolveImportance(category: String?): Int {
        return when (category) {
            Notification.CATEGORY_MESSAGE,
            Notification.CATEGORY_EMAIL,
            Notification.CATEGORY_EVENT,
            Notification.CATEGORY_CALL,
            Notification.CATEGORY_REMINDER -> 3
            Notification.CATEGORY_SOCIAL,
            Notification.CATEGORY_STATUS -> 2
            else -> 2
        }
    }

    private fun buildTags(appLabel: String, category: String?, text: String): String {
        val tags = linkedSetOf("notification", appLabel.lowercase(Locale.US))
        if (!category.isNullOrBlank()) {
            tags.add(category.lowercase(Locale.US))
        }
        val lower = text.lowercase(Locale.US)
        if (lower.contains("ประชุม") || lower.contains("meeting") || lower.contains("calendar") || lower.contains("นัด")) {
            tags.add("schedule")
        }
        if (lower.contains("โอน") || lower.contains("ชำระ") || lower.contains("invoice") || lower.contains("payment")) {
            tags.add("finance")
        }
        if (lower.contains("ด่วน") || lower.contains("urgent") || lower.contains("asap")) {
            tags.add("urgent")
        }
        return tags.joinToString(",")
    }

    private fun normalizeWhitespace(input: String): String {
        return input.replace(whitespaceRegex, " ").trim()
    }
}
