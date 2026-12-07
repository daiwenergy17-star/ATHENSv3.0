package com.example.core.evolution

import okhttp3.OkHttpClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfOtaSecurityTest {
    @Test
    fun githubPatIsAttachedOnlyToExactHttpsAllowlistedHosts() {
        val allowed = listOf(
            "https://api.github.com/repos/owner/repo/actions/artifacts",
            "https://github.com/owner/repo/releases",
            "https://uploads.github.com/repos/owner/repo/releases/assets/1"
        )
        allowed.forEach { assertTrue(it, SelfOtaInstaller.shouldAttachGitHubPat(it, "ghp_test")) }

        val rejected = listOf(
            "http://api.github.com/repos/owner/repo",
            "https://github.com.evil.example/owner/repo",
            "https://api.github.com.evil.example/repos/owner/repo",
            "https://notgithub.com/owner/repo",
            "https://evilgithub.com/owner/repo",
            "https://uploads.github.com.evil.example/asset"
        )
        rejected.forEach { assertFalse(it, SelfOtaInstaller.shouldAttachGitHubPat(it, "ghp_test")) }
        assertFalse(SelfOtaInstaller.shouldAttachGitHubPat(allowed.first(), ""))
    }

    @Test
    fun redirectFollowingIsDisabledForArtifactDownloads() {
        val client = OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        val safe = SelfOtaInstaller.redirectSafeClient(client)
        assertFalse(safe.followRedirects)
        assertFalse(safe.followSslRedirects)
        assertTrue(client.followRedirects)
    }
}
