package com.example.core.evolution

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SelfOtaSecurityTest {
    private val temporaryFiles = mutableListOf<File>()
    private val clients = mutableListOf<OkHttpClient>()

    @After
    fun tearDown() {
        clients.forEach { client ->
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdownNow()
        }
        temporaryFiles.forEach { it.delete() }
    }

    private fun destination(): File = File.createTempFile("athens-ota-test", ".zip")
        .also(temporaryFiles::add)

    private fun response(
        request: Request,
        code: Int,
        message: String,
        location: String? = null,
        bytes: ByteArray = ByteArray(0)
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message(message)
        .apply { if (location != null) header("Location", location) }
        .body(ResponseBody.create(null, bytes))
        .build()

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
    fun artifactDownloadFollowsOneHttpsPresignedRedirectWithoutForwardingAuthorization() {
        val requests = mutableListOf<Request>()
        val artifactBytes = byteArrayOf(0x50, 0x4b, 0x03, 0x04, 0x01, 0x02)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            if (requests.size == 1) {
                response(
                    request = request,
                    code = 302,
                    message = "Found",
                    location = "https://8.8.8.8/artifact.zip?sig=preset",
                )
            } else {
                response(request, 200, "OK", bytes = artifactBytes)
            }
        }.build()
        clients += client

        val result = SelfOtaInstaller.downloadArtifactWithClient(
            url = "https://api.github.com/repos/owner/repo/actions/artifacts/1/zip",
            pat = "ghp_test",
            destination = destination(),
            client = client
        )

        assertTrue(result.exceptionOrNull()?.message.orEmpty(), result.isSuccess)
        assertEquals(2, requests.size)
        assertEquals("Bearer ghp_test", requests[0].header("Authorization"))
        assertNull("Presigned storage request must not receive GitHub Authorization", requests[1].header("Authorization"))
        assertEquals("GET", requests[1].method)
        assertEquals(artifactBytes.toList(), result.getOrThrow().readBytes().toList())
    }

    @Test
    fun artifactDownloadRejectsSecondRedirectHttpAndPrivateRedirectTargets() {
        val secondHopRequests = mutableListOf<Request>()
        val secondHopClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            secondHopRequests += request
            if (secondHopRequests.size == 1) {
                response(request, 302, "Found", "https://8.8.8.8/second")
            } else {
                response(request, 302, "Found", "https://8.8.8.8/third")
            }
        }.build()
        clients += secondHopClient
        val secondHopResult = SelfOtaInstaller.downloadArtifactWithClient(
            "https://api.github.com/repos/owner/repo/actions/artifacts/1/zip",
            "ghp_test",
            destination(),
            secondHopClient
        )
        assertTrue(secondHopResult.isFailure)
        assertEquals("Second redirect must not be requested", 2, secondHopRequests.size)
        assertNull(secondHopRequests[1].header("Authorization"))

        listOf(
            "http://8.8.8.8/insecure.zip",
            "https://127.0.0.1/private.zip"
        ).forEach { target ->
            val requests = mutableListOf<Request>()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                requests += request
                response(request, 302, "Found", target)
            }.build()
            clients += client
            val result = SelfOtaInstaller.downloadArtifactWithClient(
                "https://api.github.com/repos/owner/repo/actions/artifacts/1/zip",
                "ghp_test",
                destination(),
                client
            )
            assertTrue("Unsafe redirect must fail: $target", result.isFailure)
            assertEquals("Unsafe redirect must be rejected before hop two", 1, requests.size)
        }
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
