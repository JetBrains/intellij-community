// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduce

import com.intellij.openapi.Disposable
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.junit5.TestDisposable
import org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter.ModPlanKotlinIntroduceParameterFlow
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.extension.InvocationInterceptor
import org.junit.jupiter.api.extension.ReflectiveInvocationContext
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The tests of [AbstractK2InplaceIntroduceParameterTest] on the ModPlan engine: the inplace template removes its parameter, and the
 * engine runs with the answers of the template instead of the legacy change signature.
 */
@ExtendWith(InplaceIntroduceParameterKnownGapsExtension::class)
abstract class AbstractK2InplaceIntroduceParameterOnModPlanTest : AbstractK2InplaceIntroduceParameterTest() {
    lateinit var legacyRuns: AtomicBoolean

    @BeforeEach
    fun runOnModPlan(@TestDisposable disposable: Disposable) {
        Registry.get("refactoring.introduceParameter.modPlan").setValue(true, disposable)
        legacyRuns = ModPlanKotlinIntroduceParameterFlow.watchLegacyInTests(disposable)
    }
}

/** The mechanism of `IntroduceParameterKnownGapsExtension` for the inplace twin. */
internal class InplaceIntroduceParameterKnownGapsExtension : InvocationInterceptor {
    override fun interceptTestMethod(
        invocation: InvocationInterceptor.Invocation<Void?>,
        invocationContext: ReflectiveInvocationContext<Method>,
        extensionContext: ExtensionContext,
    ) {
        val failure = runCatching { invocation.proceed() }.exceptionOrNull()
        val legacyRuns = (extensionContext.requiredTestInstance as AbstractK2InplaceIntroduceParameterOnModPlanTest).legacyRuns.get()
        if (failure != null) throw failure
        assertFalse(legacyRuns, "The legacy refactoring runs instead of the ModPlan engine")
    }
}