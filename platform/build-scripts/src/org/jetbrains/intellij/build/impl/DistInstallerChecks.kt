// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.isDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Rules of [checkClassFiles] that a caller gives in code, not in rule files: the version rules and the forbidden sub-paths.
 *
 * The form is that of one rule file of `community/build/class-file-rules/`, and `dist-installer check-class-files`
 * documents the keys. A key of [versions] is a path prefix relative to the check root, and its value is the highest Java
 * version of a class file below it. The empty prefix `""` is the default rule. An empty version ignores the classes below
 * the prefix.
 */
@ApiStatus.Internal
@Serializable
class ClassFileRules(
  @JvmField val versions: Map<String, String> = emptyMap(),
  @JvmField val forbiddenSubPaths: List<String> = emptyList(),
  @JvmField val forbiddenSubPathExceptions: List<String> = emptyList(),
) {
  companion object {
    /** Reads one rule file. */
    fun read(file: Path): ClassFileRules = Json.decodeFromString(serializer(), file.readText())
  }
}

/**
 * The failure of [checkClassFiles]. [errors] holds one line per class file problem, and it is empty when the check failed
 * for another reason, such as a rule that matches no class file.
 */
@ApiStatus.Internal
class ClassFileCheckError(message: String, @JvmField val errors: List<String> = emptyList()) : Exception(message)

/**
 * Checks the `.class` files below [root] against [ruleFiles] with `dist-installer check-class-files`. [tool] is the binary
 * of [org.jetbrains.intellij.build.NativeBinaryDownloader.getDistTool].
 *
 * Each rule file must be an absolute path. A build under `bazel run` starts in the runfiles directory, so a relative path
 * names no rule file of the checkout.
 */
@ApiStatus.Internal
fun checkClassFiles(tool: Path, ruleFiles: List<Path>, root: Path) {
  for (file in ruleFiles) {
    if (!file.isAbsolute) {
      throw ClassFileCheckError("the rule file $file is not an absolute path")
    }
  }
  withTempDirectory { directory ->
    runCheck(tool = tool, ruleFiles = ruleFiles, root = root, directory = directory)
  }
}

/**
 * Checks the `.class` files of [root] against [rules] with `dist-installer check-class-files`. [root] is a directory or
 * one jar. A version rule of a jar root applies to the whole jar, so give it only the default rule `""`.
 */
@ApiStatus.Internal
fun checkClassFiles(tool: Path, rules: ClassFileRules, root: Path) {
  withTempDirectory { directory ->
    val ruleFile = directory.resolve("rules.json")
    ruleFile.writeText(Json.encodeToString(ClassFileRules.serializer(), rules))
    val checkRoot = if (root.isDirectory()) {
      root
    }
    else {
      directory.resolve("root").also { Files.copy(root, Files.createDirectory(it).resolve(root.fileName)) }
    }
    runCheck(tool = tool, ruleFiles = listOf(ruleFile), root = checkRoot, directory = directory)
  }
}

private fun runCheck(tool: Path, ruleFiles: List<Path>, root: Path, directory: Path) {
  val arguments = listOf("--dir=$root") + ruleFiles.map { "--rules=$it" }
  val failure = runDistInstaller(tool = tool, command = "check-class-files", arguments = arguments, directory = directory) ?: return
  throw ClassFileCheckError(failure.message, failure.problems)
}

/**
 * Checks [root] and its entries for the junk files `__MACOSX` and `.DS_Store`, in any case, with `dist-installer junk-files`.
 * [tool] is the binary of [org.jetbrains.intellij.build.NativeBinaryDownloader.getDistTool]. The error names each junk file.
 */
@ApiStatus.Internal
fun checkJunkFiles(tool: Path, root: Path) {
  withTempDirectory { directory ->
    val failure = runDistInstaller(tool = tool, command = "junk-files", arguments = listOf("--dir=$root"), directory = directory)
    if (failure != null) {
      throw IllegalStateException(failure.message)
    }
  }
}

private val reportJson = Json {
  ignoreUnknownKeys = true
}

@Serializable
internal class DistInstallerReport(
  val ok: Boolean,
  val command: String,
  val error: String? = null,
  val problems: List<String> = emptyList(),
)

internal class DistInstallerFailure(
  val message: String,
  val problems: List<String> = emptyList(),
)

internal sealed interface DistInstallerOutcome {
  data object Passed : DistInstallerOutcome
  class Failed(val failure: DistInstallerFailure) : DistInstallerOutcome
  data object UnsupportedJsonFormat : DistInstallerOutcome
}

/**
 * Runs one command of `dist-installer` with `--format=json` and returns its failure, or `null` when it passes.
 * Falls back to the legacy `--out` invocation while the published `distToolsBuild` lacks `--format=json`.
 */
