// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.module.EmptyModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.systemIndependentPath
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

@TestApplication
class OrderEnumeratorHandlerRegistrationTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val myProject get() = projectFixture.get()

  @TempDir
  lateinit var tempDir: Path

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  private lateinit var rootsChangedCounter: RootsChangedCounter

  @BeforeEach
  fun setUp() {
    rootsChangedCounter = RootsChangedCounter()
    myProject.messageBus.connect(testRootDisposable).subscribe(ModuleRootListener.TOPIC, rootsChangedCounter)
  }

  private fun createTempDirectory(): File = Files.createTempDirectory(tempDir, "").toFile()

  @Test
  fun `test unregister order enumeration handler`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val (moduleA, moduleB, moduleC) = runWriteAction {
        listOf("a", "b", "c").map {
          ModuleManager.getInstance(myProject).newModule(File(createTempDirectory(), "$it.iml").systemIndependentPath, EmptyModuleType.EMPTY_MODULE)
        }
      }
      val dummyRoot = VirtualFileManager.getInstance().findFileByUrl("temp:///")!!
      ModuleRootModificationUtil.addDependency(moduleA, moduleB)
      ModuleRootModificationUtil.addDependency(moduleB, moduleC)
      val srcRoot = runWriteAction { dummyRoot.createChildDirectory(this, "project-model").createChildDirectory(this, "src") }
      PsiTestUtil.addSourceRoot(moduleC, srcRoot)
      runWithRegisteredExtension(MockOrderEnumerationHandlerFactory(processDependenciesRecursively = false)) {
        val enumerator = ModuleRootManager.getInstance(moduleA).orderEntries().recursively().roots(OrderRootType.SOURCES).usingCache()
        assertThat(enumerator.roots).isEmpty()
      }
      val enumerator = ModuleRootManager.getInstance(moduleA).orderEntries().recursively().roots(OrderRootType.SOURCES).usingCache()
      assertThat(enumerator.roots).containsExactly(srcRoot)
    }
  }

  @Test
  fun `test include test roots from dependent modules`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val (moduleA, moduleB) = runWriteAction {
        listOf("a", "b").map {
          ModuleManager.getInstance(myProject).newModule(File(createTempDirectory(), "$it.iml").systemIndependentPath, EmptyModuleType.EMPTY_MODULE)
        }
      }
      val dummyRoot = VirtualFileManager.getInstance().findFileByUrl("temp:///")!!
      ModuleRootModificationUtil.addDependency(moduleA, moduleB, DependencyScope.TEST, false)
      val moduleBTestSources = runWriteAction { dummyRoot.createChildDirectory(this, "project-model").createChildDirectory(this, "bTests") }
      PsiTestUtil.addSourceRoot(moduleB, moduleBTestSources, true)

      // recursive
      runWithRegisteredExtension(MockOrderEnumerationHandlerFactory(includeTestsFromDependentModulesToTestClasspath = false)) {
        val enumerator = ModuleRootManager.getInstance(moduleA).orderEntries().recursively().roots(OrderRootType.SOURCES).usingCache()
        assertThat(enumerator.roots).isEmpty()
      }

      // non-recursive
      runWithRegisteredExtension(MockOrderEnumerationHandlerFactory(includeTestsFromDependentModulesToTestClasspath = false)) {
        val enumerator = ModuleRootManager.getInstance(moduleA).orderEntries().roots(OrderRootType.SOURCES).usingCache()
        assertThat(enumerator.roots).isEmpty()
      }

      val enumerator = ModuleRootManager.getInstance(moduleA).orderEntries().recursively().roots(OrderRootType.SOURCES).usingCache()
      assertThat(enumerator.roots).containsExactly(moduleBTestSources)
    }
  }

  private fun runWithRegisteredExtension(factory: OrderEnumerationHandler.Factory, action: () -> Unit) {
    val orderEnumerationDisposable = Disposer.newDisposable()
    registerOrderEnumerationHandler(factory, orderEnumerationDisposable)
    try {
      action()
    }
    finally {
      rootsChangedCounter.assertRootsChanged("after unregistering ${factory.javaClass.simpleName}") {
        Disposer.dispose(orderEnumerationDisposable)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      }
    }
  }

  private fun registerOrderEnumerationHandler(factory: OrderEnumerationHandler.Factory, disposable: Disposable) {
    val orderEnumerationDisposable = Disposer.newDisposable()
    Disposer.register(disposable, Disposable {
      runWriteAction {
        Disposer.dispose(orderEnumerationDisposable)
      }
    })

    rootsChangedCounter.assertRootsChanged("after registering ${factory.javaClass.simpleName}") {
      OrderEnumerationHandler.EP_NAME.point.registerExtension(factory, orderEnumerationDisposable)
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }
  }
}

private class RootsChangedCounter : ModuleRootListener {
  private val beforeRootsChangedCount = AtomicInteger(0)
  private val rootsChangedCount = AtomicInteger(0)

  override fun beforeRootsChange(event: ModuleRootEvent) {
    beforeRootsChangedCount.incrementAndGet()
  }

  override fun rootsChanged(event: ModuleRootEvent) {
    rootsChangedCount.incrementAndGet()
  }

  fun assertRootsChanged(context: String, block: () -> Unit) {
    beforeRootsChangedCount.set(0)
    rootsChangedCount.set(0)

    block()

    val rootsChangedValue = rootsChangedCount.get()
    val beforeRootsChangedValue = beforeRootsChangedCount.get()

    check(rootsChangedValue > 0) {
      "Expected rootsChanged event $context, but received none " +
      "(beforeRootsChange=$beforeRootsChangedValue, rootsChanged=$rootsChangedValue)"
    }
    check(beforeRootsChangedValue == rootsChangedValue) {
      "Mismatched rootsChanged events $context: " +
      "beforeRootsChange=$beforeRootsChangedValue, rootsChanged=$rootsChangedValue"
    }
  }
}

private class MockOrderEnumerationHandlerFactory(
  val processDependenciesRecursively: Boolean = true,
  val includeTestsFromDependentModulesToTestClasspath: Boolean = true,
) : OrderEnumerationHandler.Factory() {
  override fun isApplicable(module: Module): Boolean = true
  override fun createHandler(module: Module): OrderEnumerationHandler = Handler()

  private inner class Handler : OrderEnumerationHandler() {
    override fun shouldProcessDependenciesRecursively(): Boolean =
      processDependenciesRecursively

    override fun shouldIncludeTestsFromDependentModulesToTestClasspath(): Boolean =
      includeTestsFromDependentModulesToTestClasspath
  }
}
