@file:Suppress("IO_FILE_USAGE", "RAW_RUN_BLOCKING")

package org.jetbrains.jewel.scripts.bazel

import com.github.ajalt.clikt.command.SuspendingCliktCommand
import com.github.ajalt.clikt.command.main
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource.Monotonic.markNow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private const val UPSTREAM_REPO = "JetBrains/intellij-community"
private const val OUTPUT_FILE = "new_release_notes.md"
private const val MAX_CONCURRENT_JOBS = 7
private const val GRADLE_PROPERTIES_FILE = "gradle.properties"
private const val VERSION_PROPERTY = "jewel.release.version"
private const val RELEASE_NOTES_FILE = "RELEASE NOTES.md"

// Matches a header such as "## v0.44 (2026-11-26)", but not the header of a patch release such as "## v0.39.1 (".
private const val RELEASE_HEADER_REGEX = "^##.v[0-9]+[.][0-9]+.[(]"

// 0.36 is the first release that its version bump opens. Before it, the bump landed when the release was cut, so the
// commits after a bump belong to the next release.
private const val FIRST_SUPPORTED_MAJOR = 0
private const val FIRST_SUPPORTED_MINOR = 36

// Run it like: bazel run //platform/jewel/build-scripts/bazel:extractReleaseNotes
fun main(args: Array<String>) {
    runBlocking { ExtractReleaseNotesCommand().main(args) }
}

