// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tools.ide.metrics.benchmark

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

internal class BenchmarkOwnerGroupNameTest {
  private class RunningTest
  private class DeclaringTest
  private class TestWithoutOwner

  private val owners = mapOf(
    RunningTest::class.java.name to "Running Owner",
    DeclaringTest::class.java.name to "Declaring Owner",
    "com.example.NamedTest" to "Named Owner",
  )

  private fun owner(runningTestClass: Class<*>?, declaringTestClass: Class<*>?, uniqueTestName: String): String? =
    benchmarkOwnerGroupName(runningTestClass, declaringTestClass, uniqueTestName, owners::get)

  @Test
  fun `the running class gives the owner before the declaring class and the name`() {
    assertEquals("Running Owner", owner(RunningTest::class.java, DeclaringTest::class.java, "com.example.NamedTest.testFoo"))
  }

  @Test
  fun `the declaring class gives the owner when the running class has none`() {
    assertEquals("Declaring Owner", owner(TestWithoutOwner::class.java, DeclaringTest::class.java, "com.example.NamedTest.testFoo"))
    assertEquals("Declaring Owner", owner(null, DeclaringTest::class.java, "com.example.NamedTest.testFoo"))
  }

  @Test
  fun `the name gives the owner when no class has one`() {
    assertEquals("Named Owner", owner(null, null, "com.example.NamedTest.testFoo"))
    assertEquals("Named Owner", owner(TestWithoutOwner::class.java, TestWithoutOwner::class.java, "com.example.NamedTest.testFoo"))
  }

  @Test
  fun `a method and a suffix with dots do not hide the class in the name`() {
    assertEquals("Named Owner", owner(null, null, "com.example.NamedTest.testFoo - parse of pallada.xml"))
    assertEquals("Named Owner", owner(null, null, "com.example.NamedTest.reload of a.b.c - completion/prefix='m.'"))
  }

  @Test
  fun `a name that starts with no known class gives no owner`() {
    assertNull(owner(null, null, "org.junit.rules.TestName.testGetPathPerformance"))
    assertNull(owner(null, null, "com.example.NamedTest"))
    assertNull(owner(null, null, "no dots"))
    assertNull(owner(null, null, ""))
  }
}
