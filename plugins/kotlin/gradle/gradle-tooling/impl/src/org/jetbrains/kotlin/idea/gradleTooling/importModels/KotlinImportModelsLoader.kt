// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.gradleTooling.importModels

import org.jetbrains.kotlin.importmodels.proto.BaseModel
import org.jetbrains.kotlin.importmodels.proto.CompilationUnitId
import org.jetbrains.kotlin.importmodels.proto.ProjectModel
import org.jetbrains.kotlin.tooling.core.KotlinToolingVersion

/**
 * Defines the required and optional model requests for [capability].
 * A Gradle project's `base` model determines which loaders apply. Several can apply to the same project.
 */
abstract class KotlinImportModelsLoader(
    val capability: BaseModel.Capability,
    val minKgpVersion: KotlinToolingVersion,
) {
    fun supports(baseModel: BaseModel, kgpVersion: KotlinToolingVersion): Boolean =
        capability in baseModel.capabilitiesList && kgpVersion >= minKgpVersion

    abstract fun load(requests: KotlinImportProjectRequests)

    protected val KotlinImportProjectRequests.compilationUnitIds: List<CompilationUnitId>
        get() = projectModel.compilationUnitIdsList
}

/**
 * Loaders in execution order. [KotlinImportTransportOptions] selects which ones run.
 * All projects use legacy import until `kotlin-import-models` publishes the per-compilation-unit
 * models needed by the JVM loader. Multiplatform import also requires `CAPABILITY_KOTLIN_MULTIPLATFORM`.
 */
fun KotlinImportTransportOptions.enabledLoaders(): List<KotlinImportModelsLoader> = emptyList()

/**
 * Collects results of [required] and [optional] requests in [KotlinImportModelsHolder].
 * Loaders that make the same request for a Gradle project share the cached result.
 */
class KotlinImportProjectRequests internal constructor(
    private val fetch: (KotlinImportModelRequest) -> KotlinImportModelFetchResult,
    val projectModel: ProjectModel,
) {
    private val payloads = LinkedHashMap<KotlinImportModelRequest, KotlinImportModelPayload>()
    private val failures = LinkedHashMap<KotlinImportModelRequest, KotlinImportModelFailure>()

    /**
     * Requests a model the IDE cannot import the project without.
     */
    fun required(request: KotlinImportModelRequest): ByteArray? = send(request, required = true)

    /**
     * Requests a model the IDE degrades without; a compatibility error is not a failure.
     */
    fun optional(request: KotlinImportModelRequest): ByteArray? = send(request, required = false)

    /**
     * Requests [primary] and, when KGP does not support its parameters, [fallback] instead. One of them is required.
     */
    fun requiredWithFallback(primary: KotlinImportModelRequest, fallback: KotlinImportModelRequest): ByteArray? {
        val result = fetch(primary)
        if (result is KotlinImportModelFetchResult.Error && result.type == ImportErrorType.ERROR_TYPE_UNSUPPORTED_MODEL_PARAMS) {
            return required(fallback)
        }
        return record(primary, result, required = true)
    }

    private fun send(request: KotlinImportModelRequest, required: Boolean): ByteArray? {
        payloads[request]?.let { return it.result }
        failures[request]?.let { memoized ->
            if (required && !memoized.required) {
                failures[request] = KotlinImportModelFailure(memoized.modelId, memoized.parameters, true, memoized.kind, memoized.message)
            }
            return null
        }
        return record(request, fetch(request), required)
    }

    private fun record(request: KotlinImportModelRequest, result: KotlinImportModelFetchResult, required: Boolean): ByteArray? {
        when (result) {
            is KotlinImportModelFetchResult.Model -> {
                payloads[request] = KotlinImportModelPayload(request.modelId, request.parameters, result.result)
                return result.result
            }
            is KotlinImportModelFetchResult.Error -> failures[request] = KotlinImportModelFailure(
                request.modelId,
                request.parameters,
                required,
                if (result.isCompatibilityError) KotlinImportModelFailure.Kind.UNSUPPORTED else KotlinImportModelFailure.Kind.ERROR,
                "${result.type}: ${result.message}",
            )
            KotlinImportModelFetchResult.Missing -> failures[request] = KotlinImportModelFailure(
                request.modelId,
                request.parameters,
                required,
                KotlinImportModelFailure.Kind.MISSING,
                "Gradle returned no model",
            )
            is KotlinImportModelFetchResult.Failure -> failures[request] = KotlinImportModelFailure(
                request.modelId,
                request.parameters,
                required,
                KotlinImportModelFailure.Kind.FETCH_FAILURE,
                result.cause.toString(),
            )
        }
        return null
    }

    fun toHolder(baseResult: ByteArray, projectResult: ByteArray): KotlinImportModelsHolder = KotlinImportModelsHolder(
        baseResult = baseResult,
        projectResult = projectResult,
        payloads = payloads.values.toList(),
        failures = failures.values.toList(),
    )
}

private typealias ImportErrorType = org.jetbrains.kotlin.importmodels.proto.Error.Type
