// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.wsl

import com.intellij.testFramework.common.timeoutRunBlocking
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.extension.InvocationInterceptor
import org.junit.jupiter.api.extension.InvocationInterceptor.Invocation
import org.junit.jupiter.api.extension.ReflectiveInvocationContext
import java.lang.reflect.Method
import kotlin.time.Duration

/**
 * Sets a [kotlinx.coroutines.Job] into [com.intellij.concurrency.currentThreadContext] for every test method.
 * The test method runs in [timeoutRunBlocking] with no timeout.
 *
 * This is the JUnit 6 form of [ProgressJobRule]. Register it with `@ExtendWith(ProgressJobExtension::class)`.
 */
@TestOnly
class ProgressJobExtension : InvocationInterceptor {
  override fun interceptTestMethod(
    invocation: Invocation<Void?>,
    invocationContext: ReflectiveInvocationContext<Method>,
    extensionContext: ExtensionContext,
  ) {
    timeoutRunBlocking(Duration.INFINITE, coroutineName = extensionContext.displayName) {
      invocation.proceed()
    }
  }
}
