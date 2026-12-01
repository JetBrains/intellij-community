// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tools.ide.starter.dockerized

import com.intellij.ide.starter.config.ConfigurationStorage
import com.intellij.ide.starter.config.useDockerContainer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetAddress

/** The JDK loads [DockerAliasResolverProvider] from the classpath of the test run: the test doesn't install it. */
class DockerAliasResolverProviderTest {
  private var useDockerBefore = false

  @BeforeEach
  fun rememberConfiguration() {
    useDockerBefore = ConfigurationStorage.useDockerContainer()
  }

  @AfterEach
  fun restoreConfiguration() {
    ConfigurationStorage.useDockerContainer(useDockerBefore)
  }

  @Test
  fun `container aliases resolve to the loopback address without Docker`() {
    ConfigurationStorage.useDockerContainer(false)

    assertEquals(InetAddress.getLoopbackAddress(), InetAddress.getByName("ide-starter-backend"))
    assertEquals(InetAddress.getLoopbackAddress(), InetAddress.getByName("ide-starter-frontend"))
  }

  @Test
  fun `other names go to the builtin resolver`() {
    assertTrue(InetAddress.getByName("localhost").isLoopbackAddress)
  }
}