internal class ExtractReleaseNotesCommand(private val commandRunner: CommandRunner = DefaultCommandRunner) :
    SuspendingCliktCommand(name = "extract-release-notes") {

    private val release: String? by
        option(
            "--release",
            "-r",
            help =
                "The Jewel version to extract the release notes for, such as 0.44. It must be 0.36 or newer. " +
                    "If omitted, it is the version that is in development.",
        )

    private val isVerbose: Boolean by option("--verbose", "-v", help = "Enables verbose logging.").flag(default = false)

    private val isCheck: Boolean by
        option(
                "--check",
                help =
                    "Checks that $RELEASE_NOTES_FILE has a note for each PR of the release that has release notes. " +
                        "It writes no draft, and it exits with 1 when a note is in no section.",
            )
            .flag(default = false)

    override fun help(context: Context): String =
        "Extracts release notes from the PRs of one Jewel release. " +
            "It reads only the commits whose subject starts with a Jewel issue ID, such as [JEWEL-1234]. " +
            "A release starts after the notes commit of the previous release, " +
            "or at the commit that sets its version in $GRADLE_PROPERTIES_FILE."

    override suspend fun run() {
        print("⏳ Locating Jewel root...")
        val jewelRoot = getJewelRoot() ?: exitWithError("Could not find the Jewel root directory.")
        println(" DONE: ${jewelRoot.canonicalPath}")

        // `bazel run` starts the process in the runfiles directory, so the file needs an explicit parent.
        val outputFile = File(jewelRoot, OUTPUT_FILE)

        // A draft of an earlier run must not stay when this run fails, because it can be the draft of another release.
        // A check writes no draft, so it leaves the file as it is.
        if (!isCheck) outputFile.delete()

        requireGhTool(commandRunner)

        // --- Phase 1: Sequentially parse local git history ---
        val commitRange = resolveCommitRange(release, jewelRoot, commandRunner)

        print("🔍 Enumerating commits in '${jewelRoot.canonicalPath}' in the range ${commitRange.gitRange}...")

        val mark = markNow()
        val gitLogCommand = "git log --pretty=format:%H ${commitRange.gitRange} -- ."

        val allCommitHashes = commandRunner(gitLogCommand, jewelRoot).output.lines().filter { it.isNotBlank() }

        val elapsed = mark.elapsedNow()

        printlnSuccess(" DONE")

        println("  ℹ️ Found ${allCommitHashes.size} commits in $elapsed")

        if (allCommitHashes.isEmpty()) {
            exitWithError(
                "The range ${commitRange.gitRange} has no commits in '${jewelRoot.canonicalPath}'. " +
                    "There is nothing to draft."
            )
        }

        print("🔍 Filtering relevant commits...")

        val prCommits = mutableListOf<CommitInfo>()
        val jewelCommitsWithoutPr = mutableListOf<Pair<String, String>>()
        val issueIdRegex = """\[(JEWEL-\d+.*)+]""".toRegex()
        val prRegex = """closes https://github.com/JetBrains/intellij-community/pull/(\d+)""".toRegex()

        for (commitHash in allCommitHashes) {
            val commitBody = commandRunner("git show -s --format=%B $commitHash", jewelRoot).output
            val subject = commitBody.lineSequence().first()

            if (!isJewelSubject(subject)) {
                if (isVerbose) {
                    println("    Commit $commitHash -> NOT A JEWEL COMMIT")
                }
                continue
            }

            val prNumber = prRegex.find(commitBody)?.groups?.get(1)?.value
            if (prNumber != null) {
                if (isVerbose) {
                    println("    Commit $commitHash -> PR #$prNumber")
                }
                val issueId = issueIdRegex.find(commitBody)?.groups?.get(1)?.value
                prCommits.add(CommitInfo(commitHash, prNumber, issueId))
            } else {
                jewelCommitsWithoutPr.add(commitHash to subject)
                if (isVerbose) {
                    println("    Commit $commitHash -> NO PR")
                }
            }
        }

        val uniquePrCommits = prCommits.distinctBy { it.prId }.sortedBy { it.issueId }

        val beforeBumpGitRange = commitRange.beforeBumpGitRange
        val commitsBeforeBump =
            if (beforeBumpGitRange != null) {
                commandRunner("git log --pretty=format:%H $beforeBumpGitRange -- .", jewelRoot)
                    .output
                    .lines()
                    .filter { it.isNotBlank() }
                    .toSet()
            } else {
                emptySet()
            }
        val prsBeforeBump = findPrsBeforeBump(prCommits, commitsBeforeBump)

        printlnSuccess(" DONE")

        println(
            "  ℹ️ Found ${uniquePrCommits.size} unique PRs to process. " +
                "(${allCommitHashes.size - uniquePrCommits.size} commits were skipped or were duplicates)"
        )

        if (isVerbose) {
            for (commitInfo in uniquePrCommits) {
                val issueId = commitInfo.issueId ?: "unknown"
                println("    Commit ${commitInfo.commitHash} -> PR #${commitInfo.prId}, issue $issueId")
            }
        }

        // --- Phase 2: Process all PRs in parallel ---
        println("🔎 Processing ${uniquePrCommits.size} PRs with up to $MAX_CONCURRENT_JOBS parallel jobs...")

        val results = coroutineScope {
            val dispatcher = Dispatchers.IO.limitedParallelism(MAX_CONCURRENT_JOBS)
            val inProgressPrs = ConcurrentHashMap.newKeySet<String>()

            // Launch a separate logger coroutine to print progress
            val loggerJob = launch {
                while (isActive) {
                    val currentPrs = inProgressPrs.sorted().joinToString(", ") { "#$it" }
                    val terminalWidth = getTerminalWidth()
                    val maxLen = terminalWidth - 20 // Hardcoded to include the "chrome"
                    print("\u001B[2K  ⏳ Processing: [${currentPrs.take(maxLen).padEnd(maxLen)}]\r")
                    delay(100.milliseconds)
                }
            }

            val jobs =
                uniquePrCommits.map { commitInfo ->
                    async(dispatcher) {
                        inProgressPrs.add(commitInfo.prId)
                        try {
                            processPr(commitInfo, isVerbose, jewelRoot, commandRunner)
                        } finally {
                            inProgressPrs.remove(commitInfo.prId)
                        }
                    }
                }

            val completedResults = jobs.awaitAll()
            loggerJob.cancel()
            print("\r\u001B[2K") // Clear the progress line completely
            println("  ✅ All PRs have been processed.")
            completedResults
        }

        // 3. Aggregate final results
        val allReleaseNotes = mutableMapOf<String, MutableList<ReleaseNoteItem>>()
        val processedPrs = mutableMapOf<String, PrProcessingResult>()

        results.forEach { result ->
            processedPrs[result.prId] = result
            result.notes.forEach { (section, items) ->
                allReleaseNotes
                    .getOrPut(section) { mutableListOf() }
                    .addAll(items.filter { it.description.isNotBlank() })
            }
        }

        // --- Print collated logs ---
        if (isVerbose) {
            println("\n--- PROCESSING LOGS ---")

            results
                .sortedBy { it.prId.toInt() }
                .forEach { result ->
                    println("\n[PR #${result.prId}]")
                    result.logMessages.forEach { msg -> println("  $msg") }
                }

            println()
        }

        val failedPrsError = describeFailedPrs(results)
        if (failedPrsError != null) exitWithError(failedPrsError)

        // 4. Write grouped release notes to the output file
        if (!isCheck) {
            println("✍️ Writing release notes to ${outputFile.canonicalPath}...")

            outputFile.writeText("")

            val sectionOrder = listOf("⚠️ Important Changes", "New features", "Bug fixes", "Deprecated API", "Other")
            val sortedSections =
                allReleaseNotes.keys.sortedBy { sectionKey ->
                    sectionOrder.indexOf(sectionKey).takeIf { it >= 0 } ?: Int.MAX_VALUE
                }

            sortedSections.forEach { sectionHeader ->
                val notes = allReleaseNotes[sectionHeader]!!
                outputFile.appendText("### $sectionHeader\n\n")
                notes.forEach { note ->
                    val formattedLine = formatReleaseNotesLine(note)
                    outputFile.appendText("$formattedLine\n")
                }
                outputFile.appendText("\n")
            }

            println("  ✅ Done.")
        }

        // 5. Final Summary Table
        println("\n--- SUMMARY ---")

        val summaryData: Map<PrProcessingStatus, List<PrProcessingResult>> =
            processedPrs.entries.groupBy({ it.value.status }, { it.value })

        PrProcessingStatus.entries.forEach { status ->
            val processingResults = summaryData[status] ?: return@forEach
            val prs = processingResults.sortedBy { it.prId }
            println("\n[${status.name}] - ${prs.size} PRs")
            for (pr in prs) {
                print(" * ")
                val id = pr.prId
                println("#$id — ${pr.prTitle}".asLink("https://github.com/JetBrains/intellij-community/pull/$id"))
            }
        }

        println("\n\n✅  All tasks complete.")

        val prsBeforeBumpWarning = describePrsBeforeBump(prsBeforeBump)
        if (prsBeforeBumpWarning != null) {
            println()
            printlnWarn(prsBeforeBumpWarning)
        }

        if (jewelCommitsWithoutPr.isNotEmpty()) {
            println()
            printlnWarn("⚠️ Found ${jewelCommitsWithoutPr.size} JEWEL commits with no PR number:")

            for ((commitHash, headerLine) in jewelCommitsWithoutPr) {
                println("  * ${commitHash.take(7)} ${headerLine}")
            }
            println()
        }

        if (isCheck) {
            val version =
                release
                    ?: findJewelVersion(File(jewelRoot, GRADLE_PROPERTIES_FILE).readText())
                    ?: exitWithError("Could not find $VERSION_PROPERTY in $GRADLE_PROPERTIES_FILE.")
            val sectionVersion = toSectionVersion(version)
            val prsWithNotes = results.filter { it.status == PrProcessingStatus.Extracted }.map { it.prId }
            val check =
                checkReleaseNotes(File(jewelRoot, RELEASE_NOTES_FILE).readText(), sectionVersion, prsWithNotes)
                    ?: exitWithError("$RELEASE_NOTES_FILE has no section for v$sectionVersion.")

            println()
            println(describeReleaseNotesCheck(check, sectionVersion, results.associate { it.prId to it.prTitle }))

            if (check.missing.isNotEmpty()) {
                exitWithError("The notes of ${check.missing.size} PR(s) are in no section of $RELEASE_NOTES_FILE.")
            }
        }
    }
}

