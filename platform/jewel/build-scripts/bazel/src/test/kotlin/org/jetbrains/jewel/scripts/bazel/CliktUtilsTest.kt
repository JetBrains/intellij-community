package org.jetbrains.jewel.scripts.bazel

import com.github.ajalt.clikt.core.PrintMessage
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.Test

class CliktUtilsTest {
    @Test
    fun `checkGhTool returns true when gh runs`() = runTest {
        val fakeRunner = FakeCommandRunner { CmdResult.Success("gh version 2.83.0 (2026-11-04)") }

        assertTrue(checkGhTool(fakeRunner))
        assertEquals(listOf("gh --version"), fakeRunner.calls)
    }

    @Test
    fun `checkGhTool returns false when gh fails`() = runTest {
        val fakeRunner = FakeCommandRunner { CmdResult.Failure("gh not found") }

        assertFalse(checkGhTool(fakeRunner))
    }

    @Test
    fun `checkGhTool returns false when the gh process cannot start`() = runTest {
        val fakeRunner = FakeCommandRunner { throw IOException("Cannot run program \"gh\": error=2") }

        assertFalse(checkGhTool(fakeRunner))
    }

    @Test
    fun `exitWithError removes the style codes that are inside of the message`() {
        val error =
            assertFailsWith<PrintMessage> {
                exitWithError("first \u001B[0;31msecond\u001B[0m third\n  * fourth \u001B[31mfifth\u001B[39m")
            }

        // On a terminal with color, the message has one style code at each end.
        val text = error.message.orEmpty().removePrefix("\u001B[0;31m").removeSuffix("\u001B[0m")
        assertEquals("first second third\n  * fourth fifth", text)
        assertEquals(1, error.statusCode)
    }

    @Test
    fun `requireGhTool returns normally when gh is present`() = runTest {
        val fakeRunner = FakeCommandRunner { CmdResult.Success("gh version 2.83.0 (2026-11-04)") }

        requireGhTool(fakeRunner) // Does not throw.
    }

    @Test
    fun `requireGhTool exits with an error when the gh process cannot start`() = runTest {
        val fakeRunner = FakeCommandRunner { throw IOException("Cannot run program \"gh\": error=2") }

        assertFailsWith<PrintMessage> { requireGhTool(fakeRunner) }
    }

    @Test
    fun `requireGhTool exits with an error when gh is absent`() = runTest {
        val fakeRunner = FakeCommandRunner { CmdResult.Failure("gh not found") }

        assertFailsWith<PrintMessage> { requireGhTool(fakeRunner) }
    }
}
