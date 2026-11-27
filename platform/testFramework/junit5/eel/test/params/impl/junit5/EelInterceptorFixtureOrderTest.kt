// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.testFramework.junit5.eel.params.impl.junit5

import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.ijent.IjentPosixApi
import com.intellij.platform.ijent.ParentOfIjentScopes
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolderImpl
import com.intellij.platform.testFramework.junit5.eel.params.api.EelSource
import com.intellij.platform.testFramework.junit5.eel.params.api.EelType
import com.intellij.platform.testFramework.junit5.eel.params.api.TestApplicationWithEel
import com.intellij.platform.testFramework.junit5.eel.params.api.WslTest
import com.intellij.platform.testFramework.junit5.eel.params.spi.EelIjentTestProvider
import com.intellij.platform.testFramework.junit5.eel.params.spi.EelIjentTestProvider.StartResult
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.testFramework.junit5.fixture.testFixture
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.TestMethodOrder
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.extension.ParameterContext
import org.junit.jupiter.api.extension.ParameterResolver
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.ArgumentsProvider
import org.junit.jupiter.params.provider.ArgumentsSource
import org.junit.jupiter.params.support.ParameterDeclarations
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.stream.Stream

/**
 * Verifies that [EelInterceptor] runs before `TestFixtureExtension` during setup and after `TestFixtureExtension` during teardown,
 * even when an earlier annotation on the class (such as `@RegistryKeyAppLevel` or [TestFixtures]) or on a superclass brings [TestFixtures].
 */
@TestFixtures
@ParameterizedClass
@ArgumentsSource(PerMethodRecordingProvider::class)
@TestApplicationWithEel(osesMayNotHaveRemoteEels = [OS.WINDOWS, OS.LINUX, OS.MAC])
internal class EelPerMethodClassFixtureOrderTest(private val holder: EelHolder) {
  companion object {
    val state = LifecycleRecordingProvider()
    val remoteTornDown = AtomicInteger()

    @JvmStatic
    @BeforeAll
    fun resetState() {
      state.reset()
      remoteTornDown.set(0)
    }

    @JvmStatic
    @AfterAll
    fun checkClosedAfterTeardown() {
      assertEquals(1, remoteTornDown.get(), "The instance fixture for the remote Eel must run its teardown")
      assertTrue(state.closed.get(), "EelInterceptor must close the Eel manager after the test")
    }
  }

  private val fixture = testFixture("per-method-class-fixture") { context ->
    assertSame(holder.eel, context.eel, "The fixture context must receive the Eel from the class constructor")
    if (holder.eel === state.eel) {
      assertTrue(state.started.get(), "EelInterceptor must start the Eel before the fixture initializes")
      assertFalse(state.closed.get(), "The Eel must be open when the fixture initializes")
    }
    val currentEel = context.eel
    initialized(currentEel) {
      if (currentEel === state.eel) {
        assertFalse(state.closed.get(), "TestFixtureExtension must tear down the fixture before EelInterceptor closes the Eel")
        remoteTornDown.incrementAndGet()
      }
    }
  }

  @Test
  fun testFixtureSeesOpenEel() {
    assertSame(holder.eel, fixture.get())
  }
}

@TestApplication
internal abstract class EelSuperclassWithTestApplicationBase

@TestApplicationWithEel(osesMayNotHaveRemoteEels = [OS.WINDOWS, OS.LINUX, OS.MAC])
internal class EelMethodSourceFixtureOrderTest : EelSuperclassWithTestApplicationBase() {
  companion object {
    val state = LifecycleRecordingProvider()
    val remoteTornDown = AtomicInteger()

    @JvmStatic
    @BeforeAll
    fun resetState() {
      state.reset()
      remoteTornDown.set(0)
    }

    @JvmStatic
    @AfterAll
    fun checkClosedAfterTeardown() {
      assertEquals(1, remoteTornDown.get(), "The fixture for the remote holder must run its teardown")
      assertTrue(state.closed.get(), "EelInterceptor must close the method Eel manager after the test")
    }
  }

  private val fixture = testFixture("method-source-fixture") { context ->
    val currentEel = context.eel
    initialized(currentEel) {
      if (currentEel === state.eel) {
        assertFalse(state.closed.get(), "TestFixtureExtension must tear down the fixture before EelInterceptor closes the method Eel")
        remoteTornDown.incrementAndGet()
      }
    }
  }

  @ParameterizedTest
  @EelSource
  @ArgumentsSource(MethodRecordingProvider::class)
  fun testMethodFixtureReceivesEel(holder: EelHolder) {
    assertSame(holder.eel, fixture.get(), "The fixture context must receive the Eel from the method parameter")
  }
}

