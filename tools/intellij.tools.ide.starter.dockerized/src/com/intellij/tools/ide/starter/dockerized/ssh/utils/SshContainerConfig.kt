package com.intellij.tools.ide.starter.dockerized.ssh.utils

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

enum class ContainerLifecycle {
  PER_TEST,
  PER_CLASS,
}

data class CleanupConfig(
  val killUserProcesses: Boolean = true,
  val cleanHomeDirectory: Boolean = false,
) {
  companion object {
    val default = CleanupConfig()
  }
}

sealed class ContainerPort(val containerPort: Int) {
  object Ssh : ContainerPort(22)
  data class Custom(val port: Int) : ContainerPort(port)
}

data class SshContainerConfig(
  val opensshVersion: String?,
  val ports: List<ContainerPort>,
  val users: List<SshContainerUser>,
  val startupTimeout: Duration,
  val lifecycle: ContainerLifecycle,
  val cleanup: CleanupConfig,
) {
  init {
    require(users.isNotEmpty()) { "At least one SSH user must be configured" }
    require(users.map { it.name }.distinct().size == users.size) { "SSH user names must be unique" }
  }

  companion object {
    fun build(block: Builder.() -> Unit): SshContainerConfig = Builder().apply(block).build()
  }

  class Builder {
    var opensshVersion: String? = null
    var startupTimeout: Duration = 2.minutes
    var lifecycle: ContainerLifecycle = ContainerLifecycle.PER_TEST
    var cleanup: CleanupConfig = CleanupConfig.default

    private val ports = mutableListOf<ContainerPort>(ContainerPort.Ssh)
    private val users = mutableListOf<SshContainerUser>()

    fun port(port: ContainerPort) {
      ports += port
    }

    fun user(name: String, auth: SshAuth) {
      users += SshContainerUser(name, auth)
    }

    fun build(): SshContainerConfig {
      val configuredUsers = users.ifEmpty {
        listOf(SshContainerUser(name = "testuser", auth = SshAuth.Password(password = "testpassword")))
      }.toList()
      return SshContainerConfig(
        opensshVersion = opensshVersion,
        ports = ports.toList(),
        users = configuredUsers,
        startupTimeout = startupTimeout,
        lifecycle = lifecycle,
        cleanup = cleanup,
      )
    }
  }
}
