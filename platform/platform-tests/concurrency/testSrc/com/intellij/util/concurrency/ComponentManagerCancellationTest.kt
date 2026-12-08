// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.concurrency

import com.intellij.codeWithMe.ClientId
import com.intellij.openapi.application.impl.ApplicationImpl
import com.intellij.openapi.client.ClientKind
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.serviceContainer.ComponentManagerImpl
import com.intellij.serviceContainer.TestComponentManager
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.application
import com.intellij.util.concurrency.ClientIdPropagationTest.TestClientAppSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class ComponentManagerCancellationTest {
  @Test
  fun `test service throws CE in cancelled context - local service`() {
    runTestLocalService { manager ->
      testServiceThrowsCE(manager)
    }
  }

  @Test
  fun `test service throws CE in cancelled context - client service via client session`() {
    runTestClientServiceViaClientService { manager ->
      testServiceThrowsCE(manager)
    }
  }

  @Test
  fun `test service throws CE in cancelled context - local service via client session`() {
    runTestLocalServiceViaClientService { manager ->
      testServiceThrowsCE(manager)
    }
  }

  @Test
  fun `test serviceIfCreated for missing service in cancelled context - local service`() {
    runTestLocalService { manager ->
      testServiceIfCreatedForMissing(manager)
    }
  }

  @Test
  fun `test serviceIfCreated for missing service in cancelled context - client service via client session`() {
    runTestClientServiceViaClientService { manager ->
      testServiceIfCreatedForMissing(manager)
    }
  }

  @Test
  fun `test serviceIfCreated for missing service in cancelled context - local service via client session`() {
    runTestLocalServiceViaClientService { manager ->
      testServiceIfCreatedForMissing(manager)
    }
  }

  @Test
  fun `test serviceIfCreated for created service in cancelled context - local service`() {
    runTestLocalService { manager ->
      testServiceIfCreatedForCreated(manager)
    }
  }

  @Test
  fun `test serviceIfCreated for created service in cancelled context - client service via client session`() {
    runTestClientServiceViaClientService { manager ->
      testServiceIfCreatedForCreated(manager)
    }
  }

  @Test
  fun `test serviceIfCreated for created service in cancelled context - local service via client session`() {
    runTestLocalServiceViaClientService { manager ->
      testServiceIfCreatedForCreated(manager)
    }
  }

  @Test
  fun `test service for unregistered service in cancelled context - local service`() {
    val manager = TestComponentManager()
    testServiceForUnregistered(manager)
  }

  @Test
  fun `test service for unregistered service in cancelled context - client service`() {
    val application = application as ApplicationImpl
    val manager = TestClientAppSession(application, TEST_CLIENT_ID)

    testServiceForUnregistered(manager)
  }

  private fun testServiceThrowsCE(manager: ComponentManagerImpl) {
    runCancellationCheck(true) {
      assertNotNull(manager.getService(SimpleService::class.java), "failed to init the service")
    }
    assertNull(manager.getServiceIfCreated(SimpleService::class.java))
  }

  private fun testServiceIfCreatedForMissing(manager: ComponentManagerImpl) {
    runCancellationCheck(false) {
      assertNull(manager.getServiceIfCreated(SimpleService::class.java), "we should not create service in getServiceIfCreated")
    }
  }

  private fun testServiceIfCreatedForCreated(manager: ComponentManagerImpl) {
    assertNotNull(manager.getService(SimpleService::class.java), "failed to init the service")

    runCancellationCheck(false) {
      assertNotNull(manager.getServiceIfCreated(SimpleService::class.java))
    }
  }

  private fun testServiceForUnregistered(manager: ComponentManagerImpl) {
    runCancellationCheck(false) {
      assertNull(manager.getService(SimpleService::class.java))
    }
  }

  private fun runTestLocalService(test: (ComponentManagerImpl) -> Unit) {
    val manager = TestComponentManager()
    manager.registerService(SimpleService::class.java, SimpleService::class.java, testPluginDescriptor, false)

    test(manager)
  }

  private fun runTestClientServiceViaClientService(test: (ComponentManagerImpl) -> Unit) {
    val application = application as ApplicationImpl
    val manager = TestClientAppSession(application, TEST_CLIENT_ID)
    manager.registerService(SimpleService::class.java, SimpleService::class.java, testPluginDescriptor, false, clientKind = ClientKind.REMOTE)

    test(manager)
  }

  private fun runTestLocalServiceViaClientService(test: (ComponentManagerImpl) -> Unit) {
    val application = application as ApplicationImpl
    val manager = TestClientAppSession(application, TEST_CLIENT_ID)
    application.registerService(SimpleService::class.java, SimpleService::class.java, testPluginDescriptor, false, clientKind = ClientKind.LOCAL)

    try {
      test(manager)
    }
    finally {
      application.unregisterService(SimpleService::class.java)
    }
  }

  private fun runCancellationCheck(shallThrowCE: Boolean, task: () -> Unit) {
    var serviceQueried = false
    var serviceQuerySucceeded = false
    runBlocking {
      val lock = CompletableDeferred<Unit>()
      val job = launch {
        try {
          lock.complete(Unit)
          awaitCancellation()
        }
        finally {
          serviceQueried = true
          try {
            task()
          }
          catch (e: CancellationException) {
            e.printStackTrace()
            throw e
          }
          serviceQuerySucceeded = true
        }
      }
      lock.await()
      job.cancelAndJoin()
    }
    assertTrue(serviceQueried, "service was not queried")

    if (shallThrowCE) {
      assertFalse(serviceQuerySucceeded, "we expected CE, but it was not thrown")
    }
    else {
      assertTrue(serviceQuerySucceeded, "we did not expect CE, but it was thrown")
    }
  }
}

private val testPluginDescriptor: DefaultPluginDescriptor = DefaultPluginDescriptor("test")

private class SimpleService

private val TEST_CLIENT_ID = ClientId("OurTestClientId")