internal data class ReleaseNoteItem(val issueId: String?, val description: String, val prId: String, val prUrl: String)

internal enum class PrProcessingStatus {
    Extracted,
    BlankReleaseNotes,
    NoReleaseNotes,
    Error,
}

internal data class CommitInfo(val commitHash: String, val prId: String, val issueId: String?)

internal data class PrProcessingResult(
    val prId: String,
    val prTitle: String,
    val status: PrProcessingStatus,
    val notes: Map<String, List<ReleaseNoteItem>> = emptyMap(),
    val logMessages: List<String> = emptyList(),
)

/**
 * The commits of one release.
 *
 * @property start The commit after which the release starts. It is not a part of the release.
 * @property end The last commit of the release, or `HEAD`.
 * @property bump The commit that sets the version of the release in `gradle.properties`.
 */
internal data class ReleaseRange(val start: String, val end: String, val bump: String) {
    /** The range in the `<start>..<end>` form that `git log` reads. */
    val gitRange: String
        get() = "$start..$end"

    /**
     * The range of the commits of the release that are older than its version bump, or `null` when the release starts
     * at its version bump. The history of master does not show which release shipped these commits: the artifacts of
     * the previous release can contain them.
     */
    val beforeBumpGitRange: String?
        get() = if (start == bump) null else "$start..$bump^"
}

