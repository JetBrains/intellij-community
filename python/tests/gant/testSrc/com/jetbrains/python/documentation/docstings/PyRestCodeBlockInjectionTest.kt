// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.documentation.docstings

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.idea.IJIgnore
import com.intellij.idea.TestFor
import com.intellij.lang.Language
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.util.Pair
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.documentation.PyDocumentationSettings
import com.jetbrains.python.documentation.docstrings.DocStringFormat
import com.jetbrains.python.documentation.docstrings.DocStringParser
import com.jetbrains.python.documentation.docstrings.DocStringUtil
import com.jetbrains.python.documentation.doctest.PyDocstringCodeBlockLanguageDialect
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.highlighting.PyHighlighter
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection
import com.jetbrains.python.psi.PyExpressionStatement
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyStringLiteralExpression
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.QuickDocumentation
@Components.Docstrings
@Layers.Functional
class PyRestCodeBlockInjectionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  @IJIgnore(issue = "AT-4013")
  @Test
  fun `test rest code-block highlighting`() {
    py.fixture.configureByText(
      "c.py",
      """
        def spam():
            '''
            Doc.

            .. code-block:: python

               def eggs():
                   if True:
                       print("ok")
            '''
            pass
      """.trimIndent()
    )

    val doc = getDocstringOfFunction("spam") ?: error("Docstring not found")

    val (injected, pyInjectedFile) = timeoutRunBlocking {
      readAction {
        val raw = doc.stringValue
        val fmt = DocStringParser.guessDocStringFormat(raw.trim(), doc)
        assertEquals(DocStringFormat.REST, fmt)

        val ilm = InjectedLanguageManager.getInstance(py.fixture.project)
        @Suppress("UNCHECKED_CAST")
        val injected: List<Pair<PsiElement, *>>? = ilm.getInjectedPsiFiles(doc)
        assertNotNull(injected, "No injected PSI files")
        val pyInjectedFile = injected!!
          .map { it.first }
          .filterIsInstance<PsiFile>()
          .firstOrNull { it.language.`is`(PyDocstringCodeBlockLanguageDialect.getInstance()) }
          ?: error("Python docstring language injection not found")
        injected to pyInjectedFile
      }
    }

    val highlightInfos: List<HighlightInfo> =
      CodeInsightTestFixtureImpl.instantiateAndRun(py.fixture.file, py.fixture.editor, intArrayOf(), true)

    val injectedRanges = injected
      .filter { it.first == pyInjectedFile }
      .mapNotNull { it.second as? com.intellij.openapi.util.TextRange }

    assertTrue(injectedRanges.isNotEmpty(), "Injected ranges are empty")

    val hasInfoInsideInjected = highlightInfos.any { info ->
      val start = info.startOffset
      injectedRanges.any { it.containsOffset(start) }
    }
    assertTrue(hasInfoInsideInjected, "Expected highlighting infos inside injected code-block")

    val containsKeywordInfo = timeoutRunBlocking {
      readAction {
        highlightInfos.any { info ->
          val text = py.fixture.file.text.substring(info.startOffset, info.endOffset.coerceAtMost(py.fixture.file.textLength))
          (text == "def" || text == "if") && injectedRanges.any { it.containsOffset(info.startOffset) }
        }
      }
    }
    assertTrue(containsKeywordInfo, "Expected Python keyword highlighting inside injected code-block")
  }

  @IJIgnore(issue = "AT-4013")
  @Test
  fun `test rest code-block is injected and preserves newlines`() {
    val fileContent = """
          def foo():
              '''
              Doc.

              .. code-block:: python

                 def hello():
                     x = 1

                     print("world")

              More text.
              '''
              pass
        """.trimIndent()

    testCodeBlockInjection("a.py", fileContent, "       def hello():\n           x = 1\n\n           print(\"world\")\n")
  }

  @IJIgnore(issue = "AT-4013")
  @Test
  fun `test extended rest code-block with options is injected and preserves newlines`() {
    val fileContent = """
          def foo():
              '''
              Doc.

              .. code-block:: python
                 :caption: Example Python Code
                 :linenos:
                 :lineno-start: 10
                 :emphasize-lines: 2-3
                 :dedent: 4

                 def hello():
                     x = 1

                     print("world")

              More text.
              '''
              pass
        """.trimIndent()

    testCodeBlockInjection("b.py", fileContent, "       def hello():\n           x = 1\n\n           print(\"world\")\n")
  }

  // PY-84818: a Markdown fenced code block in a docstring should be injected as Python in the source.
  @Test
  fun `test markdown code-block is injected`() {
    val fileContent = """
          def foo():
              '''
              Doc.

              ```py
              def hello():
                  x = 1

                  print("world")
              ```

              More text.
              '''
              pass
        """.trimIndent()

    val injection = singlePythonInjection("md.py", fileContent)
    timeoutRunBlocking {
      readAction {
        assertTrue(injection.text.contains("def hello():") &&
                   injection.text.contains("x = 1") &&
                   injection.text.contains("print(\"world\")"),
                   "Injected text should contain the fenced code, but was:\n'${injection.text}'")
      }
    }
  }

  @Test
  fun `test markdown code-block with python alias is injected`() {
    val fileContent = """
          def foo():
              '''
              ```python3
              def hello(): ...
              ```
              '''
              pass
        """.trimIndent()

    val injection = singlePythonInjection("md3.py", fileContent)
    timeoutRunBlocking {
      readAction {
        assertTrue(injection.text.contains("def hello(): ..."),
                   "Injected text should contain the fenced code, but was:\n'${injection.text}'")
      }
    }
  }

  // PY-84818: a docstring may put its summary on the same physical line as the opening quotes, so the first
  // content line has no indentation. String.trimIndent() would then see a common indent of 0 and leave the
  // fence indented (hence unrecognized); the PEP 257 dedent ignores the first line and handles this style.
  @Test
  fun `test markdown code-block after a summary line is injected`() {
    val fileContent = """
          def foo():
              '''Summary line.

              ```py
              def hello(): ...
              ```
              '''
              pass
        """.trimIndent()

    val injection = singlePythonInjection("summary.py", fileContent)
    timeoutRunBlocking {
      readAction {
        assertTrue(injection.text.contains("def hello(): ..."),
                   "Injected text should contain the fenced code, but was:\n'${injection.text}'")
      }
    }
  }

  @Test
  fun `test markdown code-block with non-python language is not injected as python`() {
    val fileContent = """
          def foo():
              '''
              ```js
              const x = 1;
              ```
              '''
              pass
        """.trimIndent()

    py.fixture.configureByText("nonpy.py", fileContent)
    val doc = getDocstringOfFunction("foo") ?: error("Docstring not found")
    timeoutRunBlocking {
      readAction {
        val ilm = InjectedLanguageManager.getInstance(py.fixture.project)
        val pyInjections = (ilm.getInjectedPsiFiles(doc) ?: emptyList())
          .mapNotNull { it.first as? PsiFile }
          .filter { it.language.`is`(PyDocstringCodeBlockLanguageDialect.getInstance()) }
        assertTrue(pyInjections.isEmpty(), "Non-Python fence must not be injected as Python, but found: " +
                   pyInjections.joinToString("\n---\n") { "'${it.text}'" })
      }
    }
  }

  @Test
  fun `test inspections are disabled for markdown code block`() {
    py.fixture.enableInspections(PyUnresolvedReferencesInspection::class.java)
    py.fixture.configureByText("a.py", """
        def foo():
            '''
            ```py
            completely_unresolved_name
            ```
            '''
            pass
    """.trimIndent())
    py.fixture.checkHighlighting(false, false, false) // no warnings expected
  }

  @TestFor(issues = ["PY-84818"])
  @Test
  fun `test large markdown code-block is injected without freezing`() {
    val text = buildString {
      append("""
        def foo():
            '''
            ```py
        
        """.trimIndent())
      repeat(10_000) {
        append("    value_").append(it).append(" = ").append(it).append('\n')
      }
      append("""
        |    ```
        |    '''
        |    pass
        """.trimMargin())
    }

    py.fixture.configureByText("big.py", text)
    val doc = getDocstringOfFunction("foo") ?: error("Docstring not found")
    timeoutRunBlocking {
      readAction {
        val ilm = InjectedLanguageManager.getInstance(py.fixture.project)

        val (injected, duration) = measureTimedValue {
          ilm.getInjectedPsiFiles(doc) ?: error("No injected PSI files found")
        }

        val pyInjections = injected
          .mapNotNull { it.first as? PsiFile }
          .filter { it.language.`is`(PyDocstringCodeBlockLanguageDialect.getInstance()) }
        assertTrue(pyInjections.isNotEmpty(), "Expected the 10K-line fenced code to be injected as Python")
        assertTrue(pyInjections.any { it.text.contains("value_9999 = 9999") },
                   "Injection should span the whole fence, down to the last line")
        // Coarse upper bound: a regression to super-linear scanning would blow far past this on 10K lines.
        assertTrue(duration < 1.seconds,
                   "Injecting a 10K-line Markdown fence took ${duration.inWholeMilliseconds}ms")
      }
    }
  }

  private fun singlePythonInjection(fileName: String, fileContent: String): PsiFile {
    py.fixture.configureByText(fileName, fileContent)
    val doc = getDocstringOfFunction("foo") ?: error("Docstring not found")
    return timeoutRunBlocking {
      readAction {
        val ilm = InjectedLanguageManager.getInstance(py.fixture.project)
        val injected = ilm.getInjectedPsiFiles(doc) ?: error("No injected PSI files found")
        val pyInjections = injected
          .mapNotNull { it.first as? PsiFile }
          .filter { it.language.`is`(PyDocstringCodeBlockLanguageDialect.getInstance()) }
        assertTrue(pyInjections.isNotEmpty(), "Expected a Python injection from the Markdown fence")
        pyInjections.first()
      }
    }
  }

  private fun testCodeBlockInjection(
    fileName: String,
    fileContent: String,
    expectedInjectedText: String,
    language: Language = PyDocstringCodeBlockLanguageDialect.getInstance(),
  ) {
    py.fixture.configureByText(fileName, fileContent)

    val doc = getDocstringOfFunction("foo") ?: error("Docstring not found")
    timeoutRunBlocking {
      readAction {
        val fmt = DocStringParser.guessDocStringFormat(doc.stringValue.trim(), doc)
        assertEquals(DocStringFormat.REST, fmt, "Docstring format should be detected as reST")

        val ilm = InjectedLanguageManager.getInstance(py.fixture.project)
        val injected = ilm.getInjectedPsiFiles(doc) ?: error("No injected PSI files found")
        assertTrue(injected.isNotEmpty(), "Expected at least one injected PSI file")

        val codeBlockInjections = injected
          .mapNotNull { it.first as? PsiFile }
          .filter { it.language.`is`(language) }

        assertTrue(codeBlockInjections.isNotEmpty(), "Expected at least one injection from code-block")

        val matchingInjection = codeBlockInjections.firstOrNull { it.text == expectedInjectedText }
        assertNotNull(
          matchingInjection,
          "Expected to find the injection with text:\n'$expectedInjectedText'\n\nBut found:\n${codeBlockInjections.joinToString("\n---\n") { "'${it.text}'" }}"
        )
      }
    }
  }

  private fun getDocstringOfFunction(functionName: String): PyStringLiteralExpression? = timeoutRunBlocking {
    readAction {
      val pyFile = py.fixture.file as? PyFile ?: return@readAction null
      val fn: PyFunction = pyFile.topLevelFunctions.firstOrNull { it.name == functionName } ?: return@readAction null

      DocStringUtil.findDocStringExpression(fn)?.let { return@readAction it }

      val firstStmt = fn.statementList.statements.firstOrNull()
      if (firstStmt is PyExpressionStatement) {
        val expr = firstStmt.expression
        if (expr is PyStringLiteralExpression) return@readAction expr
      }
      null
    }
  }

  @Test
  fun `test inspections are disabled for code block`() {
    py.fixture.enableInspections(PyUnresolvedReferencesInspection::class.java)
    py.fixture.configureByText("a.py", """
        def foo():
            '''
            .. code-block:: python

                completely_unresolved_name
            '''
            pass
    """.trimIndent())
    py.fixture.checkHighlighting(false, false, false) // no warnings expected
  }

  @Test
  fun `test inspections are enabled for doctest`() {
    py.fixture.enableInspections(PyUnresolvedReferencesInspection::class.java)
    py.fixture.configureByText("a.py", """
        def foo():
            '''
            >>> <warning descr="Unresolved reference 'completely_unresolved_name'">completely_unresolved_name</warning>
            '''
            pass
    """.trimIndent())
    py.fixture.checkHighlighting(true, false, true)
  }

  @TestFor(issues = ["PY-91625"])
  @Test
  fun `test inspections are enabled for code block when the setting is on`() {
    py.fixture.enableInspections(PyUnresolvedReferencesInspection::class.java)
    runWithInspectDocstrings {
      py.fixture.configureByText("a.py", """
          def foo():
              '''
              .. code-block:: python

                  <warning descr="Unresolved reference 'completely_unresolved_name'">completely_unresolved_name</warning>
              '''
              pass
      """.trimIndent())
      py.fixture.checkHighlighting(true, false, true)
    }
  }

  @TestFor(issues = ["PY-91625"])
  @Test
  fun `test inspections are enabled for markdown code block when the setting is on`() {
    py.fixture.enableInspections(PyUnresolvedReferencesInspection::class.java)
    runWithInspectDocstrings {
      py.fixture.configureByText("a.py", """
          def foo():
              '''
              ```py
              <warning descr="Unresolved reference 'completely_unresolved_name'">completely_unresolved_name</warning>
              ```
              '''
              pass
      """.trimIndent())
      py.fixture.checkHighlighting(true, false, true)
    }
  }

  private fun runWithInspectDocstrings(runnable: () -> Unit) {
    val settings = PyDocumentationSettings.getInstance(py.fixture.module)
    val old = settings.isInspectDocstring
    settings.isInspectDocstring = true
    try {
      runnable()
    }
    finally {
      settings.isInspectDocstring = old
    }
  }

  @TestFor(issues = ["PY-91625"])
  @Test
  fun `test code block keeps its highlighting when the setting is off`() {
    py.fixture.configureByText("a.py", """
        def foo():
            '''
            .. code-block:: python

                print("ok")
            '''
            pass
    """.trimIndent())

    val infos = CodeInsightTestFixtureImpl.instantiateAndRun(py.fixture.file, py.fixture.editor, intArrayOf(), true)

    assertTrue(infos.any { it.description == PyHighlighter.PY_BUILTIN_NAME.externalName },
               "Expected the builtin 'print' to stay highlighted inside the code block")
  }

  @TestFor(issues = ["PY-91625"])
  @Test
  fun `test code block reports no structural problem`() {
    val text = """
        def foo():
            '''
            .. code-block:: python

                return value
                break
            '''
            pass
    """.trimIndent()

    py.fixture.configureByText("off.py", text)
    py.fixture.checkHighlighting(true, false, true)

    runWithInspectDocstrings {
      py.fixture.configureByText("on.py", text)
      py.fixture.checkHighlighting(true, false, true)
    }
  }

  @TestFor(issues = ["PY-91625"])
  @Test
  fun `test code block resolves a sibling top-level function from the host file`() {
    py.fixture.enableInspections(PyUnresolvedReferencesInspection::class.java)
    runWithInspectDocstrings {
      py.fixture.configureByText("sibling.py", """
          def helper():
              return 42


          def foo():
              '''
              .. code-block:: python

                  helper()
              '''
              pass
      """.trimIndent())
      py.fixture.checkHighlighting(true, false, true)

      val ilm = InjectedLanguageManager.getInstance(py.fixture.project)
      val doc = getDocstringOfFunction("foo") ?: error("Docstring not found")
      timeoutRunBlocking {
        readAction {
          val injection = ilm.getInjectedPsiFiles(doc)
            ?.map { it.first }
            ?.filterIsInstance<PsiFile>()
            ?.firstOrNull { it.language.`is`(PyDocstringCodeBlockLanguageDialect.getInstance()) }
            ?: error("Code-block injection not found")

          val callOffset = injection.text.indexOf("helper")
          val reference = injection.findReferenceAt(callOffset) ?: error("No reference to 'helper' in the code block")
          val hostFile = py.fixture.file as PyFile
          val helper = hostFile.topLevelFunctions.firstOrNull { it.name == "helper" } ?: error("'helper' not found in the host file")
          assertEquals(helper, reference.resolve())
        }
      }
    }
  }
}