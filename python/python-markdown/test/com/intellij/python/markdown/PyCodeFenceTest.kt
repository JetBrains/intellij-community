package com.intellij.python.markdown

import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.application.ReadAction
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.inspections.PyTypeCheckerInspection
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Tests for [PyCodeFenceLanguageProvider].
 */
@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
class PyCodeFenceTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  @Test
  fun testPythonInjected() {
    py.fixture.configureByText("a.md", """
      ```python
      foo = 1
      f<caret>

      ```
    """.trimIndent())
    py.fixture.completeBasic()
    assertThat(lookupStrings).contains("foo")
  }

  @Test
  fun testPyInjected() {
    py.fixture.configureByText("a.md", """
      ```py
      foo = 1
      f<caret>

      ```
    """.trimIndent())
    py.fixture.completeBasic()
    assertThat(lookupStrings).contains("foo")
  }

  @Test
  fun testPyConInjected() {
    py.fixture.configureByText("a.md", """
      ```pycon
      >>> foo = 1
      >>> f<caret>

      ```
    """.trimIndent())
    py.fixture.completeBasic()
    assertThat(lookupStrings).contains("foo")
  }

  @Test
  fun testPyConNoCompletionForUndefinedName() {
    py.fixture.configureByText("a.md", """
      ```pycon
      >>> print(foo)
      >>> f<caret>

      ```
    """.trimIndent())
    py.fixture.completeBasic()
    assertThat(lookupStrings).doesNotContain("foo")
  }

  @Test
  fun testPythonReplInjected() {
    py.fixture.configureByText("a.md", """
      ```python-repl
      >>> foo = 1
      >>> f<caret>

      ```
    """.trimIndent())
    py.fixture.completeBasic()
    assertThat(lookupStrings).contains("foo")
  }

  @Test
  fun testPyConTypeEnter() {
    py.fixture.configureByText("a.md", """
      ```pycon
      >>> "Hello, World!"<caret>
      'Hello, World!'

      ```
    """.trimIndent())
    py.fixture.type("\n")
    py.fixture.checkResult("""
      ```pycon
      >>> "Hello, World!"
      <caret>
      'Hello, World!'

      ```
    """.trimIndent())
  }

  @Test
  fun testPyConReformat() {
    py.fixture.configureByText("a.md", """
      ```pycon
      >>> 1
      >>> 2
      
      ```
    """.trimIndent())
    py.reformatFile()
    py.fixture.checkResult("""
      ```pycon
      >>> 1
      >>> 2
      
      ```
    """.trimIndent())
  }

  @Test
  fun testReformatPreservesLineContinuationBackslash() {
    assertReformatPreservesLineContinuationBackslash("")
  }

  /**
   * The formatter applies more than 10,000 changes in parts, and each part moves the offsets of the next changes.
   * Two spaces after `#` make one change in each heading.
   */
  @Test
  fun testBulkReformatPreservesLineContinuationBackslash() {
    assertReformatPreservesLineContinuationBackslash("#  Heading\n\n".repeat(10_005))
  }

  private fun assertReformatPreservesLineContinuationBackslash(prefix: String) {
    val text = prefix + """
      ```python
      def main(very_long_parameter):
          return very_long_parameter \
                 + very_long_parameter
      ```
    """.trimIndent()
    py.fixture.configureByText("a.md", text)
    // The formatter takes the injection from the cache. In the IDE, the highlighting fills the cache.
    ReadAction.runBlocking<RuntimeException> {
      InjectedLanguageManager.getInstance(py.fixture.project).findInjectedElementAt(py.fixture.file, text.indexOf("def main"))
    }

    py.reformatFile()

    assertThat(py.fixture.file.text).endsWith("""
      ```python
      def main(very_long_parameter):
          return very_long_parameter \
              + very_long_parameter
      ```
    """.trimIndent())
  }

  @Test
  fun testDoctestInjected() {
    py.fixture.configureByText("a.md", """
      ```doctest
      foo = 1
      f<caret>

      ```
    """.trimIndent())
    py.fixture.completeBasic()
    assertThat(lookupStrings).contains("foo")
  }

  @Test
  fun testDefaultPythonDialectsInCompletion() {
    py.fixture.configureByText("a.md", """
      ```<caret>
      foo = 1
      f

      ```
    """.trimIndent())
    py.fixture.completeBasic()
    assertThat(lookupStrings).contains("doctest", "python", "pycon")
  }

  //PY-40313
  @Test
  fun testStringsAndBytesResolvedCorrectlyInPythonFragment() {
    py.fixture.configureByText("a.md", """
    ```python
    def expect_str(s:str):
        pass
    
    def expect_bytes(b:bytes):
        pass
    
    # Should not warn
    expect_str("abc")
    
    # Should warn
    expect_bytes(<warning descr="Expected type 'bytes', got 'Literal[\"abc\"]' instead">"abc"</warning>)
    ```
    """.trimIndent())
    py.fixture.enableInspections(PyTypeCheckerInspection::class.java)
    py.fixture.checkHighlighting(true, false, true)
    py.assertSdkRootsNotParsed(py.fixture.file)
  }

  private val lookupStrings: List<String>
    get() = py.fixture.lookupElementStrings ?: emptyList()
}
