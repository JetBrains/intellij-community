// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context

import com.intellij.model.Pointer
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.util.SimpleModificationTracker
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.polySymbols.PolyContextKind
import com.intellij.polySymbols.context.impl.PolyContextPackageExtensionPoint
import com.intellij.polySymbols.query.PolySymbolQueryConfigurator
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.util.containers.MultiMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import kotlin.time.Duration.Companion.seconds

/**
 * Checks [PolyContext.getPackageVersion] with a test package manager.
 */
@TestApplication
class PolyContextPackageVersionTest(testInfo: TestInfo) {

  private val testName = testInfo.testMethod.get().name.replace(' ', '-')

  private val managerId = PolyContextPackageManagerId.create("test-pm-$testName") { rawVersion, isInstalled ->
    TestVersion(rawVersion, isInstalled)
  }
  private val pkg = managerId.pkg("pkg")
  private val manager = TestPackageManager(managerId)

  private val projectFixture = projectFixture(openAfterCreation = true)
  private val sourceRootFixture = projectFixture.moduleFixture().sourceRootFixture()
  private val fileFixture = sourceRootFixture.psiFileFixture("file.txt", "text")
  private val disposableFixture = disposableFixture()

  private val project: Project get() = projectFixture.get()
  private val virtualFile: VirtualFile get() = fileFixture.get().virtualFile
  private val disposable: Disposable get() = disposableFixture.get()

  @Test
  fun `a registered package gives the version of the package manager`() : Unit = timeoutRunBlocking {
    registerManager()
    PolyContextPackage.register(project, pkg, disposable)
    manager.set("pkg", TestVersion("1.2.3", true))
    assertEquals(TestVersion("1.2.3", true), getVersion())
  }

  @Test
  fun `a package that the package manager does not find gives null`() : Unit = timeoutRunBlocking {
    registerManager()
    PolyContextPackage.register(project, pkg, disposable)
    manager.set("other", TestVersion("1.2.3", true))
    assertNull(getVersion())
  }

  @Test
  fun `a package from the extension point gives the version`() : Unit = timeoutRunBlocking {
    registerManager()
    ExtensionPointName<PolyContextPackageExtensionPoint>("com.intellij.polySymbols.contextPackage").point
      .registerExtension(PolyContextPackageExtensionPoint().also {
        it.packageManager = managerId.id
        it.name = pkg.name
      }, disposable)
    manager.set("pkg", TestVersion("^2.0.0", false))
    assertEquals(TestVersion("^2.0.0", false), getVersion())
  }

  @Test
  fun `an unregistered package logs an error and gives null`() : Unit = timeoutRunBlocking {
    registerManager()
    manager.set("pkg", TestVersion("1.2.3", true))
    var version: TestVersion? = TestVersion("", false)
    val error = LoggedErrorProcessor.executeAndReturnLoggedError {
      version = runReadAction { PolyContext.getPackageVersion(pkg, findPsiFile()) }
    }
    assertTrue(error.message!!.contains("not registered"), error.message)
    assertNull(version)
  }

  @Test
  fun `a dynamic registration ends with its disposable`() : Unit = timeoutRunBlocking {
    registerManager()
    val registrationDisposable = Disposer.newDisposable(disposable)
    PolyContextPackage.register(project, pkg, registrationDisposable)
    manager.set("pkg", TestVersion("1.2.3", true))
    assertNotNull(getVersion())
    Disposer.dispose(registrationDisposable)
    val error = LoggedErrorProcessor.executeAndReturnLoggedError {
      runReadAction { PolyContext.getPackageVersion(pkg, findPsiFile()) }
    }
    assertTrue(error.message!!.contains("not registered"), error.message)
  }

  @Test
  fun `a ws-context override wins over the package manager`() : Unit = timeoutRunBlocking {
    registerManager()
    PolyContextPackage.register(project, pkg, disposable)
    manager.set("pkg", TestVersion("1.2.3", false))
    writeWsContext("""{ "${managerId.id}:pkg": "9.9.9" }""")
    assertEquals(TestVersion("9.9.9", true), getVersion())
  }

  @Test
  fun `a null ws-context override hides the package`() : Unit = timeoutRunBlocking {
    registerManager()
    PolyContextPackage.register(project, pkg, disposable)
    manager.set("pkg", TestVersion("1.2.3", true))
    writeWsContext("""{ "${managerId.id}:pkg": null }""")
    assertNull(getVersion())
  }

  @Test
  fun `a context rule uses the proximity of the package manager`() : Unit = timeoutRunBlocking {
    registerManager()
    manager.set("pkg", TestVersion("1.2.3", true))
    val kind = "test-kind-$testName"
    registerRule(kind, "enabled", listOf("pkg"))
    assertEquals("enabled", readAction { PolyContext.get(kind, findPsiFile()) })
  }

  @Test
  fun `a context rule of a package that is not found does not apply`() : Unit = timeoutRunBlocking {
    registerManager()
    manager.set("other", TestVersion("1.2.3", true))
    val kind = "test-kind-$testName"
    registerRule(kind, "enabled", listOf("pkg"))
    assertNull(readAction { PolyContext.get(kind, findPsiFile()) })
  }

  @Test
  fun `a registration change notifies the listeners`() : Unit = timeoutRunBlocking {
    registerManager()
    val changes = subscribeToChanges()
    val registrationDisposable = Disposer.newDisposable(disposable)
    PolyContextPackage.register(project, pkg, registrationDisposable)
    withTimeout(10.seconds) { changes.receive() }
    Disposer.dispose(registrationDisposable)
    withTimeout(10.seconds) { changes.receive() }
  }