private fun runDistInstaller(tool: Path, command: String, arguments: List<String>, directory: Path): DistInstallerFailure? {
  val stdoutFile = directory.resolve("stdout.txt")
  val stderrFile = directory.resolve("stderr.txt")
  val commandLine = listOf(tool.toString(), command) + arguments + "--format=json"
  val process = ProcessBuilder(commandLine)
    .redirectOutput(stdoutFile.toFile())
    .redirectError(stderrFile.toFile())
    .start()
  if (!process.waitFor(30, TimeUnit.MINUTES)) {
    process.destroyForcibly()
    return DistInstallerFailure("dist-installer $command did not finish in 30 minutes: $commandLine")
  }
  val outcome = parseDistInstallerOutcome(
    command = command,
    exitCode = process.exitValue(),
    stdout = stdoutFile.readText(),
    stderr = stderrFile.readText(),
  )
  return when (outcome) {
    DistInstallerOutcome.Passed -> null
    is DistInstallerOutcome.Failed -> outcome.failure
    DistInstallerOutcome.UnsupportedJsonFormat -> runLegacyDistInstaller(tool = tool, command = command, arguments = arguments, directory = directory)
  }
}

internal fun parseDistInstallerOutcome(
  command: String,
  exitCode: Int,
  stdout: String,
  stderr: String,
): DistInstallerOutcome {
  val trimmedStdout = stdout.trim()
  val trimmedStderr = stderr.trim()
  if (trimmedStdout.isNotEmpty()) {
    val report = try {
      reportJson.decodeFromString(DistInstallerReport.serializer(), trimmedStdout)
    }
    catch (e: SerializationException) {
      return DistInstallerOutcome.Failed(formatMalformedJsonFailure(command, exitCode, trimmedStdout, trimmedStderr, e))
    }
    catch (e: IllegalArgumentException) {
      return DistInstallerOutcome.Failed(formatMalformedJsonFailure(command, exitCode, trimmedStdout, trimmedStderr, e))
    }
    return if (report.ok && exitCode == 0) {
      DistInstallerOutcome.Passed
    }
    else {
      val message = report.error ?: trimmedStderr.ifEmpty { "dist-installer $command exited with code $exitCode" }
      DistInstallerOutcome.Failed(DistInstallerFailure(message = message, problems = report.problems))
    }
  }
  if (exitCode != 0 && isLegacyDistInstallerError(trimmedStderr)) {
    return DistInstallerOutcome.UnsupportedJsonFormat
  }
  return if (exitCode == 0) {
    DistInstallerOutcome.Passed
  }
  else {
    DistInstallerOutcome.Failed(
      DistInstallerFailure(message = trimmedStderr.ifEmpty { "dist-installer $command exited with code $exitCode" }),
    )
  }
}

private fun formatMalformedJsonFailure(
  command: String,
  exitCode: Int,
  stdout: String,
  stderr: String,
  decodeError: Exception,
): DistInstallerFailure {
  val message = buildString {
    append("dist-installer ").append(command)
    append(" returned invalid JSON (exit code ").append(exitCode).append(')')
    decodeError.message?.takeIf { it.isNotBlank() }?.let {
      append(": ").append(it)
    }
    append("\nstdout:\n").append(stdout)
    if (stderr.isNotEmpty()) {
      append("\nstderr:\n").append(stderr)
    }
  }
  return DistInstallerFailure(message = message)
}

private fun isLegacyDistInstallerError(stderr: String): Boolean {
  return stderr.contains("--out is required") || stderr.contains("unknown option: --format")
}

private fun runLegacyDistInstaller(tool: Path, command: String, arguments: List<String>, directory: Path): DistInstallerFailure? {
  val output = directory.resolve("legacy-output.txt")
  val commandLine = listOf(tool.toString(), command) + arguments + "--out=${directory.resolve("passed")}"
  val process = ProcessBuilder(commandLine)
    .redirectErrorStream(true)
    .redirectOutput(output.toFile())
    .start()
  if (!process.waitFor(30, TimeUnit.MINUTES)) {
    process.destroyForcibly()
    return DistInstallerFailure("dist-installer $command did not finish in 30 minutes: $commandLine")
  }
  return if (process.exitValue() == 0) null else parseLegacyDistInstallerFailure(output.readText())
}

/** Temporary parser for text output of a legacy `dist-installer` binary that lacks `--format=json`. */
internal fun parseLegacyDistInstallerFailure(output: String): DistInstallerFailure {
  val message = output.trim()
  val lines = message.lines()
  val header = lines.indexOfFirst { it.contains(" problems in the class files under ") }
  val problems = if (header < 0) emptyList() else lines.drop(header + 1).filter { it.isNotBlank() }
  return DistInstallerFailure(message = message, problems = problems)
}

@OptIn(ExperimentalPathApi::class)
private inline fun withTempDirectory(task: (Path) -> Unit) {
  val directory = Files.createTempDirectory("dist-installer")
  try {
    task(directory)
  }
  finally {
    directory.deleteRecursively()
  }
}
