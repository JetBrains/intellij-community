// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.gradleTooling.importModels

import org.jetbrains.kotlin.importmodels.internal.protobuf.com.google.protobuf.Any
import org.jetbrains.kotlin.importmodels.internal.protobuf.com.google.protobuf.Message
import org.jetbrains.kotlin.importmodels.proto.BaseModel
import org.jetbrains.kotlin.importmodels.proto.CompilationUnitId
import org.jetbrains.kotlin.importmodels.proto.CompilationUnitModel
import org.jetbrains.kotlin.importmodels.proto.DependenciesModel
import org.jetbrains.kotlin.importmodels.proto.ProjectModel
import org.jetbrains.kotlin.importmodels.proto.Result
import org.jetbrains.kotlin.importmodels.proto.Version
import org.jetbrains.kotlin.importmodels.proto.Error as ImportError

/**
 * Parses `KotlinGradleModel.kotlinModelResult` and returns the model or throws [KotlinImportModelException]
 * with the error type from [ImportError]
 */
object KotlinImportModelsCodec {

    class KotlinImportModelException(val errorType: ImportError.Type, message: String) : RuntimeException(message)

    fun errorOrNull(result: ByteArray): ImportError? {
        val parsed = Result.parseFrom(result)
        return if (parsed.hasError()) parsed.error else null
    }
    inline fun <reified T : Message> parseModel(result: ByteArray): T =
        unwrapModel(result).unpack(T::class.java)

    fun compilationUnitParameters(unitId: CompilationUnitId): ByteArray =
        CompilationUnitModel.Parameters.newBuilder().setCompilationUnitId(unitId).build().toByteArray()

    fun dependenciesParameters(
        unitId: CompilationUnitId,
        scope: DependenciesModel.Scope,
        coverage: DependenciesModel.Coverage,
    ): ByteArray = DependenciesModel.Parameters.newBuilder()
        .setCompilationUnitId(unitId)
        .setScope(scope)
        .setCoverage(coverage)
        .build()
        .toByteArray()

    fun parseCompilationUnitParameters(parameters: ByteArray): CompilationUnitModel.Parameters =
        CompilationUnitModel.Parameters.parseFrom(parameters)

    fun parseDependenciesParameters(parameters: ByteArray): DependenciesModel.Parameters =
        DependenciesModel.Parameters.parseFrom(parameters)

    /**
     * Formats [Version] as `major.minor.patch[-classifier]` for `KotlinToolingVersion`
     *
     * Important: do not use `Version.toString()` because it renders a multi-line debug text
     */
    fun versionString(version: Version): String = buildString {
        append(version.major).append('.').append(version.minor).append('.').append(version.patch)
        if (version.classifier.isNotEmpty()) append('-').append(version.classifier)
    }

    @PublishedApi
    internal fun unwrapModel(result: ByteArray): Any = run {
        val parsed = Result.parseFrom(result)
        if (parsed.hasError()) {
            val error = parsed.error
            throw KotlinImportModelException(error.errorType, error.errorMessage)
        }
        check(parsed.hasModel()) { "Kotlin import model result carries neither a model nor an error" }
        parsed.model
    }
}
