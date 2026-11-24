// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.jps

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * KTIJ-40922: a registry key of [KotlinJpsBuildProcessParametersProvider] feeds the command line of the build process.
 * A change of the key must cancel the preloaded build processes of the project. Without the cancellation, the next
 * build runs in a process launched for the previous key value. That process holds the previous Kotlin JPS builder.
 */
class KotlinJpsBuildProcessParametersRegistryListenerTest : BasePlatformTestCase() {
    fun `test a change of a provider key cancels the preloaded build processes of the project`() {
        val cancelledProjects = mutableListOf<Project>()
        val listener = KotlinJpsBuildProcessParametersRegistryListener { cancelledProjects.add(it) }
        timeoutRunBlocking { listener.execute(project) }

        setKey("kotlin.jps.use.build.tools.api", true)
        setKey("kotlin.jps.use.build.tools.api", false)
        setKey("kotlin.jps.instrument.bytecode", true)

        assertEquals(
            "Every change of a provider key must cancel the preloaded build processes",
            List(3) { project },
            cancelledProjects,
        )
    }

    fun `test a change of another key keeps the preloaded build processes`() {
        val cancelledProjects = mutableListOf<Project>()
        val listener = KotlinJpsBuildProcessParametersRegistryListener { cancelledProjects.add(it) }
        timeoutRunBlocking { listener.execute(project) }

        // a Kotlin JPS registry key that does not feed the build process command line
        setKey("kotlin.jps.cache.external.system.id", true)

        assertEquals(emptyList<Project>(), cancelledProjects)
    }

    /**
     * Writes the value without reading the previous one: the light fixture declares no default for the Kotlin plugin
     * keys, so a required-value read, as in `RegistryValue.asBoolean()`, fails with a `MissingResourceException`.
     */
    private fun setKey(key: String, value: Boolean) {
        val registryValue = Registry.get(key)
        registryValue.setValue(value)
        Disposer.register(testRootDisposable) { registryValue.resetToDefault() }
    }
}
