package com.intellij.tools.ide.starter.dockerized.ssh

import com.intellij.tools.ide.starter.dockerized.ContainerFile
import com.intellij.tools.ide.starter.dockerized.DockerAliasResolverProvider
import com.intellij.tools.ide.starter.dockerized.IdeContainer
import com.intellij.tools.ide.starter.dockerized.shortId
import com.intellij.tools.ide.starter.dockerized.ssh.utils.authorizedKeysCommands
import com.intellij.tools.ide.starter.dockerized.ssh.utils.generateSshKeyPair
import com.intellij.tools.ide.starter.dockerized.ssh.utils.runAsRoot
import com.intellij.tools.ide.starter.dockerized.IdeContainer.Companion.sshDirectoryInContainer
import com.intellij.tools.ide.starter.dockerized.ssh.utils.takeOwnershipCommand
import com.intellij.tools.ide.util.common.logOutput
import org.testcontainers.containers.GenericContainer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.writeText

private const val SSHD_LOG = "/tmp/sshd.log"

/**
 * A project on a machine of its own: the backend container of a dockerized run, which this turns into an SSH host, so the
 * IDE in the *other* container - the light frontend - can reach the project only over SSH, exactly as it would on a real
 * remote machine.
 *
 * One object per test, because there is one lifetime: the path, the content and the key pair are made before the run by
 * [stageSshHostedProject], the container serving them appears during it, and [deleteLocalCopies] wipes what is left after.
 * A test writes with [seedFile] before the run and reads with [readFile] to see what the session did.
 *
 * The serving side is here because this object holds the container. Getting *in* is not: the connecting IDE's own context
 * carries the keys and does that, see [SshClientContext] - all this hands it is [knownHostsEntries]. Nothing is published
 * to this machine either, the two containers find each other over the docker network, so `docker exec` is the only way to
 * see what the host holds, which is what [readFile] does. ([com.intellij.tools.ide.starter.dockerized.ssh.utils.SshDockerContainer], the other SSH shape of this package, is the
 * opposite: an sshd of its own that *this machine* reaches over a published port.)
 *
 * Backend and SSH host are the same container on purpose: on upgrade the backend is handed the *host-native* path of what
 * the light session opened, as in production, where the backend runs on the SSH host.
 */
