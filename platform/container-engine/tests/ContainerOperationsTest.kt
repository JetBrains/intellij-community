// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import com.intellij.platform.eel.EelProcess
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** The defaults of the optional operations of [ContainerOperations]. */
class ContainerOperationsTest {
  /** Implements only the required operations. Each of them fails the test. */
  private object RequiredOnly : ContainerOperations {
    override suspend fun list(): EngineResult<List<ContainerSnapshot>> = throw AssertionError("Unexpected list operation")

    override suspend fun inspect(container: ContainerRef): EngineResult<ContainerSnapshot> = throw AssertionError("Unexpected inspect")

    override suspend fun exec(container: ContainerRef, request: ContainerExecRequest): EngineResult<EelProcess> =
      throw AssertionError("Unexpected exec")
  }

  @Test
  fun `an omitted start or stop operation is unsupported`() {
    val container = ContainerRef(EngineProviderId("test"), "id")
    assertSame(EngineResult.Unsupported, runBlocking { RequiredOnly.start(container) })
    assertSame(EngineResult.Unsupported, runBlocking { RequiredOnly.stop(container) })
  }
}
