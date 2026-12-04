// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tools.ide.starter.dockerized

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.testcontainers.containers.ContainerState
import java.nio.file.Path

class IdeContainerTest {
  @Test
  fun `IDE ports are published only on the host loopback`(@TempDir workingDir: Path) {
    val config = ContainerConfig(portsToPopulate = listOf(7777), workingDir = workingDir.toString())

    val container: ContainerState = IdeContainer(config).container

    assertEquals(setOf("127.0.0.1:5900:5900/tcp", "127.0.0.1:6080:6080/tcp", "127.0.0.1:7777:7777/tcp"), container.portBindings.toSet())
  }
}
