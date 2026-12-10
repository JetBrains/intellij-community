// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.build.classmerger.fixture

import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.coroutines.resume
import kotlin.coroutines.startCoroutine

object LazyProbe {
  @JvmField
  var secondEnumInitialized: Boolean = false
}

enum class FirstEnum { A, B }

enum class SecondEnum {
  X, Y;

  init {
    LazyProbe.secondEnumInitialized = true
  }
}

/**
 * Exercises all five Pass 1 horizontal merge categories inside one outer class plus a second outer class in the same
 * package (to verify outer-class partitioning and zero cross-outer merging).
 */
class SampleOuter {
  private var secret: Int = 10

  private fun secretMul(x: Int): Int = x * secret

  suspend fun stepOne(x: Int): Int {
    val a = yieldValue(x + 1)
    return secretMul(a)
  }

  suspend fun stepTwo(x: Int): Int {
    val a = yieldValue(x + 2)
    val b = yieldValue(a + 3)
    return b + secret
  }

  suspend fun stepThatFails(): Int {
    yieldValue(1)
    throw IllegalStateException("boom-in-cont")
  }

  fun runSuspends(): Int {
    val lambda1: suspend () -> Int = {
      val v = yieldValue(5)
      secretMul(v)
    }
    val lambda2: suspend () -> Int = {
      val v = yieldValue(7)
      v + secret
    }
    val r1 = runSync { stepOne(2) }
    val r2 = runSync { stepTwo(3) }
    val r3 = runSync(lambda1)
    val r4 = runSync(lambda2)
    return r1 + r2 + r3 + r4
  }

  fun captureContStackFrame(): StackTraceElement? {
    var captured: StackTraceElement? = null
    val cont = object : Continuation<Int> {
      override val context: CoroutineContext = EmptyCoroutineContext
      override fun resumeWith(result: Result<Int>) {
        // Triggering through startCoroutine with a throwing suspend fun.
      }
    }
    val block: suspend () -> Int = { stepThatFails() }
    val pending = mutableListOf<Continuation<Int>>()
    val wrapper = object : Continuation<Int> {
      override val context: CoroutineContext = EmptyCoroutineContext
      override fun resumeWith(result: Result<Int>) {
        val ex = result.exceptionOrNull()
        if (ex != null) {
          captured = ex.stackTrace.firstOrNull { it.fileName == "Fixture.kt" }
        }
      }
    }
    block.startCoroutine(wrapper)
    // Drain one suspension point via helper below; simpler: call captureSuspendedContinuation directly.
    return captured ?: captureViaSuspendedContinuation(cont)
  }

  private fun captureViaSuspendedContinuation(unused: Continuation<Int>): StackTraceElement? {
    var frame: StackTraceElement? = null
    var saved: Continuation<Int>? = null
    suspend fun innerSuspend(): Int {
      val x = suspendCoroutineUninterceptedOrReturn<Int> { c ->
        saved = c
        COROUTINE_SUSPENDED
      }
      return x + 1
    }
    val block: suspend () -> Int = {
      innerSuspend()
    }
    block.startCoroutine(object : Continuation<Int> {
      override val context: CoroutineContext = EmptyCoroutineContext
      override fun resumeWith(result: Result<Int>) {}
    })
    val c = saved
    if (c is kotlin.coroutines.jvm.internal.CoroutineStackFrame) {
      frame = c.getStackTraceElement()
    }
    return frame
  }

  fun captureStepOneContinuationFrame(): StackTraceElement? {
    var saved: Continuation<Int>? = null
    val savedHook = suspendHook
    suspendHook = { cont -> saved = cont }
    try {
      val block: suspend () -> Int = { stepOne(4) }
      block.startCoroutine(object : Continuation<Int> {
        override val context: CoroutineContext = EmptyCoroutineContext
        override fun resumeWith(result: Result<Int>) {}
      })
      val c = saved
      return if (c is kotlin.coroutines.jvm.internal.CoroutineStackFrame) c.getStackTraceElement() else null
    }
    finally {
      suspendHook = savedHook
    }
  }

  fun runFnRefs(): Int {
    val ref1: (Int) -> Int = ::doubleIt
    val ref2: (Int) -> Int = ::tripleIt
    val bound1: (Int) -> Int = this::secretMul
    val bound2: (Int) -> Int = this::addSecret
    return ref1(3) + ref2(4) + bound1(2) + bound2(5)
  }

  private fun addSecret(x: Int): Int = x + secret

  fun runComparators(): List<String> {
    val items = listOf("bbb", "a", "cc")
    val byLen = items.sortedWith(compareBy { it.length })
    val byDesc = items.sortedWith(compareBy { -it.length })
    return byLen + byDesc
  }

  fun mapFirst(e: FirstEnum): Int = when (e) {
    FirstEnum.A -> 11
    FirstEnum.B -> 22
  }

  companion object {
    @JvmField
    var suspendHook: ((Continuation<Int>) -> Unit)? = null

    private fun doubleIt(x: Int): Int = x * 2
    private fun tripleIt(x: Int): Int = x * 3

    suspend fun yieldValue(v: Int): Int = suspendCoroutineUninterceptedOrReturn { cont ->
      val hook = suspendHook
      if (hook != null) {
        hook(cont)
        COROUTINE_SUSPENDED
      }
      else {
        v
      }
    }

    fun <T> runSync(block: suspend () -> T): T {
      var out: Result<T>? = null
      block.startCoroutine(object : Continuation<T> {
        override val context: CoroutineContext = EmptyCoroutineContext
        override fun resumeWith(result: Result<T>) {
          out = result
        }
      })
      return out!!.getOrThrow()
    }
  }
}

class OtherOuter {
  fun mapSecond(e: SecondEnum): Int = when (e) {
    SecondEnum.X -> 101
    SecondEnum.Y -> 202
  }
}
