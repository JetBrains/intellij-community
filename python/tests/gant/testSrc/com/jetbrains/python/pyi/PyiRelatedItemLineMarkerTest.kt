// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.pyi

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.impl.LineMarkersPass.getDisplayedLineMarkers
import com.intellij.idea.TestFor
import com.intellij.openapi.application.readAction
import com.intellij.psi.util.descendantsOfType
import com.intellij.psi.util.parentOfType
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.psi.PyQualifiedNameOwner
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/pyi/lineMarkers")
@Subsystems.CodeInsight
@Components.Stubs
@Layers.Functional
class PyiRelatedItemLineMarkerTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/pyi/lineMarkers")

  @Test
  fun testOverloadsAndImplementationInPyFile() {
    assertNoMarker("baz", false)
  }

  // runtime -> stub

  @Test
  fun testNoSimilarClassForRuntimeMethod() {
    assertNoMarker("method", false)
  }

  @Test
  fun testNoSimilarForRuntimeMethod() {
    assertNoMarker("method", false)
  }

  @Test
  fun testSimilarForRuntimeMethod() {
    assertMarker("method", false)
  }

  @Test
  fun testAnotherTypeSimilarForRuntimeMethod() {
    assertMarker("method", false)
  }

  @Test
  fun testNoSimilarModuleForRuntimeFunction() {
    assertNoMarker("function", false)
  }

  @Test
  fun testNoSimilarForRuntimeFunction() {
    assertNoMarker("function", false)
  }

  @Test
  fun testSimilarForRuntimeFunction() {
    assertMarker("function", false)
  }

  @Test
  fun testAnotherTypeSimilarForRuntimeFunction() {
    assertMarker("function", false)
  }

  @Test
  fun testToStubPackage() {
    py.fixture.copyDirectoryToProject(py.getTestName(false), "")
    py.fixture.configureByFile("pkg/foo.py")

    val markers = getMarkersInCurrentFile ("bar")

    assertEquals("Has stub item in foo.pyi", timeoutRunBlocking { readAction { markers.singleOrNull()?.lineMarkerTooltip } })
  }

  // stub -> runtime

  @Test
  fun testNoSimilarClassForMethodStub() {
    assertNoMarker("bar", true)
  }

  @Test
  fun testNoSimilarForMethodStub() {
    assertNoMarker("bar", true)
  }

  @Test
  fun testSimilarForMethodStub() {
    assertMarker("bar", true)
  }

  @Test
  fun testAnotherTypeSimilarForMethodStub() {
    assertMarker("bar", true)
  }

  @Test
  fun testNoSimilarModuleForFunctionStub() {
    assertNoMarker("foo", true)
  }

  @Test
  fun testNoSimilarForFunctionStub() {
    assertNoMarker("foo", true)
  }

  @Test
  fun testSimilarForFunctionStub() {
    assertMarker("foo", true)
  }

  @Test
  fun testAnotherTypeSimilarForFunctionStub() {
    assertMarker("foo", true)
  }

  @Test
  fun testFromStubPackage() {
    py.fixture.copyDirectoryToProject(py.getTestName(false), "")
    py.fixture.configureByFile("pkg-stubs/foo.pyi")

    val markers = getMarkersInCurrentFile ("bar")

    assertEquals("Stub for item in foo.py", timeoutRunBlocking { readAction { markers.singleOrNull()?.lineMarkerTooltip } })
  }

  // `__all__` names the subpackage, so the name resolves to the package directory, which has no containing file.
  @TestFor(issues = ["PY-92908"])
  @Test
  fun testNoMarkerForStubOfSubpackageInDunderAll() {
    py.fixture.addFileToProject("pkg/__init__.py", "__all__ = ['sub']")
    py.fixture.addFileToProject("pkg/sub/__init__.py", "")
    py.fixture.addFileToProject("pkg/__init__.pyi", "sub: int")
    py.fixture.configureFromTempProjectFile("pkg/__init__.pyi")

    assertThat(getMarkersInCurrentFile("sub")).isEmpty()
  }

  // PY-38169
  @Test
  fun testNavigationToCollectionNotTyping() {
    // ensure that `typing.Mapping` links to the definition in `_collections_abc.py`
    py.runWithAdditionalFileInLibDir("_collections_abc.py", "class Mapping: ...") {
      py.fixture.copyDirectoryToProject(py.getTestName(false), "")
      py.fixture.configureByFile("typing.pyi")
      val markers = getMarkersInCurrentFile("Mapping")
      assertThat(timeoutRunBlocking { readAction { markers.map { it.lineMarkerTooltip } } }).contains("Stub for item in _collections_abc.py")
    }
  }

  private fun assertMarker(elementName: String, pyi: Boolean) {
    val expectedTooltip = if (pyi) "Stub for item in b.py" else "Has stub item in a.pyi"
    val markers = getMarkers(elementName, pyi)
    assertEquals(expectedTooltip, timeoutRunBlocking { readAction { markers.singleOrNull()?.lineMarkerTooltip } })
  }

  private fun assertNoMarker(elementName: String, pyi: Boolean) {
    assertThat(getMarkers(elementName, pyi)).isEmpty()
  }

  private fun getMarkers(elementName: String, pyi: Boolean): List<LineMarkerInfo<*>> {
    py.fixture.copyDirectoryToProject(py.getTestName(false), "")
    py.fixture.configureByFile(if (pyi) "b.pyi" else "a.py")
    return getMarkersInCurrentFile(elementName)
  }

  private fun getMarkersInCurrentFile(elementName: String): List<LineMarkerInfo<*>> {
    val definitions = timeoutRunBlocking {
      readAction {
        py.fixture.file.descendantsOfType<PyQualifiedNameOwner>()
          .filter { it.name == elementName }
          .toList()
      }
    }
    assertThat(definitions).isNotEmpty()

    py.fixture.doHighlighting()

    val result = timeoutRunBlocking {
      readAction {
        getDisplayedLineMarkers(py.fixture.editor.document, py.fixture.project)
          .filter { it.element?.parentOfType<PyQualifiedNameOwner>()?.name == elementName }
      }
    }

    py.assertProjectFilesNotParsed(py.fixture.file)
    py.assertSdkRootsNotParsed(py.fixture.file)

    return result
  }
}
