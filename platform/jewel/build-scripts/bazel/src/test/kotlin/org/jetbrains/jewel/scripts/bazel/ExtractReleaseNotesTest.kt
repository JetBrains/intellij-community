package org.jetbrains.jewel.scripts.bazel

import com.github.ajalt.clikt.command.test
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.testing.CliktCommandTestResult
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private fun prViewJson(url: String, body: String, title: String): String =
    JsonObject(mapOf("url" to JsonPrimitive(url), "body" to JsonPrimitive(body), "title" to JsonPrimitive(title)))
        .toString()

/** Runs [processPr] on a PR whose description is [body]. */
private suspend fun processBody(body: String): PrProcessingResult {
    val runner = FakeCommandRunner { CmdResult.Success(prViewJson("url", body, "title")) }
    return processPr(CommitInfo("abc123", "42", null), isVerbose = false, File("."), runner)
}

/**
 * Answers the git calls of [resolveCommitRange] from a small fake history.
 *
 * @param newestBump The newest commit that changes the version.
 * @param bumpsOfRelease The commits that add or remove the version of the requested release, newest first.
 * @param notesCommitBefore For a bump commit, the newest commit before it that added a release header.
 * @param bumpBetween For a bump commit, a version bump between that notes commit and the bump commit.
 */
private fun gitRunner(
    newestBump: String = "",
    bumpsOfRelease: String = "",
    notesCommitBefore: Map<String, String> = emptyMap(),
    bumpBetween: Map<String, String> = emptyMap(),
): FakeCommandRunner = FakeCommandRunner { command ->
    val answer =
        when {
            "--pickaxe-regex" in command -> notesCommitBefore.entries.firstOrNull { " ${it.key}^ " in command }?.value
            ".." in command -> bumpBetween.entries.firstOrNull { "..${it.key}^ " in command }?.value
            "-S" in command -> bumpsOfRelease
            else -> newestBump
        }
    CmdResult.Success(answer.orEmpty())
}

private const val PR_URL = "https://github.com/JetBrains/intellij-community/pull"

/**
 * Runs [block] and collects the text that it prints to the standard output and to the standard error.
 *
 * @return The result of [block], and the printed text.
 */
private suspend fun <T> capturePrintedText(block: suspend () -> T): Pair<T, String> {
    val originalOut = System.out
    val originalErr = System.err
    val buffer = ByteArrayOutputStream()
    val stream = PrintStream(buffer, true, Charsets.UTF_8)

    System.setOut(stream)
    System.setErr(stream)
    val result =
        try {
            block()
        } finally {
            System.setOut(originalOut)
            System.setErr(originalErr)
        }
    return result to buffer.toString(Charsets.UTF_8)
}

/** Builds the message of a commit that landed through the PR [prNumber]. */
private fun commitMessage(subject: String, prNumber: String): String = "$subject\n\ncloses $PR_URL/$prNumber\n"

/**
 * A fake Jewel root folder and a fake history for a full run of [ExtractReleaseNotesCommand]. The version in
 * development is 0.45, and `RELEASE NOTES.md` is [sampleReleaseNotes], with the sections of 0.44 and 0.43.
 *
 * @param root An empty folder. It gets `gradle.properties` and `RELEASE NOTES.md`.
 * @param commits The message of each commit of the release that the run reads, newest first. The key is the hash.
 * @param prBodies The description of each PR. The script cannot read a PR whose description is `null`.
 */
private class FakeRelease(root: File, commits: Map<String, String>, prBodies: Map<String, String?>) {
    val draft = File(root, "new_release_notes.md")

    val runner = FakeCommandRunner { command ->
        when {
            command == "gh --version" -> CmdResult.Success("gh version 2.83.0")
            command.startsWith("gh pr view ") -> {
                val prNumber = command.split(" ")[3]
                val body = prBodies[prNumber]
                if (body == null) {
                    CmdResult.Failure("HTTP 401: Bad credentials")
                } else {
                    CmdResult.Success(prViewJson("$PR_URL/$prNumber", body, "Title of $prNumber"))
                }
            }
            command.startsWith("git show -s --format=%B ") ->
                CmdResult.Success(commits.getValue(command.substringAfterLast(' ')))
            // The second form of this call asks for the commits that are older than the version bump. There are none.
            command.startsWith("git log --pretty=format:%H ") ->
                CmdResult.Success(if (command.endsWith("^ -- .")) "" else commits.keys.joinToString("\n"))
            "--pickaxe-regex" in command ->
                CmdResult.Success(
                    when {
                        " bump045^ " in command -> "notes044"
                        " bump044^ " in command -> "notes043"
                        else -> ""
                    }
                )
            ".." in command -> CmdResult.Success("")
            "-S" in command -> CmdResult.Success("bump045\nbump044")
            else -> CmdResult.Success("bump045")
        }
    }

    private val command = ExtractReleaseNotesCommand(runner) { root }

    init {
        File(root, "gradle.properties").writeText("kotlin.code.style=official\njewel.release.version=0.45.0\n")
        File(root, "RELEASE NOTES.md").writeText(sampleReleaseNotes)
    }

    /** The text that the last [run] printed with `println` and with the print helpers of the scripts. */
    var printedText: String = ""
        private set

    suspend fun run(vararg args: String): CliktCommandTestResult {
        val (result, text) = capturePrintedText { command.test(args.toList()) }
        printedText = text
        return result
    }

    val prViewCalls: List<String>
        get() = runner.calls.filter { it.startsWith("gh pr view ") }
}

