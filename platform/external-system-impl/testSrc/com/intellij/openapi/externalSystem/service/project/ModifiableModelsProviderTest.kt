// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.externalSystem.service.project

import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.TestModuleProperties
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.pathInProjectFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import kotlin.io.path.Path

@TestApplication
class ModifiableModelsProviderTest {

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
    private val moduleFixture = projectFixture.moduleFixture(projectFixture.pathInProjectFixture(Path("module.iml")))
  }

  private val project: Project get() = projectFixture.get()
  private val myModule: Module get() = moduleFixture.get()

  @Test
  fun `test module rename correctly works with production on test modules config`(): Unit = timeoutRunBlocking {
    val modifiableModelsProvider = IdeModifiableModelsProviderImpl(project)
    modifiableModelsProvider.setTestModuleProperties(myModule, "other-production-module")
    modifiableModelsProvider.modifiableModuleModel.renameModule(myModule, "new-name")

    edtWriteAction { modifiableModelsProvider.commit() }

    val moduleByNewName = ModuleManager.getInstance(project).findModuleByName("new-name")
    assertNotNull(moduleByNewName)

    assertEquals("other-production-module", TestModuleProperties.getInstance(moduleByNewName!!).productionModuleName, "messages")
  }
}
