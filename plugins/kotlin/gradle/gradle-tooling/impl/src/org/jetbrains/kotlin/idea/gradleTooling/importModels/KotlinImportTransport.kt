// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.gradleTooling.importModels

import com.intellij.gradle.toolingExtension.modelAction.GradleModelController
import org.gradle.tooling.BuildCancelledException
import org.gradle.tooling.model.gradle.BasicGradleProject
import org.jetbrains.kotlin.importmodels.KotlinGradleModel
import org.jetbrains.kotlin.importmodels.KotlinImportModelIds
import org.jetbrains.kotlin.importmodels.ModelRequest
import org.jetbrains.kotlin.importmodels.proto.BaseModel
import org.jetbrains.kotlin.importmodels.proto.CompilationUnitId
import org.jetbrains.kotlin.importmodels.proto.DependenciesModel
import org.jetbrains.kotlin.tooling.core.KotlinToolingVersion
import java.io.Serializable
import java.util.concurrent.CancellationException
import org.jetbrains.kotlin.importmodels.proto.Error as ImportError

/**
 * A Tooling API request for a Kotlin import model, with the model ID and serialized parameters.
 */
class KotlinImportModelRequest(val modelId: String, val parameters: ByteArray?) {
    override fun equals(other: Any?): Boolean =
        other is KotlinImportModelRequest && modelId == other.modelId && parameters.contentEquals(other.parameters)

    override fun hashCode(): Int = 31 * modelId.hashCode() + parameters.contentHashCode()

    override fun toString(): String = if (parameters == null) modelId else "$modelId(${parameters.size} bytes)"

    companion object {
        val BASE: KotlinImportModelRequest = KotlinImportModelRequest(KotlinImportModelIds.BASE, null)

        val PROJECT_INFORMATION: KotlinImportModelRequest = KotlinImportModelRequest(KotlinImportModelIds.PROJECT_INFORMATION, null)

        fun compilationUnit(unitId: CompilationUnitId): KotlinImportModelRequest =
            KotlinImportModelRequest(KotlinImportModelIds.COMPILATION_UNIT, KotlinImportModelsCodec.compilationUnitParameters(unitId))

        fun dependencies(
            unitId: CompilationUnitId,
            scope: DependenciesModel.Scope,
            coverage: DependenciesModel.Coverage,
        ): KotlinImportModelRequest = KotlinImportModelRequest(
            KotlinImportModelIds.DEPENDENCIES,
            KotlinImportModelsCodec.dependenciesParameters(unitId, scope, coverage),
        )
    }
}

/**
 * The outcome of one [KotlinImportModelRequest].
 */
sealed class KotlinImportModelFetchResult {
    class Model(val result: ByteArray) : KotlinImportModelFetchResult()

    class Error(val type: ImportError.Type, val message: String) : KotlinImportModelFetchResult() {
        val isCompatibilityError: Boolean get() = KotlinImportTransportSupport.isCompatibilityError(type)
    }

    /** Gradle returned no model: there is no Kotlin import model builder for the project, or the builder failed. */
    object Missing : KotlinImportModelFetchResult()

    class Failure(val cause: Throwable) : KotlinImportModelFetchResult()
}

fun GradleModelController.fetchKotlinImportModel(
    project: BasicGradleProject,
    request: KotlinImportModelRequest,
): KotlinImportModelFetchResult {
    val transportModel = try {
        fetchModelOrNull(project, KotlinGradleModel::class.java, ModelRequest::class.java) { parameters ->
            parameters.kotlinModelId = request.modelId
            parameters.kotlinModelParameters = request.parameters
        }
    } catch (e: Exception) {
        if (e is CancellationException || e is InterruptedException || e is BuildCancelledException) throw e
        return KotlinImportModelFetchResult.Failure(e)
    }
    return classifyKotlinImportModelResult(transportModel?.kotlinModelResult)
}

fun classifyKotlinImportModelResult(result: ByteArray?): KotlinImportModelFetchResult {
    if (result == null) return KotlinImportModelFetchResult.Missing
    return try {
        val error = KotlinImportModelsCodec.errorOrNull(result)
        if (error == null) KotlinImportModelFetchResult.Model(result)
        else KotlinImportModelFetchResult.Error(error.errorType, error.errorMessage)
    } catch (e: Exception) {
        KotlinImportModelFetchResult.Failure(e)
    }
}

data class KotlinImportTransportOptions(
    val enabled: Boolean,
) : Serializable {
    companion object {
        private const val serialVersionUID: Long = 1L

        val DISABLED: KotlinImportTransportOptions = KotlinImportTransportOptions(enabled = false)
    }
}

object KotlinImportTransportSupport {
    val MIN_KGP_VERSION: KotlinToolingVersion = KotlinToolingVersion("2.5.20-dev-8861")

    private val COMPATIBILITY_ERROR_TYPES = setOf(
        ImportError.Type.ERROR_TYPE_UNKNOWN_MODEL_ID,
        ImportError.Type.ERROR_TYPE_UNSUPPORTED_MODEL_ID,
        ImportError.Type.ERROR_TYPE_UNSUPPORTED_MODEL_PARAMS,
    )


    fun isCompatibilityError(errorType: ImportError.Type): Boolean = errorType in COMPATIBILITY_ERROR_TYPES
    fun kgpVersionOrNull(baseModel: BaseModel): KotlinToolingVersion? {
        if (!baseModel.hasPluginVersion()) return null
        return try {
            KotlinToolingVersion(KotlinImportModelsCodec.versionString(baseModel.pluginVersion))
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
