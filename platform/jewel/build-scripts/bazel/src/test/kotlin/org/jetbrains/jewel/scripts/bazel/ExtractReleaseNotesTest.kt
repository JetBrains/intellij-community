package org.jetbrains.jewel.scripts.bazel

import com.github.ajalt.clikt.core.UsageError
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

private fun prViewJson(url: String, body: String, title: String): String =
    JsonObject(mapOf("url" to JsonPrimitive(url), "body" to JsonPrimitive(body), "title" to JsonPrimitive(title)))
        .toString()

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
        assertEquals(
            "git log --format=%H -Sjewel.release.version=0.44.0 -- gradle.properties",
            runner.calls.first(),
        )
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

        assertEquals(
            "git log --format=%H -Sjewel.release.version=0.44.0 -- gradle.properties",
            runner.calls.first(),
        )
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

        val warning = describePrsBeforeBump(listOf("3662", "3678"))

        assertTrue(warning != null && "2 PR(s)" in warning && "#3662, #3678" in warning)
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

        assertNull(describeFailedPrs(results))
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
            describeFailedPrs(results),
        )
    }
}
