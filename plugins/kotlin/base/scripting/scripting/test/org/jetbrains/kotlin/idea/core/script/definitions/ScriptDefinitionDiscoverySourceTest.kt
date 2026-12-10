// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.definitions

import com.intellij.openapi.Disposable
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.registerExtension
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.script.experimental.api.KotlinType
import kotlin.script.experimental.api.ScriptAcceptedLocation
import kotlin.script.experimental.api.ScriptCompilationConfiguration
import kotlin.script.experimental.api.acceptedLocations
import kotlin.script.experimental.api.fileExtension
import kotlin.script.experimental.api.ide
import kotlin.script.experimental.host.ScriptDefinition
import kotlin.script.experimental.host.ScriptingHostConfiguration
import kotlin.script.experimental.host.createScriptDefinitionFromTemplate
import kotlin.script.experimental.intellij.ScriptDefinitionsProvider
import kotlin.script.experimental.jvm.defaultJvmScriptingHostConfiguration
import kotlin.script.experimental.templates.ScriptWithArgs

private const val PROVIDER_ID: String = "ScriptDefinitionDiscoverySourceTest"

@TestApplication
class ScriptDefinitionDiscoverySourceTest {
    companion object {
        private val projectFixture = kotlinProjectFixture()
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)
    private val project get() = myFixture.project

    @TestDisposable
    lateinit var testRootDisposable: Disposable

    @Test
    fun `test a definition from an extension point reports the provider id`() {
        registerProvider(definitionFor("provided.kts"))

        val source = sourceOfDefinitionWith("provided.kts")

        assertInstanceOf(ScriptDefinitionDiscoverySource.Provider::class.java, source)
        assertTrue(
            (source as ScriptDefinitionDiscoverySource.Provider).implementationFqn.startsWith(ScriptDefinitionDiscoverySourceTest::class.java.name),
            "Expected the fake provider implementation class, got $source",
        )
    }

    @Test
    fun `test the bundled default definition reports its implementation class`() {
        val default = ScriptDefinitionProviderImpl.getInstance(project).cachedProvidedDefinitions.last()
        val source = default.compilationConfiguration[ScriptCompilationConfiguration.ide.discoverySource]

        assertInstanceOf(ScriptDefinitionDiscoverySource.Provider::class.java, source)
        assertTrue(
            (source as ScriptDefinitionDiscoverySource.Provider).implementationFqn.endsWith("BundledScriptDefinition"),
            "Expected the bundled definition class, got $source",
        )
    }

    @Test
    fun `test a definition built outside the cache still reports its source`() {
        // `defaultDefinition` builds a new object on every read, so this is not the instance the cache
        // holds. A configuration key travels with it; user data on the cached instance would not.
        val fresh = project.defaultDefinition
        val cached = ScriptDefinitionProviderImpl.getInstance(project).cachedProvidedDefinitions.last()

        assertNotSame(fresh, cached, "The test is pointless if both reads return one object")
        assertInstanceOf(ScriptDefinitionDiscoverySource.Provider::class.java, fresh.compilationConfiguration[ScriptCompilationConfiguration.ide.discoverySource])
    }

    @Test
    fun `test the provider id travels in the configuration`() {
        registerProvider(definitionFor("reported.kts"))

        val definition = ScriptDefinitionProviderImpl.getInstance(project).cachedProvidedDefinitions
            .first { it.fileExtension == "reported.kts" }

        // On the configuration and not on the instance, so a rebuilt definition still reports it
        // instead of falling back to the `other` bucket.
        assertEquals(PROVIDER_ID, definition.compilationConfiguration[ScriptCompilationConfiguration.ide.providerId])
    }

    @Test
    fun `test the source stays attached after the definition cache is invalidated`() {
        registerProvider(definitionFor("reloaded.kts"))
        assertNotNull(sourceOfDefinitionWith("reloaded.kts"), "The source must be attached on the first read")

        val definitionProvider = ScriptDefinitionProviderImpl.getInstance(project)
        definitionProvider.scheduleLoading()
        runBlocking { definitionProvider.awaitLoading() }

        assertInstanceOf(ScriptDefinitionDiscoverySource.Provider::class.java, sourceOfDefinitionWith("reloaded.kts"))
    }

    private fun sourceOfDefinitionWith(extension: String): ScriptDefinitionDiscoverySource? =
        ScriptDefinitionProviderImpl.getInstance(project).cachedProvidedDefinitions
            .first { it.fileExtension == extension }
            .compilationConfiguration[ScriptCompilationConfiguration.ide.discoverySource]

    private fun definitionFor(extension: String): ScriptDefinition = createScriptDefinitionFromTemplate(
        KotlinType(ScriptWithArgs::class),
        defaultJvmScriptingHostConfiguration,
        compilation = {
            fileExtension(extension)
            ide { acceptedLocations(ScriptAcceptedLocation.Everywhere) }
        },
    )

    private fun registerProvider(definition: ScriptDefinition) {
        project.registerExtension(
            ScriptDefinitionsProvider.EP_NAME,
            object : ScriptDefinitionsProvider {
                override val id: String = PROVIDER_ID
                override fun provideDefinitions(
                    baseHostConfiguration: ScriptingHostConfiguration,
                    loadedScriptDefinitions: List<ScriptDefinition>,
                ): Iterable<ScriptDefinition> = listOf(definition)
            },
            testRootDisposable,
        )
        runBlocking { ScriptDefinitionProviderImpl.getInstance(project).awaitLoading() }
    }
}
