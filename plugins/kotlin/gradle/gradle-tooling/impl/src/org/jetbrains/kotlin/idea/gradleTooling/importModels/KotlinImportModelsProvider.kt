// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.gradleTooling.importModels

import com.intellij.gradle.toolingExtension.modelAction.GradleModelController
import org.gradle.tooling.model.gradle.GradleBuild
import org.jetbrains.kotlin.importmodels.KotlinGradleModel
import org.jetbrains.kotlin.tooling.core.KotlinToolingVersion
import org.jetbrains.plugins.gradle.model.ProjectImportModelProvider
import org.jetbrains.plugins.gradle.model.ProjectImportModelProvider.GradleModelConsumer

/**
 * Fetches Kotlin import models and publishes one [KotlinImportModelsHolder] per Gradle project
 * selected by [KotlinImportTransportSession]. Legacy providers exclude those projects
 * via [excludeProjectsImportedByTransport].
 *
 * Gradle handles requests sequentially within a project. Only `base` and `projectInformation`
 * need to be fetched in order.
 */
data class KotlinImportModelsProvider(
    private val options: KotlinImportTransportOptions,
) : ProjectImportModelProvider {

    override fun populateModels(
        modelController: GradleModelController,
        buildModels: Collection<GradleBuild>,
        modelConsumer: GradleModelConsumer,
    ) {
        if (!options.enabled) return
        val session = KotlinImportTransportSession.of(modelController)
        for (buildModel in buildModels) {
            for (gradleProject in buildModel.projects) {
                val decision = session.decisionFor(gradleProject, options) as? KotlinImportTransportDecision.ImportModels ?: continue
                val holder = session.load(gradleProject, decision)
                modelConsumer.consumeProjectModel(gradleProject, holder, KotlinImportModelsHolder::class.java)
            }
        }
    }

    companion object {
        val MODEL_CLASSPATH: Set<Class<*>> = setOf(
            KotlinImportModelsProvider::class.java,   // Module: intellij.kotlin.gradle.tooling.impl
            KotlinGradleModel::class.java,            // Library: kotlin-import-models
            KotlinToolingVersion::class.java,         // Library: kotlin-tooling-core
            Unit::class.java,                         // Library: kotlin-stdlib
        )
    }
}
