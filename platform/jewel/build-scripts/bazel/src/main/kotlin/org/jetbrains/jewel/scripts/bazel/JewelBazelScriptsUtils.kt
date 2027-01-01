@file:Suppress("IO_FILE_USAGE", "RAW_RUN_BLOCKING", "CompletableFuture.defaultExecutor", "SSBasedInspection")

package org.jetbrains.jewel.scripts.bazel

import java.io.File
import java.io.IOException
import java.util.Properties
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.intellij.lang.annotations.Language

private const val CONTROL_CODE = '\u001b'
private const val CODE_SUCCESS = "$CONTROL_CODE[0;32m"
private const val CODE_ERR = "$CONTROL_CODE[0;31m"
private const val CODE_WARN = "$CONTROL_CODE[0;33m"
private const val CODE_BOLD = "$CONTROL_CODE[1m"
private const val CODE_CLEAR = "$CONTROL_CODE[0m"

private val ansiStyleRegex = """$CONTROL_CODE\[[0-9;:]*m""".toRegex()

/** Removes the ANSI style codes from a string, such as the codes that [asError] adds. */
fun String.withoutAnsiStyle(): String = ansiStyleRegex.replace(this, "")

/**
 * Gets the argument at [index], or throws if it's missing.
 *
 * @param index The index of the argument to retrieve.
 * @return The argument at [index].
 */
fun Array<String>.getOrThrow(index: Int): String =
    this.getOrNull(index) ?: error("Index $index does not have any arguments")

/**
 * Gets the Bazel workspace root directory.
 *
 * @return The workspace directory, read from the `BUILD_WORKSPACE_DIRECTORY` environment variable. Throws if that
 *   variable isn't set or doesn't point at a valid directory — this only works when run via `bazel run`.
 */
fun getBuildWorkspaceDirectory(): File =
    File(System.getenv("BUILD_WORKSPACE_DIRECTORY")).takeIf { it.isDirectory }
        ?: error("BUILD_WORKSPACE_DIRECTORY is not set or is not a valid directory. Run via `bazel run`.".asError())

/**
 * Gets the Jewel subproject's root directory.
 *
 * @return The `platform/jewel` directory under the Bazel workspace root, or `null` if it doesn't exist.
 */
fun getJewelRoot(): File? = File(getBuildWorkspaceDirectory(), "platform/jewel").takeIf { it.isDirectory }

/**
 * Resolves [path] against the Bazel workspace root if it's relative. `bazel run` doesn't guarantee the launched
 * process's working directory matches the directory the user invoked it from, so a bare `File(path)` can silently fail
 * to find a path that's valid from the shell.
 */
fun resolvePath(path: String): File {
    val file = File(path)
    return if (file.isAbsolute) file else File(getBuildWorkspaceDirectory(), path)
}

/**
 * Reads the Jewel API version, `jewel.release.version`, from the `gradle.properties` file of [jewelDir].
 *
 * @return The version, or `null` when the file or the property is missing or blank.
 */
fun readJewelReleaseVersion(jewelDir: File): String? {
    val propertiesFile = File(jewelDir, "gradle.properties")
    if (!propertiesFile.isFile) return null

    val properties = Properties().apply { propertiesFile.inputStream().use { load(it) } }
    return properties.getProperty("jewel.release.version")?.trim()?.takeIf { it.isNotBlank() }
}

val isWindows: Boolean = "windows" in System.getProperty("os.name").lowercase()

/**
 * Renders this string as a single-quoted shell literal. Paths embedded in generated shell source must be quoted this
 * way: inside double quotes the shell would still expand `$`, backticks and backslashes.
 */
fun String.asShellLiteral(): String = "'" + replace("'", """'\''""") + "'"

private val stylingSupported = doesTerminalSupportStyling()

/**
 * Detects if the current terminal supports styling (colors, bold, etc.).
 *
 * @return `true` if a compatible terminal is detected, `false` otherwise.
 */
private fun doesTerminalSupportStyling(): Boolean =
    System.getenv("TERM")?.contains("color") == true || System.getenv("COLORTERM") == "truecolor"

fun red(text: String): String = "\u001B[31m$text\u001B[0m"

