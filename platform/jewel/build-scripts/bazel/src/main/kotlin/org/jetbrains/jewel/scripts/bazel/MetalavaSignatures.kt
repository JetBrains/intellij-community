@file:Suppress("RAW_RUN_BLOCKING", "IO_FILE_USAGE")

package org.jetbrains.jewel.scripts.bazel

import com.github.ajalt.clikt.command.SuspendingCliktCommand
import com.github.ajalt.clikt.command.SuspendingNoOpCliktCommand
import com.github.ajalt.clikt.command.main
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.restrictTo
import com.intellij.platform.bazel.runfiles.BazelRunfiles
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking

// The `metalavaSignatures` target sets this property to the runfiles path of the `metalava` launcher.
private const val METALAVA_LAUNCHER_PROPERTY = "jewel.metalava.launcher"

private const val BASELINE_HEADER = "// Baseline format: 1.0\n"

private val JEWEL_VERSION = Regex("""^\d\.\d{2,}\.\d+$""")

// Run it like: bazel run //platform/jewel/build-scripts/bazel:metalavaSignatures -- validate
fun main(args: Array<String>) {
    runBlocking {
        MetalavaSignaturesCommand().subcommands(UpdateCommand(), ValidateCommand(), CleanBaselinesCommand()).main(args)
    }
}

/** One of the two API surfaces that each module has dumps for. */
internal enum class ApiSurface(val title: String, private val fileInfix: String) {
    Stable("Stable", "stable-"),
    Experimental("Experimental", "");

    /** The name of the API dump file of [moduleName] for [version], or for the current sources with `current`. */
    fun apiFileName(moduleName: String, version: String): String = "$moduleName-api-$fileInfix$version.txt"

    fun baselineFileName(moduleName: String): String = "$moduleName-baseline-${fileInfix}current.txt"
}

private val BASE_API_ARGS =
    listOf(
        "--hide-annotation",
        "org.jetbrains.jewel.foundation.InternalJewelApi",
        "--hide-annotation",
        "org.jetbrains.annotations.ApiStatus.Internal",
        "--suppress-compatibility-meta-annotation",
        "org.jetbrains.jewel.foundation.GeneratedFromIntelliJSources",
    )

private val EXPERIMENTAL_API_ARGS =
    BASE_API_ARGS +
        listOf(
            "--suppress-compatibility-meta-annotation",
            "org.jetbrains.jewel.foundation.ExperimentalJewelApi",
            "--suppress-compatibility-meta-annotation",
            "org.jetbrains.annotations.ApiStatus.Experimental",
        )

private val STABLE_API_ARGS =
    EXPERIMENTAL_API_ARGS +
        listOf(
            "--hide-annotation",
            "org.jetbrains.jewel.foundation.ExperimentalJewelApi",
            "--hide-annotation",
            "org.jetbrains.annotations.ApiStatus.Experimental",
        )

internal fun apiSurfaceArgs(surface: ApiSurface): List<String> =
    when (surface) {
        ApiSurface.Stable -> STABLE_API_ARGS
        ApiSurface.Experimental -> EXPERIMENTAL_API_ARGS
    }

/** The Metalava arguments that write the API dump of the current sources of a module to [output]. */
internal fun buildGenerateArgs(
    jdkHome: String,
    classpath: List<File>,
    sourceRoots: List<File>,
    output: File,
    surface: ApiSurface,
): List<String> =
    listOf(
        "--format=v4",
        "--jdk-home",
        jdkHome,
        "--classpath",
        classpath.joinToString(File.pathSeparator) { it.absolutePath },
        "--source-path",
        sourceRoots.joinToString(File.pathSeparator) { it.absolutePath },
        "--api",
        output.absolutePath,
        "--warnings-as-errors",
    ) + apiSurfaceArgs(surface)

/**
 * The Metalava arguments that check [currentDump] for a change that breaks compatibility with [referenceDump]. With
 * [updateBaseline], Metalava writes each issue to [baseline] and does not fail.
 */
