package com.intellij.tools.ide.starter.dockerized.ssh.utils

import com.intellij.tools.ide.starter.dockerized.logToStarter
import com.intellij.tools.ide.starter.dockerized.shortId
import com.intellij.tools.ide.util.common.logOutput
import org.testcontainers.containers.ExecConfig
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.ImageFromDockerfile
import org.testcontainers.utility.MountableFile
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.isRegularFile
import kotlin.time.toJavaDuration

/**
 * A container that is nothing but an sshd, reached from *this machine* over a published port - [com.intellij.tools.ide.starter.dockerized.ssh.SshContainerExtension]
 * runs one and hands out its [connections].
 *
 * Use this one when the *test* has to talk SSH, and [com.intellij.tools.ide.starter.dockerized.ssh.SshHostedProject] - which turns the backend container of a dockerized
 * run into a host, unpublished and reachable only by its sibling - when the IDE under test has to.
 */
class SshDockerContainer(
  private val config: SshContainerConfig,
  private val image: SshDockerImage,
) {

  private val container: GenericContainer<*> = buildContainer()

  private val versionPin: String get() = config.opensshVersion?.let { "=$it" }.orEmpty()

  val connections: SshContainerConnections
    get() = SshContainerConnections(config.users.map { connection(it.name) })

  fun connection(userName: String): SshContainerConnection {
    check(container.isRunning) { "Container not started — call start() first" }
    val user = config.users.singleOrNull { it.name == userName } ?: error("SSH user '$userName' is not configured")
    val mappedPorts = config.ports.associate { it.containerPort to container.getMappedPort(it.containerPort) }
    return SshContainerConnection(host = container.host, mappedPorts = mappedPorts, user = user.name, auth = user.auth)
  }

  fun start() {
    logOutput("Starting SSH container (${image.name}, openssh=${config.opensshVersion ?: "default"})...")
    container.start()
    logOutput("SSH container started: ${container.shortId}")
  }

  fun stop() {
    logOutput("Stopping SSH container ${container.shortId}")
    container.stop()
  }

  fun cleanup() {
    if (config.cleanup.killUserProcesses) {
      config.users.forEach { killUserProcesses(it) }
    }
    if (config.cleanup.cleanHomeDirectory) {
      config.users.forEach { cleanHomeDirectory(it) }
    }
  }

  /**
   * Copies [source] to [relativeTarget] under the home directory of [userName] and hands the copy to that user.
   *
   * The parent directories are created as the user, so they stay writable to the user. `docker cp` writes as root, so
   * the file itself needs a `chown` afterwards.
   */
  fun copyFileToUserHome(userName: String, source: Path, relativeTarget: Path) {
    check(container.isRunning) { "Container not started — call start() first" }
    val user = config.users.singleOrNull { it.name == userName } ?: error("SSH user '$userName' is not configured")
    require(source.isRegularFile()) { "Source file does not exist or is not a regular file: $source" }
    require(!relativeTarget.isAbsolute && relativeTarget.nameCount > 0 && relativeTarget.none { it.toString() == ".." }) {
      "Target path must be relative and stay inside the user's home: $relativeTarget"
    }

    val targetPath = "${user.homeDirectory}/${relativeTarget.joinToString("/")}"
    val targetDirectory = targetPath.substringBeforeLast('/')
    execOrFail(ExecConfig.builder().user(user.name).command(arrayOf("mkdir", "-p", targetDirectory)).build())
    container.copyFileToContainer(MountableFile.forHostPath(source), targetPath)
    execOrFail(ExecConfig.builder().user("root").command(arrayOf("sh", "-c", takeOwnershipCommand(user.name, targetPath))).build())
    logOutput("Copied $source to $targetPath in container ${container.shortId}")
  }

  /** Copies the regular file [containerPath] of the running container to [target] on this machine. It replaces an existing [target]. */
  fun copyFileFromContainer(containerPath: String, target: Path) {
    check(container.isRunning) { "Container not started" }
    target.parent?.createDirectories()
    container.copyFileFromContainer(containerPath, target.toString())
    logOutput("Copied $containerPath in container ${container.shortId} to $target")
  }

  /** Runs [command] as root without a shell. Fails on a nonzero exit code and returns the trimmed standard output. */
  fun executeAsRoot(vararg command: String): String {
    check(container.isRunning) { "Container not started" }
    require(command.isNotEmpty()) { "A command is required" }
    return execOrFail(ExecConfig.builder().user("root").command(command).build())
  }

  private fun execOrFail(exec: ExecConfig): String {
    val result = container.execInContainer(exec)
    check(result.exitCode == 0) {
      val details = result.stderr.ifBlank { result.stdout }.trim()
      "'${exec.command.joinToString(" ")}' failed in container ${container.shortId} with exit code ${result.exitCode}: $details"
    }
    return result.stdout.trim()
  }

  /** `pkill` sends SIGKILL to everything the user owns - SSH sessions, IDE backends and all. */
  private fun killUserProcesses(user: SshContainerUser) {
    val result = container.execInContainer("pkill", "-9", "-u", user.name)
    when (result.exitCode) {
      0 -> logOutput("Killed user processes for '${user.name}' in container ${container.shortId}")
      1 -> logOutput("No user processes found for '${user.name}' in container ${container.shortId}")
      else -> {
        val details = result.stderr.ifBlank { result.stdout }.trim()
        logOutput("Failed to kill user processes for '${user.name}' (exit code ${result.exitCode})" +
                  details.takeIf { it.isNotEmpty() }?.let { ": $it" }.orEmpty())
      }
    }
  }

  private fun cleanHomeDirectory(user: SshContainerUser) {
    container.execInContainer("sh", "-c", "find ${user.homeDirectory} -mindepth 1 -delete || true")
    logOutput("Cleaned home directory ${user.homeDirectory} in container ${container.shortId}")
  }

  private fun buildContainer(): GenericContainer<*> =
    GenericContainer(ImageFromDockerfile().withFileFromString("Dockerfile", buildDockerfile()))
      .logToStarter("SSHD")
      .apply {
        withExposedPorts(*config.ports.map { it.containerPort }.toTypedArray())
        waitingFor(Wait.forLogMessage(SSHD_READY_LOG, 1).withStartupTimeout(config.startupTimeout.toJavaDuration()))
      }

  private fun buildDockerfile(): String = buildString {
    appendLine("FROM ${image.imageName}")
    appendLine(installSshd())
    appendLine(config.users.joinToString("\n") { userAuthBlock(it) })
    appendLine("EXPOSE ${ContainerPort.Ssh.containerPort}")
    if (config.cleanup.killUserProcesses) {
      appendLine(PKILL_AVAILABLE_CHECK)
    }
    // -e sends sshd's own diagnostics to stderr, which is what SSHD_READY_LOG waits on and what logToStarter captures
    append("""CMD ["/usr/sbin/sshd", "-D", "-e"]""")
  }

  /** Ubuntu needs the runtime directory sshd chroots into; Alpine ships without host keys and has to generate them. */
  private fun installSshd(): String = when (image) {
    SshDockerImage.Ubuntu -> """
      RUN apt-get update -qq && apt-get install -y --no-install-recommends openssh-server$versionPin procps && rm -rf /var/lib/apt/lists/*
      RUN mkdir -p /run/sshd
    """.trimIndent()
    SshDockerImage.Alpine -> """
      RUN apk add --no-cache openssh$versionPin
      RUN ssh-keygen -A
    """.trimIndent()
  }

  private fun userAuthBlock(user: SshContainerUser): String {
    val createUser = when {
      user.isRoot -> ""
      image == SshDockerImage.Ubuntu -> "RUN useradd -m -s /bin/bash ${user.name}"
      else -> "RUN adduser -D -s /bin/sh ${user.name}"
    }

    return when (val auth = user.auth) {
      is SshAuth.Password -> """
        $createUser
        RUN echo "${user.name}:${auth.password}" | chpasswd
        RUN echo "PasswordAuthentication yes" >> /etc/ssh/sshd_config
        RUN echo "PermitRootLogin yes" >> /etc/ssh/sshd_config
      """.trimIndent()

      // TODO: support key-based auth on Alpine. `adduser -D` creates the account with a locked password (`!` in
      //  /etc/shadow), and Alpine's sshd is built without PAM, so `allowed_user()` refuses every authentication
      //  method for a locked account — public keys included — and logs "User <name> not allowed because account
      //  is locked". Unlocking the account right after creation (`RUN passwd -u <name>`) makes the login work.
      is SshAuth.KeyBased -> {
        require(image != SshDockerImage.Alpine) {
          "Key-based SSH auth is not supported on the ${SshDockerImage.Alpine} image yet (user '${user.name}'): " +
          "sshd refuses the login because the account is created with a locked password. " +
          "Use ${SshDockerImage.Ubuntu} instead, or authenticate this user with a password."
        }
        buildList {
          // empty for root, which every image already has
          if (createUser.isNotEmpty()) add(createUser)
          addAll(authorizedKeysCommands(user = user.name,
                                        sshDirectory = "${user.homeDirectory}/.ssh",
                                        publicKey = auth.authorizedPublicKey).map { "RUN $it" })
          add("""RUN echo "PubkeyAuthentication yes" >> /etc/ssh/sshd_config""")
        }.joinToString("\n")
      }
    }
  }

  private companion object {
    const val SSHD_READY_LOG = ".*Server listening on.*"
    const val PKILL_AVAILABLE_CHECK =
      "RUN command -v pkill >/dev/null 2>&1 || { echo 'pkill is required for container cleanup' >&2; exit 1; }"
  }
}
