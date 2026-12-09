// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.LocalEelDescriptor
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class EngineProviderToolDefaultTest {
  private class ListingProvider(private val contexts: EngineResult<List<EngineContext>>) : EngineProvider {
    override val id: EngineProviderId = EngineProviderId("fake")
    override val displayName: String = "Fake"

    override suspend fun listContexts(
      accessEnvironment: EelDescriptor,
      parameters: Map<String, String>,
    ): EngineResult<List<EngineContext>> = contexts

    override suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations> = error("Not used")
  }

  private fun toolDefault(contexts: EngineResult<List<EngineContext>>): EngineResult<String?> =
    runBlocking { ListingProvider(contexts).toolDefaultContext(LocalEelDescriptor, emptyMap()) }

  @Test
  fun `an empty list gives a null context`() {
    assertNull(success(toolDefault(EngineResult.Success(emptyList()))))
  }

  @Test
  fun `the current context is the tool default`() {
    val contexts = listOf(EngineContext("a", "unix:///a", isCurrent = false), EngineContext("b", "unix:///b", isCurrent = true))
    assertEquals("b", success(toolDefault(EngineResult.Success(contexts))))
  }

  private fun success(result: EngineResult<String?>): String? = assertInstanceOf(EngineResult.Success::class.java, result).value as String?

  @Test
  fun `a list without a current context is the missing prerequisite`() {
    val result = toolDefault(EngineResult.Success(listOf(EngineContext("a", "unix:///a", isCurrent = false))))
    val missing = assertInstanceOf(EngineResult.MissingPrerequisite::class.java, result)
    assertEquals("The Fake CLI did not report its current context.", missing.reason)
    assertEquals("Current context not reported", missing.summary)
  }

  @Test
  fun `an unsupported list and a failure pass through`() {
    assertSame(EngineResult.Unsupported, toolDefault(EngineResult.Unsupported))
    val failure = EngineResult.Failure(1, "boom")
    assertEquals(failure, toolDefault(failure))
  }
}