/**
 * Finds the commit range of a release. The commit that sets a version in `gradle.properties` opens the release of that
 * version. The range starts where [findReleaseStart] says for that commit, and it ends where the next release starts.
 * The release that is in development ends at `HEAD`.
 *
 * @param release The version of the release, such as `0.44` or `0.44.0`. `null` selects the release in development.
 * @param jewelRoot The Jewel root directory, where `gradle.properties` is.
 * @return The range of the release.
 * @throws UsageError If [release] is not a version, if it is older than 0.36, or if no commit sets it.
 */
internal suspend fun resolveCommitRange(release: String?, jewelRoot: File, commandRunner: CommandRunner): ReleaseRange {
    if (release == null) {
        // -G finds each commit that changes the line of the version. The newest one opened the current release.
        val latestBump =
            commandRunner("git log -1 --format=%H -G$VERSION_PROPERTY= -- $GRADLE_PROPERTIES_FILE", jewelRoot)
                .output
                .trim()

        if (latestBump.isBlank()) {
            throw UsageError("No commit sets $VERSION_PROPERTY in $GRADLE_PROPERTIES_FILE.")
        }
        return ReleaseRange(findReleaseStart(latestBump, jewelRoot, commandRunner), end = "HEAD", bump = latestBump)
    }

    if (!release.matches("""\d+\.\d+(\.\d+)?""".toRegex())) {
        throw UsageError("'$release' is not a Jewel version. Use a version such as 0.44.")
    }

    val version = if (release.count { it == '.' } == 1) "$release.0" else release

    val (major, minor) = version.split('.').map { it.toIntOrNull() ?: Int.MAX_VALUE }
    if (major < FIRST_SUPPORTED_MAJOR || (major == FIRST_SUPPORTED_MAJOR && minor < FIRST_SUPPORTED_MINOR)) {
        val firstSupported = "$FIRST_SUPPORTED_MAJOR.$FIRST_SUPPORTED_MINOR"
        throw UsageError(
            "Release $release is older than $firstSupported. The script cannot find its commits, because before " +
                "$firstSupported the version bump did not open the release."
        )
    }

    // -S finds each commit that adds or removes this exact text. The oldest one sets the version, and the newest one
    // replaces it with the next version.
    val bumps =
        commandRunner("git log --format=%H -S$VERSION_PROPERTY=$version -- $GRADLE_PROPERTIES_FILE", jewelRoot)
            .output
            .lines()
            .filter { it.isNotBlank() }

    if (bumps.isEmpty()) {
        throw UsageError("No commit sets $VERSION_PROPERTY=$version in $GRADLE_PROPERTIES_FILE.")
    }

    val end = if (bumps.size > 1) findReleaseStart(bumps.first(), jewelRoot, commandRunner) else "HEAD"
    return ReleaseRange(findReleaseStart(bumps.last(), jewelRoot, commandRunner), end, bump = bumps.last())
}

/**
 * Finds the commit after which the release that [bumpCommit] opens starts. This is the commit that added the notes of
 * the previous release, when no other version bump is between the two commits. Else it is [bumpCommit].
 *
 * A commit that lands after the notes of a release were written is not in those notes. It must be in the notes of the
 * next release, also when it is older than the version bump.
 */
private suspend fun findReleaseStart(bumpCommit: String, jewelRoot: File, commandRunner: CommandRunner): String {
    // -S with --pickaxe-regex finds each commit that changes the number of release headers. A commit that only edits
    // the date of a header does not change that number.
    val notesCommit =
        commandRunner(
                "git log -1 --format=%H --pickaxe-regex -S$RELEASE_HEADER_REGEX $bumpCommit^ -- '$RELEASE_NOTES_FILE'",
                jewelRoot,
            )
            .output
            .trim()

    if (notesCommit.isBlank()) return bumpCommit

    val bumpInBetween =
        commandRunner(
                "git log -1 --format=%H -G$VERSION_PROPERTY= $notesCommit..$bumpCommit^ -- $GRADLE_PROPERTIES_FILE",
                jewelRoot,
            )
            .output
            .trim()

    return if (bumpInBetween.isBlank()) notesCommit else bumpCommit
}

