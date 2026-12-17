// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context

import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileCustomDataConsumer
import com.intellij.openapi.vfs.VirtualFileCustomDataProvider
import com.intellij.polySymbols.context.impl.PolyContextProviderExtensionPoint
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.util.CachedValueProvider
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import kotlinx.coroutines.flow.first
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

/**
 * Checks how [PolyContext.get] uses the context that the backend sends to the split-mode frontend.
 * The test gives the context to the consumer directly, as the frontend does when it gets the context from the backend.
 */
@TestApplication
class PolyContextSyncedContextTest(testInfo: TestInfo) {
  /**
   * Each test has its own context kind. The extension collector of the first test application caches the providers of a kind.
   * So a provider that a test registers must use a kind that no earlier test read.
   */
  private val kind = "test-kind-${testInfo.testMethod.get().name.replace(' ', '-')}"

  private val projectFixture = projectFixture(openAfterCreation = true)
  private val fileFixture = projectFixture.moduleFixture().sourceRootFixture().psiFileFixture("file.txt", "text")
  private val disposableFixture = disposableFixture()

  private val project: Project get() = projectFixture.get()
  private val virtualFile: VirtualFile get() = fileFixture.get().virtualFile

  @Test
  fun `the context from the backend gives the context`() = timeoutRunBlocking {
    consume(mapOf(kind to "backend"))
    assertEquals("backend", getContext())
  }

  @Test
  fun `a context provider of the frontend wins over the context from the backend`() = timeoutRunBlocking {
    registerProvider(object : PolyContextProvider {
      override fun getContextName(file: PsiFile): String = "provider"
    })
    consume(mapOf(kind to "backend"))
    assertEquals("provider", getContext())
  }

  @Test
  fun `the context from the backend hides the local discovery`() = timeoutRunBlocking {
    registerProvider(object : PolyContextProvider {
      override fun getContextNames(project: Project, directory: VirtualFile): CachedValueProvider.Result<Map<String, Int>> =
        CachedValueProvider.Result(mapOf("local" to 0), ModificationTracker.NEVER_CHANGED)
    })
    assertEquals("local", getContext())
    consume(emptyMap())
    assertNull(getContext())
  }

  @Test
  fun `a change of the context reparses the parsed file`() = timeoutRunBlocking {
    val fileBefore = readAction { findPsiFile() }
    consume(mapOf(kind to "backend"))
    readAction {
      assertFalse(fileBefore.isValid)
    }
  }

  @Test
  fun `the package version from the backend gives the version`(): Unit = timeoutRunBlocking {
    PolyContextPackage.register(project, pkg, disposableFixture.get())
    consume(emptyMap(), mapOf(pkg.toString() to Triple("1.2.3", true, false)))
    assertEquals(TestVersion("1.2.3", true, false), getVersion())
  }

  @Test
  fun `the package version from the backend needs no registration on the frontend`(): Unit = timeoutRunBlocking {
    consume(emptyMap(), mapOf(pkg.toString() to Triple("1.2.3", true, true)))
    assertEquals(TestVersion("1.2.3", true), getVersion())
  }

  @Test
  fun `the data from the backend hides the local package manager`(): Unit = timeoutRunBlocking {
    PolyContextPackage.register(project, pkg, disposableFixture.get())
    registerManager(TestVersion("1.0.0", true))
    assertEquals(TestVersion("1.0.0", true), getVersion())
    consume(emptyMap(), emptyMap())
    assertNull(getVersion())
  }

  @Test
  fun `the backend sends the versions of the registered packages`(): Unit = timeoutRunBlocking {
    PolyContextPackage.register(project, pkg, disposableFixture.get())
    registerManager(TestVersion("^2.0.0", false, false))
    val value = VirtualFileCustomDataProvider.EP_NAME.extensionList
      .single { it.id == "polyContext" }
      .getValues(project, virtualFile)
      .first()
    assertEquals(Pair(emptyMap<String, String>(), mapOf(pkg.toString() to Triple("^2.0.0", false, false))), value)
  }

  @Test
  fun `a version change of a package with rescanOnChange reparses the parsed file`(): Unit = timeoutRunBlocking {
    PolyContextPackage.register(project, pkg, disposableFixture.get(), rescanOnChange = true)
    consume(emptyMap(), mapOf(pkg.toString() to Triple("1.0.0", true, true)))
    val fileBefore = readAction { findPsiFile() }
    consume(emptyMap(), mapOf(pkg.toString() to Triple("1.1.0", true, true)))
    readAction {
      assertFalse(fileBefore.isValid)
    }
  }

  @Test
  fun `a version change of another package publishes the change and keeps the parsed file`(): Unit = timeoutRunBlocking {
    PolyContextPackage.register(project, pkg, disposableFixture.get())
    consume(emptyMap(), mapOf(pkg.toString() to Triple("1.0.0", true, true)))
    val fileBefore = readAction { findPsiFile() }
    var changes = 0
    project.messageBus.connect(disposableFixture.get()).subscribe(PolyContextChangeListener.TOPIC, PolyContextChangeListener {
      changes++
    })
    consume(emptyMap(), mapOf(pkg.toString() to Triple("1.1.0", true, true)))
    readAction {
      assertTrue(fileBefore.isValid)
    }
    // The registration can also publish a change, after a delay.
    assertTrue(changes >= 1, "changes: $changes")
  }

  private val pkg = PolyContextPackageManagerId.create("test-pm-$kind") { rawVersion, isInstalled, isDirectDependency ->
    TestVersion(rawVersion, isInstalled, isDirectDependency)
  }.pkg("pkg")

  private suspend fun consume(context: Map<String, String>, packages: Map<String, Triple<String, Boolean, Boolean>> = emptyMap()) {
    VirtualFileCustomDataConsumer.EP_NAME.extensionList
      .single { it.id == "polyContext" }
      .consumeValueAny(project, virtualFile, Pair(context, packages))
  }

  private suspend fun getVersion(): TestVersion? =
    readAction { PolyContext.getPackageVersion(pkg, findPsiFile()) }

  private fun registerManager(version: TestVersion) {
    PolyContextPackageManager.EP_NAME.point.registerExtension(object : PolyContextPackageManager<TestVersion> {
      override val id: PolyContextPackageManagerId<TestVersion> = pkg.manager
      override fun findPackages(project: Project, dir: VirtualFile, names: Set<String>): PolyContextPackageManager.Result<TestVersion> =
        PolyContextPackageManager.Result(mapOf(pkg.name to PolyContextPackageManager.FoundPackage(0.0, version)),
                                         listOf(ModificationTracker.NEVER_CHANGED))
    }, disposableFixture.get())
  }

  private data class TestVersion(
    override val rawVersion: String,
    override val isInstalled: Boolean,
    override val isDirectDependency: Boolean = true,
  ) : PolyContextPackageVersion

  private suspend fun getContext(): String? =
    readAction { PolyContext.get(kind, findPsiFile()) }

  private fun findPsiFile(): PsiFile =
    PsiManager.getInstance(project).findFile(virtualFile)!!

  private fun registerProvider(provider: PolyContextProvider) {
    PolyContext.POLY_SYMBOLS_CONTEXT_EP.point!!
      .registerExtension(PolyContextProviderExtensionPoint(kind, provider), disposableFixture.get())
  }
}
