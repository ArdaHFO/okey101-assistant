package com.okey101.assistant.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class ProfileFilesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun namesThatCollapsedToOneLegacyPathHaveDistinctKeys() {
        assertNotEquals(ProfileFiles.key("Masa / 1"), ProfileFiles.key("Masa ? 1"))
        assertNotEquals(ProfileFiles.key("Masa A"), ProfileFiles.key("masa a"))
        assertEquals(ProfileFiles.key("Masa A"), ProfileFiles.key("Masa A"))
    }

    @Test
    fun loadsOnlyExplicitlyConfirmedTemplateNames() {
        assertTrue(ProfileFiles.isConfirmedTemplate("tpl_confirmed_9234_M13.png"))
        assertTrue(ProfileFiles.isConfirmedTemplate("tpl_confirmed_-42_SAHTE.png"))
        assertFalse(ProfileFiles.isConfirmedTemplate("tpl_9234_M13.png"))
        assertFalse(ProfileFiles.isConfirmedTemplate("tpl_confirmed_9234_M20.png"))
        assertFalse(ProfileFiles.isConfirmedTemplate("../tpl_confirmed_9234_M13.png"))
    }

    @Test
    fun interruptedWriteKeepsThePreviousProfileAndCleansTheTempFile() {
        val target = folder.newFile("profile.json")
        target.writeText("previous")
        val failure = runCatching {
            ProfileFiles.writeAtomically(target) {
                it.write("incomplete".toByteArray())
                throw IOException("interrupted")
            }
        }
        assertTrue(failure.isFailure)
        assertEquals("previous", target.readText())
        assertEquals(listOf("profile.json"), folder.root.list().orEmpty().toList())
        ProfileFiles.writeAtomically(target) { it.write("complete".toByteArray()) }
        assertEquals("complete", target.readText())
    }
}