private val jewelSubjectRegex = """^\[JEWEL-\d+""".toRegex()

/**
 * Checks that the subject of a commit starts with a Jewel issue ID, such as `[JEWEL-1234]`. The script reads no other
 * commit: the release notes have only the changes of the Jewel project.
 */
internal fun isJewelSubject(subject: String): Boolean = jewelSubjectRegex.containsMatchIn(subject)

/** Finds the PRs that have a commit in [commitsBeforeBump], in the order of the PR numbers. */
internal fun findPrsBeforeBump(prCommits: List<CommitInfo>, commitsBeforeBump: Set<String>): List<String> =
    prCommits.filter { it.commitHash in commitsBeforeBump }.map { it.prId }.distinct().sortedBy { it.toInt() }

/**
 * Builds the warning for the PRs that landed before the version bump of the release.
 *
 * @return The warning text, or `null` when there is no such PR.
 */
internal fun describePrsBeforeBump(prIds: List<String>): String? {
    if (prIds.isEmpty()) return null

    return "⚠️ ${prIds.size} PR(s) landed before the version bump of this release: " +
        prIds.joinToString { "#$it" } +
        ". The artifacts of the previous release can contain them. Check which release shipped them."
}

/**
 * The result of a check of one version section of `RELEASE NOTES.md` against the PRs of that release.
 *
 * @property inSection The PRs that the section links.
 * @property inOtherSections The PRs that only other sections link, each with the versions of those sections.
 * @property missing The PRs that no section links.
 */
internal data class ReleaseNotesCheck(
    val inSection: List<String>,
    val inOtherSections: Map<String, List<String>>,
    val missing: List<String>,
)

private val sectionHeaderRegex = """^## v(\d+\.\d+(?:\.\d+)?) \(""".toRegex()
private val prLinkRegex = """intellij-community/pull/(\d+)""".toRegex()

/** Finds the value of `jewel.release.version` in the text of `gradle.properties`. */
internal fun findJewelVersion(gradlePropertiesText: String): String? =
    gradlePropertiesText
        .lineSequence()
        .map { it.trim() }
        .firstOrNull { it.startsWith("$VERSION_PROPERTY=") }
        ?.substringAfter('=')
        ?.trim()

/**
 * Converts a version such as `0.44.0` to the form that the section headers of `RELEASE NOTES.md` use, such as `0.44`.
 * A patch version such as `0.39.1` stays as it is.
 */
internal fun toSectionVersion(version: String): String {
    val parts = version.split('.')
    return if (parts.size == 3 && parts[2] == "0") "${parts[0]}.${parts[1]}" else version
}

/**
 * Finds the PR numbers that each version section of `RELEASE NOTES.md` links.
 *
 * @return The PR numbers of each section. The key is the version of the section, such as `0.44`.
 */
internal fun findPrsBySection(notesText: String): Map<String, Set<String>> {
    val prsBySection = linkedMapOf<String, MutableSet<String>>()
    var currentSection: MutableSet<String>? = null

    for (line in notesText.lineSequence()) {
        if (line.startsWith("## ")) {
            val version = sectionHeaderRegex.find(line)?.groupValues?.get(1)
            currentSection = if (version != null) prsBySection.getOrPut(version) { mutableSetOf() } else null
        } else if (currentSection != null) {
            for (match in prLinkRegex.findAll(line)) {
                currentSection.add(match.groupValues[1])
            }
        }
    }
    return prsBySection
}

/**
 * Checks that `RELEASE NOTES.md` links each PR of [prIds].
 *
 * @param sectionVersion The version of the section of the release, such as `0.44`.
 * @return The result, or `null` when the notes have no section for [sectionVersion].
 */
