// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.psi.PsiFile
import com.intellij.psi.xml.XmlFile
import com.intellij.testFramework.IndexingTestUtil.Companion.waitUntilIndexesAreReady
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.utils.vfs.createFile
import com.intellij.testFramework.utils.vfs.getPsiFile
import com.intellij.xml.XmlSchemaProvider
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@TestApplication
class XmlSchemaProviderTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun testSingleFileSource() {
    XmlSchemaProvider.EP_NAME.point.registerExtension(TestXmlSchemaProvider(), disposable)

    val testXml = runWriteActionAndWait { createSingleFileSource() }

    try {
      runReadActionBlocking {
        XmlSchemaProvider.findSchema("foo", testXml.getPsiFile(myFixture.project))
      }
    }
    finally {
      runWriteActionAndWait {
        testXml.delete(this)
      }
    }
  }

  private fun createSingleFileSource(): VirtualFile {
    val tmpRoot = checkNotNull(VirtualFileManager.getInstance().findFileByUrl("temp:///"))
    tmpRoot.refresh(false, false)

    val testXml = tmpRoot.createFile("test.xml")

    ModuleRootModificationUtil.updateModel(myFixture.module) { model: ModifiableRootModel ->
      model.addContentEntry(testXml)
    }
    waitUntilIndexesAreReady(myFixture.module.project)

    return testXml
  }

  private class TestXmlSchemaProvider : XmlSchemaProvider() {
    override fun getSchema(url: String, module: Module?, baseFile: PsiFile): XmlFile? {
      assertNotNull(module)
      return null
    }

    override fun isAvailable(file: XmlFile): Boolean = true
  }
}
