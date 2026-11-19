// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight.typing

import com.intellij.idea.TestFor
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.QualifiedName
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyDocStringOwner
import com.jetbrains.python.pyi.PyiFileType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.nio.file.Files
import kotlin.io.path.extension
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.readText
import kotlin.streams.asSequence

@Subsystems.CodeInsight
@Layers.Functional
@TestFor(issues = ["PY-83660"])
class PyTypeShedTest : PyCodeInsightTestCase() {

  @Test
  fun `stdlib has the VERSIONS file`() {
    val versions = findTypeshedFile("stdlib/VERSIONS")
    assertThat(versions.isDirectory).describedAs("stdlib/VERSIONS is a directory").isFalse()
  }

  @Test
  fun `stdlib has the python 2 directory`() {
    val python2 = findTypeshedFile("stdlib/@python2")
    assertThat(python2.isDirectory).describedAs("stdlib/@python2 is not a directory").isTrue()
  }

  @Test
  fun `typeshed has the third-party stubs directory`() {
    val stubs = findTypeshedFile("stubs")
    assertThat(stubs.isDirectory).describedAs("stubs is not a directory").isTrue()
  }

  @Test
  fun `every line in VERSIONS gives an entry`() {
    assertEveryVersionsLineGivesEntry("stdlib/VERSIONS")
  }

  @Test
  fun `every line in the python 2 VERSIONS gives an entry`() {
    assertEveryVersionsLineGivesEntry("stdlib/@python2/VERSIONS")
  }

  @Test
  fun `stdlib module names hold the modules and packages of the language level`() {
    val names = PyTypeShed.findStdlibModuleNames(LanguageLevel.PYTHON310)
    assertThat(names).contains("builtins", "math", "_socket", "collections")
    assertThat(names).doesNotContain("tomllib", "VERSIONS", "@python2", "@tests")
  }

  @Test
  fun `stdlib module names hold a module from its first language level`() {
    assertThat(PyTypeShed.findStdlibModuleNames(LanguageLevel.PYTHON311)).contains("tomllib")
  }

  @Test
  @TestFor(issues = ["PY-62799"])
  fun `python 2 stdlib module names hold the python 2 stubs and the shared stubs of python 2`() {
    val names = PyTypeShed.findStdlibModuleNames(LanguageLevel.PYTHON27)
    assertThat(names).contains("__builtin__", "typing", "optparse", "distutils", "wsgiref")
    assertThat(names).doesNotContain("queue", "asyncio", "_collections_abc", "VERSIONS", "@python2")
  }

  @Test
  @TestFor(issues = ["PY-62799"])
  fun `python 2 may search a shared stub by the python 2 VERSIONS`() {
    val [python2Root, stdlibRoot] = PyTypeShed.findStdlibRootsForLanguageLevel(LanguageLevel.PYTHON27)
    fun maySearch(name: String, root: VirtualFile) =
      PyTypeShed.maySearchForStubInRoot(QualifiedName.fromDottedString(name), root, LanguageLevel.PYTHON27)

    assertThat(maySearch("typing", python2Root)).isTrue()
    assertThat(maySearch("optparse", stdlibRoot)).isTrue()
    assertThat(maySearch("distutils.command.bdist_msi", stdlibRoot)).isTrue()
    assertThat(maySearch("typing", stdlibRoot)).isFalse()
    assertThat(maySearch("_collections_abc", stdlibRoot)).isFalse()
  }

  @Test
  @TestFor(issues = ["PY-62799"])
  fun `python 2 may search every python 2 stub regardless of the python 2 VERSIONS`() {
    val python2Root = PyTypeShed.findStdlibRootsForLanguageLevel(LanguageLevel.PYTHON27).first()
    fun maySearch(name: String) =
      PyTypeShed.maySearchForStubInRoot(QualifiedName.fromDottedString(name), python2Root, LanguageLevel.PYTHON27)

    // The @python2/VERSIONS does not list `__builtin__` and `StringIO`
    assertThat(maySearch("__builtin__")).isTrue()
    assertThat(maySearch("StringIO")).isTrue()
    // The @python2/VERSIONS gives only python 3 ranges to `typing`, `builtins` and `wsgiref.types`
    assertThat(maySearch("typing")).isTrue()
    assertThat(maySearch("builtins")).isTrue()
    assertThat(maySearch("wsgiref.types")).isTrue()
  }

  @Test
  @TestFor(issues = ["PY-94383"])
  fun `stdlib docstrings are indented to the body of their definition`() {
    val stdlib = PyTypeShed.directory!!.toNioPath().resolve("stdlib")
    val stubs = Files.walk(stdlib).use { paths -> paths.asSequence().filter { it.extension == "pyi" }.sorted().toList() }
    val misindented = stubs.flatMap { path ->
      val text = path.readText()
      runReadAction {
        val file = PsiFileFactory.getInstance(myFixture.project).createFileFromText(path.fileName.toString(), PyiFileType.INSTANCE, text)
        PsiTreeUtil.findChildrenOfType(file, PyDocStringOwner::class.java).mapNotNull { owner ->
          val docstring = owner.docStringExpression ?: return@mapNotNull null
          // black does not indent a docstring with a backslash at a line end, such as the one of smtplib.SMTP.sendmail
          if (LINE_END_BACKSLASH.containsMatchIn(docstring.text)) return@mapNotNull null
          val start = docstring.textRange.startOffset
          val indent = text.substring(StringUtil.lastIndexOf(text, '\n', 0, start) + 1, start)
          val continuationLines = docstring.text.lines().drop(1).filter { it.isNotBlank() }
          if (continuationLines.all { it.startsWith(indent) }) null
          else "${stdlib.relativize(path).invariantSeparatorsPathString}:${StringUtil.offsetToLineNumber(text, start) + 1}"
        }
      }
    }
    assertThat(misindented.take(20))
      .describedAs("${misindented.size} docstrings have a line that starts left of the docstring")
      .isEmpty()
  }

  private fun assertEveryVersionsLineGivesEntry(relativePath: String) {
    val versions = findTypeshedFile(relativePath)
    val lineCount = VfsUtilCore.loadText(versions).lineSequence().count { it.substringBefore('#').isNotBlank() }
    assertThat(PyTypeShed.parseStdlibVersions(versions)).describedAs("Lines in $relativePath without an entry").hasSize(lineCount)
  }

  private fun findTypeshedFile(relativePath: String): VirtualFile {
    val typeshed = PyTypeShed.directory ?: fail("The bundled typeshed is not found")
    return typeshed.findFileByRelativePath(relativePath) ?: fail("The bundled typeshed has no $relativePath")
  }

  private companion object {
    val LINE_END_BACKSLASH = Regex("""\\\s*\n""")
  }
}
