// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.junit5.fixture

import com.intellij.platform.eel.EelApi
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.extension.InvocationInterceptor
import org.junit.jupiter.api.extension.ReflectiveInvocationContext
import java.lang.reflect.Constructor
import java.lang.reflect.Method

/**
 * Integrates an Eel lifecycle provider with [TestFixtureExtension] via [java.util.ServiceLoader].
 *
 * [TestFixtureExtension] runs each provider before fixture setup and tears down fixtures before it closes the provider,
 * regardless of the annotation order on the test class or its superclasses.
 */
@TestOnly
@ApiStatus.Internal
interface EelForFixturesProvider {
  fun beforeAll(context: ExtensionContext)

  fun <T : Any> interceptTestClassConstructor(
    invocation: InvocationInterceptor.Invocation<T>,
    invocationContext: ReflectiveInvocationContext<Constructor<T>>,
    extensionContext: ExtensionContext,
  ): T

  /**
   * Returns the [EelApi] bound to a constructed test instance of [context], or `null` if no constructor started an Eel.
   */
  fun getConstructorEel(context: ExtensionContext): EelApi?

  /**
   * Returns `true` when [context] targets a test template method whose Eel starts in [interceptTestTemplateMethod].
   * [TestFixtureExtension] then postpones instance fixture setup until [interceptTestTemplateMethod].
   */
  fun isEelParameterizedMethod(context: ExtensionContext): Boolean

  fun interceptTestTemplateMethod(
    invocation: InvocationInterceptor.Invocation<Void?>,
    invocationContext: ReflectiveInvocationContext<Method>,
    extensionContext: ExtensionContext,
  )

  /**
   * Returns the [EelApi] for the current test template method invocation after [interceptTestTemplateMethod] started it, or `null`.
   */
  fun getMethodEel(context: ExtensionContext): EelApi?

  fun afterEach(context: ExtensionContext)

  fun afterAll(context: ExtensionContext)
}

