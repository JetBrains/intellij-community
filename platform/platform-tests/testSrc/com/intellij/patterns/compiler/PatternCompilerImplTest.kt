// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.patterns.compiler

import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.patterns.ElementPattern
import com.intellij.patterns.ObjectPattern
import com.intellij.patterns.PatternCondition
import com.intellij.patterns.StandardPatterns
import com.intellij.util.ProcessingContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class PatternCompilerImplTest {
  @Test
  fun chainOfPatternMethodsCompiles() {
    val pattern = lazyPattern("string().startsWith(\"a\").endsWith(\"b\").withLength(3)").compile()

    assertTrue(pattern.accepts("axb"))
    assertFalse(pattern.accepts("ab"))
  }

  @Test
  fun chainCannotCallMethodOutsidePatternTypes() {
    val pattern = lazyPattern("string().getClass().forName(\"java.lang.Runtime\")")

    assertThrows(NoSuchMethodException::class.java) { pattern.compile() }
  }

  @Test
  fun chainCannotCallNonPatternMethodOfPattern() {
    val pattern = lazyPattern("string().toString()")

    assertThrows(NoSuchMethodException::class.java) { pattern.compile() }
  }

  @Test
  fun chainCallsMethodOfRuntimeSubclass() {
    val pattern = lazyPattern("basePattern().withSubclassCondition()", SubclassPatterns::class.java).compile()

    assertTrue(pattern.accepts("sub"))
    assertFalse(pattern.accepts("base"))
  }

  private fun lazyPattern(text: String, patternClass: Class<*> = StandardPatterns::class.java): PatternCompilerImpl.LazyPresentablePattern<Any> {
    @Suppress("UNCHECKED_CAST")
    return PatternCompilerImpl<Any>(listOf(patternClass)).compileElementPattern(text)
      as PatternCompilerImpl.LazyPresentablePattern<Any>
  }

  @Test
  fun concurrentCallersShareOneCompilation() {
    @Suppress("UNCHECKED_CAST")
    val pattern = PatternCompilerImpl<Any>(listOf(SlowPatterns::class.java)).compileElementPattern("slowPattern()")
      as PatternCompilerImpl.LazyPresentablePattern<Any>

    val firstResult = AtomicReference<ElementPattern<Any>>()
    val first = thread { firstResult.set(pattern.compiledPattern) }
    SlowPatterns.compilationStarted.await(10, TimeUnit.SECONDS)
    val secondResult = AtomicReference<ElementPattern<Any>>()
    val second = thread { secondResult.set(pattern.compiledPattern) }
    // The second caller either blocks on the monitor of the pattern or starts a compilation of its own.
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
    while (second.state != Thread.State.BLOCKED && SlowPatterns.compilations.get() == 1 && System.nanoTime() < deadline) {
      Thread.onSpinWait()
    }
    SlowPatterns.compilationMayFinish.countDown()
    first.join()
    second.join()

    assertEquals(1, SlowPatterns.compilations.get())
    assertSame(firstResult.get(), secondResult.get())
  }

  @Test
  fun cancelledCompilationIsNotCached() {
    @Suppress("UNCHECKED_CAST")
    val pattern = PatternCompilerImpl<Any>(listOf(CancelOncePatterns::class.java)).compileElementPattern("cancelOnce()")
      as PatternCompilerImpl.LazyPresentablePattern<Any>

    assertThrows(ProcessCanceledException::class.java) { pattern.compiledPattern }
    assertTrue(pattern.compiledPattern.accepts("any"))
  }

  object CancelOncePatterns {
    private val calls = AtomicInteger()

    @JvmStatic
    fun cancelOnce(): ElementPattern<Any> {
      if (calls.getAndIncrement() == 0) throw ProcessCanceledException()
      return StandardPatterns.`object`()
    }
  }

  object SlowPatterns {
    val compilations: AtomicInteger = AtomicInteger()
    val compilationStarted: CountDownLatch = CountDownLatch(1)
    val compilationMayFinish: CountDownLatch = CountDownLatch(1)

    @JvmStatic
    fun slowPattern(): ElementPattern<Any> {
      compilations.incrementAndGet()
      compilationStarted.countDown()
      compilationMayFinish.await(10, TimeUnit.SECONDS)
      return StandardPatterns.`object`()
    }
  }

  class SubclassPattern : ObjectPattern<String, SubclassPattern>(String::class.java) {
    fun withSubclassCondition(): SubclassPattern = with(object : PatternCondition<String>("sub") {
      override fun accepts(t: String, context: ProcessingContext?): Boolean = t == "sub"
    })
  }

  object SubclassPatterns {
    /** Declares the base type, like `SqlPatterns.sqlBinaryExpression()`. */
    @JvmStatic
    fun basePattern(): ObjectPattern<String, *> = SubclassPattern()
  }
}