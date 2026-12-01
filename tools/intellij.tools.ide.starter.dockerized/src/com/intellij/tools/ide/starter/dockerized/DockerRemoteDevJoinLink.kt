package com.intellij.tools.ide.starter.dockerized

import com.intellij.ide.starter.config.ConfigurationStorage
import com.intellij.ide.starter.config.useDockerContainer

fun customizeRemoteDevJoinLinkForDocker(joinLink: String): String {
  if (!ConfigurationStorage.useDockerContainer()) return joinLink
  return joinLink.replace("0.0.0.0", DockerAliasResolverProvider.backendAlias)
}