/**
 * Formats a string as a success (green) text with ANSI escape codes if the terminal supports it.
 *
 * @return The formatted text, or the text itself if the terminal does not support styling.
 */
fun String.asSuccess(): String = if (stylingSupported) "$CODE_SUCCESS$this$CODE_CLEAR" else this

/**
 * Formats a string as a warning message with ANSI escape codes.
 *
 * @return The formatted text, or the text itself if the terminal does not support styling.
 */
fun String.asWarning(): String = if (stylingSupported) "$CODE_WARN$this$CODE_CLEAR" else this

/**
 * Formats a string as an error message with ANSI escape codes if the terminal supports it.
 *
 * @return The formatted text, or the text itself if the terminal does not support styling.
 */
fun String.asError(): String = if (stylingSupported) "$CODE_ERR$this$CODE_CLEAR" else this

/**
 * Formats a string as a bold text with ANSI escape codes if the terminal supports it.
 *
 * @return The formatted text, or the text itself if the terminal does not support styling.
 */
fun String.asBold(): String = if (stylingSupported) "$CODE_BOLD$this$CODE_CLEAR" else this

/**
 * Prints a success message to the standard output stream with success (green) formatting.
 *
 * @param message The success message to print.
 */
fun printlnSuccess(message: String) {
    println(message.asSuccess())
}

/**
 * Prints a warning message to the standard error stream with warning formatting.
 *
 * @param message The warning message to print.
 */
fun printlnWarn(message: String) {
    System.err.println(message.asWarning())
}

/**
 * Prints an error message to the standard error stream with error formatting.
 *
 * @param message The error message to print.
 */
fun printlnErr(message: String) {
    System.err.println(message.asError())
}

/**
 * Checks whether the given directory is (part of) a git repository.
 *
 * @return true if it is, false otherwise.
 */
suspend fun isDirectoryGitRepo(directory: File, runner: CommandRunner = DefaultCommandRunner): Boolean =
    runner("git rev-parse --is-inside-work-tree", directory, exitOnError = false).isSuccess

/**
 * Checks whether the given branch exists in the current git repository.
 *
 * @param branch The name of the branch to check.
 * @return true if the branch exists, false otherwise.
 */
suspend fun branchExists(branch: String, directory: File, runner: CommandRunner = DefaultCommandRunner): Boolean =
    runner("git rev-parse --verify $branch", directory, exitOnError = false).isSuccess

/**
 * Gets the date of the latest release from the "RELEASE NOTES.md" file.
 *
 * @return The latest release date in "yyyy-mm-dd" format if found, otherwise `null`.
 */
fun getLatestReleaseDate(baseDir: File = File(".").canonicalFile): String? {
    val releaseNotesFile = File(baseDir, "RELEASE NOTES.md")
    if (!releaseNotesFile.exists()) {
        printlnWarn(
            "⚠️ Release notes file not found at '${releaseNotesFile.absolutePath}', can't determine start date."
        )
        return null
    }

    val releaseHeaderRegex = """## v\d+\.\d+ \((....-..-..)\)""".toRegex()
    releaseNotesFile.useLines { lines ->
        for (line in lines) {
            val match = releaseHeaderRegex.find(line)
            if (match != null) {
                return match.groupValues[1]
            }
        }
    }
    printlnWarn("⚠️ Could not find any release date in RELEASE NOTES.md.")
    return null
}

interface CommandRunner {
    suspend operator fun invoke(
        @Language("shell") command: String,
        workingDir: File?,
        timeoutAmount: Duration = 60.seconds,
        exitOnError: Boolean = true,
        streamOutput: Boolean = false,
    ): CmdResult
}

object DefaultCommandRunner : CommandRunner {
    override suspend fun invoke(
        command: String,
        workingDir: File?,
        timeoutAmount: Duration,
        exitOnError: Boolean,
        streamOutput: Boolean,
    ): CmdResult = runCommand(command, workingDir, timeoutAmount, exitOnError, streamOutput)
}

/**
 * Splits a command string into argv tokens the way a POSIX shell would for word-splitting and quote removal — no
 * variable expansion, globbing, or command substitution (Kotlin string templates already handled any interpolation
 * before this runs). Supports single quotes (`'...'`, no escapes) and double quotes (`"..."`, with backslash escaping
 * of `\`, `"`, `$`, and `` ` ``), including quoted sections in the middle of a word (e.g. `--flag='some value'` is one
 * token, `--flag=some value`).
 */
