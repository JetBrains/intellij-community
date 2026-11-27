// Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.packaging

import com.intellij.python.requirements.PyPackageVersion
import com.intellij.python.requirements.PyPackageVersionComparator
import com.intellij.python.requirements.PyPackageVersionNormalizer
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import one.util.streamex.StreamEx
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.PackagingRequirements
@Layers.Functional
class PyPackageVersionComparatorTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  @Test
  fun testEpoch() {
    check(normalize("0!1.2.3"),
          normalize("0!1.2.3"),
          normalize("1!1.2.3"))
  }

  @Test
  fun testSameLengthRelease() {
    check(normalize("1.2"),
          normalize("1.2"),
          normalize("1.3"))

    check(normalize("1.2.3"),
          normalize("1.2.3"),
          normalize("1.2.4"))
  }

  @Test
  fun testDifferentLengthRelease() {
    check(normalize("1.2"),
          normalize("1.2.0"),
          normalize("1.2.1"))

    check(normalize("1.2.3"),
          normalize("1.2.3.0"),
          normalize("1.2.3.1"))
  }

  @Test
  fun testPost() {
    check(normalize("1.2.post1"),
          normalize("1.2.post1"),
          normalize("1.2.post2"))
  }

  @Test
  fun testPre() {
    check(normalize("1.2a1"),
          normalize("1.2a1"),
          normalize("1.2a2"))

    check(normalize("1.2a2"),
          normalize("1.2a2"),
          normalize("1.2a10"))
  }

  @Test
  fun testDev() {
    check(normalize("1.2.dev1"),
          normalize("1.2.dev1"),
          normalize("1.2.dev2"))
  }

  @Test
  fun testLocal() {
    check(normalize("1.2+abc"),
          normalize("1.2+abc"),
          normalize("1.2+def"))
  }

  @Test
  fun testSameReleaseOrder() {
    checkOrder(
      listOf(
        normalize("1.0.dev1"),
        normalize("1.0.a1.dev1"),
        normalize("1.0.a1"),
        normalize("1.0.a1.post1"),
        normalize("1.0.b1.dev1"),
        normalize("1.0.b1"),
        normalize("1.0.b1.post1"),
        normalize("1.0.c1.dev1"),
        normalize("1.0.c1"),
        normalize("1.0.c1.post1"),
        normalize("1.0"),
        normalize("1.0.post1.dev1"),
        normalize("1.0.post1")
      )
    )
  }

  @Test
  fun testDifferentReleaseOrder() {
    checkOrder(
      listOf(
        normalize("1.0.dev1"),
        normalize("1.0.a1.dev1"),
        normalize("1.0.a1"),
        normalize("1.0.a1.post1"),
        normalize("1.0.b1.dev1"),
        normalize("1.0.b1"),
        normalize("1.0.b1.post1"),
        normalize("1.0.c1.dev1"),
        normalize("1.0.c1"),
        normalize("1.0.c1.post1"),
        normalize("1.0"),
        normalize("1.0.post1.dev1"),
        normalize("1.0.post1"),

        normalize("2.0.dev1"),
        normalize("2.0.a1.dev1"),
        normalize("2.0.a1"),
        normalize("2.0.a1.post1"),
        normalize("2.0.b1.dev1"),
        normalize("2.0.b1"),
        normalize("2.0.b1.post1"),
        normalize("2.0.c1.dev1"),
        normalize("2.0.c1"),
        normalize("2.0.c1.post1"),
        normalize("2.0"),
        normalize("2.0.post1.dev1"),
        normalize("2.0.post1")
      )
    )
  }

  @Test
  fun testCompatible() {
    val pkg = normalize("1.*")

    listOf(
      normalize("1.0.dev1"),
      normalize("1.0.a1.dev1"),
      normalize("1.0.a1"),
      normalize("1.0.a1.post1"),
      normalize("1.0.b1.dev1"),
      normalize("1.0.b1"),
      normalize("1.0.b1.post1"),
      normalize("1.0.c1.dev1"),
      normalize("1.0.c1"),
      normalize("1.0.c1.post1"),
      normalize("1.0"),
      normalize("1.0.post1.dev1"),
      normalize("1.0.post1")
    )
      .forEach { check(it, pkg, true) }
  }

  private fun normalize(version: String) = PyPackageVersionNormalizer.normalize(version)!!

  private fun check(less: PyPackageVersion, equal: PyPackageVersion, greater: PyPackageVersion) {
    check(less, equal, true)
    check(less, greater)
  }

  private fun checkOrder(pkgs: List<PyPackageVersion>) {
    for (pkg in pkgs) {
      StreamEx.of(pkgs).dropWhile { it != pkg }.skip(1).forEach { check(pkg, it) }
    }
  }

  private fun check(pkg1: PyPackageVersion, pkg2: PyPackageVersion, equal: Boolean = false) {
    val message = "pkg1: $pkg1, pkg2: $pkg2"

    if (equal) {
      assertFalse(pkg1 === pkg2, message)

      assertTrue(PyPackageVersionComparator.compare(pkg1, pkg2) == 0, message)
      assertTrue(PyPackageVersionComparator.STR_COMPARATOR.compare(pkg1.presentableText, pkg2.presentableText) == 0, message)

      assertTrue(PyPackageVersionComparator.compare(pkg2, pkg1) == 0, message)
      assertTrue(PyPackageVersionComparator.STR_COMPARATOR.compare(pkg2.presentableText, pkg1.presentableText) == 0, message)
    }
    else {
      assertTrue(PyPackageVersionComparator.compare(pkg1, pkg2) < 0, message)
      assertTrue(PyPackageVersionComparator.STR_COMPARATOR.compare(pkg1.presentableText, pkg2.presentableText) < 0, message)

      assertTrue(PyPackageVersionComparator.compare(pkg2, pkg1) > 0, message)
      assertTrue(PyPackageVersionComparator.STR_COMPARATOR.compare(pkg2.presentableText, pkg1.presentableText) > 0, message)
    }
  }
}