internal fun checkReleaseNotes(notesText: String, sectionVersion: String, prIds: List<String>): ReleaseNotesCheck? {
    val prsBySection = findPrsBySection(notesText)
    val section = prsBySection[sectionVersion] ?: return null

    val inSection = mutableListOf<String>()
    val inOtherSections = linkedMapOf<String, List<String>>()
    val missing = mutableListOf<String>()

    for (prId in prIds.distinct().sortedBy { it.toInt() }) {
        val otherVersions = prsBySection.filter { (version, prs) -> version != sectionVersion && prId in prs }.keys
        when {
            prId in section -> inSection.add(prId)
            otherVersions.isNotEmpty() -> inOtherSections[prId] = otherVersions.toList()
            else -> missing.add(prId)
        }
    }
    return ReleaseNotesCheck(inSection, inOtherSections, missing)
}

/**
 * Builds the text of the result of [check] for the terminal.
 *
 * @param prTitles The title of each PR.
 */
internal fun describeReleaseNotesCheck(
    check: ReleaseNotesCheck,
    sectionVersion: String,
    prTitles: Map<String, String>,
): String =
    buildString {
            appendLine("--- CHECK OF v$sectionVersion ---")
            appendLine("✅ ${check.inSection.size} PR(s) with release notes are in the section.")

            if (check.inOtherSections.isNotEmpty()) {
                appendLine("ℹ️ ${check.inOtherSections.size} PR(s) with release notes are in another section:")
                for ((prId, versions) in check.inOtherSections) {
                    appendLine("  * #$prId — ${prTitles[prId].orEmpty()} (in ${versions.joinToString { "v$it" }})")
                }
            }

            if (check.missing.isNotEmpty()) {
                appendLine("❌ ${check.missing.size} PR(s) with release notes are in no section:")
                for (prId in check.missing) {
                    appendLine("  * #$prId — ${prTitles[prId].orEmpty()}")
                }
            }
        }
        .trimEnd()

/**
 * Builds the error text for the PRs that could not be read. A draft without their notes looks complete, so the caller
 * stops and does not write the draft.
 *
 * @return The error text, or `null` when no PR failed.
 */
internal fun describeFailedPrs(results: List<PrProcessingResult>): String? {
    val failedPrs = results.filter { it.status == PrProcessingStatus.Error }.sortedBy { it.prId.toInt() }
    if (failedPrs.isEmpty()) return null

    return buildString {
        append("Could not read ${failedPrs.size} PR(s). The draft was not written.")
        for (pr in failedPrs) {
            appendLine()
            append("  * #${pr.prId}: ${pr.logMessages.lastOrNull().orEmpty()}")
        }
    }
}

internal fun getIndentation(line: String): Int = line.takeWhile { it.isWhitespace() }.length

internal fun formatReleaseNotesLine(note: ReleaseNoteItem): String {
    val lines = note.description.lines()
    val firstLine = lines.first()
    val otherLines = lines.drop(1)

    return buildString {
        append(" *")
        if (note.issueId != null) {
            append(" **")
            append(note.issueId)
            append("**")
        }
        append(" ")
        append(firstLine.cleanupEntry(note.issueId))
        append(" ([#")
        append(note.prId)
        append("](")
        append(note.prUrl)
        append("))")

        if (otherLines.isNotEmpty()) {
            val otherLinesText = otherLines.joinToString("\n")
            if (otherLinesText.isNotBlank()) {
                append("\n")
                append(otherLinesText)
            }
        }
    }
}

internal fun String.cleanupEntry(issueIdText: String?): String {
    // 1. Remove trailing dot
    val step1 = removeSuffix(".")
    // 2. Remove issue ID if present
    val step2 =
        if (issueIdText != null) {
            step1.removePrefix("$issueIdText ").removePrefix("**$issueIdText** ")
        } else {
            step1
        }
    // 3. Trim
    return step2.trim()
}