internal fun buildCheckArgs(
    jdkHome: String,
    currentDump: File,
    referenceDump: File,
    baseline: File,
    surface: ApiSurface,
    updateBaseline: Boolean,
): List<String> = buildList {
    add("--format=v4")
    add("--jdk-home")
    add(jdkHome)
    add("--source-files")
    add(currentDump.absolutePath)
    add("--check-compatibility:api:released")
    add(referenceDump.absolutePath)
    add("--warnings-as-errors")
    addAll(apiSurfaceArgs(surface))
    add("--baseline")
    add(baseline.absolutePath)
    if (updateBaseline) {
        add("--pass-baseline-updates")
        add("--update-baseline")
        add(baseline.absolutePath)
    }
}

/**
 * The result of one step for one module and one API surface.
 *
 * @property message The line to print for the step. For a failure, it explains the failure in full.
 * @property toolOutput The output of Metalava without the lines that [unreadableMetadata] replaces.
 * @property unreadableMetadata The jars with Kotlin metadata that Metalava cannot read.
 */
internal class StepResult(
    val moduleName: String,
    val surface: ApiSurface,
    val isSuccess: Boolean,
    val message: String,
    val toolOutput: String = "",
    val unreadableMetadata: Set<UnreadableMetadata> = emptySet(),
)

/** A jar on the classpath with Kotlin metadata of [metadataVersion], which is newer than Metalava can read. */
internal data class UnreadableMetadata(val jarName: String, val metadataVersion: String, val expectedVersion: String)

// The Kotlin compiler inside Metalava prints one such line for each `.kotlin_module` file that it cannot read.
private val UNREADABLE_METADATA_LINE =
    Regex(
        """^e: \S*?([^/!\s]+\.jar)!\S* Module was compiled with an incompatible version of Kotlin\. """ +
            """The binary version of its metadata is ([\w.-]+), expected version is ([\w.-]+)\.$"""
    )

/**
 * Splits the output of Metalava into the lines to show and the jars with metadata that Metalava cannot read.
 *
 * One run can print many of these lines, one for each metadata file, and they hide the other lines.
 */
internal fun splitToolOutput(output: ProcessOutput): Pair<String, Set<UnreadableMetadata>> {
    val unreadable = linkedSetOf<UnreadableMetadata>()
    val lines =
        (output.stdout.lines() + output.stderr.lines()).filter { line ->
            val match = UNREADABLE_METADATA_LINE.find(line.trim())
            if (match != null) {
                val (jarName, metadataVersion, expectedVersion) = match.destructured
                unreadable += UnreadableMetadata(jarName, metadataVersion, expectedVersion)
            }
            match == null && line.isNotBlank()
        }
    return lines.joinToString("\n") to unreadable
}

/**
 * Generates, checks and updates the Metalava API dumps of a module.
 *
 * @param workspaceDir The root of the Bazel workspace. The path in a patch is relative to it.
 * @param jdkHome The JDK whose classes Metalava resolves.
 * @param metalavaLauncher The path of the executable that starts Metalava.
 * @param processRunner Starts Metalava and `diff`.
 */
