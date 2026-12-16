// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.junit5

import com.intellij.testFramework.TestLoggerFactory
import com.intellij.util.ui.EDT
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

internal class CurrentTestClassTest {
  abstract class DeclaringTest {
    @Test
    fun `an inherited test sees the running class`() {
      assertThat(javaClass).isNotEqualTo(DeclaringTest::class.java)
      assertThat(TestLoggerFactory.getCurrentTestClass()).isEqualTo(javaClass)
    }
  }

  @Nested
  inner class OnTestThread : DeclaringTest() {
    @Test
    fun `a test sees the running class`() {
      assertThat(EDT.isCurrentThreadEdt()).isFalse()
      assertThat(TestLoggerFactory.getCurrentTestClass()).isEqualTo(javaClass)
    }
  }

  @Nested
  @Suppress("DEPRECATION")
  @RunInEdt
  inner class OnEdt : DeclaringTest() {
    @Test
    fun `a test on the EDT sees the running class`() {
      assertThat(EDT.isCurrentThreadEdt()).isTrue()
      assertThat(TestLoggerFactory.getCurrentTestClass()).isEqualTo(javaClass)
    }
  }

  @Test
  fun `the previous class comes back after the action`() {
    val previous = TestLoggerFactory.getCurrentTestClass()
    val inAction = TestLoggerFactory.computeWithCurrentTestClass<Class<*>?, Throwable>(String::class.java) {
      TestLoggerFactory.getCurrentTestClass()
    }
    assertThat(inAction).isEqualTo(String::class.java)
    assertThat(TestLoggerFactory.getCurrentTestClass()).isEqualTo(previous)
  }

  @Test
  fun `no class hides the previous class during the action`() {
    val previous = TestLoggerFactory.getCurrentTestClass()
    assertThat(previous).isNotNull()
    val inAction = TestLoggerFactory.computeWithCurrentTestClass<Class<*>?, Throwable>(null) {
      TestLoggerFactory.getCurrentTestClass()
    }
    assertThat(inAction).isNull()
    assertThat(TestLoggerFactory.getCurrentTestClass()).isEqualTo(previous)
  }
}