internal suspend fun processPr(
    commitInfo: CommitInfo,
    isVerbose: Boolean,
    jewelRoot: File,
    commandRunner: CommandRunner,
): PrProcessingResult {
    val (_, prNumber, issueId) = commitInfo
    val logs = mutableListOf<String>()

    try {
        val prInfo =
            commandRunner("gh pr view $prNumber --repo $UPSTREAM_REPO --json url,body,title", jewelRoot).output.let {
                Json.parseToJsonElement(it).jsonObject
            }

        val prUrl = prInfo["url"]?.jsonPrimitive?.content!!
        val prBody = prInfo["body"]?.jsonPrimitive?.content!!.substringBefore("<!-- CURSOR_SUMMARY -->")
        val prTitle = prInfo["title"]?.jsonPrimitive?.content!!
        if (isVerbose) logs.add("ℹ️  PR body fetched:\n${prBody.prependIndent("      ")}\n")

        val lines = prBody.lines()
        val headerIndex =
            lines.indexOfFirst { it.trim().matches("""##+\s+release notes""".toRegex(RegexOption.IGNORE_CASE)) }

        if (headerIndex == -1) {
            logs.add("⚠️ No 'Release Notes' section found.".asWarning())
            return PrProcessingResult(prNumber, prTitle, PrProcessingStatus.NoReleaseNotes, logMessages = logs)
        }

        val subsequentLines = lines.drop(headerIndex + 1)
        val nextHeaderIndex = subsequentLines.indexOfFirst { it.trim().matches("""^#{1,2}\s+.*""".toRegex()) }
        val releaseNotesText =
            (if (nextHeaderIndex != -1) subsequentLines.take(nextHeaderIndex) else subsequentLines)
                .joinToString("\n")
                .trim()

        if (releaseNotesText.isBlank()) {
            logs.add("⚠️ 'Release Notes' section found but it was empty.".asWarning())
            return PrProcessingResult(prNumber, prTitle, PrProcessingStatus.BlankReleaseNotes, logMessages = logs)
        }
        if (isVerbose) logs.add("ℹ️  Extracted release notes text:\n$releaseNotesText\n")

        val notesInPr = mutableMapOf<String, MutableList<ReleaseNoteItem>>()
        var currentSection = "Other"
        val releaseLines = releaseNotesText.lines()

        var i = 0
        while (i < releaseLines.size) {
            val (nextIndex, nextSection) =
                processLine(i, releaseLines, currentSection, issueId, prNumber, prUrl, notesInPr)
            i = nextIndex
            currentSection = nextSection
        }

        logs.add("✅ Parsed notes successfully.")
        return PrProcessingResult(prNumber, prTitle, PrProcessingStatus.Extracted, notesInPr, logs)
    } catch (e: Exception) {
        // The message of a failed command has the command on one line and its output on the next lines.
        val reason = e.message?.lines()?.filter { it.isNotBlank() }?.joinToString(" ") { it.trim() }
        logs.add("❌ Error processing PR: $reason".asError())
        return PrProcessingResult(prNumber, "[ERROR]", PrProcessingStatus.Error, logMessages = logs)
    }
}

internal fun processLine(
    index: Int,
    releaseLines: List<String>,
    currentSectionIn: String,
    issueId: String?,
    prNumber: String,
    prUrl: String,
    notesInPr: MutableMap<String, MutableList<ReleaseNoteItem>>,
): Pair<Int, String> {
    var currentSection = currentSectionIn
    val line = releaseLines[index]

    val headerMatch = """^#+\s+(.*)""".toRegex().find(line.trim())
    if (headerMatch != null) {
        currentSection = headerMatch.groupValues[1].trim()
        return index + 1 to currentSection
    }

    if (line.isBlank()) {
        return index + 1 to currentSection
    }

    val trimmedLine = line.trim()
    val isListItem = trimmedLine.startsWith("*") || trimmedLine.startsWith("-")

    if (isListItem) {
        val baseIndentation = getIndentation(line)
        val mainText = trimmedLine.removePrefix("*").removePrefix("-").trim()
        val noteLines = mutableListOf(mainText)

        var j = index + 1
        while (j < releaseLines.size) {
            val nextLine = releaseLines[j]
            if (nextLine.isNotBlank()) {
                if ("""^#+\s+(.*)""".toRegex().find(nextLine.trim()) != null) break // Stop at next header
                if (getIndentation(nextLine) <= baseIndentation) break // Stop at new top-level item
            }

            noteLines.add(nextLine)
            j++
        }

        val fullDescription = noteLines.joinToString("\n")
        val noteItem = ReleaseNoteItem(issueId, fullDescription, prNumber, prUrl)
        notesInPr.getOrPut(currentSection) { mutableListOf() }.add(noteItem)
        return j to currentSection
    } else {
        // This line is not a list item, so we skip it.
        return index + 1 to currentSection
    }
}
