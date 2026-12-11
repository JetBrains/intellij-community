// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.gradleJava.configuration.importModels

import com.intellij.openapi.diagnostic.Logger
import org.jetbrains.kotlin.idea.gradleTooling.importModels.KotlinImportModelFailure
import org.jetbrains.kotlin.idea.gradleTooling.importModels.KotlinImportModelsCodec
import org.jetbrains.kotlin.idea.gradleTooling.importModels.KotlinImportModelsCodec.KotlinImportModelException
import org.jetbrains.kotlin.idea.gradleTooling.importModels.KotlinImportModelsHolder
import org.jetbrains.kotlin.importmodels.proto.BaseModel
import org.jetbrains.kotlin.importmodels.proto.ProjectModel

/**
 * Decoded Kotlin import models for one Gradle project.
 */
class KotlinImportedProject(
    val baseModel: BaseModel,
    val projectModel: ProjectModel,
    val failures: List<KotlinImportedModelFailure>,
) {
    val kgpVersion: String = KotlinImportModelsCodec.versionString(baseModel.pluginVersion)

    val capabilities: Set<BaseModel.Capability> = baseModel.capabilitiesList.toSet()
}

/**
 * KGP failed to provide the model (see [KotlinImportModelFailure]), or the IDE failed to decode it.
 *
 * @property required Whether the IDE needs the model to import the project.
 */
data class KotlinImportedModelFailure(
    val modelId: String,
    val required: Boolean,
    val message: String,
)

/** Turns a [KotlinImportModelsHolder] into a [KotlinImportedProject]. */
object KotlinImportModelsDecoder {
    private val LOG = Logger.getInstance(KotlinImportModelsDecoder::class.java)

    /**
     * Decodes [holder]. Missing models are reported in [KotlinImportedProject.failures].
     *
     * @throws KotlinImportModelException if KGP reports an error for `base` or `projectInformation`.
     */
    fun decode(holder: KotlinImportModelsHolder): KotlinImportedProject {
        val baseModel = KotlinImportModelsCodec.parseModel<BaseModel>(holder.baseResult)
        val projectModel = KotlinImportModelsCodec.parseModel<ProjectModel>(holder.projectResult)

        val failures = holder.failures.map { failure ->
            KotlinImportedModelFailure(failure.modelId, failure.required, "${failure.kind}: ${failure.message}")
        }
        for (payload in holder.payloads) {
            LOG.debug("Kotlin import models: ignoring the model '${payload.modelId}', the IDE does not read it")
        }

        return KotlinImportedProject(baseModel, projectModel, failures)
    }
}
