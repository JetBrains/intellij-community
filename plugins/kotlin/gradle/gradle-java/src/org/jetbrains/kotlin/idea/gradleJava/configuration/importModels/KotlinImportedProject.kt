// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.gradleJava.configuration.importModels

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.Logger
import org.jetbrains.kotlin.idea.gradleTooling.importModels.KotlinImportModelFailure
import org.jetbrains.kotlin.idea.gradleTooling.importModels.KotlinImportModelPayload
import org.jetbrains.kotlin.idea.gradleTooling.importModels.KotlinImportModelsCodec
import org.jetbrains.kotlin.idea.gradleTooling.importModels.KotlinImportModelsCodec.KotlinImportModelException
import org.jetbrains.kotlin.idea.gradleTooling.importModels.KotlinImportModelsHolder
import org.jetbrains.kotlin.importmodels.KotlinImportModelIds
import org.jetbrains.kotlin.importmodels.proto.BaseModel
import org.jetbrains.kotlin.importmodels.proto.CompilationUnitId
import org.jetbrains.kotlin.importmodels.proto.CompilationUnitModel
import org.jetbrains.kotlin.importmodels.proto.DependenciesModel
import org.jetbrains.kotlin.importmodels.proto.ProjectModel

/**
 * Decoded Kotlin import models for one Gradle project.
 */
class KotlinImportedProject(
    val baseModel: BaseModel,
    val projectModel: ProjectModel,
    val units: List<KotlinImportedCompilationUnit>,
    val failures: List<KotlinImportedModelFailure>,
) {
    val kgpVersion: String = KotlinImportModelsCodec.versionString(baseModel.pluginVersion)

    val capabilities: Set<BaseModel.Capability> = baseModel.capabilitiesList.toSet()
}

/**
 * A compilation unit and its dependencies grouped by scope and coverage.
 */
class KotlinImportedCompilationUnit(
    val id: CompilationUnitId,
    val model: CompilationUnitModel,
    val dependencies: Map<KotlinImportedDependenciesKey, DependenciesModel>,
) {
    /**
     * `null` if KGP doesn't provide the compiler version.
     */
    val compilerVersion: String? =
        if (model.hasCompilerVersion()) KotlinImportModelsCodec.versionString(model.compilerVersion) else null

    /**
     * Returns dependencies for [scope] with `ALL` coverage, or `null` if unavailable.
     */
    fun dependencies(scope: DependenciesModel.Scope): DependenciesModel? =
        dependencies[KotlinImportedDependenciesKey(scope, DependenciesModel.Coverage.DEPENDENCY_COVERAGE_ALL)]
}

data class KotlinImportedDependenciesKey(val scope: DependenciesModel.Scope, val coverage: DependenciesModel.Coverage)

/**
 * KGP failed to provide the model (see [KotlinImportModelFailure]), or the IDE failed to decode it.
 *
 * @property required Whether the IDE needs the model to import the project.
 */
data class KotlinImportedModelFailure(
    val modelId: String,
    val compilationUnitId: String?,
    val required: Boolean,
    val message: String,
) {
    override fun toString(): String =
        if (compilationUnitId == null) "$modelId: $message" else "$modelId [$compilationUnitId]: $message"
}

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

        val failures = holder.failures.mapTo(ArrayList()) { failure ->
            KotlinImportedModelFailure(
                failure.modelId,
                compilationUnitIdOrNull(failure.modelId, failure.parameters),
                failure.required,
                "${failure.kind}: ${failure.message}",
            )
        }
        val unitModels = HashMap<String, CompilationUnitModel>()
        val dependencies = HashMap<String, MutableMap<KotlinImportedDependenciesKey, DependenciesModel>>()
        for (payload in holder.payloads) {
            try {
                when (payload.modelId) {
                    KotlinImportModelIds.COMPILATION_UNIT -> {
                        val parameters = KotlinImportModelsCodec.parseCompilationUnitParameters(payload.requiredParameters())
                        unitModels[parameters.compilationUnitId.value] = KotlinImportModelsCodec.parseModel<CompilationUnitModel>(payload.result)
                    }
                    KotlinImportModelIds.DEPENDENCIES -> {
                        val parameters = KotlinImportModelsCodec.parseDependenciesParameters(payload.requiredParameters())
                        val key = KotlinImportedDependenciesKey(parameters.scope, parameters.coverage)
                        dependencies.getOrPut(parameters.compilationUnitId.value) { HashMap() }[key] =
                            KotlinImportModelsCodec.parseModel<DependenciesModel>(payload.result)
                    }
                    else -> LOG.debug("Kotlin import models: ignoring the model '${payload.modelId}', the IDE does not read it")
                }
            } catch (e: Exception) {
                rethrowControlFlowException(e)
                failures += KotlinImportedModelFailure(
                    payload.modelId,
                    compilationUnitIdOrNull(payload.modelId, payload.parameters),
                    payload.required,
                    "could not be decoded: $e",
                )
            }
        }

        val units = projectModel.compilationUnitIdsList.mapNotNull { unitId ->
            val model = unitModels[unitId.value]
            if (model == null) {
                val reported = failures.any { it.modelId == KotlinImportModelIds.COMPILATION_UNIT && it.compilationUnitId == unitId.value }
                if (!reported) {
                    failures += KotlinImportedModelFailure(KotlinImportModelIds.COMPILATION_UNIT, unitId.value, required = true, "the model was not requested")
                }
                return@mapNotNull null
            }
            KotlinImportedCompilationUnit(unitId, model, dependencies[unitId.value].orEmpty())
        }
        return KotlinImportedProject(baseModel, projectModel, units, failures)
    }

    private fun KotlinImportModelPayload.requiredParameters(): ByteArray =
        parameters ?: error("the '$modelId' model was requested without parameters")

    private fun compilationUnitIdOrNull(modelId: String, parameters: ByteArray?): String? {
        if (parameters == null) return null
        return try {
            when (modelId) {
                KotlinImportModelIds.COMPILATION_UNIT -> KotlinImportModelsCodec.parseCompilationUnitParameters(parameters).compilationUnitId.value
                KotlinImportModelIds.DEPENDENCIES -> KotlinImportModelsCodec.parseDependenciesParameters(parameters).compilationUnitId.value
                else -> null
            }
        } catch (e: Exception) {
            rethrowControlFlowException(e)
            null
        }
    }
}
