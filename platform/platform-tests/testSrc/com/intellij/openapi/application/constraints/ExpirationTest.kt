// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.application.constraints

import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import kotlinx.coroutines.Job
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

/**
 * @author eldar
 */
@TestApplication
class ExpirationTest {
  @TestDisposable
  lateinit var testRootDisposable: Disposable

  private lateinit var name: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    name = testInfo.testMethod.get().name
  }

  private fun createTestDisposable(): Disposable {
    return Disposer.newDisposable(name).also { Disposer.register(testRootDisposable, it) }
  }

  private fun createCompositeExpiration(vararg expiration: Expiration): Expiration {
    assertTrue(expiration.isNotEmpty())
    return Expiration.composeExpiration(expiration.toList())!!
  }

  @Test
  fun `test isExpired for already disposed Disposable`() {
    val disposable = createTestDisposable()
    Disposer.dispose(disposable)
    val expiration = DisposableExpiration(disposable)
    assertTrue(expiration.isExpired, "Expiration.isExpired must be true")
  }

  @Test
  fun `test isExpired for JobExpiration`() {
    val job = Job()
    val expiration = JobExpiration(job)
    doTestExpiration(expiration) {
      job.cancel()
    }
  }

  @Test
  fun `test isExpired for DisposableExpiration`() {
    val disposable = createTestDisposable()
    val expiration = DisposableExpiration(disposable)
    doTestExpiration(expiration) {
      Disposer.dispose(disposable)
    }
  }

  @Test
  fun `test isExpired for composite JobExpiration`() {
    val job = Job()
    val disposable = createTestDisposable()
    val compositeExpiration = createCompositeExpiration(JobExpiration(job),
                                                        DisposableExpiration(disposable))
    doTestExpiration(compositeExpiration) {
      job.cancel()
    }
  }

  @Test
  fun `test isExpired for composite DisposableExpiration`() {
    val job = Job()
    val disposable = createTestDisposable()
    val compositeExpiration = createCompositeExpiration(JobExpiration(job),
                                                        DisposableExpiration(disposable))
    doTestExpiration(compositeExpiration) {
      Disposer.dispose(disposable)
    }
  }

  private fun doTestExpiration(expiration: Expiration, expire: () -> Unit) {
    assertFalse(expiration.isExpired)

    var wasHandlerCalled = false
    expiration.invokeOnExpiration {
      assertFalse(expiration.isExpired, "Expiration.isExpired must be false inside the first handler")
      wasHandlerCalled = true
    }
    assertFalse(wasHandlerCalled, "Expiration handler must have not been called until expiration")

    expire()

    assertTrue(expiration.isExpired, "Expiration.isExpired must be true")
    assertTrue(wasHandlerCalled, "Expiration handler must have been called")

    var wasHandlerCalledAgain = false
    expiration.invokeOnExpiration {
      assertTrue(expiration.isExpired, "Expiration.isExpired must be true inside the second handler")
      wasHandlerCalledAgain = true
    }
    assertTrue(wasHandlerCalledAgain, "Expiration handler must have been called immediately")
  }
}