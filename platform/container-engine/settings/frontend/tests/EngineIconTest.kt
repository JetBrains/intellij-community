// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.icons.AllIcons
import com.intellij.platform.containerEngine.docker.DOCKER_PROVIDER_ID
import com.intellij.platform.containerEngine.icons.PlatformContainerEngineIcons
import com.intellij.platform.containerEngine.podman.PODMAN_PROVIDER_ID
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

@TestApplication
class EngineIconTest {
  @Test
  fun `a known provider gets its own icon`() {
    assertSame(AllIcons.FileTypes.Docker, engineIcon(DOCKER_PROVIDER_ID.value))
    assertSame(PlatformContainerEngineIcons.Podman, engineIcon(PODMAN_PROVIDER_ID.value))
  }

  @Test
  fun `an unknown provider gets the fallback icon`() {
    assertSame(AllIcons.Webreferences.Server, engineIcon("containerd"))
  }
}
