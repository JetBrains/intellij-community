// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ijent.community.impl

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.ijent.EelDescriptorWithIjentTransport
import com.intellij.platform.ijent.community.impl.nio.fsBlocking
import com.intellij.platform.ijent.community.impl.nio.fsBlockingRelease
import com.intellij.testFramework.junit5.TestApplication
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.minutes

/**
 * The synchronous NIO bridge fails fast while the transport of a live IJent session is down ([EelDescriptorWithIjentTransport]),
 * instead of blocking its thread until the reconnect layer gets the transport back.
 */
@TestApplication
class IjentFsBlockingTransportDownTest {
  private fun descriptor(connected: StateFlow<Boolean>?): EelDescriptor = object : EelDescriptorWithIjentTransport {
    override val name: String = "IjentFsBlockingTransportDownTest descriptor"
    override val osFamily: EelOsFamily = EelOsFamily.Posix
    override val ijentTransportConnected: StateFlow<Boolean>? = connected
  }

  @Test
  fun `transport down on a background thread fails fast and the body never runs`() {
    val bodyRan = AtomicBoolean()
    shouldThrow<EelUnavailableException.CommunicationFailure> {
      descriptor(MutableStateFlow(false)).fsBlocking { bodyRan.set(true) }
    }
    bodyRan.get() shouldBe false
  }

  @Test
  fun `transport down on EDT fails fast and the body never runs`() {
    val bodyRan = AtomicBoolean()
    SwingUtilities.invokeAndWait {
      shouldThrow<EelUnavailableException.CommunicationFailure> {
        descriptor(MutableStateFlow(false)).fsBlocking { bodyRan.set(true) }
      }
    }
    bodyRan.get() shouldBe false
  }

  @Test
  fun `transport up runs the body`() {
    descriptor(MutableStateFlow(true)).fsBlocking { "listed" } shouldBe "listed"
  }

  @Test
  fun `transport up on EDT runs the body`() {
    lateinit var result: String
    SwingUtilities.invokeAndWait {
      result = descriptor(MutableStateFlow(true)).fsBlocking { "listed" }
    }
    result shouldBe "listed"
  }

  @Test
  fun `transport up keeps the error of the body`() {
    val error = shouldThrow<IOException> {
      descriptor(MutableStateFlow(true)).fsBlocking { throw IOException("no such file") }
    }
    (error is EelUnavailableException) shouldBe false
    error.message shouldBe "no such file"
  }

  @Test
  fun `no running session runs the body`() {
    descriptor(connected = null).fsBlocking { "listed" } shouldBe "listed"
  }

  @Test
  fun `descriptor without the transport state runs the body`() {
    val plain = object : EelDescriptor {
      override val name: String = "IjentFsBlockingTransportDownTest plain descriptor"
      override val osFamily: EelOsFamily = EelOsFamily.Posix
    }
    plain.fsBlocking { "listed" } shouldBe "listed"
  }

  @Test
  fun `call in flight fails when the transport drops and its body is cancelled`() {
    val connected = MutableStateFlow(true)
    val bodyStarted = CountDownLatch(1)
    val bodyCancelled = AtomicBoolean()
    val outcome = CompletableFuture<Result<String>>()
    thread(name = "IjentFsBlockingTransportDownTest call") {
      outcome.complete(runCatching {
        descriptor(connected).fsBlocking {
          bodyStarted.countDown()
          try {
            delay(1.minutes)  // stands for a gRPC call parked by the reconnect layer
            "finished"
          }
          catch (e: CancellationException) {
            bodyCancelled.set(true)
            throw e
          }
        }
      })
    }
    bodyStarted.await(1, TimeUnit.MINUTES) shouldBe true

    connected.value = false

    val result = outcome.get(2, TimeUnit.MINUTES)
    result.exceptionOrNull().shouldBeInstanceOf<EelUnavailableException.CommunicationFailure>()
    bodyCancelled.get() shouldBe true
  }

  @Test
  fun `release with transport down returns and finishes after the reconnect`() {
    val connected = MutableStateFlow(false)
    val released = CompletableFuture<Unit>()
    descriptor(connected).fsBlockingRelease {
      connected.first { it }  // stands for a gRPC call parked by the reconnect layer
      released.complete(Unit)
    }
    released.isDone shouldBe false

    connected.value = true

    released.get(1, TimeUnit.MINUTES)
  }

  @Test
  fun `release in flight returns when the transport drops and is not cancelled`() {
    val connected = MutableStateFlow(true)
    val releaseStarted = CountDownLatch(1)
    val reconnected = CompletableDeferred<Unit>()
    val released = CompletableFuture<Unit>()
    val outcome = CompletableFuture<Result<Unit>>()
    thread(name = "IjentFsBlockingTransportDownTest release") {
      outcome.complete(runCatching {
        descriptor(connected).fsBlockingRelease {
          releaseStarted.countDown()
          try {
            reconnected.await()  // stands for a gRPC call parked by the reconnect layer
            released.complete(Unit)
          }
          catch (e: CancellationException) {
            released.completeExceptionally(e)
            throw e
          }
        }
      })
    }
    releaseStarted.await(1, TimeUnit.MINUTES) shouldBe true

    connected.value = false

    outcome.get(2, TimeUnit.MINUTES).exceptionOrNull() shouldBe null
    released.isDone shouldBe false

    reconnected.complete(Unit)

    released.get(1, TimeUnit.MINUTES)
  }

  @Test
  fun `release with transport up keeps the error of the body`() {
    val error = shouldThrow<IOException> {
      descriptor(MutableStateFlow(true)).fsBlockingRelease { throw IOException("no such file") }
    }
    error.message shouldBe "no such file"
  }

  @Test
  fun `release with transport up keeps a communication failure of the body`() {
    val error = shouldThrow<EelUnavailableException.CommunicationFailure> {
      descriptor(MutableStateFlow(true)).fsBlockingRelease { throw EelUnavailableException.CommunicationFailure("session died") }
    }
    error.message shouldBe "session died"
  }

  @Test
  fun `release with no running session runs in place`() {
    val caller = Thread.currentThread()
    lateinit var releaseThread: Thread
    descriptor(connected = null).fsBlockingRelease { releaseThread = Thread.currentThread() }
    releaseThread shouldBe caller
  }
}
