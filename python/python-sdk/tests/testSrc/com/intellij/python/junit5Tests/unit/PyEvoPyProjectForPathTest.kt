// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit

import com.intellij.python.sdk.common.evolution.EvoPyProjectDto
import com.intellij.python.sdk.common.evolution.EvoPyStructureDto
import com.intellij.python.sdk.frontend.evolution.pyProjectForFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Guards `pyProjectForFile`, the rule the interpreter widget resolves "open file -> `PyProject`" by where there is no
 * module model to ask. Until PY-94235 the rule lived inline in the widget and no test could reach it.
 */
class PyEvoPyProjectForPathTest {
  private fun pyProjectForPath(
    dtos: List<EvoPyProjectDto>,
    path: String?,
    otherModuleRoots: List<String> = emptyList(),
    excludedRoots: List<String> = emptyList(),
  ): EvoPyProjectDto? = pyProjectForFile(EvoPyStructureDto(dtos, otherModuleRoots, excludedRoots), path)

  private fun dto(key: String, vararg contentRoots: String, isMain: Boolean = false): EvoPyProjectDto =
    EvoPyProjectDto(key = key, name = key.substringAfterLast('/'), isMain = isMain, contentRoots = contentRoots.toList())

  /** The monorepo of the report: a root that is no Python project, a uv member, and a member of that member. */
  private val root = dto("/home/me/mono", "/home/me/mono", isMain = true)
  private val uv = dto("/home/me/mono/uv", "/home/me/mono/uv")
  private val subuv = dto("/home/me/mono/uv/subuv1", "/home/me/mono/uv/subuv1")
  private val all = listOf(root, uv, subuv)

  @Test
  @DisplayName("a file in a member resolves to that member, not to the project root")
  fun fileInMember() {
    assertEquals(uv, pyProjectForPath(all, "/home/me/mono/uv/main.py"))
  }

  @Test
  @DisplayName("a nested project wins over the one it sits in: the longest root matches")
  fun nestedWins() {
    assertEquals(subuv, pyProjectForPath(all, "/home/me/mono/uv/subuv1/src/app.py"))
  }

  @Test
  @DisplayName("a file at a content root resolves to its project")
  fun fileAtRoot() {
    assertEquals(uv, pyProjectForPath(all, "/home/me/mono/uv"))
  }

  @Test
  @DisplayName("a path order independent of the order the backend sent the projects in")
  fun orderIndependent() {
    assertEquals(subuv, pyProjectForPath(all.reversed(), "/home/me/mono/uv/subuv1/src/app.py"))
  }

  @Test
  @DisplayName("matching is on whole segments: a sibling whose name starts with a root's name is not held by it")
  fun segmentBoundary() {
    assertEquals(root, pyProjectForPath(all, "/home/me/mono/uvtools/main.py"))
  }

  @Test
  @DisplayName("a second content root of a module answers for that module too")
  fun secondContentRoot() {
    val withTests = dto("/home/me/mono/uv", "/home/me/mono/uv", "/home/me/tests")
    assertEquals(withTests, pyProjectForPath(listOf(root, withTests), "/home/me/tests/test_app.py"))
  }

  @Test
  @DisplayName("a backend that states no content roots still answers by its key")
  fun keyAloneMatches() {
    val keyOnly = dto("/home/me/mono/uv")
    assertEquals(keyOnly, pyProjectForPath(listOf(keyOnly), "/home/me/mono/uv/main.py"))
  }

  @Test
  @DisplayName("a file in no module gets the main project")
  fun outsideEveryRoot() {
    assertEquals(root, pyProjectForPath(all, "/home/me/elsewhere/scratch.py"))
  }

  @Test
  @DisplayName("no open file gets the main project")
  fun noFile() {
    assertEquals(root, pyProjectForPath(all, null))
  }

  @Test
  @DisplayName("a file in no module of a project without a main project gets nothing")
  fun outsideEveryRootWithoutMain() {
    assertNull(pyProjectForPath(listOf(uv), "/home/me/elsewhere/scratch.py"))
  }

  @Test
  @DisplayName("a file in a module without a PyProject gets nothing, as the backend gives it (PY-90174)")
  fun fileInJavaModule() {
    assertNull(pyProjectForPath(all, "/home/me/mono/java/src/Main.java", otherModuleRoots = listOf("/home/me/mono/java")))
  }

  @Test
  @DisplayName("a Python project nested in a Java module wins for its own files")
  fun pythonInsideJava() {
    val nested = dto("/home/me/java/py", "/home/me/java/py")
    assertEquals(nested, pyProjectForPath(listOf(root, nested), "/home/me/java/py/app.py", otherModuleRoots = listOf("/home/me/java")))
  }

  @Test
  @DisplayName("a file in an excluded root of a member is in no module, so it gets the main project")
  fun excludedInMember() {
    assertEquals(root, pyProjectForPath(all, "/home/me/mono/uv/.venv/lib/site.py", excludedRoots = listOf("/home/me/mono/uv/.venv")))
  }

  @Test
  @DisplayName("a file in an excluded root of a Java module gets the main project")
  fun excludedInJava() {
    assertEquals(root, pyProjectForPath(all, "/home/me/mono/java/build/gen.py",
                                        otherModuleRoots = listOf("/home/me/mono/java"), excludedRoots = listOf("/home/me/mono/java/build")))
  }

  @Test
  @DisplayName("a content root nested in an excluded root belongs to its module")
  fun moduleInsideExcluded() {
    val nested = dto("/home/me/mono/out/py", "/home/me/mono/out/py")
    assertEquals(nested, pyProjectForPath(all + nested, "/home/me/mono/out/py/app.py", excludedRoots = listOf("/home/me/mono/out")))
  }

  @Test
  @DisplayName("a source root inside an excluded root belongs to its module")
  fun sourceRootInsideExcluded() {
    val member = dto("/home/me/mono/uv", "/home/me/mono/uv", "/home/me/mono/uv/out/generated")
    assertEquals(member, pyProjectForPath(listOf(root, member), "/home/me/mono/uv/out/generated/a.py",
                                          excludedRoots = listOf("/home/me/mono/uv/out")))
  }

  @Test
  @DisplayName("a Java module nested in a Python project wins for its own files")
  fun javaInsidePython() {
    assertNull(pyProjectForPath(all, "/home/me/mono/uv/java/Main.java", otherModuleRoots = listOf("/home/me/mono/uv/java")))
  }
}
