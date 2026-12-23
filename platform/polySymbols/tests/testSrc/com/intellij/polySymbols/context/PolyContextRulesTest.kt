// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.polySymbols.query.PolySymbolQueryExecutorFactory
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Checks the `psiFile` and `virtualFile` conditions of the context rules, and [StaticPolyContextRulesProvider].
 */
@TestApplication
class PolyContextRulesTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val sourceRootFixture = projectFixture.moduleFixture().sourceRootFixture()
  private val fileFixture = sourceRootFixture.psiFileFixture("file.txt", "marker")
  private val otherFileFixture = sourceRootFixture.psiFileFixture("other.txt", "text")
  private val disposableFixture = disposableFixture()

  private val project: Project get() = projectFixture.get()
  private val file: PsiFile get() = fileFixture.get()
  private val otherFile: PsiFile get() = otherFileFixture.get()

  @Test
  fun `a PSI file condition gives the name only to a PSI location`(): Unit = timeoutRunBlocking {
    register { contextName("psi") { enabledWhen { psiFile { file.textContains('m') } } } }
    assertEquals("psi", getContext(file))
    assertNull(getContext(otherFile))
    assertNull(getContext(file.virtualFile))
  }

  @Test
  fun `a virtual file condition gives the name to each location`(): Unit = timeoutRunBlocking {
    register { contextName("virtual") { enabledWhen { virtualFile { file.name == "file.txt" && !project.isDefault } } } }
    assertEquals("virtual", getContext(file))
    assertEquals("virtual", getContext(file.virtualFile))
    assertEquals("virtual", getContext(LightVirtualFile("file.txt", "text")))
    assertNull(getContext(otherFile))
  }

  @Test
  fun `each condition on the file gives the name to a file without a folder`(): Unit = timeoutRunBlocking {
    val defaultProject = ProjectManager.getInstance().defaultProject
    val textFile = LightVirtualFile("file.txt", PlainTextFileType.INSTANCE, "marker")
    // PolyContext caches the rules before the registration.
    assertNull(readAction { PolyContext.get(KIND, textFile, defaultProject) })
    register {
      contextName("extension") {
        enabledWhen { fileExtensions(listOf("txt")) }
        disableWhen { fileNamePatterns(listOf(Regex("disabled.*"))) }
      }
      contextName("pattern") { enabledWhen { fileNamePatterns(listOf(Regex("pattern.*"))) } }
      contextName("virtual") { enabledWhen { virtualFile { file.name == "file.txt" } } }
      contextName("psi") { enabledWhen { psiFile { file.textContains('m') } } }
    }
    assertEquals("virtual", readAction { PolyContext.get(KIND, textFile, defaultProject) })
    readAction {
      val psiFile = PsiFileFactory.getInstance(defaultProject).createFileFromText("file.txt", PlainTextFileType.INSTANCE, "marker")
      assertEquals("psi", PolyContext.get(KIND, psiFile))
      assertEquals("psi", PolySymbolQueryExecutorFactory.create(psiFile).context[KIND])
    }
    suspend fun getContextWithoutFolder(name: String): String? =
      readAction { PolyContext.get(KIND, LightVirtualFile(name, PlainTextFileType.INSTANCE, "text"), defaultProject) }
    assertEquals("extension", getContextWithoutFolder("other.txt"))
    assertEquals("pattern", getContextWithoutFolder("pattern.md"))
    assertNull(getContextWithoutFolder("disabled.txt"))
    assertNull(getContextWithoutFolder("other.md"))
  }

  @Test
  fun `files in memory with different names do not reload the project`(): Unit = timeoutRunBlocking {
    register {
      contextName("extension") { enabledWhen { fileExtensions(listOf("txt")) } }
      contextName("pattern") { enabledWhen { fileNamePatterns(listOf(Regex("pattern.*"))) } }
    }
    val rootsChanges = AtomicInteger()
    project.messageBus.connect(disposableFixture.get()).subscribe(ModuleRootListener.TOPIC, object : ModuleRootListener {
      override fun rootsChanged(event: ModuleRootEvent) {
        rootsChanges.incrementAndGet()
      }
    })
    assertEquals("extension", getContext(LightVirtualFile("file.txt", "text")))
    assertEquals("pattern", getContext(LightVirtualFile("pattern.md", "text")))
    assertNull(getContext(LightVirtualFile("other.md", "text")))
    // A reload starts from an EDT event, which runs before this one.
    withContext(Dispatchers.EDT) {}
    assertEquals(0, rootsChanges.get())
  }

  @Test
  fun `a PSI file condition wins over a virtual file condition and over a file extension`(): Unit = timeoutRunBlocking {
    register {
      contextName("extension") { enabledWhen { fileExtensions(listOf("txt")) } }
      contextName("virtual") { enabledWhen { virtualFile { file.name == "file.txt" } } }
      contextName("psi") { enabledWhen { psiFile { file.name == "file.txt" } } }
    }
    assertEquals("psi", getContext(file))
    assertEquals("virtual", getContext(file.virtualFile))
    assertEquals("extension", getContext(otherFile))
  }

  @Test
  fun `a file condition wins over a context file and a file extension does not`(): Unit = timeoutRunBlocking {
    register {
      contextName("extension") { enabledWhen { fileExtensions(listOf("txt")) } }
      contextName("virtual") { enabledWhen { virtualFile { file.name == "file.txt" } } }
    }
    edtWriteAction {
      sourceRootFixture.get().virtualFile.createChildData(this, PolyContext.POLY_CONTEXT_FILE)
        .setBinaryContent("""{ "$KIND": "context-file" }""".toByteArray())
    }
    assertEquals("virtual", getContext(file.virtualFile))
    assertEquals("context-file", getContext(otherFile.virtualFile))
  }

  @Test
  fun `a disablement rule wins over the file conditions of the name`(): Unit = timeoutRunBlocking {
    register {
      contextName("name") {
        enabledWhen {
          psiFile { true }
          virtualFile { true }
        }
        disableWhen { fileNamePatterns(listOf(Regex("other.*"))) }
      }
    }
    assertEquals("name", getContext(file))
    assertEquals("name", getContext(file.virtualFile))
    assertNull(getContext(otherFile))
    assertNull(getContext(otherFile.virtualFile))
  }

  @Test
  fun `a static provider builds the rules one time`() {
    var count = 0
    val provider = object : StaticPolyContextRulesProvider({
      count++
      contextKind(KIND) { contextName("name") { } }
    }) {}
    val directory = file.virtualFile.parent
    assertSame(provider.getContextRules(project, directory).single(), provider.getContextRules(project, directory).single())
    assertEquals(1, count)
  }

  private fun register(builder: PolyContextKindRules.Builder.() -> Unit) {
    PolyContextRulesProvider.EP_NAME.point.registerExtension(object : StaticPolyContextRulesProvider({
      contextKind(KIND, builder)
    }) {}, disposableFixture.get())
  }

  private suspend fun getContext(location: PsiFile): String? =
    readAction { PolyContext.get(KIND, location) }

  private suspend fun getContext(location: VirtualFile): String? =
    readAction { PolyContext.get(KIND, location, project) }
}

private const val KIND = "test-file-conditions"