class SshHostedProject internal constructor(
  /** Where the project sits on the host - gateway's own vocabulary: a path on the *remote* machine, not on this one. */
  val pathOnHost: String,
  /**
   * Copied to [pathOnHost] when the serving container starts, and into that container only, so the frontend has to cross
   * SSH to see it. Not a live mapping: every write the session makes lands on the host alone.
   */
  private val stagedDirectory: Path,
  /** The key pair reaching in: the private half is the client's to copy, the public half is let into the host below. */
  internal val sshDirectory: Path,
  private val authorizedPublicKey: String,
) {
  /** The container that took [stagedDirectory]: written by the backend's launch, read from the test's own thread. */
  @Volatile
  private var servingContainer: GenericContainer<*>? = null

  /**
   * The `known_hosts` lines of the sshd serving this project, or `null` until it runs - what a client has to trust to get
   * in without a prompt.
   *
   * Every key type the image generated is here, so the entry matches whichever one the two sides negotiate. Read out of
   * the running container: `ssh-keyscan` cannot reach an unpublished port from this machine.
   */
  @Volatile
  internal var knownHostsEntries: List<String>? = null
    private set

  /** Writes [text] at [relativePath] in the project the host will serve. Before the run only, see [seed]. */
  fun seedFile(relativePath: String, text: String): Unit =
    seed { it.resolve(relativePath).also { file -> file.parent.createDirectories() }.writeText(text) }

  /**
   * Writes the project the host will serve into the staged directory.
   *
   * Before the run: the container takes its copy when it starts, so a later write would stay on this machine and never
   * reach the host - hence the check. What the session itself writes over SSH is another matter, that is what a test is
   * about, and [readFile] is how to see it.
   */
  fun seed(populate: (Path) -> Unit) {
    check(servingContainer == null) { "The SSH host already holds its copy of the project: seed it before the run" }
    populate(stagedDirectory)
  }

  /** Reads [relativePath] back off the SSH host - out of the container serving it - trailing whitespace trimmed. */
  fun readFile(relativePath: String): String {
    val filePath = "$pathOnHost/$relativePath"
    val container = checkNotNull(servingContainer) { "No container serves this project, so there is no $filePath to read" }
    check(container.isRunning) { "The container serving this project is gone: $filePath is readable only while the run is on" }
    val result = container.execInContainer("cat", filePath)
    check(result.exitCode == 0) {
      "Failed to read $filePath of ${container.shortId}: exit code ${result.exitCode}\n${result.stdout}\n${result.stderr}"
    }
    return result.stdout.trim()
  }

  /**
   * Deletes what this project left on *this* machine - the staged copy and the keys. For the run that staged it to call.
   *
   * Nothing else to clean up: what the host itself held went away with its container, and the contexts carry this object,
   * so it goes away with them.
   */
  @OptIn(ExperimentalPathApi::class)
  fun deleteLocalCopies() {
    // best-effort, so a teardown failure cannot hide the test's own failure
    runCatching { stagedDirectory.deleteRecursively() }
    runCatching { sshDirectory.deleteRecursively() }
  }

  /**
   * Copied in rather than bind-mounted, so the host holds the only live copy of what it serves. Everything else a
   * dockerized run needs stays bind-mounted, see `ContainerConfig.filesToCopy`.
   */
  internal val filesToCopy: List<ContainerFile>
    get() = listOf(ContainerFile(local = stagedDirectory, pathInContainer = pathOnHost))

  /**
   * Starts sshd in [container] and takes it as the one serving this project from now on.
   *
   * The port stays unpublished - only the frontend container connects, over the docker network.
   */
  internal fun startSshdIn(container: GenericContainer<*>) {
    val result = container.runAsRoot(
      listOf(takeOwnershipCommand(user = IdeContainer.userName, path = pathOnHost)) +
      authorizedKeysCommands(user = IdeContainer.userName,
                             sshDirectory = sshDirectoryInContainer,
                             publicKey = authorizedPublicKey) +
      "/usr/sbin/sshd -E $SSHD_LOG"
    )
    // sshd binds its socket before it daemonizes, so a zero exit code here means the port is already open
    check(result.exitCode == 0) {
      "Failed to start sshd in the container: exit code ${result.exitCode}\n${result.stdout}\n${result.stderr}\n" +
      runCatching { container.execInContainer("cat", SSHD_LOG).stdout }.getOrElse { "($SSHD_LOG is unreadable: ${it.message})" }
    }
    servingContainer = container
    knownHostsEntries = readKnownHostsEntriesOf(container)
    logOutput("[docker-ssh] sshd is listening in ${container.shortId} for $dockerizedSshUser@$dockerizedSshHostAlias")
  }

  private fun readKnownHostsEntriesOf(container: GenericContainer<*>): List<String> {
    val result = container.execInContainer("sh", "-c", "cat /etc/ssh/ssh_host_*_key.pub")
    val hostKeys = result.stdout.lines().map { it.trim() }.filter { it.isNotEmpty() }
    check(result.exitCode == 0 && hostKeys.isNotEmpty()) {
      "Failed to read the host keys of ${container.shortId}: exit code ${result.exitCode}\n${result.stdout}\n${result.stderr}"
    }
    // the bare host name, not the `[host]:port` form: sshd listens on 22, the port `ssh` assumes when given none
    return hostKeys.map { "$dockerizedSshHostAlias $it" }
  }

  override fun toString(): String = "SshHostedProject[${pathOnHost.replace("/", "-")}]"
}

/**
 * Stages the project of one test: a key pair and a staging directory of this machine, to be served at [pathOnHost].
 *
 * Nothing is started here - the host becomes reachable when the container serving it starts, inside the run.
 */
fun stageSshHostedProject(pathOnHost: String): SshHostedProject {
  val sshDirectory = Files.createTempDirectory("ij-light-over-ssh-keys")
  logOutput("[docker-ssh] $pathOnHost will be served to $dockerizedSshUser@$dockerizedSshHostAlias")
  return SshHostedProject(pathOnHost = pathOnHost,
                          stagedDirectory = Files.createTempDirectory("ij-light-over-ssh-project"),
                          sshDirectory = sshDirectory,
                          authorizedPublicKey = generateSshKeyPair(sshDirectory).authorizedPublicKey)
}

/**
 * The name that reaches the sshd: the network alias of the backend container, resolved by docker's own DNS - and by
 * [DockerAliasResolverProvider], so a test on this machine can spell the same host the containers do.
 */
val dockerizedSshHostAlias: String get() = DockerAliasResolverProvider.backendAlias

/** The account an SSH login into a container lands in: the one the IDE there runs as. */
val dockerizedSshUser: String get() = IdeContainer.userName
