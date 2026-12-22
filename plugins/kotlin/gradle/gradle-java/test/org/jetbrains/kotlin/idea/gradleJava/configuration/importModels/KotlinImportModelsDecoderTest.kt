// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.gradleJava.configuration.importModels

import org.jetbrains.kotlin.idea.gradleTooling.importModels.KotlinImportModelFailure
import org.jetbrains.kotlin.idea.gradleTooling.importModels.KotlinImportModelsHolder
import org.jetbrains.kotlin.importmodels.KotlinImportModelIds
import org.jetbrains.kotlin.importmodels.proto.BaseModel
import org.jetbrains.kotlin.importmodels.proto.CompilationUnitId
import org.jetbrains.kotlin.importmodels.proto.ProjectModel
import org.jetbrains.kotlin.importmodels.proto.Result
import org.jetbrains.kotlin.importmodels.proto.Version
import org.jetbrains.kotlin.tooling.core.KotlinToolingVersion
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.jetbrains.kotlin.importmodels.internal.protobuf.com.google.protobuf.Any as ProtoAny
import org.jetbrains.kotlin.importmodels.internal.protobuf.com.google.protobuf.Message as ProtoMessage

/**
 * The IDE-side decoding of a [KotlinImportModelsHolder]: the `base` and `projectInformation` models and the failures
 * of the requests the plan issued.
 */
class KotlinImportModelsDecoderTest {
    private val baseResult: ByteArray = modelResult(
        BaseModel.newBuilder()
            .setId(KotlinImportModelIds.BASE)
            .setPluginVersion(version("2.5.20-dev-1000"))
            .addCapabilities(BaseModel.Capability.CAPABILITY_KOTLIN_JVM)
            .build(),
    )
    private val projectResult: ByteArray = modelResult(
        ProjectModel.newBuilder()
            .setId(KotlinImportModelIds.PROJECT_INFORMATION)
            .addCompilationUnitIds(CompilationUnitId.newBuilder().setValue(":app|jvm|main"))
            .build(),
    )

    @Test
    fun `decodes the base and the project model of a holder`() {
        val imported = KotlinImportModelsDecoder.decode(KotlinImportModelsHolder(baseResult, projectResult, emptyList(), emptyList()))

        assertEquals("2.5.20-dev-1000", imported.kgpVersion)
        assertEquals(setOf(BaseModel.Capability.CAPABILITY_KOTLIN_JVM), imported.capabilities)
        assertEquals(listOf(":app|jvm|main"), imported.projectModel.compilationUnitIdsList.map { it.value })
        assertEquals(emptyList(), imported.failures)
    }

    @Test
    fun `maps the failures of the holder with their required flag`() {
        val holder = KotlinImportModelsHolder(
            baseResult = baseResult,
            projectResult = projectResult,
            payloads = emptyList(),
            failures = listOf(
                KotlinImportModelFailure("compilationUnit", "unit-parameters".toByteArray(), required = true, kind = KotlinImportModelFailure.Kind.MISSING, message = "Gradle returned no model"),
                KotlinImportModelFailure("executions", null, required = false, kind = KotlinImportModelFailure.Kind.UNSUPPORTED, message = "ERROR_TYPE_UNSUPPORTED_MODEL_ID: not served"),
            ),
        )

        val imported = KotlinImportModelsDecoder.decode(holder)

        assertEquals(
            listOf(
                KotlinImportedModelFailure("compilationUnit", required = true, message = "MISSING: Gradle returned no model"),
                KotlinImportedModelFailure("executions", required = false, message = "UNSUPPORTED: ERROR_TYPE_UNSUPPORTED_MODEL_ID: not served"),
            ),
            imported.failures,
        )
    }

    @Test
    fun `a holder whose base model does not decode fails the decode`() {
        val holder = KotlinImportModelsHolder(byteArrayOf(0x7f, 0x1f), projectResult, emptyList(), emptyList())

        // The Protobuf runtime is relocated inside the artifact; a malformed envelope fails with its parse exception.
        assertFailsWith<org.jetbrains.kotlin.importmodels.internal.protobuf.com.google.protobuf.InvalidProtocolBufferException> {
            KotlinImportModelsDecoder.decode(holder)
        }
    }
}

private fun modelResult(model: ProtoMessage): ByteArray =
    Result.newBuilder().setModel(ProtoAny.pack(model)).build().toByteArray()

private fun version(version: String): Version {
    val parsed = KotlinToolingVersion(version)
    return Version.newBuilder()
        .setMajor(parsed.major)
        .setMinor(parsed.minor)
        .setPatch(parsed.patch)
        .apply { parsed.classifier?.let { setClassifier(it) } }
        .build()
}
