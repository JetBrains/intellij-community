// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging.conda

import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.python.community.impl.conda.environmentYml.format.CondaEnvironmentYmlParser
import com.intellij.python.community.impl.conda.environmentYml.format.EnvironmentYmlModifier
import com.intellij.python.requirements.parser.PyRequirementParser
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyTestFixture.Companion.getVirtualFileByName
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.packaging.PyRequirement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.io.File

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.Interpreters
@Components.Conda
@Layers.Functional
class EnvironmentYmlHelperTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  @Test
  fun testAddRequirementEmpty(): Unit = timeoutRunBlocking {
    val virtualFile = getVirtualFileByName("${py.testDataPath}/requirement/environmentYmlEmpty/environment.yml")!!

    // Create a temporary copy of the file
    val tempDir = FileUtil.createTempDirectory(py.getTestName(false), null)
    val tempFile = File(tempDir.path, "environment.yml")
    virtualFile.inputStream.use { input ->
      tempFile.outputStream().use { output ->
        input.copyTo(output)
      }
    }
    val tempVirtualFile = VirtualFileManager.getInstance().refreshAndFindFileByUrl("file://${tempFile.absolutePath}")!!

    // Parse the updated file and check if the package was added
    val requirements = CondaEnvironmentYmlParser.fromFile(tempVirtualFile)!!
    Assertions.assertEquals(emptyList<PyRequirement>(), requirements)

    // Add a new package that doesn't exist in the file
    val newPackageName = "new-test-package"
    withContext(Dispatchers.EDT) { EnvironmentYmlModifier.addRequirement(py.fixture.project, tempVirtualFile, newPackageName) }
    val newPackageRequirement = PyRequirementParser.fromLine(newPackageName)!!

    // Parse the file again and check that the package appears only once
    val updatedRequirements = CondaEnvironmentYmlParser.fromFile(tempVirtualFile)!!
    Assertions.assertEquals(listOf(newPackageRequirement), updatedRequirements)
  }

  @Test
  fun testAddRequirement(): Unit = timeoutRunBlocking {
    val virtualFile = getVirtualFileByName("${py.testDataPath}/requirement/environmentYml/environment.yml")!!

    // Create a temporary copy of the file
    val tempDir = FileUtil.createTempDirectory(py.getTestName(false), null)
    val tempFile = File(tempDir.path, "environment.yml")
    virtualFile.inputStream.use { input ->
      tempFile.outputStream().use { output ->
        input.copyTo(output)
      }
    }
    val tempVirtualFile = VirtualFileManager.getInstance().refreshAndFindFileByUrl("file://${tempFile.absolutePath}")!!

    // Add a new package that doesn't exist in the file
    val newPackageName = "new-test-package"
    withContext(Dispatchers.EDT) { EnvironmentYmlModifier.addRequirement(py.fixture.project, tempVirtualFile, newPackageName) }

    // Parse the updated file and check if the package was added
    val requirements = CondaEnvironmentYmlParser.fromFile(tempVirtualFile)!!
    val newPackageRequirement = PyRequirementParser.fromLine(newPackageName)!!

    Assertions.assertTrue(requirements.contains(newPackageRequirement),
                          "The new package should be added to the environment.yml file")

    // Try to add the same package again - it should not be added twice
    withContext(Dispatchers.EDT) { EnvironmentYmlModifier.addRequirement(py.fixture.project, tempVirtualFile, newPackageName) }

    // Parse the file again and check that the package appears only once
    val updatedRequirements = CondaEnvironmentYmlParser.fromFile(tempVirtualFile)!!
    val count = updatedRequirements.count { it.name == newPackageRequirement.name }

    Assertions.assertEquals(1, count,
                            "The package should appear only once in the environment.yml file")
  }
}
