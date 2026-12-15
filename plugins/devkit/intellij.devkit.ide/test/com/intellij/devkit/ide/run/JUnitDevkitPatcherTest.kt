// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.ide.run

import com.intellij.execution.configurations.ParametersList
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.lang.JavaVersion
import com.intellij.util.system.OS
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
class JUnitDevkitPatcherTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val moduleFixture = projectFixture.moduleFixture(tempPathFixture(), addPathToSourceRoot = true)

  @Test
  fun jdk17AddOpens(): Unit = timeoutRunBlocking {
    val module = moduleFixture.get()
    edtWriteAction {
      val file = ModuleRootManager.getInstance(module).contentRoots[0].createChildData(this, "OpenedPackages.txt")
      file.setBinaryContent("""
          --add-opens=java.base/java.io=ALL-UNNAMED
          --add-opens=java.base/java.lang=ALL-UNNAMED
          --add-opens=java.desktop/sun.awt.windows=ALL-UNNAMED
          --add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED
          --add-opens=java.desktop/sun.lwawt=ALL-UNNAMED
          """.trimIndent().toByteArray())
    }
    val jdk = IdeaTestUtil.getMockJdk(JavaVersion.parse("25.0.1"))
    val parametersList = ParametersList()

    DevKitPatcherHelper.appendAddOpensWhenNeeded(projectFixture.get(), jdk, parametersList)

    val awtPackage = when (OS.CURRENT) {
      OS.Windows -> "sun.awt.windows"
      OS.macOS -> "sun.lwawt"
      else -> "sun.awt.X11"
    }
    assertThat(parametersList.list).containsExactly(
      "--enable-native-access=ALL-UNNAMED",
      "--add-opens=java.base/java.io=ALL-UNNAMED",
      "--add-opens=java.base/java.lang=ALL-UNNAMED",
      "--add-opens=java.desktop/${awtPackage}=ALL-UNNAMED")
  }
}
