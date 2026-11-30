// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.facet

import com.intellij.facet.impl.invalid.InvalidFacetManager
import com.intellij.facet.mock.MockFacet
import com.intellij.facet.mock.MockFacetConfiguration
import com.intellij.facet.mock.MockFacetType
import com.intellij.facet.mock.MockSubFacetType
import com.intellij.facet.mock.registerFacetType
import com.intellij.facet.mock.runWithRegisteredFacetTypes
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.module.impl.ProjectLoadingErrorsHeadlessNotifier
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.JDOMUtil
import com.intellij.platform.backend.workspace.WorkspaceModelChangeListener
import com.intellij.platform.backend.workspace.WorkspaceModelTopics
import com.intellij.platform.workspace.jps.entities.FacetEntity
import com.intellij.platform.workspace.storage.VersionedStorageChange
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.TestFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

@TestApplication
class FacetTypeUnloadingTest {
  companion object {
    private val moduleFixture: TestFixture<Module> = FacetTestFixture.facetModuleFixture()
  }

  private val module: Module get() = moduleFixture.get()
  private val myProject: Project get() = module.project

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  @Test
  fun `test unload and load facet`(): Unit = timeoutRunBlocking {
    val facetManager = FacetManager.getInstance(module)
    val addedFacet = runWithRegisteredFacetTypes(MockFacetType()) {
      edtWriteAction {
        val model = facetManager.createModifiableModel()
        val facet = MockFacet(module, "mock", MockFacetConfiguration("my data"))
        model.addFacet(facet)
        model.commit()
        assertTrue(facet.isInitialized)
        assertFalse(facet.isDisposed)
        assertEquals("mock", facetManager.getFacetsByType(MockFacetType.ID).single().name)
        return@edtWriteAction facet
      }
    }

    assertTrue(facetManager.getFacetsByType(MockFacetType.ID).isEmpty())
    assertTrue(addedFacet.isDisposed)
    val invalidFacet = InvalidFacetManager.getInstance(myProject).invalidFacets.single()
    assertEquals("mock", invalidFacet.name)
    assertEquals("<configuration data=\"my data\" />", JDOMUtil.write(invalidFacet.configuration.facetState.configuration!!))

    registerFacetType(MockFacetType(), testRootDisposable)
    assertTrue(InvalidFacetManager.getInstance(myProject).invalidFacets.isEmpty())
    val mockFacet = facetManager.getFacetsByType(MockFacetType.ID).single()
    assertEquals("mock", mockFacet.name)
    assertEquals("my data", mockFacet.configuration.data)
    assertTrue(mockFacet.isInitialized)
    assertFalse(mockFacet.isDisposed)
  }

  @Test
  fun `test unload and load facet with sub facets`(): Unit = timeoutRunBlocking {
    val facetManager = FacetManager.getInstance(module)
    runWithRegisteredFacetTypes(MockFacetType(), MockSubFacetType()) {
      edtWriteAction {
        val model = facetManager.createModifiableModel()
        val facet = MockFacet(module, "mock")
        model.addFacet(facet)
        model.addFacet(MockSubFacetType.getInstance().createFacet(module, "sub-facet", MockFacetConfiguration(), facet))
        model.commit()
      }
      assertEquals("mock", facetManager.getFacetsByType(MockFacetType.ID).single().name)
      assertEquals("sub-facet", facetManager.getFacetsByType(MockSubFacetType.ID).single().name)
    }

    assertTrue(facetManager.getFacetsByType(MockFacetType.ID).isEmpty())
    assertTrue(facetManager.getFacetsByType(MockSubFacetType.ID).isEmpty())
    val invalidFacet = InvalidFacetManager.getInstance(myProject).invalidFacets.single()
    assertEquals("mock", invalidFacet.name)
    val subFacetState = invalidFacet.configuration.facetState.subFacets.single()
    assertEquals("sub-facet", subFacetState.name)

    registerFacetType(MockFacetType(), testRootDisposable)
    registerFacetType(MockSubFacetType(), testRootDisposable)

    assertTrue(InvalidFacetManager.getInstance(myProject).invalidFacets.isEmpty())
    val mockFacet = facetManager.getFacetsByType(MockFacetType.ID).single()
    assertEquals("mock", mockFacet.name)
    val mockSubFacet = facetManager.getFacetsByType(MockSubFacetType.ID).single()
    assertEquals("sub-facet", mockSubFacet.name)
    //suppressed until https://youtrack.jetbrains.com/issue/IDEA-294031 being fixed
    @Suppress("AssertBetweenInconvertibleTypes")
    assertSame(mockFacet, mockSubFacet.underlyingFacet)
  }

