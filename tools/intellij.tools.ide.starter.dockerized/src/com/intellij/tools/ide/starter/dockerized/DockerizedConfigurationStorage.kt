package com.intellij.tools.ide.starter.dockerized

import com.intellij.ide.starter.config.ConfigurationStorage
import com.intellij.ide.starter.models.SystemBind

private const val ENV_USE_DOCKER_ADDITIONAL_BINDS = "USE_DOCKER_ADDITIONAL_BINDS"
private const val DOCKER_IMAGE_PACKAGES = "DOCKER_IMAGE_PACKAGES"
private const val ENV_USE_DOCKER_ADDITIONAL_PORTS = "USE_DOCKER_ADDITIONAL_PORTS"

fun ConfigurationStorage.Companion.setAdditionDockerBinds(value: Set<SystemBind>) = instance().put(ENV_USE_DOCKER_ADDITIONAL_BINDS, SystemBind.string(value))
fun ConfigurationStorage.Companion.additionDockerBinds(): Set<SystemBind> = SystemBind.setFromString(instance().get(ENV_USE_DOCKER_ADDITIONAL_BINDS)
                                                                                                     ?: "")

/**
 * TCP ports that the container publishes 1:1 on the loopback of the host (127.0.0.1), besides the debug, JMX and RPC ports of
 * the IDE VM options.
 */
fun ConfigurationStorage.Companion.setAdditionDockerPorts(value: Set<Int>) = instance().put(ENV_USE_DOCKER_ADDITIONAL_PORTS, value.joinToString(","))
fun ConfigurationStorage.Companion.additionDockerPorts(): Set<Int> =
  instance().get(ENV_USE_DOCKER_ADDITIONAL_PORTS)?.split(",")?.mapNotNull { it.trim().toIntOrNull() }?.toSet() ?: emptySet()

private val debianPackageName = Regex("[a-z0-9][a-z0-9+.-]+")

/** The Debian packages that the image of a dockerized IDE gets in addition to its own, sorted. */
fun ConfigurationStorage.Companion.dockerImagePackages(): List<String> =
  instance().get(DOCKER_IMAGE_PACKAGES)?.split(' ')?.filter { it.isNotEmpty() } ?: emptyList()

/**
 * Adds the Debian [packages] to the image of a dockerized IDE, for a test that runs their programs in the container.
 * Add them before the IDE starts. Each package set gets an image of its own, on top of the layers of the common image.
 */
fun ConfigurationStorage.Companion.addDockerImagePackages(vararg packages: String) {
  packages.forEach { require(debianPackageName.matches(it)) { "Not a Debian package name: '$it'" } }
  instance().put(DOCKER_IMAGE_PACKAGES, (dockerImagePackages() + packages).distinct().sorted().joinToString(" "))
}