internal class MetalavaSignatures(
    private val workspaceDir: File,
    private val jdkHome: String,
    private val metalavaLauncher: String,
    private val processRunner: ProcessRunner = DefaultProcessRunner,
) {
    /**
     * Writes the dump of the current sources over the stored dump of [version]. Also creates the baseline file when it
     * does not exist, so that a new module gets all its files from one run.
     */
    fun update(module: MetalavaModule, surface: ApiSurface, version: String): StepResult {
        val generated = generate(module, surface)
        val currentDump = generated.dump ?: return generated.failure(module, surface)

        val storedDump = storedDumpOf(module, surface, version)
        currentDump.copyTo(storedDump, overwrite = true)
        val baseline = baselineFileOf(module.directory, surface)
        val message = buildString {
            append("Updated ${storedDump.relativeToOrSelf(workspaceDir).invariantSeparatorsPath}")
            if (createMissingBaseline(baseline)) {
                append(". Created ${baseline.relativeToOrSelf(workspaceDir).invariantSeparatorsPath}")
            }
        }
        return StepResult(
            moduleName = module.name,
            surface = surface,
            isSuccess = true,
            message = message,
            toolOutput = generated.toolOutput,
            unreadableMetadata = generated.unreadableMetadata,
        )
    }

    /** Checks the dump of the current sources for a change that breaks compatibility with the dump of [version]. */
    fun validate(module: MetalavaModule, surface: ApiSurface, version: String, updateBaseline: Boolean): StepResult {
        val storedDump = storedDumpOf(module, surface, version)
        if (!storedDump.isFile) {
            return StepResult(
                moduleName = module.name,
                surface = surface,
                isSuccess = false,
                message =
                    "The ${surface.title} API dump ${storedDump.absolutePath} does not exist. " +
                        "Run the 'update' command with '--release $version' to create it.",
            )
        }

        val generated = generate(module, surface)
        val currentDump = generated.dump ?: return generated.failure(module, surface)

        val baseline = baselineFileOf(module.directory, surface)
        createMissingBaseline(baseline)
        val baselineBefore = if (updateBaseline) baseline.readText() else null

        val patchFile = File(reportsDirectoryOf(module), currentDump.nameWithoutExtension + ".patch")
        patchFile.delete()

        val checkArgs = buildCheckArgs(jdkHome, currentDump, storedDump, baseline, surface, updateBaseline)
        val checkOutput = runMetalava(checkArgs, module)
        val (checkText, checkUnreadable) = splitToolOutput(checkOutput)
        val toolOutput = listOf(generated.toolOutput, checkText).filter { it.isNotBlank() }.joinToString("\n")
        val unreadableMetadata = generated.unreadableMetadata + checkUnreadable

        if (checkOutput.exitCode == 0) {
            // With a baseline update, Metalava exits with 0 even when it wrote new issues to the baseline file.
            val message =
                if (updateBaseline && baseline.readText() != baselineBefore) {
                    val baselinePath = baseline.relativeToOrSelf(workspaceDir).invariantSeparatorsPath
                    "Checked against ${storedDump.name}. The check changed the baseline file $baselinePath"
                } else {
                    "Compatible with ${storedDump.name}"
                }
            return StepResult(
                moduleName = module.name,
                surface = surface,
                isSuccess = true,
                message = message,
                toolOutput = toolOutput,
                unreadableMetadata = unreadableMetadata,
            )
        }

        val patch = generateApiDumpPatch(storedDump, currentDump, workspaceDir, processRunner)
        val patchWrite = (patch as? PatchGenerationResult.Generated)?.let { writeApiDumpPatch(patchFile, it.diffText) }
        return StepResult(
            moduleName = module.name,
            surface = surface,
            isSuccess = false,
            message = buildCheckFailureMessage(surface, patch, patchWrite, workspaceDir),
            toolOutput = toolOutput,
            unreadableMetadata = unreadableMetadata,
        )
    }

    private class Generated(
        val dump: File?,
        val toolOutput: String,
        val unreadableMetadata: Set<UnreadableMetadata>,
        private val failureMessage: String,
    ) {
        fun failure(module: MetalavaModule, surface: ApiSurface): StepResult =
            StepResult(
                moduleName = module.name,
                surface = surface,
                isSuccess = false,
                message = failureMessage,
                toolOutput = toolOutput,
                unreadableMetadata = unreadableMetadata,
            )
    }

    private fun generate(module: MetalavaModule, surface: ApiSurface): Generated {
        val currentDump = File(reportsDirectoryOf(module), surface.apiFileName(module.name, "current"))
        currentDump.parentFile.mkdirs()
        currentDump.delete()

        // Metalava also rejects a classpath entry that does not exist. This check fails before a process starts, and
        // its message counts the missing jars.
        val missingJars = module.classpath.filterNot { it.exists() }
        if (missingJars.isNotEmpty()) {
            return Generated(
                dump = null,
                toolOutput = "",
                unreadableMetadata = emptySet(),
                failureMessage =
                    "${missingJars.size} of the ${module.classpath.size} classpath jars of ${module.name} do not " +
                        "exist, for example ${missingJars.first().absolutePath}",
            )
        }

        val args =
            buildGenerateArgs(
                jdkHome = jdkHome,
                classpath = module.classpath,
                sourceRoots = module.sourceRoots.filter { it.exists() },
                output = currentDump,
                surface = surface,
            )
        val output = runMetalava(args, module)
        val (toolOutput, unreadableMetadata) = splitToolOutput(output)
        val dump = currentDump.takeIf { output.exitCode == 0 && it.isFile }
        return Generated(
            dump = dump,
            toolOutput = toolOutput,
            unreadableMetadata = unreadableMetadata,
            failureMessage = "Metalava could not generate the ${surface.title} API dump from the current sources.",
        )
    }

    // Metalava prints paths relative to its working directory, so it runs in the module directory.
    private fun runMetalava(args: List<String>, module: MetalavaModule): ProcessOutput =
        processRunner.run(listOf(metalavaLauncher) + args, module.directory)

    private fun metalavaDirectoryOf(module: MetalavaModule): File = File(module.directory, METALAVA_DIRECTORY_NAME)

    // `build/` is in the `.gitignore` of Jewel, so git does not see the reports.
    private fun reportsDirectoryOf(module: MetalavaModule): File = File(module.directory, "build/reports/metalava")

    private fun storedDumpOf(module: MetalavaModule, surface: ApiSurface, version: String): File =
        File(metalavaDirectoryOf(module), surface.apiFileName(module.name, version))
}

