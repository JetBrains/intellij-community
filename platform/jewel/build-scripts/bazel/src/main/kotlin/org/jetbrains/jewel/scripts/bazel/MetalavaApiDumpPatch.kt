@file:Suppress("IO_FILE_USAGE")

package org.jetbrains.jewel.scripts.bazel

import java.io.File
import java.io.IOException

/** The outcome of an attempt to make a patch from two API dump files. */
internal sealed interface PatchGenerationResult {
    /** [diffText] is the unified diff. */
    data class Generated(val diffText: String) : PatchGenerationResult

    /** The two files are equal, so there is no patch. */
    data object NoChanges : PatchGenerationResult

    /** The `diff` executable is not available on this system. */
    data object DiffUnavailable : PatchGenerationResult

    /** The `diff` command failed. [message] describes the error. */
    data class DiffFailed(val message: String) : PatchGenerationResult
}

/**
 * Makes a unified patch that turns [referenceDump], the stored API dump, into [currentDump], the dump of the current
 * sources.
 *
 * Both labels of the patch are the path of [referenceDump] relative to [workspaceDir], with the `a/` and `b/`
 * prefixes. So `git apply` in [workspaceDir] changes the stored dump in place.
 */
internal fun generateApiDumpPatch(
    referenceDump: File,
    currentDump: File,
    workspaceDir: File,
    processRunner: ProcessRunner,
): PatchGenerationResult {
    val label = referenceDump.relativeToOrSelf(workspaceDir).invariantSeparatorsPath
    val command =
        listOf(
            "diff",
            "-u",
            "--label",
            "a/$label",
            "--label",
            "b/$label",
            referenceDump.absolutePath,
            currentDump.absolutePath,
        )

    val output =
        try {
            processRunner.run(command, workspaceDir)
        } catch (_: IOException) {
            return PatchGenerationResult.DiffUnavailable
        }

    // `diff` exits with 0 for equal files, with 1 for different files, and with 2 or more for an error.
    return when (output.exitCode) {
        0 -> PatchGenerationResult.NoChanges
        1 ->
            if (output.stdout.isBlank()) {
                PatchGenerationResult.DiffFailed(
                    "The 'diff' command reported file differences but did not produce a patch."
                )
            } else {
                PatchGenerationResult.Generated(output.stdout.ensureTrailingNewline())
            }
        else ->
            PatchGenerationResult.DiffFailed(
                buildString {
                    append("The 'diff' command exited with code ${output.exitCode}.")
                    val errorText = output.stderr.trim()
                    if (errorText.isNotEmpty()) {
                        appendLine()
                        append(errorText)
                    }
                }
            )
    }
}

private fun String.ensureTrailingNewline(): String =
    if (endsWith(System.lineSeparator())) this else this + System.lineSeparator()

/** The outcome of an attempt to write a patch file. */
internal sealed interface PatchWriteResult {
    data class Success(val patchFile: File) : PatchWriteResult

    /** [message] describes the error. */
    data class Failure(val message: String) : PatchWriteResult
}

internal fun writeApiDumpPatch(patchFile: File, patchText: String): PatchWriteResult =
    try {
        patchFile.parentFile.mkdirs()
        patchFile.writeText(patchText, Charsets.UTF_8)
        PatchWriteResult.Success(patchFile)
    } catch (e: IOException) {
        PatchWriteResult.Failure(
            "Failed to write patch file '${patchFile.absolutePath}': ${e.message ?: e.javaClass.name}"
        )
    }
