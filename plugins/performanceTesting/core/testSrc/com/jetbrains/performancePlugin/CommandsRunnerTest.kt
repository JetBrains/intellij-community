package com.jetbrains.performancePlugin

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture

class CommandsRunnerTest {
  @Test
  fun `a setup script that has not started or still runs has not succeeded`() {
    assertFalse(CommandsRunner.hasSucceeded(null))
    assertFalse(CommandsRunner.hasSucceeded(CompletableFuture<Any?>()))
  }

  @Test
  fun `a setup script that ended without a failure has succeeded`() {
    assertTrue(CommandsRunner.hasSucceeded(CompletableFuture.completedFuture(null)))
  }

  @Test
  fun `a failed setup script gives its failure`() {
    val setupCallback = CompletableFuture.failedFuture<Any?>(RuntimeException("No such SDK"))

    val failure = assertThrows(IllegalStateException::class.java) { CommandsRunner.hasSucceeded(setupCallback) }

    assertEquals("The setup script failed: java.lang.RuntimeException: No such SDK", failure.message)
  }
}
