package com.intellij.tools.ide.starter.dockerized.ssh.utils

import java.nio.file.Path

sealed interface SshAuth {
  data class Password(val password: String) : SshAuth

  data class KeyBased(
    val privateKey: Path,
    val authorizedPublicKey: String,
  ) : SshAuth
}

data class SshContainerUser(
  val name: String,
  val auth: SshAuth,
) {
  val isRoot: Boolean get() = name == "root"

  /** Where every image this container supports puts the user's home: `root` keeps `/root`, the rest land under `/home`. */
  val homeDirectory: String get() = if (isRoot) "/root" else "/home/$name"
}
