package com.intellij.tools.ide.starter.dockerized.ssh.utils

data class SshContainerConnection(
  val host: String,
  val mappedPorts: Map<Int, Int>,
  val user: String,
  val auth: SshAuth,
) {
  val sshPort: Int get() = mappedPorts[ContainerPort.Ssh.containerPort] ?: error("SSH port not mapped")
}

class SshContainerConnections(
  connections: List<SshContainerConnection>,
) : Iterable<SshContainerConnection> {
  private val connectionsByUser = connections.associateBy { it.user }

  init {
    require(connectionsByUser.isNotEmpty()) { "At least one SSH connection must be provided" }
    require(connectionsByUser.size == connections.size) { "SSH connection user names must be unique" }
  }

  operator fun get(userName: String): SshContainerConnection =
    connectionsByUser[userName] ?: error("SSH user '$userName' is not configured")

  override fun iterator(): Iterator<SshContainerConnection> = connectionsByUser.values.iterator()
}
