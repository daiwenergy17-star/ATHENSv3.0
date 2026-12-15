package com.example.core.autonomous.subagent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class SubAgentProviderCompatibilityTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
        temporaryFolder.delete()
    }

    @Test fun legacyJsonWithoutProviderFieldsLoadsSuccessfully() = runBlocking {
        val file = File(temporaryFolder.root, "legacy.json")
        file.writeText("""{"version":1,"customProfiles":[{"id":"legacy","name":"Legacy Agent","description":"old","systemPrompt":"Do work"}]}""")
        val profile = SubAgentProfileStore(file).listProfiles().first { it.id == "legacy" }
        assertEquals(null, profile.providerId)
        assertEquals(null, profile.modelOverride)
        assertEquals(emptyList<String>(), profile.allowedTools)
    }

    @Test fun providerAndModelOverridePersistAndReachAgentRequest() = runBlocking {
        val store = SubAgentProfileStore(File(temporaryFolder.root, "profiles.json"))
        store.upsertCustomProfile(SubAgentProfile(
            id = "provider-agent", name = "Provider Agent", description = "provider profile",
            systemPrompt = "Be concise", providerId = "OPENROUTER", modelOverride = "openai/gpt-4o-mini"
        )).getOrThrow()
        var captured: SubAgentExecutionRequest? = null
        val orchestrator = SubAgentOrchestrator(
            profileStore = store,
            plannerExecutor = { _, _, _, _ -> listOf(SubAgentTask(id = "t1", profileIdOrName = "provider_agent", instruction = "Inspect")) },
            subAgentExecutor = { request -> captured = request; "received" },
            synthesizerExecutor = { _, results -> results.first().output }
        )
        assertTrue(orchestrator.executeMission("compatibility").success)
        assertNotNull(captured)
        assertEquals("OPENROUTER", captured?.providerId)
        assertEquals("openai/gpt-4o-mini", captured?.modelOverride)
        val reloaded = SubAgentProfileStore(File(temporaryFolder.root, "profiles.json")).findProfile("provider-agent")
        assertEquals("OPENROUTER", reloaded?.providerId)
        assertEquals("openai/gpt-4o-mini", reloaded?.modelOverride)
    }

    @Test fun taskProviderOverrideWinsOverProfileProvider() = runBlocking {
        val store = SubAgentProfileStore(File(temporaryFolder.root, "override.json"))
        store.upsertCustomProfile(SubAgentProfile(
            id = "agent", name = "Agent", description = "Agent", systemPrompt = "Do work",
            providerId = "NVIDIA_NIM", modelOverride = "profile-model"
        )).getOrThrow()
        var captured: SubAgentExecutionRequest? = null
        val orchestrator = SubAgentOrchestrator(
            profileStore = store,
            plannerExecutor = { _, _, _, _ -> listOf(SubAgentTask(
                id = "t1", profileIdOrName = "agent", instruction = "Run",
                providerId = "OPENROUTER", modelOverride = "task-model"
            )) },
            subAgentExecutor = { request -> captured = request; "received" },
            synthesizerExecutor = { _, results -> results.first().output }
        )
        assertTrue(orchestrator.executeMission("override").success)
        assertEquals("OPENROUTER", captured?.providerId)
        assertEquals("task-model", captured?.modelOverride)
    }
}
