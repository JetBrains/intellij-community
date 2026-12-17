// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution

import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.testFramework.newVirtualFile
import com.intellij.testFramework.removeModule
import com.intellij.testFramework.runInEdtAndWait
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path

@TestApplication
class UpdateRCInArbitraryFilesAfterProjectModelChangesTest {
  private val projectDir = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDir, openAfterCreation = true)

  private val baseNonProjectDirFixture = vfsDeletedTempPathFixture()
  private val baseNonProjectDir: Path get() = baseNonProjectDirFixture.get()

  @Test
  fun `add and remove module`() {
    val file = baseNonProjectDir.newVirtualFile("m/a.run.xml", generateRunXmlFileText("a"))
    assertThat(runConfigurations).isEmpty()
    val module = projectFixture.get().createModule("m", baseNonProjectDir)
    ModuleRootModificationUtil.addContentRoot(module, file.parent.path)
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get())
    assertThat(runConfigurations.single().name).isEqualTo("a")
    projectFixture.get().removeModule(module)
    runInEdtAndWait { NonBlockingReadActionImpl.waitForAsyncTaskCompletion() }
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get())
    assertThat(runConfigurations).isEmpty()
  }
  @Test
  fun `remove source root under excluded folder`() {
    val contentRoot = projectDir.get().newVirtualDirectory("m")
    val excludedRoot = projectDir.get().newVirtualDirectory("m/exc")
    val srcRoot = projectDir.get().newVirtualDirectory("m/exc/src")
    val module = projectFixture.get().createModule("m")
    ModuleRootModificationUtil.addContentRoot(module, contentRoot)
    PsiTestUtil.addSourceRoot(module, srcRoot)
    PsiTestUtil.addExcludedRoot(module, excludedRoot)
    projectDir.get().newVirtualFile("m/exc/src/b.run.xml", generateRunXmlFileText("b"))
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get())

    assertThat(runConfigurations.single().name).isEqualTo("b")
    
    PsiTestUtil.removeSourceRoot(module, srcRoot)
    runInEdtAndWait { NonBlockingReadActionImpl.waitForAsyncTaskCompletion() }
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get())
    assertThat(runConfigurations).isEmpty()
  }
  
  private val runConfigurations: List<RunnerAndConfigurationSettings>
    get() = RunManager.getInstance(projectFixture.get()).allSettings

  private fun generateRunXmlFileText(rcName: String): ByteArray {
    return """
      |<component name='ProjectRunConfigurationManager'>
      |  <configuration name='$rcName' type='CompoundRunConfigurationType' factoryName='CompoundRunConfigurationType'/>
      |</component>
      |""".trimMargin().toByteArray()
  }

}