/** The baseline file of the module in [moduleDirectory] for [surface]. The name of the directory is the module name. */
private fun baselineFileOf(moduleDirectory: File, surface: ApiSurface): File =
    File(File(moduleDirectory, METALAVA_DIRECTORY_NAME), surface.baselineFileName(moduleDirectory.name))

/** Creates [baseline] with only the baseline header when it does not exist. Returns true when it created the file. */
private fun createMissingBaseline(baseline: File): Boolean {
    val created = baseline.createNewFile()
    if (created) baseline.writeText(BASELINE_HEADER)
    return created
}

/**
 * Writes only the baseline header to the baseline file of the module in [moduleDirectory] for [surface]. The message of
 * the result holds the previous content when there was one.
 */
internal fun cleanMetalavaBaseline(moduleDirectory: File, surface: ApiSurface, workspaceDir: File): StepResult {
    val baseline = baselineFileOf(moduleDirectory, surface)
    val path = baseline.relativeToOrSelf(workspaceDir).invariantSeparatorsPath
    val previous =
        try {
            val content = if (baseline.isFile) baseline.readText() else null
            baseline.parentFile.mkdirs()
            baseline.writeText(BASELINE_HEADER)
            content
        } catch (e: IOException) {
            val message = "Could not reset $path: ${e.message ?: e.javaClass.name}"
            return StepResult(moduleDirectory.name, surface, isSuccess = false, message = message)
        }

    val message =
        if (previous == null || previous == BASELINE_HEADER) {
            "$path holds only the baseline header"
        } else {
            buildString {
                appendLine("Replaced the content of $path with the baseline header. The previous content was:")
                appendLine("-----8<-----")
                appendLine(previous.trimEnd())
                append("----->8-----")
            }
        }
    return StepResult(moduleDirectory.name, surface, isSuccess = true, message = message)
}

