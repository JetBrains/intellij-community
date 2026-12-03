// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.rename

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.psi.PsiFile
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.intellij.lang.annotations.Language
import org.jetbrains.idea.devkit.module.PluginModuleType
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class PluginModuleRenameTest {
  private val myFixture by javaModuleCodeInsightFixture(PathManager.getHomePath())
  private val project get() = myFixture.project
  private val module get() = myFixture.module

  @Test
  fun `test rename module file`() {
    addModule("intellij.test.module1")
    val moduleFile = myFixture.addXmlFile("intellij.test.module1/intellij.test.module1.xml", """
      <idea-plugin>
      </idea-plugin>
      """.trimIndent()
    )

    addModule("intellij.test.plugin1")
    myFixture.addXmlFile("intellij.test.plugin1/plugin.xml", """
      <idea-plugin>
        <content>
          <module name="intellij.test.module1"/>
        </content>
      </idea-plugin>
      """.trimIndent()
    )

    addModule("intellij.test.plugin2")
    myFixture.addXmlFile("intellij.test.plugin2/plugin.xml", """
      <idea-plugin>
        <dependencies>
          <module name="intellij.test.module1"/>
        </dependencies>
      </idea-plugin>
      """.trimIndent()
    )

    timeoutRunBlocking(timeout = 1.minutes, context = Dispatchers.EDT) {
      myFixture.renameElement(moduleFile, "intellij.test.module.renamed.xml")
    }
    assertThat(moduleFile.name).isEqualTo("intellij.test.module.renamed.xml")

    myFixture.checkResult("intellij.test.plugin1/plugin.xml", """
      <idea-plugin>
        <content>
          <module name="intellij.test.module.renamed"/>
        </content>
      </idea-plugin>
      """.trimIndent(), true)
    myFixture.checkResult("intellij.test.plugin2/plugin.xml", """
      <idea-plugin>
        <dependencies>
          <module name="intellij.test.module.renamed"/>
        </dependencies>
      </idea-plugin>
      """.trimIndent(), true
    )
  }

  private fun addModule(moduleName: String) {
    PsiTestUtil.addModule(
      project,
      PluginModuleType.getInstance(),
      moduleName,
      myFixture.tempDirFixture.findOrCreateDir(moduleName)
    )
  }

  private fun CodeInsightTestFixture.addXmlFile(relativePath: String, @Language("XML") fileText: String): PsiFile {
    return this.addFileToProject(relativePath, fileText)
  }

}
