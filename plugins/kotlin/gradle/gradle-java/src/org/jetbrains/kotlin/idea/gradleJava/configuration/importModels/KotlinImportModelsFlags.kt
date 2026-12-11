// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.gradleJava.configuration.importModels

import com.intellij.openapi.util.Key
import com.intellij.openapi.util.registry.Registry
import org.jetbrains.kotlin.idea.gradleTooling.importModels.KotlinImportTransportOptions
import org.jetbrains.plugins.gradle.service.project.ProjectResolverContext

/**
 * IDE settings for importing Protobuf models from KGP. The resolver reads them once per Gradle sync.
 */
object KotlinImportModelsFlags {
    const val ENABLED_REGISTRY_KEY: String = "kotlin.gradle.import.models.enabled.preview"

    /**
     * Allows CI to enable Kotlin import models for all Gradle import tests
     * without changing individual test configurations.
     */
    const val TEST_SYSTEM_PROPERTY: String = "kotlin.gradle.import.models.enabled.preview"

    fun isEnabled(): Boolean = Registry.`is`(ENABLED_REGISTRY_KEY, false)

    /**
     * All Kotlin model providers in this sync need the same options because they share
     * the import decision for each project in the Gradle daemon.
     */
    fun transportOptions(resolverCtx: ProjectResolverContext): KotlinImportTransportOptions {
        if (!isEnabled()) return KotlinImportTransportOptions.DISABLED
        // Android Studio requests variant-specific legacy models; the transport has no counterpart for that request yet
        val androidRequestKey = Key.findKeyByName("IS_ANDROID_PLUGIN_REQUESTING_KOTLIN_GRADLE_MODEL_KEY")
        if (androidRequestKey != null && resolverCtx.getUserData(androidRequestKey) != null) return KotlinImportTransportOptions.DISABLED
        return KotlinImportTransportOptions(enabled = true)
    }
}