internal fun tokenizeCommand(command: String): List<String> {
    val tokens = mutableListOf<String>()
    val current = StringBuilder()
    var hasToken = false
    var i = 0

    fun endToken() {
        if (hasToken) {
            tokens.add(current.toString())
            current.clear()
            hasToken = false
        }
    }

    while (i < command.length) {
        when (val c = command[i]) {
            ' ',
            '\t' -> {
                endToken()
                i++
            }

            '\'' -> {
                hasToken = true
                i++
                while (i < command.length && command[i] != '\'') {
                    current.append(command[i])
                    i++
                }
                check(i < command.length) { "Unterminated single quote in command: $command" }
                i++
            }

            '"' -> {
                hasToken = true
                i++
                while (i < command.length && command[i] != '"') {
                    if (command[i] == '\\' && i + 1 < command.length && command[i + 1] in "\\\"$`") {
                        current.append(command[i + 1])
                        i += 2
                    } else {
                        current.append(command[i])
                        i++
                    }
                }
                check(i < command.length) { "Unterminated double quote in command: $command" }
                i++
            }

            else -> {
                hasToken = true
                current.append(c)
                i++
            }
        }
    }
    endToken()

    return tokens
}

/**
 * Runs a shell command and captures its output and exit code.
 *
 * @param command The command to run.
 * @param workingDir The working directory for the command. Can be `null` to use the current directory.
 * @param timeoutAmount The maximum duration to wait for the command to complete. Defaults to 60 seconds.
 * @param exitOnError If `true`, the process will exit if the command returns a non-zero exit code. Defaults to `true`.
 * @return A [CmdResult] object containing the output and exit code of the command.
 */
private suspend fun runCommand(
    @Language("shell") command: String,
    workingDir: File?,
    timeoutAmount: Duration = 60.seconds,
    exitOnError: Boolean = true,
    streamOutput: Boolean = false,
): CmdResult =
    withContext(Dispatchers.IO) {
        val process =
            ProcessBuilder(tokenizeCommand(command))
                .directory(workingDir)
                .redirectErrorStream(true)
                .redirectOutput(if (streamOutput) ProcessBuilder.Redirect.INHERIT else ProcessBuilder.Redirect.PIPE)
                .redirectError(if (streamOutput) ProcessBuilder.Redirect.INHERIT else ProcessBuilder.Redirect.PIPE)
                .start()

        val outputFuture =
            if (!streamOutput) {
                CompletableFuture.supplyAsync { process.inputStream.bufferedReader().readText() }
            } else null

        val finishedInTime = process.waitFor(timeoutAmount.inWholeSeconds, TimeUnit.SECONDS)
        if (!finishedInTime) {
            process.destroyForcibly()
            error("Command '$command' timed out after $timeoutAmount".asError())
        }

        val exitCode = process.exitValue()
        val output = outputFuture?.get(timeoutAmount.inWholeSeconds, TimeUnit.SECONDS) ?: ""

        if (exitCode == 0) {
            CmdResult.Success(output)
        } else {
            if (exitOnError) {
                error(
                    buildString {
                        appendLine()
                        append("Command '$command' failed with exit code $exitCode".asError())
                        if (output.isNotBlank()) {
                            appendLine(":".asError())
                            appendLine(output.asError())
                        } else {
                            appendLine()
                        }
                    }
                )
            }
            CmdResult.Failure(output)
        }
    }

// Similar to Kotlin's Result, but always carries output
sealed interface CmdResult {
    val output: String

    val isSuccess: Boolean
        get() = this is Success

    val isFailure: Boolean
        get() = this is Failure

    /** Gets the output of the command if it was successful, otherwise throws an exception. */
    fun getOrThrow(): String =
        if (isSuccess) {
            output.trim()
        } else {
            throw UnsupportedOperationException("Command failed with output $output")
        }

    /**
     * Represents a successful command execution.
     *
     * @param output The standard output of the command.
     */
    data class Success(override val output: String) : CmdResult

