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
 * The tests of `IntroduceParameter` of Kotlin on the ModPlan engine: the handler runs as in the legacy test, and where it performs the
 * refactoring, the engine runs with the answers of the test instead of the legacy change signature. The test fails if the legacy
 * refactoring runs instead, as it does for what the engine does not support. A test of [KNOWN_GAPS] must run the legacy refactoring or fail, so
 * it fails once the gap is gone.
 */
@ExtendWith(IntroduceParameterKnownGapsExtension::class)
abstract class AbstractK2IntroduceParameterOnModPlanTest : AbstractK2IntroduceParameterTest() {
    lateinit var legacyRuns: AtomicBoolean

    @BeforeEach
    fun runOnModPlan(@TestDisposable disposable: Disposable) {
        Registry.get("refactoring.introduceParameter.modPlan").setValue(true, disposable)
        legacyRuns = ModPlanKotlinIntroduceParameterFlow.watchLegacyInTests(disposable)
    }
}

/**
 * Fails a test if the legacy refactoring ran instead of the engine, and a test of [KNOWN_GAPS] if it did not. The legacy refactoring
 * runs to its end, so its result and its conflicts are those of the legacy test; a refusal that failed the test would be taken for a
 * conflict, and the test would write its `.conflicts` file.
 */
internal class IntroduceParameterKnownGapsExtension : InvocationInterceptor {
    override fun interceptTestMethod(
        invocation: InvocationInterceptor.Invocation<Void?>,
        invocationContext: ReflectiveInvocationContext<Method>,
        extensionContext: ExtensionContext,
    ) {
        val failure = runCatching { invocation.proceed() }.exceptionOrNull()
        val testName = extensionContext.requiredTestMethod.name
        val legacyRuns = (extensionContext.requiredTestInstance as AbstractK2IntroduceParameterOnModPlanTest).legacyRuns.get()
        if (KNOWN_GAPS.values.any { testName in it }) {
            assertTrue(legacyRuns || failure != null, "The known gap is gone: remove $testName from the known gaps")
            return
        }
        if (failure != null) throw failure
        assertFalse(legacyRuns, "The legacy refactoring runs instead of the ModPlan engine")
    }
}

/** The names of the tests that fail on the ModPlan engine, by the reason. */
private val KNOWN_GAPS: Map<String, List<String>> = mapOf(
    "The selection is in a default value of a parameter: the engine refuses it with the message of the handler, the legacy change signature throws (IGNORE_K2)" to
        listOf(
            "testSelectionInDefaultValue",
        ),
)
