package com.intellij.tools.ide.starter.dockerized.ssh.utils

import com.intellij.tools.ide.util.common.logOutput
import org.testcontainers.containers.Container
import org.testcontainers.containers.ExecConfig
import org.testcontainers.containers.GenericContainer
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.io.path.deleteIfExists
import kotlin.io.path.readText
import kotlin.io.path.writeText

private const val CONNECT_TIMEOUT_SECONDS = 10
private const val COMMAND_TIMEOUT_MINUTES = 1L
private const val TEARDOWN_TIMEOUT_SECONDS = 10L

/**
 * Runs [command] on the container as this connection's user and returns its trimmed output; [stdin], when given, is fed
 * to it.
 *
 * Requires [SshAuth.KeyBased]: the key file goes to `ssh` directly, which is what keeps the login non-interactive.
 */
fun SshContainerConnection.executeOverSsh(command: String, stdin: String? = null): String {
  val keyBasedAuth = auth as? SshAuth.KeyBased ?: error("Key-based auth is required to run commands, got $auth")
  return runSshCliProcess(
    listOf(
      "ssh",
      "-i", keyBasedAuth.privateKey.toString(),
      "-p", sshPort.toString(),
      // every container gets a fresh host key, so do not pollute (or clash with) the real known_hosts
      "-o", "StrictHostKeyChecking=no",
      "-o", "UserKnownHostsFile=/dev/null",
      "-o", "BatchMode=yes",
      "-o", "LogLevel=ERROR",
      "-o", "ConnectTimeout=$CONNECT_TIMEOUT_SECONDS",
      "$user@$host",
      command,
    ),
    stdin = stdin,
  )
}

/** Reads [remotePath] from the container; the result is trimmed, like every command output here. */
fun SshContainerConnection.readRemoteFile(remotePath: String): String = executeOverSsh("cat ${remotePath.quoteForShell()}")

/** Writes [content] to [remotePath], creating parent directories. [content] goes over stdin, so it needs no quoting. */
fun SshContainerConnection.writeRemoteFile(remotePath: String, content: String) {
  val quoted = remotePath.quoteForShell()
  executeOverSsh("mkdir -p \"\$(dirname $quoted)\" && cat > $quoted", stdin = content)
}

/**
 * The container's `known_hosts` entries, in the `[host]:port` form. Read at runtime: every container gets a fresh host key.
 *
 * Only for a container reached on a published port. `ssh-keyscan` cannot reach the unpublished one `jetbrainsd` connects
 * to - [com.intellij.tools.ide.starter.dockerized.ssh.SshHostedProject.startSshdIn] reads those keys out of the container instead.
 */
fun SshContainerConnection.hostKeyEntries(): List<String> =
  runSshCliProcess(listOf("ssh-keyscan", "-p", sshPort.toString(), host))
    .lineSequence()
    .map { it.trim() }
    .filter { it.isNotEmpty() && !it.startsWith("#") }
    .toList()

/**
 * The command that hands [path] to [user], recursively - what a copy into a container needs, since `docker cp` writes as
 * root. Root has to run it too, so it belongs in the same script as the rest of a container's privileged setup.
 */
internal fun takeOwnershipCommand(user: String, path: String): String =
  "chown -R ${user.quoteForShell()} ${path.quoteForShell()}"

/**
 * Runs [commands] in this container as root, stopping at the first that fails.
 *
 * Root because the IDE's own user can neither bind port 22, nor give a file the ownership sshd's `StrictModes` insists
 * on, nor take over the copies the container was built with - `docker cp` wrote those as root's.
 */
internal fun GenericContainer<*>.runAsRoot(commands: List<String>): Container.ExecResult {
  val script = (listOf("set -e") + commands).joinToString("\n")
  return execInContainer(ExecConfig.builder().user("root").command(arrayOf("sh", "-c", script)).build())
}

/** Single-quotes [this] for `sh`, so spaces, quotes and `$` reach the container unchanged. */
internal fun String.quoteForShell(): String = "'" + replace("'", "'\\''") + "'"

/**
 * Runs an OpenSSH CLI tool with [env] added to the inherited environment, and returns its trimmed output.
 *
 * Input and output go through files, so nothing has to drain a pipe while the process runs and the calling thread has
 * only [COMMAND_TIMEOUT_MINUTES] to wait out. The input file exists even for an empty [stdin]: a command reading stdin
 * then sees EOF at once instead of waiting for one.
 */
internal fun runSshCliProcess(command: List<String>, stdin: String? = null, env: Map<String, String> = emptyMap()): String {
  val presentableCommand = command.joinToString(" ")
  val inputFile = Files.createTempFile("ssh-cli-input", ".txt")
  val outputFile = Files.createTempFile("ssh-cli-output", ".log")
  try {
    stdin?.let { inputFile.writeText(it) }
    val process = ProcessBuilder(command)
      .redirectErrorStream(true)
      // the only java.io.File on this path: ProcessBuilder takes nothing else
      .redirectInput(inputFile.toFile())
      .redirectOutput(outputFile.toFile())
      .apply { environment().putAll(env) }
      .start()

    val finished = process.waitFor(COMMAND_TIMEOUT_MINUTES, TimeUnit.MINUTES)
    if (!finished) process.destroyForcibly().waitFor(TEARDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    // read after the wait either way: a killed process wrote whatever it managed to, and that is the diagnostics
    val output = outputFile.readText().trim()

    check(finished) { "'$presentableCommand' did not finish within $COMMAND_TIMEOUT_MINUTES min and was killed. Output:\n$output" }
    check(process.exitValue() == 0) { "'$presentableCommand' exited with ${process.exitValue()}. Output:\n$output" }
    logOutput("[ssh-container] '$presentableCommand' succeeded")
    return output
  }
  finally {
    inputFile.deleteIfExists()
    outputFile.deleteIfExists()
  }
}