private fun buildCheckFailureMessage(
    surface: ApiSurface,
    patch: PatchGenerationResult,
    patchWrite: PatchWriteResult?,
    workspaceDir: File,
): String = buildString {
    append(
        """
        [Metalava] ${surface.title} API compatibility check failed.

        If this API change is intended, apply the generated patch to update the API dump file and commit it.

        If this failure should be suppressed instead (for example, a hidden/internal API issue),
        update the Metalava baseline file accordingly and commit that change.

        See platform/jewel/docs/api-compatibility.md for compatibility and remediation guidance.
        See platform/jewel/docs/pr-guide.md and platform/jewel/docs/releasing-guide.md for workflow details.
        """
            .trimIndent()
            .wrapInStars()
    )

    when (patch) {
        is PatchGenerationResult.Generated -> {
            appendLine("Generated ${surface.title} API dump patch:")
            appendLine("----- BEGIN METALAVA API PATCH -----")
            append(patch.diffText)
            appendLine("----- END METALAVA API PATCH -----")
        }
        PatchGenerationResult.NoChanges ->
            appendLine("${surface.title} API dump patch not generated because there were no changes.")
        PatchGenerationResult.DiffUnavailable ->
            appendLine(
                "${surface.title} API dump patch could not be produced because the 'diff' executable " +
                    "is not available."
            )
        is PatchGenerationResult.DiffFailed -> {
            appendLine("${surface.title} API dump patch could not be produced because running 'diff' failed.")
            appendLine(patch.message)
        }
    }

    when (patchWrite) {
        is PatchWriteResult.Success -> {
            appendLine()
            appendLine("${surface.title} API dump patch written to file: ${patchWrite.patchFile.absolutePath}")
            // The paths in the patch are relative to the workspace, so `git apply` must run there.
            append(
                "Apply it by running: git -C ${workspaceDir.absolutePath.asShellLiteral()} apply " +
                    patchWrite.patchFile.absolutePath.asShellLiteral()
            )
        }
        is PatchWriteResult.Failure -> {
            appendLine()
            appendLine("Unable to write ${surface.title} API dump patch to file.")
            append(patchWrite.message)
        }
        null -> Unit
    }
}

/** The text to print for [result]. For a failure, the output of Metalava comes first, because it names the cause. */
internal fun formatStepResult(result: StepResult): String = buildString {
    val title = "${result.moduleName} (${result.surface.title})"
    val toolOutput = result.toolOutput.takeIf { it.isNotBlank() }?.prependIndent("    ")
    if (result.isSuccess) {
        appendLine("✅ $title: ${result.message}")
        if (toolOutput != null) appendLine(toolOutput)
    } else {
        appendLine("❌ $title".asError())
        if (toolOutput != null) appendLine(toolOutput)
        appendLine(result.message.asError())
    }
}

private const val MAX_UNREADABLE_JARS_IN_WARNING = 3

/** One warning for all the jars with Kotlin metadata that Metalava cannot read, or `null` when there is none. */
internal fun formatUnreadableMetadataWarning(unreadableMetadata: List<UnreadableMetadata>): String? {
    val jars = unreadableMetadata.distinctBy { it.jarName }
    if (jars.isEmpty()) return null

    val expected = jars.map { it.expectedVersion }.distinct().joinToString(", ")
    val examples =
        jars.take(MAX_UNREADABLE_JARS_IN_WARNING).joinToString(", ") { "${it.jarName} (${it.metadataVersion})" }
    val more = (jars.size - MAX_UNREADABLE_JARS_IN_WARNING).takeIf { it > 0 }?.let { " and $it more" }.orEmpty()
    return "⚠️ The Kotlin compiler in Metalava reads Kotlin metadata up to version $expected. " +
        "${jars.size} jar(s) on the classpath have a newer version: $examples$more. " +
        "A newer Metalava release removes this warning."
}

