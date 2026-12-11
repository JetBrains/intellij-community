// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.gradleJava.configuration.importModels

import com.intellij.build.events.MessageEvent
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.project.ModuleData
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.util.ExternalSystemTelemetryUtil
import com.intellij.openapi.util.Key
import org.gradle.tooling.model.idea.IdeaModule
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.idea.gradle.KotlinIdeaGradleBundle
import org.jetbrains.kotlin.idea.gradleTooling.importModels.KotlinImportModelsHolder
import org.jetbrains.kotlin.idea.gradleTooling.importModels.KotlinImportModelsProvider
import org.jetbrains.kotlin.psi.UserDataProperty
import org.jetbrains.plugins.gradle.model.ProjectImportModelProvider
import org.jetbrains.plugins.gradle.service.project.AbstractProjectResolverExtension

/**
 * Imports Kotlin project data from Protobuf models provided by KGP.
 * Registers [KotlinImportModelsProvider], decodes [KotlinImportModelsHolder], and reports import failures.
 */
class KotlinImportModelsProjectResolverExtension : AbstractProjectResolverExtension() {

    override fun getToolingExtensionsClasses(): Set<Class<*>> = KotlinImportModelsProvider.MODEL_CLASSPATH

    override fun getModelProvider(): ProjectImportModelProvider =
        KotlinImportModelsProvider(KotlinImportModelsFlags.transportOptions(resolverCtx))

    override fun createModule(gradleModule: IdeaModule, projectDataNode: DataNode<ProjectData>): DataNode<ModuleData>? {
        val moduleNode = super.createModule(gradleModule, projectDataNode) ?: return null
        val holder = resolverCtx.getExtraProject(gradleModule, KotlinImportModelsHolder::class.java) ?: return moduleNode
        ExternalSystemTelemetryUtil.runWithSpan(projectDataNode.data.owner, "kotlin_import_models_createModule") {
            initializeModuleData(gradleModule, moduleNode, holder)
        }
        return moduleNode
    }

    private fun initializeModuleData(gradleModule: IdeaModule, moduleNode: DataNode<ModuleData>, holder: KotlinImportModelsHolder) {
        val moduleId = moduleNode.data.id
        val imported = try {
            KotlinImportModelsDecoder.decode(holder)
        } catch (e: Exception) {
            rethrowControlFlowException(e)
            LOG.warn("Kotlin import models: the models of '$moduleId' could not be decoded", e)
            reportIssue(
                MessageEvent.Kind.ERROR,
                KotlinIdeaGradleBundle.message("kotlin.import.models.issue.not.imported.title"),
                KotlinIdeaGradleBundle.message("kotlin.import.models.issue.not.imported.description", moduleId, e.toString()),
            )
            return
        }
        moduleNode.kotlinImportedProject = imported
        LOG.debug {
            "Kotlin import models: '$moduleId' (KGP ${imported.kgpVersion}, ${imported.capabilities}) " +
                    "has ${imported.projectModel.compilationUnitIdsCount} compilation units"
        }
        reportFailures(imported, moduleId)
    }

    private fun reportFailures(imported: KotlinImportedProject, moduleId: String) {
        val (required, optional) = imported.failures.partition { it.required }
        if (required.isNotEmpty()) {
            LOG.warn("Kotlin import models: '$moduleId' is imported without Kotlin configuration, required models are missing: $required")

            val details = required.joinToString("\n") { failure ->
                "${failure.modelId}: ${failure.message}"
            }

            reportIssue(
                MessageEvent.Kind.ERROR,
                KotlinIdeaGradleBundle.message("kotlin.import.models.issue.not.imported.title"),
                KotlinIdeaGradleBundle.message("kotlin.import.models.issue.not.imported.description", moduleId, details),
            )
        }
        if (optional.isNotEmpty()) {
            LOG.info("Kotlin import models: '$moduleId' lacks optional models: $optional")
        }
    }

    private fun reportIssue(kind: MessageEvent.Kind, title: String, description: String) {
        resolverCtx.report(kind, KotlinImportModelsBuildIssue(title, description))
    }

    companion object {
        private val LOG = Logger.getInstance(KotlinImportModelsProjectResolverExtension::class.java)
    }
}

private val KOTLIN_IMPORTED_PROJECT_KEY = Key.create<KotlinImportedProject>("org.jetbrains.kotlin.idea.gradleJava.importModels.importedProject")

/**
 * Decoded models for this module's Gradle project, available during resolution only when
 * the project uses Protobuf import. Tests use them to identify the import path.
 */
@get:ApiStatus.Internal
@set:ApiStatus.Internal
var DataNode<out ModuleData>.kotlinImportedProject: KotlinImportedProject? by UserDataProperty(KOTLIN_IMPORTED_PROJECT_KEY)
