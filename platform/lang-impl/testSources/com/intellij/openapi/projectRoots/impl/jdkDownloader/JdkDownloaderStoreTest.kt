// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.projectRoots.impl.jdkDownloader

import com.intellij.openapi.components.reloadApplicationState
import com.intellij.openapi.components.service
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.io.path.createTempDirectory

@TestApplication
class JdkDownloaderStoreTest {
  @Test
  fun testState() {
    val item1 = jdkItemForTest("urk-1", JdkPackageType.ZIP, 123, "sha-1")
    val item2 = jdkItemForTest("urk-2", JdkPackageType.ZIP, 432, "sha-2")
    val path1 = createTempDirectory("path-1")
    service.registerInstall(item1, path1)

    assertEquals(listOf(path1), service.findInstallations(item1).toList())
    assertTrue(service.findInstallations(item2).isEmpty())

    service.reloadApplicationState()

    assertEquals(listOf(path1), service.findInstallations(item1).toList())
    assertTrue(service.findInstallations(item2).isEmpty())
  }

  private val service get() = service<JdkInstallerStore>()

  @BeforeEach
  fun setUp() {
    service.reloadApplicationState()
  }
}
