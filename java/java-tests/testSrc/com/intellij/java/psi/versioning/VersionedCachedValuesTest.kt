// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.psi.versioning

import com.intellij.ide.highlighter.JavaFileType
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.util.SimpleModificationTracker
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiManager
import com.intellij.psi.stubs.StubBuildCachedValuesManager
import com.intellij.psi.stubs.StubBuildCachedValuesManager.StubBuildCachedValueProvider
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.ParameterizedCachedValueProvider
import com.intellij.psi.util.PsiVersioningService
import com.intellij.psi.util.PsiVersioningService.Caches.CachedValueResult
import com.intellij.psi.util.PsiVersioningService.Caches.CachedValueResult.Available
import com.intellij.psi.util.PsiVersioningService.Caches.CachedValueResult.Refused
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LeakHunter
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.useProjectAsync
import com.intellij.util.concurrency.ThreadingAssertions
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function

/**
 * A frozen PSI version prohibits locks, so it must not compute cached values.
 * The getters of [PsiVersioningService.Caches] and [StubBuildCachedValuesManager.getCachedValueStubBuildOptimizedMaybeCompute]
 * compute the value outside a frozen PSI version.
 * Inside it, they return the up-to-date stored value as [Available], or [Refused].
 * After [Refused], a background read action computes the value for the next access.
 */
@TestApplication
internal class VersionedCachedValuesTest {

  private companion object {
    private const val TEXT = "class Small {}"
    private const val VALUE = "value"
    private const val REFUSED_VALUE = "refused"
  }

  private val _project = projectFixture(openAfterCreation = true)
  private val _module = _project.moduleFixture("src")
  private val _sourceRoot = _module.sourceRootFixture()
  private val _psiFile = _sourceRoot.psiFileFixture("Small.java", TEXT)
  private val disposedProjectDir by tempPathFixture()

  private val project by _project
  private val psiFile by _psiFile

  private val tracker = SimpleModificationTracker()

  @BeforeEach
  fun awaitIndexing() {
    IndexingTestUtil.waitUntilIndexesAreReady(project)
  }

  @Test
  fun `global key for a class is stable and is the key of the context cached value`() = timeoutRunBlocking {
    val provider = CountingProvider(tracker)
    val key = CachedValuesManager.getGlobalKeyForClass<String>(CountingProvider::class.java)
    Assertions.assertSame(key, CachedValuesManager.getGlobalKeyForClass<String>(CountingProvider::class.java))
    Assertions.assertNotSame(key, CachedValuesManager.getGlobalKeyForClass<String>(CountingParameterizedProvider::class.java))

    val psiClass = smallClass()
    readAction {
      Assertions.assertNull(psiClass.getUserData(key))
      Assertions.assertEquals(VALUE, CachedValuesManager.getCachedValue(psiClass, provider))
      Assertions.assertNotNull(psiClass.getUserData(key), "CachedValuesManager.getCachedValue must store the value under the global key")
    }
  }

