// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.jps

import com.intellij.compiler.server.BuildManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.registry.RegistryValue
import com.intellij.openapi.util.registry.RegistryValueListener
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinArtifactsDownloader
import org.jetbrains.kotlin.idea.core.KotlinPluginDisposable

/**
 * Clears the resident JPS build process state of the project when a registry key of
 * [KotlinJpsBuildProcessParametersProvider] changes its value, as [KotlinGlobalSettingsChangeListener] does for a
 * settings change.
 *
 * [BuildManager] preloads a process for the next build right after the previous one. The preloaded process keeps the
 * command line of that moment, and [BuildManager] takes it on the next build without computing the command line again.
 * A key change without this activity leaves the next build on the previous command line. That build runs the previous
 * Kotlin JPS builder and the previous system properties.
 */
class KotlinJpsBuildProcessParametersRegistryListener(
    private val clearBuildProcessState: (Project) -> Unit = { project ->
        BuildManager.getInstance()?.clearState(project)
    },
) : ProjectActivity {
    override suspend fun execute(project: Project) {
        if (project.isDefault) return

        val listener = object : RegistryValueListener {
            override fun afterValueChanged(value: RegistryValue) {
                if (!project.isDisposed) {
                    clearBuildProcessState(project)
                }
            }
        }
        affectingRegistryKeys.forEach { key ->
            Registry.get(key).addListener(listener, KotlinPluginDisposable.getInstance(project))
        }
    }
}

/**
 * Every registry key that [KotlinJpsBuildProcessParametersProvider] reads. A key that joins the provider joins this
 * list too. Otherwise, the first build after its change runs on the previous command line.
 */
private val affectingRegistryKeys = listOf(
    KotlinArtifactsDownloader.USE_BUILD_TOOLS_API_REGISTRY_KEY,
    KotlinJpsBuildProcessParametersProvider.INSTRUMENT_BYTECODE_REGISTRY_KEY,
)
