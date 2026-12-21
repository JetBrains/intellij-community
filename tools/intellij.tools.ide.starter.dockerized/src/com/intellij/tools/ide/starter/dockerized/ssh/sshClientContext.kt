package com.intellij.tools.ide.starter.dockerized.ssh

import com.intellij.tools.ide.starter.dockerized.ContainerFile
import com.intellij.tools.ide.starter.dockerized.IdeContainer
import com.intellij.tools.ide.starter.dockerized.shortId
import com.intellij.tools.ide.starter.dockerized.ssh.utils.quoteForShell
import com.intellij.tools.ide.starter.dockerized.ssh.utils.runAsRoot
import com.intellij.tools.ide.starter.dockerized.IdeContainer.Companion.sshDirectoryInContainer
import com.intellij.tools.ide.starter.dockerized.ssh.utils.takeOwnershipCommand
import com.intellij.ide.starter.ide.IDERemDevTestContext
import com.intellij.ide.starter.ide.IDETestContext
import com.intellij.tools.ide.util.common.logOutput
import org.testcontainers.containers.GenericContainer
import kotlin.io.path.div
import kotlin.io.path.writeText

private const val KNOWN_HOSTS = "known_hosts"

/**
 * The client side of the connection an [SshHostedProject] is reached over: the context of the IDE that connects.
 *
 * The other side of that object, and the thinner one - it holds nothing of its own, only reads the keys and the host keys
 * the project keeps. An interface because the frontend IDE launches from the context object itself, see
 * [IDERemDevTestContext.frontendIDEContext], so the data of one run belongs on that object rather than in storage the next
 * run would share. `UnifiedIdeSshTestContext` is the one implementation.
 */
interface SshClientContext {
  val sshHostedProject: SshHostedProject
}

/**
 * The keys of the project this context connects to, copied into its container as `~/.ssh`: the private key, and the
 * `known_hosts` that [trustSshHostKeys] writes next to it.
 *
 * A copy rather than a mount, so `ssh` keeping `known_hosts` current stays inside the container.
 */
internal val SshClientContext.filesToCopy: List<ContainerFile>
  get() = listOf(ContainerFile(local = sshHostedProject.sshDirectory, pathInContainer = sshDirectoryInContainer))

/**
 * Writes the host keys of the served project into the `known_hosts` this context will bring, so the first connection is
 * not a question: nothing on the daemon's path overrides `StrictHostKeyChecking=ask`, and an unknown key would surface as
 * a modal dialog only UI automation could answer.
 *
 * Call it before [filesToCopy] is read: the container is built from a copy of that directory, and the entries have to be
 * in it by then. Which is also why the file is written here rather than where the keys are read - the serving container is
 * long since up, and it never sees the directory the connecting one keeps its keys in.
 */
internal fun SshClientContext.trustSshHostKeys() {
  val sshDirectory = sshHostedProject.sshDirectory
  val entries = checkNotNull(sshHostedProject.knownHostsEntries) {
    "The sshd serving the project has published no host keys yet - its container starts before the one connecting to it"
  }
  (sshDirectory / KNOWN_HOSTS).writeText(entries.joinToString("\n", postfix = "\n"))
  logOutput("[docker-ssh] ${entries.size} host key(s) of $dockerizedSshHostAlias are trusted in $sshDirectory/$KNOWN_HOSTS")
}

/**
 * Hands the `~/.ssh` [container] was built with to the account the IDE there runs as, in the modes `ssh` insists on - it
 * refuses a private key it does not own, or one anyone else can read. `jetbrainsd` does the rest.
 *
 * Right after the start is early enough: the container's command is the IDE, and a frontend takes far longer to reach a
 * connection than a `docker exec` takes to return.
 */
internal fun SshClientContext.prepareSshClientIn(container: GenericContainer<*>) {
  val quotedDirectory = sshDirectoryInContainer.quoteForShell()
  val result = container.runAsRoot(listOf(
    takeOwnershipCommand(user = IdeContainer.userName, path = sshDirectoryInContainer),
    "chmod 700 $quotedDirectory",
    // `find`, not `chmod 600 <dir>/*`: an unmatched glob would reach chmod as a literal and fail the script
    "find $quotedDirectory -type f -exec chmod 600 {} +",
  ))
  check(result.exitCode == 0) {
    "Failed to hand ${sshDirectoryInContainer} to ${IdeContainer.userName} in ${container.shortId}: " +
    "exit code ${result.exitCode}\n${result.stdout}\n${result.stderr}"
  }
  logOutput("[docker-ssh] ${container.shortId} holds the keys of ${sshHostedProject.sshDirectory} " +
            "to reach $dockerizedSshUser@$dockerizedSshHostAlias")
}

/**
 * The project served *in* the container this context launches, or `null` when it serves none - as in every dockerized run
 * but this one.
 *
 * Serving is the backend's side, and a split run launches its backend from the remdev context while the context that one
 * holds launches the frontend: so a run holding a client context is a run whose backend serves that client.
 */
internal val IDETestContext.sshProjectServedHere: SshHostedProject?
  get() = ((this as? IDERemDevTestContext)?.frontendIDEContext as? SshClientContext)?.sshHostedProject

/**
 * This context as the client of an SSH host, or `null` when its container connects to none.
 *
 * Asked of the context directly: a client context is the frontend's own, the object that IDE launches from.
 */
internal val IDETestContext.sshClientLaunchedHere: SshClientContext?
  get() = this as? SshClientContext