private fun String.wrapInStars(): String {
    val lines = lines()
    val width = lines.maxOf { it.length }
    val border = " " + "*".repeat(width + 4)
    return buildString {
        appendLine(border)
        lines.forEach { appendLine(" * ${it.padEnd(width)} *") }
        appendLine(border)
        appendLine()
    }
}

/**
 * Runs [step] for [module] and [surface]. A step starts processes and writes files, and each of these can fail with an
 * [IOException]. The exception becomes a failed result, so the steps of the other modules still finish.
 */
internal fun runStepOrFail(
    module: MetalavaModule,
    surface: ApiSurface,
    step: (MetalavaModule, ApiSurface) -> StepResult,
): StepResult =
    try {
        step(module, surface)
    } catch (e: IOException) {
        StepResult(
            moduleName = module.name,
            surface = surface,
            isSuccess = false,
            message = "The step stopped with an I/O error: ${e.message ?: e.javaClass.name}",
        )
    }

private class MetalavaSignaturesCommand : SuspendingNoOpCliktCommand(name = "metalavaSignatures") {
    override fun help(context: Context): String =
        "Updates and validates the Metalava API signatures of the Jewel modules."
}

/** A command for the modules and the API surfaces that its options select. */
private abstract class BaseMetalavaCommand(name: String) : SuspendingCliktCommand(name = name) {
    private val module: String? by
        option(
            "--module",
            help = "Only one module, as a Gradle path (':markdown:core') or a directory (markdown/core).",
        )
    private val stableOnly by option("--stable-only", help = "Only the stable API surface.").flag()
    private val experimentalOnly by option("--experimental-only", help = "Only the experimental API surface.").flag()

    protected val workspaceDir: File by lazy { getBuildWorkspaceDirectory() }

    protected val jewelRoot: File by lazy {
        getJewelRoot() ?: exitWithError("Could not find the Jewel folder in ${workspaceDir.absolutePath}.")
    }

    /** The API surfaces that the options select. A command calls this first, so a wrong option fails at once. */
    protected fun selectedSurfaces(): List<ApiSurface> {
        if (stableOnly && experimentalOnly) {
            exitWithError("--stable-only and --experimental-only cannot be used at the same time.")
        }
        return when {
            stableOnly -> listOf(ApiSurface.Stable)
            experimentalOnly -> listOf(ApiSurface.Experimental)
            else -> listOf(ApiSurface.Stable, ApiSurface.Experimental)
        }
    }

    /** Whether `--module` accepts a module that has no `metalava` directory yet. */
    protected open val allowMissingDumps: Boolean
        get() = false

    protected val moduleDirectories: List<File> by lazy {
        try {
            selectModuleDirectories(jewelRoot, module, allowMissingDumps)
        } catch (e: IllegalStateException) {
            exitWithError(e.message.orEmpty())
        }
    }

    @Synchronized
    protected fun printResult(result: StepResult) {
        print(formatStepResult(result))
    }

    /** Prints the summary of [results], and exits with an error when a step failed. */
    protected fun finish(results: List<StepResult>, failureMessage: String) {
        val metadataWarning = formatUnreadableMetadataWarning(results.flatMap { it.unreadableMetadata })
        if (metadataWarning != null) printlnWarn(metadataWarning)

        val failed = results.filterNot { it.isSuccess }
        if (failed.isEmpty()) {
            printlnSuccess("\n✅ Done!")
        } else {
            val names = failed.joinToString(", ") { "${it.moduleName} (${it.surface.title})" }
            exitWithError("$failureMessage Failed: $names")
        }
    }
}

/** A command that runs Metalava for the dumps of one Jewel release. */
private abstract class MetalavaRunCommand(name: String) : BaseMetalavaCommand(name) {
    private val release: String? by
        option(
            "--release",
            help =
                "The Jewel release whose API dumps the command checks against or writes. " +
                    "The default is the current Jewel API version in gradle.properties.",
        )
    private val jobs: Int by
        option("--jobs", help = "The number of Metalava processes that run at the same time.")
            .int()
            .restrictTo(min = 1)
            .default(minOf(4, Runtime.getRuntime().availableProcessors()))

