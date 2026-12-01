package com.intellij.tools.ide.starter.dockerized.ssh.utils


/** The base images an [SshDockerContainer] can be built from. */
enum class SshDockerImage(val imageName: String) {
  Ubuntu("ubuntu:22.04"),
  Alpine("alpine:3.19"),
}