  @Test
  fun `test unload and load sub facet`(): Unit = timeoutRunBlocking {
    val facetManager = FacetManager.getInstance(module)
    registerFacetType(MockFacetType(), testRootDisposable)
    runWithRegisteredFacetTypes(MockSubFacetType()) {
      edtWriteAction {
        val model = facetManager.createModifiableModel()
        val facet = MockFacet(module, "mock")
        model.addFacet(facet)
        model.addFacet(MockSubFacetType.getInstance().createFacet(module, "sub-facet", MockFacetConfiguration(), facet))
        model.commit()
      }
      assertEquals("mock", facetManager.getFacetsByType(MockFacetType.ID).single().name)
      assertEquals("sub-facet", facetManager.getFacetsByType(MockSubFacetType.ID).single().name)
    }

    val mockFacet = facetManager.getFacetsByType(MockFacetType.ID).single()
    assertEquals("mock", mockFacet.name)
    assertTrue(facetManager.getFacetsByType(MockSubFacetType.ID).isEmpty())
    val invalidFacet = InvalidFacetManager.getInstance(myProject).invalidFacets.single()
    assertEquals("sub-facet", invalidFacet.name)
    //suppressed until https://youtrack.jetbrains.com/issue/IDEA-294031 being fixed
    @Suppress("AssertBetweenInconvertibleTypes")
    assertSame(mockFacet, invalidFacet.underlyingFacet)

    registerFacetType(MockSubFacetType(), testRootDisposable)
    assertTrue(InvalidFacetManager.getInstance(myProject).invalidFacets.isEmpty())
    val mockSubFacet = facetManager.getFacetsByType(MockSubFacetType.ID).single()
    assertEquals("sub-facet", mockSubFacet.name)
    //suppressed until https://youtrack.jetbrains.com/issue/IDEA-294031 being fixed
    @Suppress("AssertBetweenInconvertibleTypes")
    assertSame(mockFacet, mockSubFacet.underlyingFacet)
  }

  @Test
  fun `test unload and load facets in two modules`(): Unit = timeoutRunBlocking {
    val secondModule = FacetTestFixture.createEmptyModule(myProject, "second")
    val facetEvents = countFacetEvents()
    runWithRegisteredFacetTypes(MockFacetType()) {
      edtWriteAction {
        for (m in listOf(module, secondModule)) {
          val model = FacetManager.getInstance(m).createModifiableModel()
          model.addFacet(MockFacet(m, "mock", MockFacetConfiguration("${m.name} data")))
          model.commit()
        }
      }
      facetEvents.set(0)
    }

    assertEquals(1, facetEvents.get())
    for (m in listOf(module, secondModule)) {
      assertTrue(FacetManager.getInstance(m).getFacetsByType(MockFacetType.ID).isEmpty())
    }
    assertThat(InvalidFacetManager.getInstance(myProject).invalidFacets.map { it.module }).containsExactlyInAnyOrder(module, secondModule)

    facetEvents.set(0)
    registerFacetType(MockFacetType(), testRootDisposable)
    assertEquals(1, facetEvents.get())
    assertTrue(InvalidFacetManager.getInstance(myProject).invalidFacets.isEmpty())
    for (m in listOf(module, secondModule)) {
      val mockFacet = FacetManager.getInstance(m).getFacetsByType(MockFacetType.ID).single()
      assertEquals("${m.name} data", mockFacet.configuration.data)
    }
  }

  private fun countFacetEvents(): AtomicInteger {
    val counter = AtomicInteger()
    myProject.messageBus.connect(testRootDisposable).subscribe(WorkspaceModelTopics.CHANGED, object : WorkspaceModelChangeListener {
      override fun changed(event: VersionedStorageChange) {
        if (event.getChanges(FacetEntity::class.java).isNotEmpty()) counter.incrementAndGet()
      }
    })
    return counter
  }

  @BeforeEach
  fun setUp() {
    //initialize facet types and register listeners
    FacetTypeRegistry.getInstance().facetTypes
    ProjectLoadingErrorsHeadlessNotifier.setErrorHandler(testRootDisposable, {})
  }

  /**
   * Removes the facets of the test and the module "second", because the tests of the class share the project.
   * The facet types of the test are still registered here, so the facets do not become invalid.
   */
  @AfterEach
  fun tearDown() {
    WriteAction.runAndWait<RuntimeException> {
      val moduleManager = ModuleManager.getInstance(myProject)
      for (m in moduleManager.modules) {
        val model = FacetManager.getInstance(m).createModifiableModel()
        for (facet in model.allFacets) {
          model.removeFacet(facet)
        }
        model.commit()
      }
      for (m in moduleManager.modules) {
        if (m != module) {
          moduleManager.disposeModule(m)
        }
      }
    }
  }
}