    protected val targetVersion: String by lazy {
        val version =
            release?.trim()?.takeIf { it.isNotBlank() }
                ?: readJewelReleaseVersion(jewelRoot)
                ?: exitWithError("Could not find the Jewel API version in gradle.properties (jewel.release.version).")
        if (!JEWEL_VERSION.matches(version)) exitWithError("Invalid Jewel version: $version")
        version
    }

    protected fun createSignatures(): MetalavaSignatures {
        val launcherPath =
            System.getProperty(METALAVA_LAUNCHER_PROPERTY)
                ?: exitWithError("The property $METALAVA_LAUNCHER_PROPERTY is not set. Run via `bazel run`.")
        val launcher = BazelRunfiles.resolveRunfilePath(launcherPath).toAbsolutePath().normalize().toString()
        return MetalavaSignatures(workspaceDir, System.getProperty("java.home"), launcher)
    }

    protected fun resolveModules(): List<MetalavaModule> {
        println("⏳ Building ${moduleDirectories.size} module(s) and reading their sources and classpaths...")
        return try {
            resolveMetalavaModules(moduleDirectories, workspaceDir, bazelCommandOf(workspaceDir))
        } catch (e: IllegalStateException) {
            exitWithError(e.message.orEmpty())
        } catch (e: IOException) {
            exitWithError("Could not run Bazel: ${e.message ?: e.javaClass.name}")
        }
    }

    /**
     * Runs [step] for each module and each of [surfaces], with [jobs] Metalava processes at a time, and prints each
     * result.
     */
    protected suspend fun runSteps(
        modules: List<MetalavaModule>,
        surfaces: List<ApiSurface>,
        step: (MetalavaModule, ApiSurface) -> StepResult,
    ): List<StepResult> = coroutineScope {
        val dispatcher = Dispatchers.IO.limitedParallelism(jobs)
        modules
            .flatMap { module -> surfaces.map { surface -> module to surface } }
            .map { (module, surface) -> async(dispatcher) { runStepOrFail(module, surface, step).also(::printResult) } }
            .awaitAll()
    }
}

private class UpdateCommand : MetalavaRunCommand(name = "update") {
    override fun help(context: Context): String = "Updates the stored Metalava API signature dumps."

    // The command writes the first dumps of a new module.
    override val allowMissingDumps: Boolean
        get() = true

    override suspend fun run() {
        val surfaces = selectedSurfaces()
        val version = targetVersion
        val signatures = createSignatures()
        val results =
            runSteps(resolveModules(), surfaces) { module, surface -> signatures.update(module, surface, version) }
        finish(results, "Metalava could not update all API dumps.")
    }
}

private class ValidateCommand : MetalavaRunCommand(name = "validate") {
    private val updateBaseline by
        option(
                "--update-baseline",
                "--update-baselines",
                help = "Writes the API check issues to the baseline file and does not fail on them.",
            )
            .flag()

    override fun help(context: Context): String = "Validates the current signatures against the stored ones."

    override suspend fun run() {
        val surfaces = selectedSurfaces()
        val version = targetVersion
        val signatures = createSignatures()
        val results =
            runSteps(resolveModules(), surfaces) { module, surface ->
                signatures.validate(module, surface, version, updateBaseline)
            }
        finish(results, "The Metalava API compatibility check failed. See the output above for details.")
    }
}

private class CleanBaselinesCommand : BaseMetalavaCommand(name = "clean-baselines") {
    override fun help(context: Context): String = "Resets the baseline files to the baseline header."

    override suspend fun run() {
        val surfaces = selectedSurfaces()
        val results =
            moduleDirectories.flatMap { directory ->
                surfaces.map { surface -> cleanMetalavaBaseline(directory, surface, workspaceDir).also(::printResult) }
            }
        finish(results, "Could not reset all baseline files.")
    }
}
