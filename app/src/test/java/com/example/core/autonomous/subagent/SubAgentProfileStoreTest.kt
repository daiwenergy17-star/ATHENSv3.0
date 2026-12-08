package com.example.core.autonomous.subagent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SubAgentProfileStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newStoreFile(): File =
        File(File(tempFolder.root, "athens_subagents"), "profiles.json")

    @Test
    fun builtInProfiles_alwaysLoadedAndProtectedFromDeleteOrOverwrite() = runBlocking {
        val store = SubAgentProfileStore(newStoreFile())

        val initial = store.listProfiles()
        assertEquals(4, initial.size)
        assertTrue(initial.all { it.isBuiltIn })
        assertEquals(
            setOf("Researcher", "Builder", "System Ops", "Verifier"),
            initial.map { it.name }.toSet()
        )

        // Built-in profiles cannot be deleted by ID or display name
        assertFalse(store.deleteCustomProfile("researcher"))
        assertFalse(store.deleteCustomProfile("System Ops"))
        assertFalse(store.deleteCustomProfile("VERIFIER"))
        assertEquals(4, store.listProfiles().size)

        // Built-in profiles cannot be overwritten by upsertCustomProfile
        val overwriteAttempt = store.upsertCustomProfile(
            SubAgentProfile(
                id = "builder",
                name = "Builder",
                description = "Fake override",
                systemPrompt = "Override attempt",
                allowedTools = listOf("get_device_telemetry")
            )
        )
        assertTrue(overwriteAttempt.isFailure)
        assertEquals(4, store.listProfiles().size)
    }

    @Test
    fun customProfiles_persistReloadUpdateAndDeleteCleanly() = runBlocking {
        val file = newStoreFile()
        val store = SubAgentProfileStore(file)

        val created = store.upsertCustomProfile(
            SubAgentProfile(
                id = "",
                name = "LAN Debugger",
                description = "Diagnoses local network sockets and ports",
                systemPrompt = "Focus on LAN and socket troubleshooting.",
                allowedTools = listOf("scan_local_network", "send_raw_socket_command")
            )
        ).getOrThrow()

        assertFalse(created.isBuiltIn)
        assertEquals("lan_debugger", created.id)
        assertTrue(file.exists())

        // Reload from disk using a brand-new store instance
        val reloadedStore = SubAgentProfileStore(file)
        val foundByName = reloadedStore.findProfile("LAN Debugger")
        assertNotNull(foundByName)
        assertEquals("lan_debugger", foundByName?.id)
        assertEquals(listOf("scan_local_network", "send_raw_socket_command"), foundByName?.allowedTools)

        // Update existing custom profile
        val updated = reloadedStore.upsertCustomProfile(
            created.copy(description = "Updated LAN & HTTP debugger")
        ).getOrThrow()
        assertEquals("Updated LAN & HTTP debugger", updated.description)
        assertEquals(5, reloadedStore.listProfiles().size)

        // Delete custom profile and verify persistence
        assertTrue(reloadedStore.deleteCustomProfile("LAN Debugger"))
        assertNull(reloadedStore.findProfile("lan_debugger"))
        assertEquals(4, SubAgentProfileStore(file).listProfiles().size)
    }

    @Test
    fun customProfiles_enforceMaximumOfSixteenPermanentEntries() = runBlocking {
        val store = SubAgentProfileStore(newStoreFile())

        for (i in 1..SubAgentProfileStore.MAX_CUSTOM_PROFILES) {
            val res = store.upsertCustomProfile(
                SubAgentProfile(
                    id = "custom_$i",
                    name = "Specialist $i",
                    description = "Desc $i",
                    systemPrompt = "Prompt $i",
                    allowedTools = listOf("get_device_telemetry")
                )
            )
            assertTrue("Expected custom #$i to succeed", res.isSuccess)
        }

        assertEquals(4 + 16, store.listProfiles().size)

        // 17th distinct custom profile must be rejected
        val overflow = store.upsertCustomProfile(
            SubAgentProfile(
                id = "custom_17",
                name = "Specialist 17",
                description = "Too many",
                systemPrompt = "Prompt 17",
                allowedTools = listOf("get_device_telemetry")
            )
        )
        assertTrue(overflow.isFailure)

        // Updating an existing custom profile still succeeds at capacity
        val updateExisting = store.upsertCustomProfile(
            SubAgentProfile(
                id = "custom_1",
                name = "Specialist 1",
                description = "Refined desc",
                systemPrompt = "Refined prompt",
                allowedTools = listOf("get_device_telemetry")
            )
        )
        assertTrue(updateExisting.isSuccess)

        // Deleting one frees a slot for a new custom profile
        assertTrue(store.deleteCustomProfile("custom_1"))
        val afterFree = store.upsertCustomProfile(
            SubAgentProfile(
                id = "custom_17",
                name = "Specialist 17",
                description = "Now fits",
                systemPrompt = "Prompt 17",
                allowedTools = listOf("get_device_telemetry")
            )
        )
        assertTrue(afterFree.isSuccess)
    }


    @Test
    fun corruptedJson_listProfilesReturnsBuiltInsAndRecordsReadFailure() = runBlocking {
        val file = newStoreFile().apply {
            parentFile?.mkdirs()
            writeText("{ this is not valid JSON", Charsets.UTF_8)
        }
        val store = SubAgentProfileStore(file)

        val profiles = store.listProfiles()

        assertEquals(4, profiles.size)
        assertTrue(profiles.all { it.isBuiltIn })
        assertTrue(store.lastReadError?.contains("JSON") == true)
        assertTrue(file.readText(Charsets.UTF_8).startsWith("{ this is not valid JSON"))
    }

    @Test
    fun corruptedJson_upsertAndDeleteFailWithoutOverwritingOriginalFile() = runBlocking {
        val upsertFile = newStoreFile().apply {
            parentFile?.mkdirs()
            writeText("{ broken profile data", Charsets.UTF_8)
        }
        val originalUpsertContent = upsertFile.readText(Charsets.UTF_8)
        val upsertStore = SubAgentProfileStore(upsertFile)

        val upsertResult = upsertStore.upsertCustomProfile(
            SubAgentProfile(
                id = "safe_profile",
                name = "Safe Profile",
                description = "Must not overwrite corrupt data",
                systemPrompt = "Preserve the original profile file.",
                allowedTools = emptyList()
            )
        )

        assertTrue(upsertResult.isFailure)
        assertTrue(upsertResult.exceptionOrNull()?.message?.contains("JSON") == true)
        assertEquals(originalUpsertContent, upsertFile.readText(Charsets.UTF_8))

        val deleteFile = File(upsertFile.parentFile, "delete_profiles.json").apply {
            writeText("{ broken profile data", Charsets.UTF_8)
        }
        val originalDeleteContent = deleteFile.readText(Charsets.UTF_8)
        val deleteStore = SubAgentProfileStore(deleteFile)
        var deleteFailure: IllegalStateException? = null
        try {
            deleteStore.deleteCustomProfile("missing_profile")
        } catch (failure: IllegalStateException) {
            deleteFailure = failure
        }

        assertNotNull("Delete must report a clear failure", deleteFailure)
        assertTrue(deleteFailure?.message?.contains("JSON") == true)
        assertEquals(originalDeleteContent, deleteFile.readText(Charsets.UTF_8))
    }

    @Test
    fun missingProfileFile_allowsCreatingAndPersistingCustomProfile() = runBlocking {
        val file = newStoreFile()
        assertFalse(file.exists())
        val store = SubAgentProfileStore(file)

        val result = store.upsertCustomProfile(
            SubAgentProfile(
                id = "first_custom",
                name = "First Custom",
                description = "Created when no profile file exists",
                systemPrompt = "Persist this custom profile.",
                allowedTools = listOf("get_device_telemetry")
            )
        )

        assertTrue(result.isSuccess)
        assertTrue(file.exists())
        val reloaded = SubAgentProfileStore(file).findProfile("first_custom")
        assertNotNull(reloaded)
        assertEquals("First Custom", reloaded?.name)
        assertFalse(reloaded?.isBuiltIn ?: true)
    }

    @Test
    fun toolValidator_stripsUnknownAndRecursiveTools() {
        val registered = setOf(
            "get_device_telemetry",
            "scan_local_network",
            "execute_sandbox_script",
            "delegate_to_sub_agents",
            "create_sub_agent",
            "delete_sub_agent",
            "cancel_sub_agents",
            "list_sub_agents"
        )

        val validation = SubAgentToolValidator.validateAllowedTools(
            requestedTools = listOf(
                "get_device_telemetry",
                "delegate_to_sub_agents",
                "create_sub_agent",
                "delete_sub_agent",
                "cancel_sub_agents",
                "hallucinated_magic_tool",
                "scan_local_network",
                "get_device_telemetry", // duplicate
                "  "
            ),
            registeredTools = registered
        )

        assertEquals(
            listOf("get_device_telemetry", "scan_local_network"),
            validation.allowedTools
        )
        assertEquals(
            listOf("delegate_to_sub_agents", "create_sub_agent", "delete_sub_agent", "cancel_sub_agents"),
            validation.rejectedRecursiveTools
        )
        assertEquals(
            listOf("hallucinated_magic_tool"),
            validation.rejectedUnknownTools
        )
    }
}