  @Test
  fun `a version change restarts the code analysis`() : Unit = timeoutRunBlocking {
    registerManager()
    val changes = subscribeToChanges()
    PolyContextPackage.register(project, pkg, disposable)
    withTimeout(10.seconds) { changes.receive() }
    manager.set("pkg", TestVersion("1.0.0", true))
    assertEquals(TestVersion("1.0.0", true), getVersion())

    val rescan = expectRescan()
    manager.set("pkg", TestVersion("1.1.0", true))
    assertEquals(TestVersion("1.1.0", true), getVersion())
    withTimeout(10.seconds) { changes.receive() }
    // A rescan starts from an EDT event, which runs before this one.
    withContext(Dispatchers.EDT) {}
    assertFalse(rescan.isCompleted, "A package without rescanOnChange must not rescan the project")
  }

  @Test
  fun `a version change of a package with rescanOnChange rescans the project`() : Unit = timeoutRunBlocking {
    registerManager()
    PolyContextPackage.register(project, pkg, disposable, rescanOnChange = true)
    manager.set("pkg", TestVersion("1.0.0", true))
    assertEquals(TestVersion("1.0.0", true), getVersion())

    val rescan = expectRescan()
    manager.set("pkg", TestVersion("1.1.0", true))
    assertEquals(TestVersion("1.1.0", true), getVersion())
    withTimeout(10.seconds) { rescan.await() }
  }

  @Test
  fun `a package that appears with rescanOnChange rescans the project`() : Unit = timeoutRunBlocking {
    registerManager()
    PolyContextPackage.register(project, pkg, disposable, rescanOnChange = true)
    assertNull(getVersion())

    val rescan = expectRescan()
    manager.set("pkg", TestVersion("1.0.0", true))
    assertNotNull(getVersion())
    withTimeout(10.seconds) { rescan.await() }
  }

  @Test
  fun `a package that disappears with rescanOnChange rescans the project`() : Unit = timeoutRunBlocking {
    registerManager()
    PolyContextPackage.register(project, pkg, disposable, rescanOnChange = true)
    manager.set("pkg", TestVersion("1.0.0", true))
    assertNotNull(getVersion())

    val rescan = expectRescan()
    manager.set("other", TestVersion("1.0.0", true))
    assertNull(getVersion())
    withTimeout(10.seconds) { rescan.await() }
  }

  /**
   * Gives the events of [PolyContextChangeListener]. The PolyContext data of the project exists after the call,
   * so a registration change publishes an event.
   */
  private suspend fun subscribeToChanges(): Channel<Unit> {
    readAction { PolyContext.get("test-kind-$testName", findPsiFile()) }
    val changes = Channel<Unit>(Channel.UNLIMITED)
    project.messageBus.connect(disposable).subscribe(PolyContextChangeListener.TOPIC, PolyContextChangeListener {
      changes.trySend(Unit)
    })
    return changes
  }

  private fun expectRescan(): CompletableDeferred<Unit> {
    val rescan = CompletableDeferred<Unit>()
    project.messageBus.connect(disposable).subscribe(ModuleRootListener.TOPIC, object : ModuleRootListener {
      override fun rootsChanged(event: ModuleRootEvent) {
        rescan.complete(Unit)
      }
    })
    return rescan
  }

  private suspend fun getVersion(): TestVersion? =
    readAction { PolyContext.getPackageVersion(pkg, findPsiFile()) }

  private fun findPsiFile(): PsiFile =
    PsiManager.getInstance(project).findFile(virtualFile)!!

  private fun registerManager() {
    PolyContextPackageManager.EP_NAME.point.registerExtension(manager, disposable)
  }

  private suspend fun writeWsContext(content: String) {
    val dir = sourceRootFixture.get().virtualFile
    edtWriteAction {
      VfsUtil.saveText(dir.createChildData(this, PolyContext.POLY_SYMBOLS_CONTEXT_FILE), content)
    }
  }

  private fun registerRule(kind: PolyContextKind, name: String, packages: List<String>) {
    val rules = MultiMap<PolyContextKind, PolyContextKindRules>()
    rules.putValue(kind, PolyContextKindRules.create {
      contextName(name) {
        enabledWhen {
          pkgManagerDependencies(managerId, packages)
        }
      }
    })
    val provider = object : PolyContextRulesProvider {
      override val modificationTracker: ModificationTracker = ModificationTracker.NEVER_CHANGED
      override fun getContextRules(): MultiMap<PolyContextKind, PolyContextKindRules> = rules
      override fun createPointer(): Pointer<out PolyContextRulesProvider> = Pointer.hardPointer(this)
    }
    PolySymbolQueryConfigurator.EP_NAME.point.registerExtension(object : PolySymbolQueryConfigurator {
      override fun getContextRulesProviders(project: Project, dir: VirtualFile): List<PolyContextRulesProvider> =
        listOf(provider)
    }, disposable)
  }

  private data class TestVersion(
    override val rawVersion: String,
    override val isInstalled: Boolean,
  ) : PolyContextPackageVersion

  private class TestPackageManager(override val id: PolyContextPackageManagerId<TestVersion>) : PolyContextPackageManager<TestVersion> {
    private val tracker = SimpleModificationTracker()

    @Volatile
    private var packages: Map<String, TestVersion> = emptyMap()

    fun set(name: String, version: TestVersion) {
      packages = mapOf(name to version)
      tracker.incModificationCount()
    }

    override fun findPackages(project: Project, dir: VirtualFile, names: Set<String>): PolyContextPackageManager.Result<TestVersion> =
      PolyContextPackageManager.Result(
        packages.filterKeys { it in names }.mapValues { PolyContextPackageManager.FoundPackage(0.0, it.value) },
        listOf(tracker),
      )
  }
}
