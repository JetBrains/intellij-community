// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.ThreadLocalRandom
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
  withDistInstallerTempDirectory { directory ->
    runCheck(tool = tool, ruleFiles = ruleFiles, root = root, directory = directory)
  }
}

/**
 * Checks the `.class` files of [root] against [rules] with `dist-installer check-class-files`. [root] is a directory or
 * one jar. A version rule of a jar root applies to the whole jar, so give it only the default rule `""`.
 */
@ApiStatus.Internal
fun checkClassFiles(tool: Path, rules: ClassFileRules, root: Path) {
  withDistInstallerTempDirectory { directory ->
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
  withDistInstallerTempDirectory { directory ->
    val failure = runDistInstaller(tool = tool, command = "junk-files", arguments = listOf("--dir=$root"), directory = directory)
    if (failure != null) {
      throw IllegalStateException(failure.message)
    }
  }
}

private const val MAX_SIGN_ATTEMPTS = 4
private val SIGN_RETRY_BASE_DELAYS_MS = longArrayOf(2_000L, 5_000L, 10_000L)
private const val MAX_SIGN_RETRY_JITTER_MS = 500L

private val TRANSIENT_CODESIGN_PHRASES = arrayOf(
  "internal server error",
  "bad gateway",
  "service unavailable",
  "gateway timeout",
  "gateway time-out",
  "too many requests",
  "connection reset",
  "connection refused",
  "unexpected eof",
  "timed out",
  "tls handshake timeout",
  "i/o timeout",
  "client.timeout",
  "deadline exceeded",
  "broken pipe",
  "temporary failure in name resolution",
  "no such host",
  "server misbehaving",
  "eai_again",
  "client connection lost",
  "server sent goaway",
  "use of closed network connection",
  "network is unreachable",
  "host is unreachable",
  "no route to host",
  "forcibly closed",
)

private val TRANSIENT_HTTP_CODES = arrayOf("429", "500", "502", "503", "504")

private val HTTP_STATUS_PREFIX_WORDS = setOf(
  "http",
  "status",
  "status_code",
  "statuscode",
  "code",
  "returned",
  "got",
  "received",
  "response",
  "error",
)

/**
 * Signs unsigned macOS binaries inside [library] with `dist-installer sign-native-jar --kinds=mac`.
 * When [overlay] is `true`, [out] receives only the signed entries. Otherwise, [out] receives the repacked archive.
 */
@ApiStatus.Internal
fun signNativeJarWithDistInstaller(
  tool: Path,
  library: Path,
  out: Path,
  overlay: Boolean,
  signClient: Path,
  signOptions: Path,
  signCredentials: Path,
  allowUnsigned: Boolean,
) {
  signNativeJarWithDistInstaller(
    tool = tool,
    library = library,
    out = out,
    overlay = overlay,
    signClient = signClient,
    signOptions = signOptions,
    signCredentials = signCredentials,
    allowUnsigned = allowUnsigned,
    sleep = Thread::sleep,
  )
}

internal fun signNativeJarWithDistInstaller(
  tool: Path,
  library: Path,
  out: Path,
  overlay: Boolean,
  signClient: Path,
  signOptions: Path,
  signCredentials: Path,
  allowUnsigned: Boolean,
  sleep: (Long) -> Unit,
) {
  val arguments = buildList {
    add("--library=$library")
    add(if (overlay) "--overlay=$out" else "--out=$out")
    add("--sign-client=$signClient")
    add("--sign-options=$signOptions")
    add("--sign-credentials=$signCredentials")
    add("--kinds=mac")
    if (allowUnsigned) {
      add("--allow-unsigned")
    }
  }
  var attempt = 1
  while (true) {
    if (attempt > 1) {
      deletePartialOutputBeforeRetry(library = library, out = out)
    }
    val failure = withDistInstallerTempDirectory { directory ->
      runDistInstaller(tool = tool, command = "sign-native-jar", arguments = arguments, directory = directory)
    } ?: return
    if (attempt < MAX_SIGN_ATTEMPTS && isTransientCodesignFailure(failure.message)) {
      sleep(signRetryDelayMs(attempt - 1))
      attempt += 1
      continue
    }
    if (attempt == 1) {
      throw IllegalStateException(failure.message)
    }
    throw IllegalStateException("${failure.message} (after $attempt attempts)")
  }
}

private fun deletePartialOutputBeforeRetry(library: Path, out: Path) {
  if (Files.exists(out) && (!Files.exists(library) || !Files.isSameFile(library, out))) {
    Files.deleteIfExists(out)
  }
}

internal fun signRetryDelayMs(retryIndex: Int): Long {
  return SIGN_RETRY_BASE_DELAYS_MS[retryIndex] + ThreadLocalRandom.current().nextLong(MAX_SIGN_RETRY_JITTER_MS)
}

internal fun isTransientCodesignFailure(output: String): Boolean {
  val lower = output.lowercase(Locale.ROOT)
  if (TRANSIENT_CODESIGN_PHRASES.any { lower.contains(it) }) {
    return true
  }
  if (containsTransientHttpStatus(lower)) {
    return true
  }
  if (containsStandaloneTimeout(lower)) {
    return true
  }
  return containsConnectionEof(lower)
}

private fun containsTransientHttpStatus(lower: String): Boolean {
  for (code in TRANSIENT_HTTP_CODES) {
    var searchFrom = 0
    while (true) {
      val start = lower.indexOf(code, searchFrom)
      if (start < 0) {
        break
      }
      val end = start + code.length
      searchFrom = end
      val beforeIsAlnum = start > 0 && isAsciiAlphanumeric(lower[start - 1])
      val afterIsAlnum = end < lower.length && isAsciiAlphanumeric(lower[end])
      if (beforeIsAlnum || afterIsAlnum) {
        continue
      }
      if (start >= "<title>".length && lower.regionMatches(start - "<title>".length, "<title>", 0, "<title>".length)) {
        return true
      }
      var prefixEnd = start
      while (prefixEnd > 0 && lower[prefixEnd - 1] in " \t:=(\"'") {
        prefixEnd -= 1
      }
      var wordStart = prefixEnd
      while (wordStart > 0) {
        val c = lower[wordStart - 1]
        if (!isAsciiAlphanumeric(c) && c != '_' && c != '/' && c != '.') {
          break
        }
        wordStart -= 1
      }
      val word = lower.substring(wordStart, prefixEnd)
      if (word.startsWith("http/") || word in HTTP_STATUS_PREFIX_WORDS) {
        return true
      }
    }
  }
  return false
}

private fun containsStandaloneTimeout(lower: String): Boolean {
  val needle = "timeout"
  var searchFrom = 0
  while (true) {
    val start = lower.indexOf(needle, searchFrom)
    if (start < 0) {
      break
    }
    val end = start + needle.length
    searchFrom = end
    val beforeBlocks = start > 0 && (isAsciiAlphanumeric(lower[start - 1]) || lower[start - 1] in "/\\-_.")
    val afterBlocks = end < lower.length && (isAsciiAlphanumeric(lower[end]) || lower[end] in "-_.")
    if (!beforeBlocks && !afterBlocks) {
      return true
    }
  }
  return false
}

private fun containsConnectionEof(lower: String): Boolean {
  val needle = ": eof"
  var searchFrom = 0
  while (true) {
    val start = lower.indexOf(needle, searchFrom)
    if (start < 0) {
      break
    }
    val end = start + needle.length
    searchFrom = end
    if (end == lower.length || (!isAsciiAlphanumeric(lower[end]) && lower[end] != '_')) {
      return true
    }
  }
  return false
}

private fun isAsciiAlphanumeric(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'

/**
 * Packs [directories] under [rootDir] into a deterministic POSIX `.tar.gz` archive at [archive]
 * with `dist-installer tar-gz`.
 */
@ApiStatus.Internal
fun tarGzWithDistInstaller(
  tool: Path,
  archive: Path,
  rootDir: String,
  directories: List<Path>,
  executableGlobs: Collection<String>,
  buildDateInSeconds: Long,
) {
  val normalizedRoot = rootDir.removeSuffix("/")
  withDistInstallerTempDirectory { directory ->
    val arguments = buildList {
      add("--out=$archive")
      add("--root=$normalizedRoot")
      for (dir in directories) {
        add("--dir=$dir")
      }
      for (glob in executableGlobs) {
        add("--exec-glob=$glob")
      }
      add("--mtime=$buildDateInSeconds")
    }
    runDistInstallerPrimitive(tool = tool, command = "tar-gz", arguments = arguments, directory = directory)
  }
}

/**
 * Packs [directories] (optionally under [rootDir]) into a deterministic `.zip` archive at [archive]
 * with `dist-installer zip-dir`.
 */
@ApiStatus.Internal
fun zipDirWithDistInstaller(
  tool: Path,
  archive: Path,
  rootDir: String,
  directories: List<Path>,
  compress: Boolean,
  buildDateInSeconds: Long,
) {
  val normalizedRoot = rootDir.trim('/')
  withDistInstallerTempDirectory { directory ->
    val arguments = buildList {
      add("--out=$archive")
      if (normalizedRoot.isNotEmpty()) {
        add("--root=$normalizedRoot")
      }
      for (dir in directories) {
        add("--dir=$dir")
      }
      if (!compress) {
        add("--store")
      }
      add("--mtime=$buildDateInSeconds")
    }
    runDistInstallerPrimitive(tool = tool, command = "zip-dir", arguments = arguments, directory = directory)
  }
}

@ApiStatus.Internal
data class SearchableOptionsEntry(val entryName: String, val file: Path)

@ApiStatus.Internal
data class SearchableOptionsInjection(val jar: Path, val entries: List<SearchableOptionsEntry>)

@Serializable
private class SearchableOptionsSpecEntry(
  val name: String,
  val file: String,
)

@Serializable
private class SearchableOptionsSpecItem(
  val jar: String,
  val entries: List<SearchableOptionsSpecEntry>,
)

/**
 * Rewrites each JAR of [injections] in place, adding its searchable options entries and a fresh `__index__`
 * via `dist-installer searchable-options --spec`.
 */
@ApiStatus.Internal
fun injectSearchableOptionsWithDistInstaller(tool: Path, injections: List<SearchableOptionsInjection>) {
  val active = injections.filter { it.entries.isNotEmpty() }
  if (active.isEmpty()) {
    return
  }
  withDistInstallerTempDirectory { directory ->
    val specFile = directory.resolve("searchable-options-spec.json")
    val spec = active.map { injection ->
      SearchableOptionsSpecItem(
        jar = injection.jar.toString(),
        entries = injection.entries.map { entry ->
          SearchableOptionsSpecEntry(name = entry.entryName, file = entry.file.toString())
        },
      )
    }
    specFile.writeText(Json.encodeToString(spec))
    runDistInstallerPrimitive(
      tool = tool,
      command = "searchable-options",
      arguments = listOf("--spec=$specFile"),
      directory = directory,
    )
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
}

internal fun runDistInstallerPrimitive(
  tool: Path,
  command: String,
  arguments: List<String>,
  directory: Path,
) {
  val failure = runDistInstaller(tool = tool, command = command, arguments = arguments, directory = directory)
  if (failure != null) {
    throw IllegalStateException(failure.message)
  }
}

internal fun <T> runDistInstallerJson(
  tool: Path,
  command: String,
  arguments: List<String>,
  directory: Path,
  serializer: KSerializer<T>,
): T {
  val result = executeDistInstaller(tool = tool, command = command, arguments = arguments, directory = directory)
  val outcome = parseDistInstallerOutcome(
    command = command,
    exitCode = result.exitCode,
    stdout = result.stdout,
    stderr = result.stderr,
  )
  when (outcome) {
    DistInstallerOutcome.Passed -> return reportJson.decodeFromString(serializer, result.stdout.trim())
    is DistInstallerOutcome.Failed -> throw IllegalStateException(outcome.failure.message)
  }
}

private class DistInstallerProcessResult(
  val exitCode: Int,
  val stdout: String,
  val stderr: String,
)

private fun executeDistInstaller(
  tool: Path,
  command: String,
  arguments: List<String>,
  directory: Path,
): DistInstallerProcessResult {
  val stdoutFile = directory.resolve("stdout.txt")
  val stderrFile = directory.resolve("stderr.txt")
  val commandLine = listOf(tool.toString(), command) + arguments + "--format=json"
  val process = ProcessBuilder(commandLine)
    .redirectOutput(stdoutFile.toFile())
    .redirectError(stderrFile.toFile())
    .start()
  if (!process.waitFor(30, TimeUnit.MINUTES)) {
    process.destroyForcibly()
    throw IllegalStateException("dist-installer $command did not finish in 30 minutes: $commandLine")
  }
  return DistInstallerProcessResult(
    exitCode = process.exitValue(),
    stdout = stdoutFile.readText(),
    stderr = stderrFile.readText(),
  )
}

/**
 * Runs one command of `dist-installer` with `--format=json` and returns its failure, or `null` when it passes.
 */
private fun runDistInstaller(tool: Path, command: String, arguments: List<String>, directory: Path): DistInstallerFailure? {
  val result = try {
    executeDistInstaller(tool = tool, command = command, arguments = arguments, directory = directory)
  }
  catch (e: IllegalStateException) {
    return DistInstallerFailure(e.message ?: "dist-installer $command failed")
  }
  val outcome = parseDistInstallerOutcome(
    command = command,
    exitCode = result.exitCode,
    stdout = result.stdout,
    stderr = result.stderr,
  )
  return when (outcome) {
    DistInstallerOutcome.Passed -> null
    is DistInstallerOutcome.Failed -> outcome.failure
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

@OptIn(ExperimentalPathApi::class)
internal inline fun <T> withDistInstallerTempDirectory(task: (Path) -> T): T {
  val directory = Files.createTempDirectory("dist-installer")
  try {
    return task(directory)
  }
  finally {
    directory.deleteRecursively()
  }
}
