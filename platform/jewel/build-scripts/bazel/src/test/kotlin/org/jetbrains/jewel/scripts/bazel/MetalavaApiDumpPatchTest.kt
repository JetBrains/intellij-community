@file:Suppress("IO_FILE_USAGE")

package org.jetbrains.jewel.scripts.bazel

import java.io.File
import java.io.IOException
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import org.junit.Test

class MetalavaApiDumpPatchTest {
    private val workspaceDir = createSafeTempDir("metalava-api-dump-patch-test")
    private val referenceDump = workspaceDir.resolve("platform/jewel/ui/metalava/ui-api-0.44.0.txt")
    private val currentDump = workspaceDir.resolve("platform/jewel/ui/build/reports/metalava/ui-api-current.txt")

    private fun patchWith(output: ProcessOutput): PatchGenerationResult =
        generateApiDumpPatch(referenceDump, currentDump, workspaceDir) { _, _ -> output }

    @Test
    fun `generateApiDumpPatch labels both sides with the path of the reference dump in the workspace`() {
        var command = emptyList<String>()
        var workingDir: File? = null

        generateApiDumpPatch(referenceDump, currentDump, workspaceDir) { receivedCommand, receivedWorkingDir ->
            command = receivedCommand
            workingDir = receivedWorkingDir
            ProcessOutput(0, "", "")
        }

        assertEquals(
            listOf(
                "diff",
                "-u",
                "--label",
                "a/platform/jewel/ui/metalava/ui-api-0.44.0.txt",
                "--label",
                "b/platform/jewel/ui/metalava/ui-api-0.44.0.txt",
                referenceDump.absolutePath,
                currentDump.absolutePath,
            ),
            command,
        )
        assertEquals(workspaceDir, workingDir)
    }

    @Test
    fun `generateApiDumpPatch reports no changes when diff exits with 0`() {
        assertEquals(PatchGenerationResult.NoChanges, patchWith(ProcessOutput(0, "", "")))
    }

    @Test
    fun `generateApiDumpPatch adds a line feed to a diff that does not end with one`() {
        val result = patchWith(ProcessOutput(1, "--- a/x\n+++ b/x\n-old\n+new", ""))

        assertEquals(PatchGenerationResult.Generated("--- a/x\n+++ b/x\n-old\n+new\n"), result)
    }

    @Test
    fun `generateApiDumpPatch does not change a diff that ends with a line feed`() {
        val result = patchWith(ProcessOutput(1, "--- a/x\n+++ b/x\n-old\n+new\n", ""))

        assertEquals(PatchGenerationResult.Generated("--- a/x\n+++ b/x\n-old\n+new\n"), result)
    }

    @Test
    fun `generateApiDumpPatch fails when diff reports a difference without a patch`() {
        assertIs<PatchGenerationResult.DiffFailed>(patchWith(ProcessOutput(1, "  \n", "")))
    }

    @Test
    fun `generateApiDumpPatch fails with the error text when diff exits with 2`() {
        val result = patchWith(ProcessOutput(2, "", "diff: missing operand\n"))

        val failure = assertIs<PatchGenerationResult.DiffFailed>(result)
        assertContains(failure.message, "exited with code 2")
        assertContains(failure.message, "diff: missing operand")
    }

    @Test
    fun `generateApiDumpPatch reports that diff is unavailable when the process does not start`() {
        val result =
            generateApiDumpPatch(referenceDump, currentDump, workspaceDir) { _, _ ->
                throw IOException("Cannot run program \"diff\"")
            }

        assertEquals(PatchGenerationResult.DiffUnavailable, result)
    }

    @Test
    fun `writeApiDumpPatch creates the directory and writes the patch`() {
        val patchFile = workspaceDir.resolve("reports-${System.nanoTime()}/metalava/ui-api-current.patch")

        val result = writeApiDumpPatch(patchFile, "the patch\n")

        assertEquals(PatchWriteResult.Success(patchFile), result)
        assertEquals("the patch\n", patchFile.readText())
    }
}