  @Test
  fun `context cached value is computed outside a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingProvider(tracker)
    val psiClass = smallClass()
    readAction {
      assertAvailable(PsiVersioningService.Caches.getCachedValueMaybeCompute(psiClass, provider))
      assertAvailable(PsiVersioningService.Caches.getCachedValueMaybeCompute(psiClass, provider))
    }
    Assertions.assertEquals(1, provider.computations.get())
  }

  @Test
  fun `missing context cached value is computed in the background after a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingProvider(tracker)
    val psiClass = smallClass()
    assertComputedInBackground(provider.computations, expectedComputations = 1) {
      PsiVersioningService.Caches.getCachedValueMaybeCompute(psiClass, provider)
    }
  }

  @Test
  fun `context cached value is scheduled once while its background computation runs`() = timeoutRunBlocking {
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    val provider = CountingProvider(tracker, started, release)
    val psiClass = smallClass()
    try {
      Assertions.assertEquals(Refused, inFrozenPsiVersion { PsiVersioningService.Caches.getCachedValueMaybeCompute(psiClass, provider) })
      Assertions.assertTrue(started.await(30, TimeUnit.SECONDS), "The background computation must start")
      repeat(3) {
        Assertions.assertEquals(Refused, inFrozenPsiVersion { PsiVersioningService.Caches.getCachedValueMaybeCompute(psiClass, provider) })
      }
    }
    finally {
      release.countDown()
    }
    waitUntil("The background computation must store the value") {
      inFrozenPsiVersion { PsiVersioningService.Caches.getCachedValueMaybeCompute(psiClass, provider) }.isAvailableValue()
    }
    Assertions.assertEquals(1, provider.computations.get())
  }

  @Test
  fun `refused cached value of a disposed project keeps no reference to the project`() = timeoutRunBlocking {
    val disposedProject = ProjectManagerEx.getInstanceEx().newProjectAsync(disposedProjectDir, OpenProjectTask {
      isNewProject = true
      runConfigurators = false
      projectName = "VersionedCachedValuesTest.disposed"
    })
    val file = disposedProject.useProjectAsync { project ->
      readAction { PsiFileFactory.getInstance(project).createFileFromText("Disposed.java", JavaFileType.INSTANCE, TEXT) }
    }
    Assertions.assertTrue(disposedProject.isDisposed, "useProjectAsync must dispose the project")
    val provider = CountingProvider(tracker)

    Assertions.assertThrows(CancellationException::class.java) {
      inFrozenPsiVersion { PsiVersioningService.Caches.getCachedValueMaybeCompute(file, provider) }
    }
    LeakHunter.checkLeak(ApplicationManager.getApplication().service<PsiVersioningService>(), Project::class.java) { it === disposedProject }
  }

  @Test
  fun `context cached value is reused in a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingProvider(tracker)
    val psiClass = smallClass()
    readAction { CachedValuesManager.getCachedValue(psiClass, provider) }

    val result = inFrozenPsiVersion { PsiVersioningService.Caches.getCachedValueMaybeCompute(psiClass, provider) }
    assertAvailable(result)
    Assertions.assertEquals(1, provider.computations.get())
  }

  @Test
  fun `outdated context cached value is recomputed in the background after a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingProvider(tracker)
    val psiClass = smallClass()
    readAction { CachedValuesManager.getCachedValue(psiClass, provider) }
    tracker.incModificationCount()

    assertComputedInBackground(provider.computations, expectedComputations = 2) {
      PsiVersioningService.Caches.getCachedValueMaybeCompute(psiClass, provider)
    }
  }

  @Test
  fun `context cached value reads a psi dependent cache in a frozen psi version`() = timeoutRunBlocking {
    val provider = PsiDependentProvider()
    val psiClass = smallClass()
    readAction { CachedValuesManager.getProjectPsiDependentCache(psiClass, provider) }

    val result = inFrozenPsiVersion { PsiVersioningService.Caches.getCachedValueMaybeCompute(psiClass, provider) }
    assertAvailable(result)
    Assertions.assertEquals(1, provider.computations.get())
  }

  @Test
  fun `keyed cached value is computed outside a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingProvider(tracker)
    val key = Key.create<CachedValue<String>>("VersionedCachedValuesTest.keyed")
    val psiClass = smallClass()
    readAction {
      assertAvailable(PsiVersioningService.Caches.getCachedValueMaybeCompute(project, psiClass, key, provider, false))
      assertAvailable(PsiVersioningService.Caches.getCachedValueMaybeCompute(project, psiClass, key, provider, false))
    }
    Assertions.assertEquals(1, provider.computations.get())
  }

  @Test
  fun `missing keyed cached value is computed in the background after a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingProvider(tracker)
    val key = Key.create<CachedValue<String>>("VersionedCachedValuesTest.keyed")
    val psiClass = smallClass()

    assertComputedInBackground(provider.computations, expectedComputations = 1) {
      PsiVersioningService.Caches.getCachedValueMaybeCompute(project, psiClass, key, provider, false)
    }
  }

  @Test
  fun `keyed cached value is reused in a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingProvider(tracker)
    val key = Key.create<CachedValue<String>>("VersionedCachedValuesTest.keyed")
    val psiClass = smallClass()
    readAction { CachedValuesManager.getManager(project).getCachedValue(psiClass, key, provider, false) }

    val result = inFrozenPsiVersion { PsiVersioningService.Caches.getCachedValueMaybeCompute(project, psiClass, key, provider, false) }
    assertAvailable(result)
    Assertions.assertEquals(1, provider.computations.get())
  }

  @Test
  fun `outdated keyed cached value is recomputed in the background after a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingProvider(tracker)
    val key = Key.create<CachedValue<String>>("VersionedCachedValuesTest.keyed")
    val psiClass = smallClass()
    readAction { CachedValuesManager.getManager(project).getCachedValue(psiClass, key, provider, false) }
    tracker.incModificationCount()

    assertComputedInBackground(provider.computations, expectedComputations = 2) {
      PsiVersioningService.Caches.getCachedValueMaybeCompute(project, psiClass, key, provider, false)
    }
  }

  @Test
  fun `parameterized cached value is computed outside a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingParameterizedProvider<PsiClass>(tracker)
    val stubBuildProvider = StubBuildCachedValueProvider("VersionedCachedValuesTest.parameterized", provider)
    val key = stubBuildProvider.parametrizedCacheKey
    val psiClass = smallClass()
    readAction {
      assertAvailable(PsiVersioningService.Caches.getParameterizedCachedValueMaybeCompute(project, psiClass, key, provider, false, psiClass))
      assertAvailable(PsiVersioningService.Caches.getParameterizedCachedValueMaybeCompute(project, psiClass, key, provider, false, psiClass))
    }
    Assertions.assertEquals(1, provider.computations.get())
  }

  @Test
  fun `missing parameterized cached value is computed in the background after a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingParameterizedProvider<PsiClass>(tracker)
    val key = StubBuildCachedValueProvider("VersionedCachedValuesTest.parameterized", provider).parametrizedCacheKey
    val psiClass = smallClass()

    assertComputedInBackground(provider.computations, expectedComputations = 1) {
      PsiVersioningService.Caches.getParameterizedCachedValueMaybeCompute(project, psiClass, key, provider, false, psiClass)
    }
  }

  @Test
  fun `parameterized cached value is reused in a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingParameterizedProvider<PsiClass>(tracker)
    val key = StubBuildCachedValueProvider("VersionedCachedValuesTest.parameterized", provider).parametrizedCacheKey
    val psiClass = smallClass()
    readAction { CachedValuesManager.getManager(project).getParameterizedCachedValue(psiClass, key, provider, false, psiClass) }

    val result = inFrozenPsiVersion {
      PsiVersioningService.Caches.getParameterizedCachedValueMaybeCompute(project, psiClass, key, provider, false, psiClass)
    }
    assertAvailable(result)
    Assertions.assertEquals(1, provider.computations.get())
  }

  @Test
  fun `outdated parameterized cached value is recomputed in the background after a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingParameterizedProvider<PsiClass>(tracker)
    val key = StubBuildCachedValueProvider("VersionedCachedValuesTest.parameterized", provider).parametrizedCacheKey
    val psiClass = smallClass()
    readAction { CachedValuesManager.getManager(project).getParameterizedCachedValue(psiClass, key, provider, false, psiClass) }
    tracker.incModificationCount()

    assertComputedInBackground(provider.computations, expectedComputations = 2) {
      PsiVersioningService.Caches.getParameterizedCachedValueMaybeCompute(project, psiClass, key, provider, false, psiClass)
    }
  }

  @Test
  fun `stub build optimized cached value is computed outside a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingParameterizedProvider<PsiClass>(tracker)
    val stubBuildProvider = StubBuildCachedValueProvider("VersionedCachedValuesTest.stubBuild", provider)
    val psiClass = smallClass()
    readAction {
      assertAvailable(StubBuildCachedValuesManager.getCachedValueStubBuildOptimizedMaybeCompute(psiClass, stubBuildProvider))
      assertAvailable(StubBuildCachedValuesManager.getCachedValueStubBuildOptimizedMaybeCompute(psiClass, stubBuildProvider))
      Assertions.assertNotNull(psiClass.getUserData(stubBuildProvider.parametrizedCacheKey))
    }
    Assertions.assertEquals(1, provider.computations.get())
  }

  @Test
  fun `stub build optimized cached value uses the stub building cache during stub building`() = timeoutRunBlocking {
    val provider = CountingParameterizedProvider<PsiClass>(tracker)
    val stubBuildProvider = StubBuildCachedValueProvider("VersionedCachedValuesTest.stubBuild", provider)
    val psiClass = smallClass()
    readAction {
      StubBuildCachedValuesManager.startBuildingStubs()
      try {
        assertAvailable(StubBuildCachedValuesManager.getCachedValueStubBuildOptimizedMaybeCompute(psiClass, stubBuildProvider))
        assertAvailable(StubBuildCachedValuesManager.getCachedValueStubBuildOptimizedMaybeCompute(psiClass, stubBuildProvider))
      }
      finally {
        StubBuildCachedValuesManager.finishBuildingStubs()
      }
      Assertions.assertNull(
        psiClass.getUserData(stubBuildProvider.parametrizedCacheKey),
        "Stub building must not create a regular cached value",
      )
    }
    Assertions.assertEquals(1, provider.computations.get())
  }

  @Test
  fun `missing stub build optimized cached value is computed in the background after a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingParameterizedProvider<PsiClass>(tracker)
    val stubBuildProvider = StubBuildCachedValueProvider("VersionedCachedValuesTest.stubBuild", provider)
    val psiClass = smallClass()

    assertComputedInBackground(provider.computations, expectedComputations = 1) {
      StubBuildCachedValuesManager.getCachedValueStubBuildOptimizedMaybeCompute(psiClass, stubBuildProvider)
    }
    readAction {
      Assertions.assertNotNull(psiClass.getUserData(stubBuildProvider.parametrizedCacheKey), "The background computation must create a regular cached value")
    }
  }

  @Test
  fun `stub build optimized cached value is reused in a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingParameterizedProvider<PsiClass>(tracker)
    val stubBuildProvider = StubBuildCachedValueProvider("VersionedCachedValuesTest.stubBuild", provider)
    val psiClass = smallClass()
    readAction { StubBuildCachedValuesManager.getCachedValueStubBuildOptimized(psiClass, stubBuildProvider) }

    val result = inFrozenPsiVersion { StubBuildCachedValuesManager.getCachedValueStubBuildOptimizedMaybeCompute(psiClass, stubBuildProvider) }
    assertAvailable(result)
    Assertions.assertEquals(1, provider.computations.get())
  }

  @Test
  fun `outdated stub build optimized cached value is recomputed in the background after a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingParameterizedProvider<PsiClass>(tracker)
    val stubBuildProvider = StubBuildCachedValueProvider("VersionedCachedValuesTest.stubBuild", provider)
    val psiClass = smallClass()
    readAction { StubBuildCachedValuesManager.getCachedValueStubBuildOptimized(psiClass, stubBuildProvider) }
    tracker.incModificationCount()

    assertComputedInBackground(provider.computations, expectedComputations = 2) {
      StubBuildCachedValuesManager.getCachedValueStubBuildOptimizedMaybeCompute(psiClass, stubBuildProvider)
    }
  }

  @Test
  @RegistryKey(key = "psi.versioning.cached.value.computation.delay.ms", value = "500")
  fun `background computation of a refused cached value waits for the configured delay`() = timeoutRunBlocking {
    val provider = CountingProvider(tracker)
    val psiClass = smallClass()
    val getter = { PsiVersioningService.Caches.getCachedValueMaybeCompute(psiClass, provider) }
    val start = System.nanoTime()
    Assertions.assertEquals(Refused, inFrozenPsiVersion(getter))
    awaitStoredValues(listOf(getter))
    val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
    Assertions.assertTrue(elapsedMs >= 500, "The background computation must wait for the delay, but the value was stored after $elapsedMs ms")
    Assertions.assertEquals(1, provider.computations.get())
  }

  @Test
  fun `countRejections counts no rejection outside a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingProvider(tracker)
    val psiClass = smallClass()
    val counted = readAction {
      PsiVersioningService.Caches.countRejections { PsiVersioningService.Caches.getCachedValueMaybeCompute(psiClass, provider) }
    }
    assertAvailable(counted.value)
    Assertions.assertEquals(0, counted.rejections)
    Assertions.assertFalse(counted.hasRejections)
    Assertions.assertEquals(1, provider.computations.get())
  }

  @Test
  fun `countRejections counts no rejection for a stored cached value in a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingProvider(tracker)
    val psiClass = smallClass()
    readAction { CachedValuesManager.getCachedValue(psiClass, provider) }

    val counted = inFrozenPsiVersion {
      PsiVersioningService.Caches.countRejections { PsiVersioningService.Caches.getCachedValueMaybeCompute(psiClass, provider) }
    }
    assertAvailable(counted.value)
    Assertions.assertEquals(0, counted.rejections)
    Assertions.assertFalse(counted.hasRejections)
  }

  @Test
  fun `countRejections counts the refused cached values of each getter in a frozen psi version`() = timeoutRunBlocking {
    val contextProvider = CountingProvider(tracker)
    val keyedProvider = CountingProvider(tracker)
    val keyedKey = Key.create<CachedValue<String>>("VersionedCachedValuesTest.countedKeyed")
    val parameterizedProvider = CountingParameterizedProvider<PsiClass>(tracker)
    val parameterizedKey = StubBuildCachedValueProvider("VersionedCachedValuesTest.countedParameterized", parameterizedProvider).parametrizedCacheKey
    val stubBuildProvider = StubBuildCachedValueProvider("VersionedCachedValuesTest.countedStubBuild", CountingParameterizedProvider<PsiClass>(tracker))
    val psiClass = smallClass()
    val getters = listOf(
      { PsiVersioningService.Caches.getCachedValueMaybeCompute(psiClass, contextProvider) },
      { PsiVersioningService.Caches.getCachedValueMaybeCompute(project, psiClass, keyedKey, keyedProvider, false) },
      { PsiVersioningService.Caches.getParameterizedCachedValueMaybeCompute(project, psiClass, parameterizedKey, parameterizedProvider, false, psiClass) },
      { StubBuildCachedValuesManager.getCachedValueStubBuildOptimizedMaybeCompute(psiClass, stubBuildProvider) },
    )

    val counted = inFrozenPsiVersion {
      PsiVersioningService.Caches.countRejections { getters.map { it() } }
    }
    Assertions.assertEquals(List(getters.size) { Refused }, counted.value)
    Assertions.assertEquals(getters.size, counted.rejections)
    Assertions.assertTrue(counted.hasRejections)
    awaitStoredValues(getters)

    val countedAfterComputation = inFrozenPsiVersion {
      PsiVersioningService.Caches.countRejections { getters.map { it() } }
    }
    Assertions.assertTrue(countedAfterComputation.value.all { it.isAvailableValue() }, "Each getter must return the stored value")
    Assertions.assertEquals(0, countedAfterComputation.rejections)
  }

  @Test
  fun `countRejections counts each access to a refused cached value`() = timeoutRunBlocking {
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    val provider = CountingProvider(tracker, started, release)
    val psiClass = smallClass()
    val getter = { PsiVersioningService.Caches.getCachedValueMaybeCompute(psiClass, provider) }
    val counted = try {
      inFrozenPsiVersion {
        PsiVersioningService.Caches.countRejections {
          val first = getter()
          Assertions.assertTrue(started.await(30, TimeUnit.SECONDS), "The background computation must start")
          listOf(first, getter())
        }
      }
    }
    finally {
      release.countDown()
    }
    Assertions.assertEquals(listOf(Refused, Refused), counted.value)
    Assertions.assertEquals(2, counted.rejections)
    awaitStoredValues(listOf(getter))
    Assertions.assertEquals(1, provider.computations.get())
  }

  @Test
  fun `countRejections counts the rejections of a nested countRejections`() = timeoutRunBlocking {
    val provider = CountingProvider(tracker)
    val psiClass = smallClass()
    val getters = List(4) { index ->
      val key = Key.create<CachedValue<String>>("VersionedCachedValuesTest.nested$index")
      val getter: () -> CachedValueResult<String> = {
        PsiVersioningService.Caches.getCachedValueMaybeCompute(project, psiClass, key, provider, false)
      }
      getter
    }

    val (outer, nested) = inFrozenPsiVersion {
      Assertions.assertEquals(Refused, getters[0]())
      var nested: PsiVersioningService.Caches.CountedRejections<CachedValueResult<String>>? = null
      val outer = PsiVersioningService.Caches.countRejections {
        getters[1]()
        nested = PsiVersioningService.Caches.countRejections { getters[2]() }
        getters[3]()
      }
      outer to nested!!
    }
    Assertions.assertEquals(Refused, nested.value)
    Assertions.assertEquals(1, nested.rejections, "A nested countRejections must count only its own rejections")
    Assertions.assertEquals(Refused, outer.value)
    Assertions.assertEquals(3, outer.rejections, "An enclosing countRejections must count the nested rejections and no earlier rejections")
    awaitStoredValues(getters)
  }

  @Test
  fun `cached value stores no result that depends on a refused cached value`() = timeoutRunBlocking {
    val innerProvider = CountingProvider(tracker)
    val psiClass = smallClass()
    val innerGetter = { PsiVersioningService.Caches.getCachedValueMaybeCompute(psiClass, innerProvider) }
    val outerKey = Key.create<CachedValue<String>>("VersionedCachedValuesTest.dependsOnRefused")
    val outerComputations = AtomicInteger()
    // The provider must not capture the test instance, because the fixtures of the test instance hold PSI.
    val dependency = tracker
    val outerProvider = CachedValueProvider {
      outerComputations.incrementAndGet()
      val inner = innerGetter()
      CachedValueProvider.Result.create(if (inner is Available) inner.value else REFUSED_VALUE, dependency)
    }
    val outerGetter = { CachedValuesManager.getManager(project).getCachedValue(psiClass, outerKey, outerProvider, false) }

    val counted = inFrozenPsiVersion { PsiVersioningService.Caches.countRejections(outerGetter) }
    Assertions.assertEquals(REFUSED_VALUE, counted.value)
    Assertions.assertEquals(1, counted.rejections, "The rejection inside the cached value must reach the enclosing countRejections")
    Assertions.assertFalse(readAction { psiClass.getUserData(outerKey)?.hasUpToDateValue() ?: false },
                           "The cached value must not store a result that depends on a refused cached value")
    awaitStoredValues(listOf(innerGetter))

    Assertions.assertEquals(VALUE, inFrozenPsiVersion(outerGetter))
    Assertions.assertEquals(2, outerComputations.get())
    Assertions.assertEquals(VALUE, inFrozenPsiVersion(outerGetter))
    Assertions.assertEquals(2, outerComputations.get(), "A result without rejections must be cached")
  }

  @Test
  fun `context cached value of CachedValuesManager warns in a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingProvider(tracker)
    val psiClass = smallClass()
    readAction { CachedValuesManager.getCachedValue(psiClass, provider) }

    assertWarnsInFrozenPsiVersion { CachedValuesManager.getCachedValue(psiClass, provider) }
  }

  @Test
  fun `keyed cached value of CachedValuesManager warns in a frozen psi version`() = timeoutRunBlocking {
    val provider = CountingProvider(tracker)
    val key = Key.create<CachedValue<String>>("VersionedCachedValuesTest.keyedWarning")
    val psiClass = smallClass()
    readAction { CachedValuesManager.getManager(project).getCachedValue(psiClass, key, provider, false) }

    assertWarnsInFrozenPsiVersion { CachedValuesManager.getManager(project).getCachedValue(psiClass, key, provider, false) }
  }

  private suspend fun smallClass(): PsiClass = readAction {
    val currentFile = PsiManager.getInstance(project).findFile(psiFile.virtualFile) ?: error("PSI file should exist for ${psiFile.virtualFile}")
    (currentFile as PsiJavaFile).classes.single()
  }

  /**
   * Checks that [getter] in a frozen PSI version returns [Refused] and does not compute the value.
   * Then it waits until a background computation stores the value, and checks that [getter] returns it.
   */
  private suspend fun assertComputedInBackground(
    computations: AtomicInteger,
    expectedComputations: Int,
    getter: () -> CachedValueResult<String>,
  ) {
    val computationsBefore = computations.get()
    Assertions.assertEquals(Refused, inFrozenPsiVersion(getter))
    waitUntil("The background computation must store the value") {
      computations.get() > computationsBefore && inFrozenPsiVersion(getter).isAvailableValue()
    }
    Assertions.assertEquals(expectedComputations, computations.get())
  }

  /**
   * [Available] has identity equality, so this check compares its value with [VALUE].
   */
  private fun assertAvailable(result: CachedValueResult<String>) {
    when (result) {
      is Available -> Assertions.assertEquals(VALUE, result.value)
      Refused -> Assertions.fail<Unit>("The cached value must be available, but it was refused")
    }
  }

  /**
   * `true` when the result is [Available] with [VALUE]. [Available] has identity equality, so `==` cannot do this check.
   */
  private fun CachedValueResult<String>.isAvailableValue(): Boolean = this is Available && value == VALUE

  /**
   * Waits until the background computations store the values, so that each of [getters] in a frozen PSI version returns [Available].
   */
  private suspend fun awaitStoredValues(getters: List<() -> CachedValueResult<String>>) {
    waitUntil("The background computations must store the values") {
      getters.all { inFrozenPsiVersion(it).isAvailableValue() }
    }
  }

  /**
   * Checks that [action] in a frozen PSI version makes [CachedValuesManager] log the warning that suggests [PsiVersioningService.Caches].
   * The warning is throttled, so [action] runs again until the warning appears.
   */
  private suspend fun assertWarnsInFrozenPsiVersion(action: () -> Unit) {
    val warnings = ConcurrentLinkedQueue<String>()
    val processor = object : LoggedErrorProcessor() {
      override fun processWarn(category: String, message: String, t: Throwable?): Boolean {
        if (message.startsWith("CachedValuesManager is used in a frozen PSI version")) {
          warnings.add(message)
          return false
        }
        return true
      }
    }
    LoggedErrorProcessor.executeWith(processor).use {
      waitUntil("CachedValuesManager must warn in a frozen PSI version") {
        inFrozenPsiVersion(action)
        warnings.isNotEmpty()
      }
    }
    val warning = warnings.first()
    Assertions.assertTrue(warning.contains("PsiVersioningService.Caches.getCachedValueMaybeCompute"), warning)
    Assertions.assertTrue(warning.contains(CountingProvider::class.java.name), warning)
  }

  private fun <T> inFrozenPsiVersion(action: () -> T): T {
    return PsiVersioningService.freezePsiVersion {
      // A frozen version degrades to a plain read action when frozen PSI is switched off.
      // There the getters compute the value, and the assertions would pass for the wrong reason.
      ThreadingAssertions.assertNoReadAccess()
      Assertions.assertTrue(PsiVersioningService.isInsideVersioningButNotLocks())
      action()
    }
  }

  /**
   * Counts the computations.
   * When [started] and [release] are set, each computation signals [started] and then waits for [release].
   */
  private class CountingProvider(
    private val dependency: ModificationTracker,
    private val started: CountDownLatch? = null,
    private val release: CountDownLatch? = null,
  ) : CachedValueProvider<String> {
    val computations = AtomicInteger()

    override fun compute(): CachedValueProvider.Result<String> {
      computations.incrementAndGet()
      started?.countDown()
      release?.await(30, TimeUnit.SECONDS)
      return CachedValueProvider.Result.create(VALUE, dependency)
    }
  }

  private class CountingParameterizedProvider<P>(private val dependency: ModificationTracker) : ParameterizedCachedValueProvider<String, P> {
    val computations = AtomicInteger()

    override fun compute(param: P): CachedValueProvider.Result<String> {
      computations.incrementAndGet()
      return CachedValueProvider.Result.create(VALUE, dependency)
    }
  }

  /**
   * [CachedValuesManager.getProjectPsiDependentCache] stores a parameterized cached value under the global key of this class.
   * [PsiVersioningService.Caches.getCachedValueMaybeCompute] reads the same key, so it must also read such a value.
   */
  private class PsiDependentProvider : CachedValueProvider<String>, Function<PsiElement, String> {
    val computations = AtomicInteger()

    override fun apply(element: PsiElement): String {
      computations.incrementAndGet()
      return VALUE
    }

    override fun compute(): CachedValueProvider.Result<String> {
      error("Only getProjectPsiDependentCache computes this value")
    }
  }
}