    /**
     * Represents a failed command execution.
     *
     * @param output The standard error of the command.
     */
    data class Failure(override val output: String) : CmdResult
}

suspend fun getCurrentBranchName(directory: File, runner: CommandRunner = DefaultCommandRunner): String =
    runner("git rev-parse --abbrev-ref HEAD", directory, exitOnError = true).output.trim()

/**
 * Gets the current terminal width by executing `tput cols`, `stty size`, or checking COLUMNS, or using a fallback
 * value.
 *
 * @return The terminal width in columns.
 */
fun getTerminalWidth(): Int {
    try {
        val tputCols = runBlocking { runCommand(command = "tput cols", workingDir = null, exitOnError = false) }
        if (tputCols.isSuccess) return tputCols.output.trim().toInt()

        val sttySize = runBlocking { runCommand(command = "stty size", workingDir = null, exitOnError = false) }
        if (sttySize.isSuccess) return sttySize.output.trim().split(" ").last().toInt()

        return System.getenv("COLUMNS")?.toIntOrNull() ?: 80
    } catch (_: Exception) {
        return 80
    }
}

/**
 * Detects if the current terminal likely supports OSC 8 hyperlinks by checking for known environment variables.
 *
 * @return `true` if a compatible terminal is detected, `false` otherwise.
 */
private fun doesTerminalSupportHyperlinks(): Boolean {
    // Check for iTerm, VSCode, Hyper, WezTerm, etc.
    val termProgram = System.getenv("TERM_PROGRAM")
    if (termProgram != null) {
        return when (termProgram) {
            "iTerm.app",
            "vscode",
            "WezTerm",
            "Hyper" -> true
            else -> false
        }
    }

    // Check for VTE-based terminals (GNOME Terminal, Tilix)
    // Support was added in version 0.50 -> 5000
    val vteVersion = System.getenv("VTE_VERSION")?.toIntOrNull()
    if (vteVersion != null && vteVersion >= 5000) {
        return true
    }

    // Check for IntelliJ's built-in terminal
    if (System.getenv("TERMINAL_EMULATOR") == "JetBrains-JediTerm") {
        return true
    }

    // Fallback if no known terminal is detected
    return false
}

/**
 * Formats a string as a hyperlink using OSC 8 escape codes if the terminal supports it.
 *
 * @param url The URL for the hyperlink.
 * @return The formatted string with the hyperlink, or the original string if hyperlinks are not supported.
 */
fun String.asLink(url: String): String {
    if (!doesTerminalSupportHyperlinks()) return this
    val bell = '\u0007' // Bell character (acts as separator)
    return "$CONTROL_CODE]8;;$url$bell$this$CONTROL_CODE]8;;$bell"
}

/** The result of one finished process: its exit code and its two output streams. */
class ProcessOutput(val exitCode: Int, val stdout: String, val stderr: String)

/**
 * Starts a process and waits for it. Throws [IOException] when the executable does not start.
 *
 * It differs from [CommandRunner] in three ways. It takes the arguments as a list, so an argument with a space or a
 * quote needs no escape. It keeps the two output streams separate. It has no timeout.
 */
fun interface ProcessRunner {
    fun run(command: List<String>, workingDir: File): ProcessOutput
}

/** A [ProcessRunner] that starts the command as a process of the operating system. */
object DefaultProcessRunner : ProcessRunner {
    override fun run(command: List<String>, workingDir: File): ProcessOutput =
        collectProcessOutput(ProcessBuilder(command).directory(workingDir).start())
}

/**
 * Reads the output of [process], waits for it, and returns its result.
 *
 * It reads the error stream on a thread of its own and the output stream on the calling thread, so a large output on
 * one stream cannot block the other. That thread is new for each call. Callers run many processes at the same time, and
 * a shared pool can have no free thread for the error stream.
 *
 * When the read or the wait fails, it stops the process and throws the failure. It also throws a failure of the error
 * stream reader, or adds it as suppressed when the calling thread failed too.
 *
 * @param readsErrorStream `false` when the error stream of [process] goes to the terminal, so there is nothing to read.
 */
