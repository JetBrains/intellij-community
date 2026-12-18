// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import org.jetbrains.intellij.build.dependencies.BuildDependenciesDownloader
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.random.Random
import kotlin.random.asJavaRandom

/**
 * Runs [action] up to [attempts] times, and sleeps on the calling thread between two attempts.
 *
 * The delay grows by [backOffFactor] after every failure, up to [backOffLimitMs]. The [backOffJitter] randomizes each delay.
 * The last failure is thrown with the other failures suppressed. An [IExceptionWithRetryPolicy] that forbids a retry,
 * or a `false` from [isRetryAllowed], stops the retries at once.
 */
fun <T> retryWithExponentialBackOff(
  attempts: Int = 5,
  initialDelayMs: Long = TimeUnit.SECONDS.toMillis(5),
  backOffLimitMs: Long = TimeUnit.MINUTES.toMillis(3),
  backOffFactor: Int = 2, backOffJitter: BackOffJitter = BackOffJitter.Gaussian(0.1),
  onException: (attempt: Int, e: Exception) -> Unit = { attempt, e -> defaultExceptionConsumer(attempt, e) },
  isRetryAllowed: (e: Exception) -> Boolean = { true },
  action: (attempt: Int) -> T
): T {
  var baseDelay = initialDelayMs
  var effectiveDelay = when (backOffJitter) {
    is BackOffJitter.Gaussian -> initialDelayMs
    BackOffJitter.Full -> fullJitterDelay(baseDelay)
  }
  val exceptions = mutableListOf<Exception>()
  for (attempt in 1..attempts) try {
    if (Thread.currentThread().isInterrupted) throw InterruptedException("The retry was interrupted")
    return action(attempt)
  }
  catch (e: InterruptedException) {
    // an interrupt is a cancel of the caller, not a failure of the attempt
    throw e
  }
  catch (e: CancellationException) {
    throw e
  }
  catch (e: Exception) {
    if (Thread.currentThread().isInterrupted) throw InterruptedException("The retry was interrupted").apply { initCause(e) }
    if (generateSequence<Throwable>(e) { it.cause }.any { it is InterruptedException || it is CancellationException }) throw e
    onException(attempt, e)
    if ((e is IExceptionWithRetryPolicy && e.isRetryAllowed.not()) || isRetryAllowed(e).not()) {
      throw Exception("Attempt $attempt failed, stopping retries", e).apply {
        exceptions.forEach(this::addSuppressed)
      }
    }
    exceptions += if (effectiveDelay > 0) {
      Exception("Attempt $attempt failed with '${e.message}', retrying in ${effectiveDelay}ms", e)
    }
    else e
    if (attempt == attempts) {
      throw Exception("$attempts attempts failed, see suppressed exceptions for details").apply {
        exceptions.forEach(this::addSuppressed)
      }
    }
    if (effectiveDelay > 0) {
      Thread.sleep(effectiveDelay)
    }
    effectiveDelay = when (backOffJitter) {
      is BackOffJitter.Gaussian -> nextDelay(
        previousDelay = effectiveDelay,
        backOffLimitMs = backOffLimitMs,
        backOffFactor = backOffFactor,
        backOffJitter = backOffJitter.ratio,
        exceptions = exceptions
      )
      BackOffJitter.Full -> {
        baseDelay = if (backOffFactor > 0 && baseDelay > backOffLimitMs / backOffFactor) backOffLimitMs
        else min(baseDelay * backOffFactor, backOffLimitMs)
        fullJitterDelay(baseDelay)
      }
    }
  }
  error("Should never be reached")
}

private fun defaultExceptionConsumer(attempt: Int, e: Exception) {
  val spanMessage = if (e is IExceptionWithRetryPolicy && e.isRetryAllowed.not()) "Exception is not retryable" else "Retrying action with exponential back off"
  BuildDependenciesDownloader.TRACER.spanBuilder(spanMessage).startSpan().use { span ->
    span.addEvent("Attempt failed", Attributes.of(
      AttributeKey.longKey("attemptNumber"), attempt.toLong(),
      AttributeKey.stringKey("error"), e.toString()
    ))
  }
}

private fun nextDelay(
  previousDelay: Long,
  backOffLimitMs: Long,
  backOffFactor: Int,
  backOffJitter: Double,
  exceptions: List<Exception>
): Long {
  val nextDelay = min(previousDelay * backOffFactor, backOffLimitMs) + (Random.asJavaRandom().nextGaussian() * previousDelay * backOffJitter).toLong()
  if (nextDelay > backOffLimitMs) {
    throw Exception("Back off limit ${backOffLimitMs}ms exceeded, see suppressed exceptions for details").apply {
      exceptions.forEach(this::addSuppressed)
    }
  }
  return nextDelay
}

private fun fullJitterDelay(baseDelay: Long): Long = if (baseDelay > 0) Random.nextLong(baseDelay) else 0

/** Selects how [retryWithExponentialBackOff] randomizes the delay between two attempts. */
sealed interface BackOffJitter {
  /**
   * Adds a Gaussian noise to each delay after the first one. The standard deviation is [ratio] times the previous delay.
   * A delay above `backOffLimitMs` stops the retries.
   */
  class Gaussian(@JvmField val ratio: Double) : BackOffJitter

  /**
   * Picks each delay uniformly from zero to the base delay, also the first one.
   * The base delay starts at `initialDelayMs`, grows by `backOffFactor`, and stays at `backOffLimitMs` after it reaches it.
   * Use it when many callers can fail at the same time, so that their retries spread out.
   */
  data object Full : BackOffJitter
}

interface IExceptionWithRetryPolicy{
  val isRetryAllowed: Boolean
}
