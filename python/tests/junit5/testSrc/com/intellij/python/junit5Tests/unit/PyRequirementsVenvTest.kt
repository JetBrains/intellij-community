// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit

import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.junit5Tests.framework.rootSourceRootFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jetbrains.python.venv.sdk.configuration.requirementsShortcuts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.io.path.createFile

@TestApplication
class PyRequirementsVenvTest {
  private val project = projectFixture(openAfterCreation = true)
  private val pyProject = project.pyProjectFixture()
  private val root = pyProject.rootSourceRootFixture()

  @Test
  fun `keep each file choice stable until the default file exists`(): Unit = timeoutRunBlocking {
    root.get()
    val owner = pyProject.get()
    fun add(name: String) {
      val file = owner.baseDir.resolve(name).createFile()
      VirtualFileManager.getInstance().refreshAndFindFileByNioPath(file)
    }

    add("requirements-test.txt")
    val testId = requirementsShortcuts(owner).keys.single()
    add("requirements-dev.txt")
    add("prod-requirements.txt")
    add("requirements.in")
    add("notes.txt")
    val choices = requirementsShortcuts(owner)
    val names = listOf("prod-requirements.txt", "requirements-dev.txt", "requirements-test.txt")
    assertEquals(names.size, choices.size)
    names.zip(choices.values).forEach { (name, option) ->
      assertTrue(option.createSdkInfo.intentionName.contains(name))
    }
    assertTrue(choices.getValue(testId).createSdkInfo.intentionName.contains("requirements-test.txt"))

    add("requirements.txt")
    assertTrue(requirementsShortcuts(owner).isEmpty())
  }
}