internal fun collectProcessOutput(process: Process, readsErrorStream: Boolean = true): ProcessOutput {
    var stderr = ""
    var stderrFailure: Throwable? = null
    val stderrReader =
        if (readsErrorStream) {
            thread(isDaemon = true) {
                try {
                    stderr = process.errorStream.bufferedReader().use { it.readText() }
                } catch (e: Throwable) {
                    stderrFailure = e
                }
            }
        } else {
            null
        }

    val result = runCatching {
        val stdout = process.inputStream.bufferedReader().use { it.readText() }
        stdout to process.waitFor()
    }

    // The process is alive here only after a failure. Its end closes the error stream, so the reader ends too.
    if (process.isAlive) process.destroyForcibly()
    stderrReader?.join()

    val (stdout, exitCode) =
        result.getOrElse { failure ->
            stderrFailure?.let(failure::addSuppressed)
            throw failure
        }
    stderrFailure?.let { throw it }
    return ProcessOutput(exitCode, stdout, stderr)
}

/** The key of the `JavaInfo` provider in the `providers(target)` dictionary of `bazel cquery --output=starlark`. */
const val JAVA_INFO_KEY: String = "@@rules_java+//java/private:java_info.bzl%JavaInfo"

/** Runs one Bazel command, such as `query` or `build`, and returns its standard output. */
fun interface BazelCommand {
    operator fun invoke(vararg args: String): String
}

/**
 * Returns a [BazelCommand] that runs the `bazel.cmd` wrapper of [workspaceDir]. It fails when Bazel exits with an
 * error.
 *
 * A `build` command can take minutes, so its progress goes to the terminal. The other commands are quiet, and the
 * failure message holds their error stream.
 */
fun bazelCommandOf(workspaceDir: File): BazelCommand {
    val bazelCmd = File(workspaceDir, "bazel.cmd").absolutePath
    return BazelCommand { args -> runBazelCommand(bazelCmd, workspaceDir, *args) }
}

/**
 * Runs [bazelCmd] with [args] in [workspaceDir] and returns its standard output. Fails when the exit code is not 0.
 *
 * Bazel writes its progress (`INFO:`, `Loading:`, `Analyzing:`) to the standard error stream and the result to the
 * standard output stream. The two streams must stay separate, or the progress corrupts the result.
 */
private fun runBazelCommand(bazelCmd: String, workspaceDir: File, vararg args: String): String {
    val command = listOf(bazelCmd, *args)
    val output =
        if (args.firstOrNull() == "build") {
            val process =
                ProcessBuilder(command).directory(workspaceDir).redirectError(ProcessBuilder.Redirect.INHERIT).start()
            collectProcessOutput(process, readsErrorStream = false)
        } else {
            DefaultProcessRunner.run(command, workspaceDir)
        }
    check(output.exitCode == 0) {
        val details = if (output.stderr.isBlank()) "." else ":\n${output.stderr.trimEnd()}"
        "The Bazel command '${args.joinToString(" ")}' failed with exit code ${output.exitCode}$details"
    }
    return output.stdout
}

/**
 * The two directories that hold the files of a path that Bazel prints.
 *
 * An `external/...` path is a fetched dependency. It is under [outputBase]. The execution root has an `external/`
 * directory too, but it links only the repositories of the last build. A `bazel-out/...` path is a generated file. It
 * is under [executionRoot].
 */
class BazelOutputRoots(val outputBase: String, val executionRoot: String) {
    fun resolve(path: String): String =
        if (path.startsWith("external/")) "$outputBase/$path" else "$executionRoot/$path"
}

/** Reads the [BazelOutputRoots] of the workspace from `bazel info`. */
fun readBazelOutputRoots(bazel: BazelCommand): BazelOutputRoots =
    parseBazelOutputRoots(bazel("info", "output_base", "execution_root"))

internal fun parseBazelOutputRoots(bazelInfoOutput: String): BazelOutputRoots {
    val infoByKey =
        bazelInfoOutput
            .lineSequence()
            .mapNotNull { line ->
                line.indexOf(": ").takeIf { it != -1 }?.let { line.substring(0, it) to line.substring(it + 2) }
            }
            .toMap()
    return BazelOutputRoots(infoByKey.getValue("output_base"), infoByKey.getValue("execution_root"))
}