private val sampleReleaseNotes =
    """
    # Jewel Release Notes

    See [#9999](https://github.com/JetBrains/intellij-community/pull/9999) for the format.

    ## v0.44 (2026-11-26)

    ### Bug fixes

    * **JEWEL-1457** A fix ([#3751](https://github.com/JetBrains/intellij-community/pull/3751))
    * **JEWEL-1472** A fix in two lines
      ([#3756](https://github.com/JetBrains/intellij-community/pull/3756))
    * **JEWEL-1472** A second note of the same PR
      ([#3756](https://github.com/JetBrains/intellij-community/pull/3756))

    ## v0.43 (2026-11-17)

    * **JEWEL-225** A feature ([#3690](https://github.com/JetBrains/intellij-community/pull/3690))

    ## v0.39.1 (2026-07-24)

    * **JEWEL-1374** A fix with no link

    ## Earlier versions (0.27 and lower)

    * An old note ([#711](https://github.com/JetBrains/intellij-community/pull/711))
    """
        .trimIndent()

class ExtractReleaseNotesTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test
    fun `run writes the draft from the PRs of the Jewel commits and skips the commit of another team`() = runTest {
        val release =
            FakeRelease(
                temporaryFolder.newFolder(),
                commits =
                    mapOf(
                        "c2" to commitMessage("IJPL-1 A change of another team", "3802"),
                        "c1" to commitMessage("[JEWEL-1500] Add a thing", "3801"),
                    ),
                prBodies =
                    mapOf(
                        "3801" to "## Release notes\n\n### New features\n * Added a thing\n",
                        "3802" to "## Release notes\n\n### New features\n * A note of another team\n",
                    ),
            )

        val result = release.run()

        assertEquals(0, result.statusCode)
        assertEquals(
            "### New features\n\n * **JEWEL-1500** Added a thing ([#3801]($PR_URL/3801))\n\n",
            release.draft.readText(),
        )
        assertEquals(
            listOf("gh pr view 3801 --repo JetBrains/intellij-community --json url,body,title"),
            release.prViewCalls,
        )
    }

    @Test
    fun `run writes no draft and deletes the old draft when it cannot read a PR`() = runTest {
        val release =
            FakeRelease(
                temporaryFolder.newFolder(),
                commits =
                    mapOf(
                        "c2" to commitMessage("[JEWEL-1501] Fix a thing", "3803"),
                        "c1" to commitMessage("[JEWEL-1500] Add a thing", "3801"),
                    ),
                prBodies = mapOf("3801" to "## Release notes\n * Added a thing\n", "3803" to null),
            )
        release.draft.writeText("The draft of an earlier run")

        val result = release.run()

        assertEquals(1, result.statusCode)
        assertTrue("Could not read 1 PR(s). The draft was not written." in result.output)
        assertTrue("#3803" in result.output && "HTTP 401: Bad credentials" in result.output)
        assertFalse(release.draft.exists())
    }

    @Test
    fun `run stops when the range has no commit`() = runTest {
        val release = FakeRelease(temporaryFolder.newFolder(), commits = emptyMap(), prBodies = emptyMap())

        val result = release.run()

        assertEquals(1, result.statusCode)
        assertTrue("There is nothing to draft." in result.output)
        assertFalse(release.draft.exists())
    }

    @Test
    fun `check passes when the section links each PR with notes, and it does not touch the draft`() = runTest {
        val release =
            FakeRelease(
                temporaryFolder.newFolder(),
                commits =
                    mapOf(
                        "c2" to commitMessage("[JEWEL-1472] Skip image state", "3756"),
                        "c1" to commitMessage("[JEWEL-1457] Replace JNA", "3751"),
                    ),
                prBodies =
                    mapOf(
                        "3751" to "## Release notes\n### Bug fixes\n * A fix\n",
                        "3756" to "## Release notes\n### Bug fixes\n * A fix in two lines\n",
                    ),
            )
        release.draft.writeText("The draft of an earlier run")

        val result = release.run("--release", "0.44", "--check")

        assertEquals(0, result.statusCode)
        assertEquals("The draft of an earlier run", release.draft.readText())
        assertTrue("git log --pretty=format:%H notes043..notes044 -- ." in release.runner.calls)
        assertTrue("--- CHECK OF v0.44 ---" in release.printedText)
        assertTrue("✅ 2 PR(s) with release notes are in the section." in release.printedText)
    }

    @Test
    fun `run warns about a section with no list item and about text outside of the list items`() = runTest {
        val release =
            FakeRelease(
                temporaryFolder.newFolder(),
                commits =
                    mapOf(
                        "c2" to commitMessage("[JEWEL-1501] Fix a thing", "3900"),
                        "c1" to commitMessage("[JEWEL-1500] Add a thing", "3801"),
                    ),
                prBodies =
                    mapOf(
                        "3801" to "## Release notes\nThis PR has one note.\n * Added a thing\n",
                        "3900" to "## Release notes\n\n### Bug fixes\n *\n",
                    ),
            )

        val result = release.run()

        assertEquals(0, result.statusCode)
        assertTrue(release.draft.exists())
        assertTrue("1 PR(s) have a malformed release notes section: #3900." in release.printedText)
        assertTrue(
            "1 PR(s) have text in the release notes section that is not in a list item: #3801." in release.printedText
        )
        assertTrue("[MalformedReleaseNotes] - 1 PRs" in release.printedText)
    }

    @Test
    fun `check fails when no section links a PR with notes`() = runTest {
        val release =
            FakeRelease(
                temporaryFolder.newFolder(),
                commits =
                    mapOf(
                        "c2" to commitMessage("[JEWEL-1500] Add a thing", "3900"),
                        "c1" to commitMessage("[JEWEL-1457] Replace JNA", "3751"),
                    ),
                prBodies =
                    mapOf(
                        "3751" to "## Release notes\n### Bug fixes\n * A fix\n",
                        "3900" to "## Release notes\n### New features\n * Added a thing\n",
                    ),
            )

        val result = release.run("--release", "0.44", "--check")

        assertEquals(1, result.statusCode)
        assertTrue("The notes of 1 PR(s) are in no section of RELEASE NOTES.md." in result.output)
    }

    @Test
    fun `check fails for a release notes section with no list item with text`() = runTest {
        val release =
            FakeRelease(
                temporaryFolder.newFolder(),
                commits =
                    mapOf(
                        "c2" to commitMessage("[JEWEL-1500] Add a thing", "3900"),
                        "c1" to commitMessage("[JEWEL-1501] Fix a thing", "3901"),
                    ),
                prBodies =
                    mapOf(
                        "3900" to "## Release notes\n\n### New features\n *\n\n### Bug fixes\n *\n",
                        "3901" to "## Release notes\n",
                    ),
            )

        val result = release.run("--release", "0.44", "--check")

        assertEquals(1, result.statusCode)
        assertTrue("The release notes section of 2 PR(s) is malformed." in result.output)
        assertTrue("❌ 2 PR(s) have a malformed release notes section:" in release.printedText)
    }

    @Test
    fun `check passes for a section with no list item when the notes link that PR`() = runTest {
        val release =
            FakeRelease(
                temporaryFolder.newFolder(),
                commits = mapOf("c1" to commitMessage("[JEWEL-1457] Replace JNA", "3751")),
                prBodies = mapOf("3751" to "## Release notes\nSee the description above.\n"),
            )

        val result = release.run("--release", "0.44", "--check")

        assertEquals(0, result.statusCode)
    }

    @Test
    fun `check stops before it reads a PR when the notes have no section for the version`() = runTest {
        val release =
            FakeRelease(
                temporaryFolder.newFolder(),
                commits = mapOf("c1" to commitMessage("[JEWEL-1500] Add a thing", "3801")),
                prBodies = mapOf("3801" to "## Release notes\n * Added a thing\n"),
            )

        val result = release.run("--check")

        assertEquals(1, result.statusCode)
        assertTrue("RELEASE NOTES.md has no section for v0.45." in result.output)
        assertTrue(release.prViewCalls.isEmpty())
        assertTrue(release.runner.calls.none { it.startsWith("git show ") })
    }

    @Test
    fun `getIndentation returns the count of leading whitespace characters`() {
        assertEquals(0, getIndentation("no indent"))
        assertEquals(3, getIndentation("   indented"))
        assertEquals(0, getIndentation(""))
    }

    @Test
    fun `cleanupEntry removes a trailing dot and trims`() {
        assertEquals("Some fix", " Some fix.".cleanupEntry(null))
    }

    @Test
    fun `cleanupEntry removes a plain issue id prefix`() {
        assertEquals("Some fix", "JEWEL-100 Some fix.".cleanupEntry("JEWEL-100"))
    }

    @Test
    fun `cleanupEntry removes a bold issue id prefix`() {
        assertEquals("Some fix", "**JEWEL-100** Some fix.".cleanupEntry("JEWEL-100"))
    }

    @Test
    fun `formatReleaseNotesLine renders the issue id in bold when present`() {
        val note = ReleaseNoteItem("JEWEL-100", "Fixed the thing", "42", "https://github.com/x/y/pull/42")

        assertEquals(
            " * **JEWEL-100** Fixed the thing ([#42](https://github.com/x/y/pull/42))",
            formatReleaseNotesLine(note),
        )
    }

    @Test
    fun `formatReleaseNotesLine omits the issue id marker when absent`() {
        val note = ReleaseNoteItem(null, "Fixed the thing", "42", "https://github.com/x/y/pull/42")

        assertEquals(" * Fixed the thing ([#42](https://github.com/x/y/pull/42))", formatReleaseNotesLine(note))
    }

    @Test
    fun `formatReleaseNotesLine appends non-blank continuation lines after the first`() {
        val note = ReleaseNoteItem(null, "Fixed the thing\n  with extra detail", "42", "url")

        assertEquals(" * Fixed the thing ([#42](url))\n  with extra detail", formatReleaseNotesLine(note))
    }

    @Test
    fun `formatReleaseNotesLine omits continuation lines that are all blank`() {
        val note = ReleaseNoteItem(null, "Fixed the thing\n\n", "42", "url")

        assertEquals(" * Fixed the thing ([#42](url))", formatReleaseNotesLine(note))
    }

    @Test
    fun `processLine on a header line updates the current section`() {
        val notes = mutableMapOf<String, MutableList<ReleaseNoteItem>>()

        val (nextIndex, nextSection) = processLine(0, listOf("## New features"), "Other", null, "42", "url", notes)

        assertEquals(1, nextIndex)
        assertEquals("New features", nextSection)
        assertTrue(notes.isEmpty())
    }

    @Test
    fun `processLine on a blank line skips it and keeps the current section`() {
        val notes = mutableMapOf<String, MutableList<ReleaseNoteItem>>()

        val (nextIndex, nextSection) = processLine(0, listOf(""), "Other", null, "42", "url", notes)

        assertEquals(1, nextIndex)
        assertEquals("Other", nextSection)
    }

    @Test
    fun `processLine on a single-line list item records one note under the current section`() {
        val notes = mutableMapOf<String, MutableList<ReleaseNoteItem>>()
        val lines = listOf("* First item", "* Second item")

        val (nextIndex, _) = processLine(0, lines, "Other", "JEWEL-123", "42", "url", notes)

        assertEquals(1, nextIndex)
        assertEquals(listOf(ReleaseNoteItem("JEWEL-123", "First item", "42", "url")), notes.getValue("Other"))
    }

    @Test
    fun `processLine also recognizes dash bullets as list items`() {
        val notes = mutableMapOf<String, MutableList<ReleaseNoteItem>>()

        processLine(0, listOf("- Dash item"), "Other", null, "42", "url", notes)

        assertEquals("Dash item", notes["Other"]!!.single().description)
    }

    @Test
    fun `processLine folds indented continuation lines into the same note`() {
        val notes = mutableMapOf<String, MutableList<ReleaseNoteItem>>()
        val lines = listOf("* First item", "  continuation", "* Second item")

        val (nextIndex, _) = processLine(0, lines, "Other", null, "42", "url", notes)

        assertEquals(2, nextIndex)
        assertEquals("First item\n  continuation", notes["Other"]!!.single().description)
    }

    @Test
    fun `processLine stops a list item at the next header`() {
        val notes = mutableMapOf<String, MutableList<ReleaseNoteItem>>()
        val lines = listOf("* First item", "## New section")

        val (nextIndex, _) = processLine(0, lines, "Other", null, "42", "url", notes)

        assertEquals(1, nextIndex)
    }

    @Test
    fun `processLine skips a line that is neither blank, a header, nor a list item`() {
        val notes = mutableMapOf<String, MutableList<ReleaseNoteItem>>()

        val (nextIndex, nextSection) =
            processLine(0, listOf("Just prose, not a list item."), "Other", null, "42", "url", notes)

        assertEquals(1, nextIndex)
        assertEquals("Other", nextSection)
        assertTrue(notes.isEmpty())
    }

    @Test
    fun `processPr extracts release notes from the PR body`() = runTest {
        val body =
            """
            Some description here, unrelated to release notes.

            ## Release Notes

            * Fixed the first thing
            * Fixed the second thing

            ## Testing
            Not part of release notes.
            """
                .trimIndent()
        val json = prViewJson("https://github.com/x/y/pull/42", body, "My PR title")
        val runner = FakeCommandRunner { CmdResult.Success(json) }

        val result = processPr(CommitInfo("abc123", "42", "JEWEL-100"), isVerbose = false, File("."), runner)

        assertEquals(PrProcessingStatus.Extracted, result.status)
        assertEquals("My PR title", result.prTitle)
        assertEquals(
            listOf(
                ReleaseNoteItem("JEWEL-100", "Fixed the first thing", "42", "https://github.com/x/y/pull/42"),
                ReleaseNoteItem("JEWEL-100", "Fixed the second thing", "42", "https://github.com/x/y/pull/42"),
            ),
            result.notes.getValue("Other"),
        )
    }

    @Test
    fun `processPr matches the release notes header case-insensitively`() = runTest {
        val body = "## release notes\n\n* A fix"
        val json = prViewJson("url", body, "title")
        val runner = FakeCommandRunner { CmdResult.Success(json) }

        val result = processPr(CommitInfo("abc123", "42", null), isVerbose = false, File("."), runner)

        assertEquals(PrProcessingStatus.Extracted, result.status)
    }

    @Test
    fun `processPr reports MalformedReleaseNotes when the release notes heading has one hash`() = runTest {
        val result = processBody("# Release notes\n\n### Bug fixes\n- Fixed a thing\n")

        assertEquals(PrProcessingStatus.MalformedReleaseNotes, result.status)
        assertTrue(result.notes.isEmpty())
    }

    @Test
    fun `processPr reports NoReleaseNotes when no release notes header is found`() = runTest {
        val json = prViewJson("url", "Just a description, no headers at all.", "title")
        val runner = FakeCommandRunner { CmdResult.Success(json) }

        val result = processPr(CommitInfo("abc123", "42", null), isVerbose = false, File("."), runner)

        assertEquals(PrProcessingStatus.NoReleaseNotes, result.status)
    }

    @Test
    fun `processPr reports BlankReleaseNotes when the section has no content`() = runTest {
        val body = "## Release Notes\n\n\n## Testing\nSomething"
        val json = prViewJson("url", body, "title")
        val runner = FakeCommandRunner { CmdResult.Success(json) }

        val result = processPr(CommitInfo("abc123", "42", null), isVerbose = false, File("."), runner)

        assertEquals(PrProcessingStatus.BlankReleaseNotes, result.status)
    }

    @Test
    fun `processPr reports MalformedReleaseNotes when the section is the template with empty list items`() = runTest {
        val body = "## Release notes\n\n### New features\n *\n\n### Bug fixes\n *\n"
        val runner = FakeCommandRunner { CmdResult.Success(prViewJson("url", body, "title")) }

        val result = processPr(CommitInfo("abc123", "42", null), isVerbose = false, File("."), runner)

        assertEquals(PrProcessingStatus.MalformedReleaseNotes, result.status)
        assertTrue(result.notes.isEmpty())
    }

    @Test
    fun `processPr reports MalformedReleaseNotes when the section has text but no list item`() = runTest {
        for (sectionText in listOf("None", "N/A", "This change has no visible effect.")) {
            val body = "## Release notes\n\n$sectionText\n"
            val runner = FakeCommandRunner { CmdResult.Success(prViewJson("url", body, "title")) }

            val result = processPr(CommitInfo("abc123", "42", null), isVerbose = false, File("."), runner)

            assertEquals(PrProcessingStatus.MalformedReleaseNotes, result.status, "section text: $sectionText")
        }
    }

    @Test
    fun `processPr keeps the list items with text and drops the empty ones`() = runTest {
        val body = "## Release notes\n\n### New features\n * Added a thing\n *\n\n### Bug fixes\n *\n"
        val runner = FakeCommandRunner { CmdResult.Success(prViewJson("url", body, "title")) }

        val result = processPr(CommitInfo("abc123", "42", null), isVerbose = false, File("."), runner)

        assertEquals(PrProcessingStatus.Extracted, result.status)
        assertEquals(setOf("New features"), result.notes.keys)
        assertEquals(listOf("Added a thing"), result.notes.getValue("New features").map { it.description })
    }

    @Test
    fun `processPr does not read a line that starts with bold text as a list item`() = runTest {
        val body = "## Release notes\n\n**Note:** this change has no visible effect.\n---\n"

        assertEquals(PrProcessingStatus.MalformedReleaseNotes, processBody(body).status)
    }

    @Test
    fun `processPr reads two list items that have the same indentation as two notes`() = runTest {
        val result = processBody("## Release notes\n * First\n * Second\n")

        assertEquals(listOf("First", "Second"), result.notes.getValue("Other").map { it.description })
    }

    @Test
    fun `processPr ends the section at the next heading of the same level`() = runTest {
        val body = "### Release notes\n#### Bug fixes\n* Fixed a thing\n### Testing\n* Ran the sample\n"

        val result = processBody(body)

        assertEquals(setOf("Bug fixes"), result.notes.keys)
        assertEquals(listOf("Fixed a thing"), result.notes.getValue("Bug fixes").map { it.description })
    }

    @Test
    fun `processPr reports BlankReleaseNotes when the subsections have the level of the release notes heading`() =
        runTest {
            val body = "### Release notes\n### New features\n* Added a thing\n"

            assertEquals(PrProcessingStatus.BlankReleaseNotes, processBody(body).status)
        }

    @Test
    fun `processPr ignores a release notes heading that is in a code block`() = runTest {
        val body = "## Changes\n```\n## Release notes\n* Not a note\n```\n"

        assertEquals(PrProcessingStatus.NoReleaseNotes, processBody(body).status)
    }

    @Test
    fun `processPr keeps a code block of a list item as text of that note`() = runTest {
        val body = "## Release notes\n* Use the new API:\n  ```\n  # not a heading\n  * not an item\n  ```\n* Second\n"

        val notes = processBody(body).notes.getValue("Other")

        assertEquals(2, notes.size)
        assertTrue("# not a heading" in notes[0].description && "* not an item" in notes[0].description)
        assertEquals("Second", notes[1].description)
    }

    @Test
    fun `processPr does not read a list item that is in an HTML comment`() = runTest {
        val result = processBody("## Release notes\n<!--\n* An example of a note\n-->\n* A real note\n")

        assertEquals(listOf("A real note"), result.notes.getValue("Other").map { it.description })
        assertEquals(
            PrProcessingStatus.BlankReleaseNotes,
            processBody("## Release notes\n<!-- * An example of a note -->\n").status,
        )
    }

    @Test
    fun `processPr marks a section that has notes and also text outside of the list items`() = runTest {
        assertTrue(processBody("## Release notes\nThis PR has one note.\n* A note\n").hasTextOutsideItems)
        assertFalse(processBody("## Release notes\n### Bug fixes\n* A note\n  * A detail\n").hasTextOutsideItems)
    }

    @Test
    fun `findFencedLines does not read a line that starts with a code span as a fence`() {
        val lines = "```code``` and text\n## Release notes\n~~~ a`b\nc\n~~~".lines()

        assertEquals(setOf(2, 3, 4), findFencedLines(lines))
    }

    @Test
    fun `processPr finds the release notes after a line that starts with a code span`() = runTest {
        val result = processBody("```gh pr view``` fails here.\n\n## Release notes\n* A note\n")

        assertEquals(listOf("A note"), result.notes.getValue("Other").map { it.description })
    }

    @Test
    fun `processPr removes the style codes from the message of a failed command`() = runTest {
        val styledMessage =
            "\n\u001B[0;31mCommand 'gh pr view 42' failed with exit code 1\u001B[0m\u001B[0;31m:\u001B[0m\n" +
                "\u001B[0;31mHTTP 401: Bad credentials\u001B[0m\n"
        val runner = FakeCommandRunner { error(styledMessage) }

        val result = processPr(CommitInfo("abc123", "42", null), isVerbose = false, File("."), runner)

        assertEquals(PrProcessingStatus.Error, result.status)
        assertEquals(
            "❌ Error processing PR: Command 'gh pr view 42' failed with exit code 1: HTTP 401: Bad credentials",
            result.logMessages.last(),
        )
    }

    @Test
    fun `describeFailedPrs gives a text with no style code, also when a log message has one`() {
        val styledLog = "❌ Error processing PR: \u001B[0;31mCommand failed\u001B[0m \u001B[31mHTTP 401\u001B[39m"
        val results =
            listOf(
                PrProcessingResult("5", "[ERROR]", PrProcessingStatus.Error, logMessages = listOf(styledLog)),
                PrProcessingResult("6", "[ERROR]", PrProcessingStatus.Error, logMessages = listOf(styledLog)),
            )

        val text = describeFailedPrs(results, isCheck = false).orEmpty()

        assertFalse('\u001B' in text)
        assertEquals(
            "Could not read 2 PR(s). The draft was not written.\n" +
                "  * #5: ❌ Error processing PR: Command failed HTTP 401\n" +
                "  * #6: ❌ Error processing PR: Command failed HTTP 401",
            text,
        )
    }

    @Test
    fun `findFencedLines finds the lines of each code block, with the lines of the fences`() {
        val lines = "a\n```kotlin\nb\n~~~\n```\nc\n~~~~\nd\n~~~~".lines()

        assertEquals(setOf(1, 2, 3, 4, 6, 7, 8), findFencedLines(lines))
    }

    @Test
    fun `describePrsWithTextOutsideItems names the PRs, and returns null when there are none`() {
        assertNull(describePrsWithTextOutsideItems(emptyList()))
        assertEquals(
            "⚠️ 1 PR(s) have text in the release notes section that is not in a list item: #3801. " +
                "The draft does not have that text. Read their descriptions.",
            describePrsWithTextOutsideItems(listOf("3801")),
        )
    }

    @Test
    fun `processPr truncates the body at the CURSOR_SUMMARY marker before looking for release notes`() = runTest {
        val body = "No release notes here.\n<!-- CURSOR_SUMMARY -->\n## Release Notes\n\n* Hidden fix"
        val json = prViewJson("url", body, "title")
        val runner = FakeCommandRunner { CmdResult.Success(json) }

        val result = processPr(CommitInfo("abc123", "42", null), isVerbose = false, File("."), runner)

        assertEquals(PrProcessingStatus.NoReleaseNotes, result.status)
    }

    @Test
    fun `processPr reports Error status when the gh output is not valid JSON`() = runTest {
        val runner = FakeCommandRunner { CmdResult.Success("not json") }

        val result = processPr(CommitInfo("abc123", "42", null), isVerbose = false, File("."), runner)

        assertEquals(PrProcessingStatus.Error, result.status)
        assertEquals("[ERROR]", result.prTitle)
    }

    @Test
    fun `processPr keeps the output of the failed command in the error message`() = runTest {
        val runner = FakeCommandRunner { CmdResult.Failure("HTTP 401: Bad credentials") }

        val result = processPr(CommitInfo("abc123", "42", null), isVerbose = false, File("."), runner)

        assertEquals(PrProcessingStatus.Error, result.status)
        assertTrue("HTTP 401: Bad credentials" in result.logMessages.last())
    }

    @Test
    fun `resolveCommitRange starts at the newest version bump when no release is given`() = runTest {
        val runner = gitRunner(newestBump = "bump045\n")

        val range = resolveCommitRange(release = null, File("."), runner).gitRange

        assertEquals("bump045..HEAD", range)
        assertEquals("git log -1 --format=%H -Gjewel.release.version= -- gradle.properties", runner.calls.first())
    }

    @Test
    fun `resolveCommitRange starts at the notes commit of the previous release when it is older than the bump`() =
        runTest {
            val runner = gitRunner(newestBump = "bump045", notesCommitBefore = mapOf("bump045" to "notes044\n"))

            val range = resolveCommitRange(release = null, File("."), runner).gitRange

            assertEquals("notes044..HEAD", range)
            assertTrue(
                "git log -1 --format=%H --pickaxe-regex -S^##.v[0-9]+[.][0-9]+.[(] bump045^ -- 'RELEASE NOTES.md'" in
                    runner.calls
            )
            assertTrue(
                "git log -1 --format=%H -Gjewel.release.version= notes044..bump045^ -- gradle.properties" in
                    runner.calls
            )
        }

    @Test
    fun `resolveCommitRange starts at the bump when another bump is between it and the notes commit`() = runTest {
        val runner =
            gitRunner(
                newestBump = "bump045",
                notesCommitBefore = mapOf("bump045" to "notes043"),
                bumpBetween = mapOf("bump045" to "bump044"),
            )

        val range = resolveCommitRange(release = null, File("."), runner).gitRange

        assertEquals("bump045..HEAD", range)
    }

    @Test
    fun `resolveCommitRange ends where the next release starts for a finished release`() = runTest {
        val runner =
            gitRunner(
                bumpsOfRelease = "bump045\nbump044",
                notesCommitBefore = mapOf("bump044" to "notes043", "bump045" to "notes044"),
            )

        val range = resolveCommitRange(release = "0.44.0", File("."), runner).gitRange

        assertEquals("notes043..notes044", range)
        assertEquals("git log --format=%H -Sjewel.release.version=0.44.0 -- gradle.properties", runner.calls.first())
    }

    @Test
    fun `resolveCommitRange ends at HEAD when no commit sets a later version`() = runTest {
        val runner = gitRunner(bumpsOfRelease = "bump045")

        val range = resolveCommitRange(release = "0.45.0", File("."), runner).gitRange

        assertEquals("bump045..HEAD", range)
    }

    @Test
    fun `resolveCommitRange adds the patch number to a two-part release`() = runTest {
        val runner = gitRunner(bumpsOfRelease = "bump045\nbump044")

        resolveCommitRange(release = "0.44", File("."), runner)

        assertEquals("git log --format=%H -Sjewel.release.version=0.44.0 -- gradle.properties", runner.calls.first())
    }

    @Test
    fun `resolveCommitRange fails when no commit sets the release`() = runTest {
        val runner = gitRunner()

        assertFailsWith<UsageError> { resolveCommitRange(release = "0.99", File("."), runner) }
    }

    @Test
    fun `resolveCommitRange fails without a git call when the release is not a version`() = runTest {
        val runner = gitRunner(bumpsOfRelease = "bump045")

        assertFailsWith<UsageError> { resolveCommitRange(release = "0.44 --all", File("."), runner) }
        assertTrue(runner.calls.isEmpty())
    }

    @Test
    fun `resolveCommitRange fails without a git call for a release older than the first supported one`() = runTest {
        val runner = gitRunner(bumpsOfRelease = "bump035")

        assertFailsWith<UsageError> { resolveCommitRange(release = "0.35", File("."), runner) }
        assertFailsWith<UsageError> { resolveCommitRange(release = "0.9.1", File("."), runner) }
        assertTrue(runner.calls.isEmpty())
    }

    @Test
    fun `resolveCommitRange accepts the first supported release and a later major version`() = runTest {
        assertEquals(
            "bump036..bump037",
            resolveCommitRange(release = "0.36", File("."), gitRunner(bumpsOfRelease = "bump037\nbump036")).gitRange,
        )
        assertEquals(
            "bump10..HEAD",
            resolveCommitRange(release = "1.0", File("."), gitRunner(bumpsOfRelease = "bump10")).gitRange,
        )
    }

    @Test
    fun `resolveCommitRange reports the bump commit and the commits before it`() = runTest {
        val runner = gitRunner(newestBump = "bump045", notesCommitBefore = mapOf("bump045" to "notes044"))

        val range = resolveCommitRange(release = null, File("."), runner)

        assertEquals(ReleaseRange(start = "notes044", end = "HEAD", bump = "bump045"), range)
        assertEquals("notes044..bump045^", range.beforeBumpGitRange)
    }

    @Test
    fun `ReleaseRange has no commits before the bump when the release starts at its bump`() {
        assertNull(ReleaseRange(start = "bump045", end = "HEAD", bump = "bump045").beforeBumpGitRange)
    }

    @Test
    fun `findPrsBeforeBump returns each PR once, in the order of the PR numbers`() {
        val prCommits =
            listOf(
                CommitInfo("c1", "3678", null),
                CommitInfo("c2", "3662", "JEWEL-1440"),
                CommitInfo("c3", "3662", "JEWEL-1440"),
                CommitInfo("c4", "3700", null),
            )

        assertEquals(listOf("3662", "3678"), findPrsBeforeBump(prCommits, setOf("c1", "c2", "c3")))
    }

    @Test
    fun `describePrsBeforeBump names the PRs, and returns null when there are none`() {
        assertNull(describePrsBeforeBump(emptyList()))
        assertEquals(
            "⚠️ 2 PR(s) landed before the version bump of this release: #3662, #3678. " +
                "The artifacts of the previous release can contain them. Check which release shipped them.",
            describePrsBeforeBump(listOf("3662", "3678")),
        )
    }

    @Test
    fun `isJewelSubject accepts only a subject that starts with a Jewel issue ID`() {
        assertTrue(isJewelSubject("[JEWEL-1440] JDialogRenderer loses Escape on a nested submenu"))
        assertTrue(isJewelSubject("[JEWEL-1397, JEWEL-1441] Run showcase e2e scenarios in both hosts"))
        assertTrue(isJewelSubject("[JEWEL-1029] [JEWEL-1230] Reimplement `Dropdown` component"))

        assertFalse(isJewelSubject("[compose] IJPL-244729 IDE now throws exception on attempt to use Compose UI"))
        assertFalse(isJewelSubject("IJPL-176416 New Icons API"))
        assertFalse(isJewelSubject("misc [jewel] Add Modifier.resizeHostOnContentSizeChange"))
        assertFalse(isJewelSubject("[jewel] JEWEL-1139 Upgrade Compose Multiplatform platform libraries"))
        assertFalse(isJewelSubject("[JEWEL] Add release notes extractor script"))
        assertFalse(isJewelSubject("Set 0.31 release date"))
        assertFalse(isJewelSubject(""))
    }

    @Test
    fun `findIssueIds reads each ID in the brackets at the start of the subject`() {
        assertEquals("JEWEL-1440", findIssueIds("[JEWEL-1440] JDialogRenderer loses Escape on a nested submenu"))
        assertEquals(
            "JEWEL-1397, JEWEL-1441",
            findIssueIds("[JEWEL-1397, JEWEL-1441] Run showcase e2e scenarios in both hosts"),
        )
        assertEquals(
            "JEWEL-1029, JEWEL-1230",
            findIssueIds("[JEWEL-1029] [JEWEL-1230] Reimplement `Dropdown` component"),
        )
    }

    @Test
    fun `findIssueIds ignores a bracket that is not at the start of the subject`() {
        assertEquals("JEWEL-123", findIssueIds("[JEWEL-123] Fix [foo] bar"))
        assertEquals("JEWEL-123", findIssueIds("[JEWEL-123] See [JEWEL-456] for the cause"))
    }

    @Test
    fun `findIssueIds returns null when the subject does not start with a Jewel issue ID`() {
        assertNull(findIssueIds("IJPL-176416 New Icons API"))
        assertNull(findIssueIds("[compose] IJPL-244729 IDE now throws exception on attempt to use Compose UI"))
        assertNull(findIssueIds("Fix [JEWEL-123] in the middle of the subject"))
        assertNull(findIssueIds(""))
    }

    @Test
    fun `toSectionVersion removes a zero patch number and keeps the other forms`() {
        assertEquals("0.44", toSectionVersion("0.44.0"))
        assertEquals("0.44", toSectionVersion("0.44"))
        assertEquals("0.39.1", toSectionVersion("0.39.1"))
        assertEquals("1.0", toSectionVersion("1.0"))
    }

    @Test
    fun `findJewelVersion reads the version from the properties text`() {
        val properties = "kotlin.code.style=official\n\njewel.release.version=0.45.0\nbundled.jdk.version=25\n"

        assertEquals("0.45.0", findJewelVersion(properties))
        assertNull(findJewelVersion("kotlin.code.style=official\n"))
    }

    @Test
    fun `findPrsBySection collects the PR links of each version section`() {
        val prsBySection = findPrsBySection(sampleReleaseNotes)

        assertEquals(listOf("0.44", "0.43", "0.39.1"), prsBySection.keys.toList())
        assertEquals(setOf("3751", "3756"), prsBySection["0.44"])
        assertEquals(setOf("3690"), prsBySection["0.43"])
        assertEquals(emptySet(), prsBySection["0.39.1"])
    }

    @Test
    fun `findPrsBySection ignores the links after a header that is not a version`() {
        val prsBySection = findPrsBySection(sampleReleaseNotes)

        assertTrue(prsBySection.values.none { "711" in it || "9999" in it })
    }

    @Test
    fun `checkReleaseNotes splits the PRs into the three groups, in the order of the PR numbers`() {
        val check = checkReleaseNotes(sampleReleaseNotes, "0.44", listOf("3756", "3777", "3690", "3751", "3637"))

        assertEquals(
            ReleaseNotesCheck(
                inSection = listOf("3751", "3756"),
                inOtherSections = mapOf("3690" to listOf("0.43")),
                missing = listOf("3637", "3777"),
            ),
            check,
        )
    }

    @Test
    fun `checkReleaseNotes reports a malformed PR only when no section links it`() {
        val malformedPrIds = listOf("9000", "3751", "8000")

        val check = checkReleaseNotes(sampleReleaseNotes, "0.44", prIds = emptyList(), malformedPrIds)

        assertEquals(listOf("8000", "9000"), check?.malformed)
    }

    @Test
    fun `checkReleaseNotes returns null when the notes have no section for the version`() {
        assertNull(checkReleaseNotes(sampleReleaseNotes, "0.45", listOf("3751")))
        assertNull(checkReleaseNotes(sampleReleaseNotes, "0.4", listOf("3751")))
    }

    @Test
    fun `describeReleaseNotesCheck lists the PRs of the two groups that need attention`() {
        val check =
            ReleaseNotesCheck(
                inSection = listOf("3751", "3756"),
                inOtherSections = mapOf("3662" to listOf("0.42")),
                missing = listOf("3637"),
            )

        val text = describeReleaseNotesCheck(check, "0.43", mapOf("3662" to "Escape fix", "3637" to "Scroll indicator"))

        assertEquals(
            """
            --- CHECK OF v0.43 ---
            ✅ 2 PR(s) with release notes are in the section.
            ℹ️ 1 PR(s) with release notes are in another section:
              * #3662 — Escape fix (in v0.42)
            ❌ 1 PR(s) with release notes are in no section:
              * #3637 — Scroll indicator
            """
                .trimIndent(),
            text,
        )
    }

    @Test
    fun `describeReleaseNotesCheck lists the PRs with a malformed release notes section`() {
        val check =
            ReleaseNotesCheck(
                inSection = listOf("3751"),
                inOtherSections = emptyMap(),
                missing = emptyList(),
                malformed = listOf("3801"),
            )

        assertEquals(
            "--- CHECK OF v0.44 ---\n" +
                "✅ 1 PR(s) with release notes are in the section.\n" +
                "❌ 1 PR(s) have a malformed release notes section:\n" +
                "  * #3801 — Empty template",
            describeReleaseNotesCheck(check, "0.44", mapOf("3801" to "Empty template")),
        )
    }

    @Test
    fun `describeMalformedPrs names the PRs, and returns null when there are none`() {
        assertNull(describeMalformedPrs(emptyList()))
        assertEquals(
            "⚠️ 2 PR(s) have a malformed release notes section: #3801, #3900. " +
                "The section has no list item with text, or its heading has one `#`. The draft has no note for them.",
            describeMalformedPrs(listOf("3900", "3801")),
        )
    }

    @Test
    fun `describeReleaseNotesCheck prints only the count when each PR is in the section`() {
        val check = ReleaseNotesCheck(inSection = listOf("3751"), inOtherSections = emptyMap(), missing = emptyList())

        assertEquals(
            "--- CHECK OF v0.44 ---\n✅ 1 PR(s) with release notes are in the section.",
            describeReleaseNotesCheck(check, "0.44", emptyMap()),
        )
    }

    @Test
    fun `describeFailedPrs returns null when no PR failed`() {
        val results =
            listOf(
                PrProcessingResult("1", "First", PrProcessingStatus.Extracted),
                PrProcessingResult("2", "Second", PrProcessingStatus.NoReleaseNotes),
            )

        assertNull(describeFailedPrs(results, isCheck = false))
        assertNull(describeFailedPrs(results, isCheck = true))
    }

    @Test
    fun `describeFailedPrs lists each failed PR with its error, in the order of the PR numbers`() {
        val results =
            listOf(
                PrProcessingResult("30", "[ERROR]", PrProcessingStatus.Error, logMessages = listOf("timed out")),
                PrProcessingResult("4", "Fine", PrProcessingStatus.Extracted),
                PrProcessingResult("5", "[ERROR]", PrProcessingStatus.Error, logMessages = listOf("not JSON")),
            )

        assertEquals(
            "Could not read 2 PR(s). The draft was not written.\n  * #5: not JSON\n  * #30: timed out",
            describeFailedPrs(results, isCheck = false),
        )
    }

    @Test
    fun `describeFailedPrs does not name a draft when the script runs a check`() {
        val results =
            listOf(PrProcessingResult("5", "[ERROR]", PrProcessingStatus.Error, logMessages = listOf("not JSON")))

        assertEquals(
            "Could not read 1 PR(s). The check did not run.\n  * #5: not JSON",
            describeFailedPrs(results, isCheck = true),
        )
    }
}
