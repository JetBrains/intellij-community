// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tools.ide.starter.dockerized

import com.intellij.ide.starter.config.ConfigurationStorage
import com.intellij.ide.starter.config.useDockerContainer
import com.intellij.ide.starter.di.di
import com.intellij.ide.starter.runner.IDEProcess
import com.intellij.ide.starter.runner.LocalIDEProcess
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.kodein.di.direct
import org.kodein.di.instance

/** The bindings come from [DockerizedStarterListener], which the test run loads from the classpath: the test doesn't set them up. */
class DockerizedStarterDITest {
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
  fun `IDE runs in a container when Docker is requested`() {
    ConfigurationStorage.useDockerContainer(true)

    assertInstanceOf(DockerIDEProcess::class.java, di.direct.instance<IDEProcess>())
  }

  @Test
  fun `IDE runs on the test machine when Docker is not requested`() {
    ConfigurationStorage.useDockerContainer(false)

    assertInstanceOf(LocalIDEProcess::class.java, di.direct.instance<IDEProcess>())
  }
}
