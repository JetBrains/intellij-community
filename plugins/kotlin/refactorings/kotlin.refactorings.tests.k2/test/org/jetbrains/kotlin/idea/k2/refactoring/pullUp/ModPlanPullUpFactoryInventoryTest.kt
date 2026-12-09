// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.pullUp

import com.intellij.lang.LanguageExtensionPoint
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.refactoring.memberPullUp.PullUpHelperFactory
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpProvider
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Each language that has a `PullUpHelperFactory` is either on the Java provider of the engine, or has a provider of its own, or is named
 * in [LEGACY_LANGUAGES]. A new language fails this test until someone decides which of the three it is.
 */
@TestApplication
class ModPlanPullUpFactoryInventoryTest {
    @Test
    fun testEveryHelperFactoryHasAnOwnerOnTheEngineOrIsNamedAsLegacy() {
        val factoryPoint = ExtensionPointName<LanguageExtensionPoint<PullUpHelperFactory>>("com.intellij.refactoring.pullUpHelperFactory")
        val factories = factoryPoint.extensionList
        assertTrue(factories.size >= 2, "Java and Kotlin register a factory")
        val providerClasses = ModPlanPullUpProvider.EP_NAME.extensionList.map { it.javaClass.name }

        val languagesWithNoOwner = factories.filter { factory ->
            val isSupported = factory.instance.isModPlanSupported
            val hasOwnProvider = LANGUAGES_WITH_OWN_PROVIDER[factory.language]?.let { it in providerClasses } == true
            !isSupported && !hasOwnProvider && factory.language !in LEGACY_LANGUAGES
        }.map { it.language }

        assertEquals(emptyList<String>(), languagesWithNoOwner)
    }

    private companion object {
        /** The language of a factory, and the class of the provider that owns its source classes. */
        val LANGUAGES_WITH_OWN_PROVIDER: Map<String, String> = mapOf(
            "kotlin" to "org.jetbrains.kotlin.idea.k2.refactoring.pullUp.ModPlanKotlinPullUpProvider",
        )

        /** The languages that stay on the legacy processor. None yet. */
        val LEGACY_LANGUAGES: Set<String> = emptySet()
    }
}
