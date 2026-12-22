// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context

import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.polySymbols.context.impl.PolyContextProviderExtensionPoint
import com.intellij.psi.util.CachedValueProvider
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

/**
 * Checks how [PolyContext.get] uses the methods of a [PolyContextProvider] registered without a name,
 * and of a provider with the deprecated name.
 */
@TestApplication
class PolyContextProviderTest(testInfo: TestInfo) {
  /**
   * Each test has its own context kind. The extension collector of the first test application caches the providers of a kind.
   * So a provider that a test registers must use a kind that no earlier test read.
   */
  private val kind = "test-kind-${testInfo.testMethod.get().name.replace(' ', '-')}"

  private val projectFixture = projectFixture(openAfterCreation = true)
  private val sourceRootFixture = projectFixture.moduleFixture().sourceRootFixture()
  private val fileFixture = sourceRootFixture.psiFileFixture("file.txt", "text")
  private val disposableFixture = disposableFixture()

  private val project: Project get() = projectFixture.get()
  private val virtualFile: VirtualFile get() = fileFixture.get().virtualFile

  @Test
  fun `the provider gives the name of a file`() = timeoutRunBlocking {
    registerProvider(fileProvider("file-name"))
    assertEquals("file-name", getContext())
  }

  @Test
  fun `the provider gives no name to another file`() = timeoutRunBlocking {
    registerProvider(fileProvider("file-name", fileName = "other.txt"))
    assertNull(getContext())
  }

  @Test
  fun `the provider gives the name of a file in memory`() = timeoutRunBlocking {
    registerProvider(fileProvider("file-name"))
    assertEquals("file-name", getContext(LightVirtualFile("file.txt", "text")))
  }

  @Test
  fun `the name with the lowest proximity in the directory wins`() = timeoutRunBlocking {
    registerProvider(directoryProvider("far" to 2, "near" to 1))
    registerProvider(directoryProvider("far" to 0))
    assertEquals("far", getContext())
  }

  @Test
  fun `the name of the file wins over a context file`() = timeoutRunBlocking {
    registerProvider(fileProvider("file-name"))
    writeContextFile("context-file")
    assertEquals("file-name", getContext())
  }

  @Test
  fun `a context file wins over the name of the directory`() = timeoutRunBlocking {
    registerProvider(directoryProvider("directory" to 0))
    writeContextFile("context-file")
    assertEquals("context-file", getContext())
  }

  @Test
  fun `a context file with the legacy name wins over the name of the directory`() = timeoutRunBlocking {
    registerProvider(directoryProvider("directory" to 0))
    writeContextFile("legacy", LEGACY_CONTEXT_FILE)
    assertEquals("legacy", getContext())
  }

  @Test
  fun `a context file wins over a context file with the legacy name in the same directory`() = timeoutRunBlocking {
    val legacyFile = writeContextFile("legacy", LEGACY_CONTEXT_FILE)
    assertEquals("legacy", getContext())
    val contextFile = writeContextFile("context-file")
    assertEquals("context-file", getContext())
    edtWriteAction { contextFile.delete(this) }
    assertEquals("legacy", getContext())
    edtWriteAction { legacyFile.delete(this) }
    assertNull(getContext())
  }

  @Test
  fun `a context file with the legacy name in a subdirectory wins over a context file of the parent directory`() = timeoutRunBlocking {
    writeContextFile("parent")
    val subdirectory = edtWriteAction { sourceRootFixture.get().virtualFile.createChildDirectory(this, "sub") }
    val file = edtWriteAction { subdirectory.createChildData(this, "file.txt") }
    edtWriteAction {
      subdirectory.createChildData(this, LEGACY_CONTEXT_FILE).setBinaryContent("""{ "$kind": "legacy" }""".toByteArray())
    }
    assertEquals("legacy", getContext(file))
    assertEquals("parent", getContext())
  }

  @Test
  fun `a provider without a name forbids each name of the directory`() = timeoutRunBlocking {
    registerProvider(directoryProvider("a" to 0, "b" to 1))
    registerProvider(object : PolyContextProvider {
      override fun isForbidden(contextFile: VirtualFile, project: Project): Boolean = true
    })
    assertNull(getContext())
  }