@TestFixtures
@TestApplicationWithEel(osesMayNotHaveRemoteEels = [OS.WINDOWS, OS.LINUX, OS.MAC])
internal class EelPerClassFixtureOrderTest {
  companion object {
    val state = LifecycleRecordingProvider()
    val remoteTornDown = AtomicInteger()

    @JvmStatic
    @BeforeAll
    fun resetState() {
      state.reset()
      remoteTornDown.set(0)
    }

    @JvmStatic
    @AfterAll
    fun checkClosedAfterNestedPerClassTeardown() {
      assertEquals(1, remoteTornDown.get(), "The PER_CLASS fixture must tear down once after all tests in the nested class")
      assertTrue(state.closed.get(), "EelInterceptor must close the PER_CLASS Eel manager after fixture teardown")
    }
  }

  @Nested
  @TestInstance(TestInstance.Lifecycle.PER_CLASS)
  @TestMethodOrder(MethodOrderer.OrderAnnotation::class)
  @ExtendWith(PerClassHolderResolver::class)
  inner class PerClassNested(private val holder: EelHolder) {
    private val fixture = testFixture("per-class-fixture") { context ->
      assertSame(holder.eel, context.eel, "The PER_CLASS fixture context must receive the Eel from the constructor")
      assertTrue(state.started.get(), "EelInterceptor must start the Eel before the PER_CLASS fixture initializes")
      assertFalse(state.closed.get(), "The Eel must be open when the PER_CLASS fixture initializes")
      val currentEel = context.eel
      initialized(currentEel) {
        assertFalse(state.closed.get(), "TestFixtureExtension must tear down the PER_CLASS fixture before EelInterceptor closes the Eel")
        remoteTornDown.incrementAndGet()
      }
    }

    @Test
    @Order(1)
    fun firstTest() {
      assertSame(holder.eel, fixture.get())
      assertFalse(state.closed.get())
    }

    @Test
    @Order(2)
    fun secondTest() {
      assertSame(holder.eel, fixture.get())
      assertFalse(state.closed.get(), "EelInterceptor must keep the PER_CLASS Eel open across test methods")
    }
  }
}

private class PerClassHolderResolver : ParameterResolver {
  override fun supportsParameter(parameterContext: ParameterContext, extensionContext: ExtensionContext): Boolean =
    parameterContext.parameter.type == EelHolder::class.java

  override fun resolveParameter(parameterContext: ParameterContext, extensionContext: ExtensionContext): Any =
    EelHolderImpl(EelPerClassFixtureOrderTest.state, null)
}

private class PerMethodRecordingProvider : ArgumentsProvider {
  override fun provideArguments(parameters: ParameterDeclarations, context: ExtensionContext): Stream<out Arguments> =
    Stream.of(Arguments.of(EelHolderImpl(EelPerMethodClassFixtureOrderTest.state, null)))
}

private class MethodRecordingProvider : ArgumentsProvider {
  override fun provideArguments(parameters: ParameterDeclarations, context: ExtensionContext): Stream<out Arguments> =
    Stream.of(Arguments.of(EelHolderImpl(EelMethodSourceFixtureOrderTest.state, null)))
}

internal class LifecycleRecordingProvider : EelIjentTestProvider<WslTest> {
  val started = AtomicBoolean()
  val closed = AtomicBoolean()

  val eel: IjentPosixApi = Proxy.newProxyInstance(
    IjentPosixApi::class.java.classLoader,
    arrayOf(IjentPosixApi::class.java),
  ) { proxy, method, args ->
    when (method.name) {
      "getDescriptor" -> LocalEelDescriptor
      "close" -> {
        closed.set(true)
        Unit
      }
      "waitUntilExit" -> Unit
      "isRunning" -> !closed.get()
      "equals" -> proxy === args?.firstOrNull()
      "hashCode" -> System.identityHashCode(proxy)
      "toString" -> "LifecycleRecordingIjentPosixApi"
      else -> error("Unexpected call to ${method.name}")
    }
  } as IjentPosixApi

  override val name: String = "lifecycle-recording"
  override val eelType: EelType = EelType.Docker
  override val mandatoryAnnotationClass = WslTest::class

  fun reset() {
    started.set(false)
    closed.set(false)
  }

  override suspend fun start(scope: ParentOfIjentScopes, annotation: WslTest?): StartResult {
    started.set(true)
    return StartResult.Started(
      eel = eel,
      legacyTargetConfig = { error("Legacy target is not expected") },
      closeable = { closed.set(true) },
    )
  }

  override fun annotationToUserVisibleString(annotation: WslTest): String = annotation.distroNamePart
  override fun isMandatory(annotation: WslTest): Boolean = annotation.mandatory
}