  @Test
  fun `a file in memory gets the names of the project directory`() = timeoutRunBlocking {
    registerProvider(directoryProvider("directory" to 0))
    assertEquals("directory", getContext(LightVirtualFile("file.txt", "text")))
  }

  @Test
  fun `a provider without a name can forbid the names of the directory for a file in memory`() = timeoutRunBlocking {
    registerProvider(directoryProvider("directory" to 0))
    registerProvider(object : PolyContextProvider {
      override fun isForbidden(contextFile: VirtualFile, project: Project): Boolean = !contextFile.isInLocalFileSystem
    })
    assertNull(getContext(LightVirtualFile("file.txt", "text")))
    assertEquals("directory", getContext())
  }

  @Suppress("DEPRECATION")
  @Test
  fun `a provider with a name gives this name`() = timeoutRunBlocking {
    registerNamedProvider("named", object : PolyContextProvider {
      override fun isEnabled(file: VirtualFile, project: Project): Boolean = true
    })
    assertEquals("named", getContext())
  }

  @Suppress("DEPRECATION")
  @Test
  fun `a provider with a name gets no file in memory`() = timeoutRunBlocking {
    registerNamedProvider("named", object : PolyContextProvider {
      override fun isEnabled(file: VirtualFile, project: Project): Boolean = true
    })
    assertNull(getContext(LightVirtualFile("file.txt", "text")))
  }

  @Suppress("DEPRECATION")
  @Test
  fun `a provider with a name forbids only this name`() = timeoutRunBlocking {
    registerProvider(directoryProvider("a" to 0, "b" to 1))
    registerNamedProvider("a", object : PolyContextProvider {
      override fun isForbidden(contextFile: VirtualFile, project: Project): Boolean = true
    })
    assertEquals("b", getContext())
  }

  @Suppress("DEPRECATION")
  @Test
  fun `a provider with a name forbids nothing for a file in memory`() = timeoutRunBlocking {
    registerProvider(directoryProvider("a" to 0))
    registerNamedProvider("a", object : PolyContextProvider {
      override fun isForbidden(contextFile: VirtualFile, project: Project): Boolean = true
    })
    assertEquals("a", getContext(LightVirtualFile("file.txt", "text")))
  }

  private fun fileProvider(name: String, fileName: String = "file.txt"): PolyContextProvider =
    object : PolyContextProvider {
      override fun getContextName(project: Project, file: VirtualFile): String? =
        name.takeIf { file.name == fileName }
    }

  private fun directoryProvider(vararg proximity: Pair<String, Int>): PolyContextProvider =
    object : PolyContextProvider {
      override fun getContextNames(project: Project, directory: VirtualFile): CachedValueProvider.Result<Map<String, Int>> =
        CachedValueProvider.Result(mapOf(*proximity), ModificationTracker.NEVER_CHANGED)
    }

  private suspend fun writeContextFile(name: String, fileName: String = PolyContext.POLY_CONTEXT_FILE): VirtualFile =
    edtWriteAction {
      sourceRootFixture.get().virtualFile
        .createChildData(this, fileName)
        .also { it.setBinaryContent("""{ "$kind": "$name" }""".toByteArray()) }
    }

  private suspend fun getContext(file: VirtualFile = virtualFile): String? =
    readAction { PolyContext.get(kind, file, project) }

  private fun registerProvider(provider: PolyContextProvider) {
    PolyContext.POLY_SYMBOLS_CONTEXT_EP.point!!
      .registerExtension(PolyContextProviderExtensionPoint(kind, provider), disposableFixture.get())
  }

  @Suppress("DEPRECATION")
  private fun registerNamedProvider(name: String, provider: PolyContextProvider) {
    PolyContext.POLY_SYMBOLS_CONTEXT_EP.point!!
      .registerExtension(PolyContextProviderExtensionPoint(kind, name, provider), disposableFixture.get())
  }
}

@Suppress("DEPRECATION")
private val LEGACY_CONTEXT_FILE: String = PolyContext.POLY_SYMBOLS_CONTEXT_FILE
