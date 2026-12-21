// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.gradleJava.configuration.importModels

import org.jetbrains.kotlin.idea.gradleTooling.importModels.KotlinImportModelFailure
import org.jetbrains.kotlin.idea.gradleTooling.importModels.KotlinImportModelPayload
import org.jetbrains.kotlin.idea.gradleTooling.importModels.KotlinImportModelsCodec
import org.jetbrains.kotlin.idea.gradleTooling.importModels.KotlinImportModelsHolder
import org.jetbrains.kotlin.importmodels.KotlinImportModelIds
import org.jetbrains.kotlin.importmodels.proto.ArtifactPath
import org.jetbrains.kotlin.importmodels.proto.BaseModel
import org.jetbrains.kotlin.importmodels.proto.BinaryDependency
import org.jetbrains.kotlin.importmodels.proto.CompilationUnitId
import org.jetbrains.kotlin.importmodels.proto.CompilationUnitModel
import org.jetbrains.kotlin.importmodels.proto.DependenciesModel
import org.jetbrains.kotlin.importmodels.proto.DependenciesModel.Coverage.DEPENDENCY_COVERAGE_ALL
import org.jetbrains.kotlin.importmodels.proto.DependenciesModel.Coverage.DEPENDENCY_COVERAGE_LOCAL
import org.jetbrains.kotlin.importmodels.proto.DependenciesModel.Scope.DEPENDENCY_SCOPE_COMPILE
import org.jetbrains.kotlin.importmodels.proto.DependenciesModel.Scope.DEPENDENCY_SCOPE_COMPILER_PLUGIN
import org.jetbrains.kotlin.importmodels.proto.ProjectModel
import org.jetbrains.kotlin.importmodels.proto.Result
import org.jetbrains.kotlin.importmodels.proto.Version
import org.jetbrains.kotlin.tooling.core.KotlinToolingVersion
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import org.jetbrains.kotlin.importmodels.internal.protobuf.com.google.protobuf.Any as ProtoAny
import org.jetbrains.kotlin.importmodels.internal.protobuf.com.google.protobuf.Message as ProtoMessage

/**
 * The IDE-side decoding of a [KotlinImportModelsHolder]: the `base` and `projectInformation` models, the compilation
 * units with their dependencies, and the failures of the requests the plan issued.
 */
class KotlinImportModelsDecoderTest {
    private val main = ":app|jvm|main"
    private val test = ":app|jvm|test"

    private val baseResult: ByteArray = modelResult(
        BaseModel.newBuilder()
            .setId(KotlinImportModelIds.BASE)
            .setPluginVersion(version("2.5.20-dev-1000"))
            .addCapabilities(BaseModel.Capability.CAPABILITY_KOTLIN_JVM)
            .build(),
    )

    private fun projectResult(vararg units: String): ByteArray = modelResult(
        ProjectModel.newBuilder()
            .setId(KotlinImportModelIds.PROJECT_INFORMATION)
            .addAllCompilationUnitIds(units.map(::unitId))
            .build(),
    )

    private fun holder(
        units: List<String>,
        payloads: List<KotlinImportModelPayload> = emptyList(),
        failures: List<KotlinImportModelFailure> = emptyList(),
    ) = KotlinImportModelsHolder(baseResult, projectResult(*units.toTypedArray()), payloads, failures)

    @Test
    fun `decodes the units of the project with their dependencies, in the order of the project model`() {
        val imported = KotlinImportModelsDecoder.decode(
            holder(
                units = listOf(main, test),
                payloads = listOf(
                    unitPayload(test),
                    dependenciesPayload(test, DEPENDENCY_SCOPE_COMPILE, DEPENDENCY_COVERAGE_ALL),
                    unitPayload(main),
                    dependenciesPayload(main, DEPENDENCY_SCOPE_COMPILE, DEPENDENCY_COVERAGE_ALL),
                    dependenciesPayload(main, DEPENDENCY_SCOPE_COMPILER_PLUGIN, DEPENDENCY_COVERAGE_ALL),
                ),
            ),
        )

        assertEquals("2.5.20-dev-1000", imported.kgpVersion)
        assertEquals(setOf(BaseModel.Capability.CAPABILITY_KOTLIN_JVM), imported.capabilities)
        assertEquals(listOf(main, test), imported.units.map { it.id.value })
        assertEquals(listOf("main", "test"), imported.units.map { it.model.name })
        assertEquals(listOf("2.5.20-dev-1000", null), imported.units.map { it.compilerVersion })
        val mainUnit = imported.units.first()
        assertEquals(
            setOf(
                KotlinImportedDependenciesKey(DEPENDENCY_SCOPE_COMPILE, DEPENDENCY_COVERAGE_ALL),
                KotlinImportedDependenciesKey(DEPENDENCY_SCOPE_COMPILER_PLUGIN, DEPENDENCY_COVERAGE_ALL),
            ),
            mainUnit.dependencies.keys,
        )
        assertEquals(listOf("kotlin-compiler-plugin.jar"), mainUnit.dependencies(DEPENDENCY_SCOPE_COMPILER_PLUGIN)!!.artifactNames())
        assertEquals(listOf("kotlin-stdlib.jar"), imported.units.last().dependencies(DEPENDENCY_SCOPE_COMPILE)!!.artifactNames())
        assertEquals(emptyList(), imported.failures)
    }

    @Test
    fun `the dependencies of a scope are its ALL coverage, a LOCAL answer never substitutes for it`() {
        val both = KotlinImportModelsDecoder.decode(
            holder(
                units = listOf(main),
                payloads = listOf(
                    unitPayload(main),
                    dependenciesPayload(main, DEPENDENCY_SCOPE_COMPILE, DEPENDENCY_COVERAGE_LOCAL),
                    dependenciesPayload(main, DEPENDENCY_SCOPE_COMPILE, DEPENDENCY_COVERAGE_ALL),
                ),
            ),
        ).units.single()
        val localOnly = KotlinImportModelsDecoder.decode(
            holder(units = listOf(main), payloads = listOf(unitPayload(main), dependenciesPayload(main, DEPENDENCY_SCOPE_COMPILE, DEPENDENCY_COVERAGE_LOCAL))),
        ).units.single()

        assertEquals(DEPENDENCY_COVERAGE_ALL, both.dependencies(DEPENDENCY_SCOPE_COMPILE)!!.parameters.coverage)
        assertNull(localOnly.dependencies(DEPENDENCY_SCOPE_COMPILE), "a LOCAL answer may omit entries")
        assertEquals(
            DEPENDENCY_COVERAGE_LOCAL,
            localOnly.dependencies.getValue(KotlinImportedDependenciesKey(DEPENDENCY_SCOPE_COMPILE, DEPENDENCY_COVERAGE_LOCAL)).parameters.coverage,
            "the LOCAL answer is kept by its key",
        )
        assertNull(localOnly.dependencies(DEPENDENCY_SCOPE_COMPILER_PLUGIN))
    }

    @Test
    fun `maps the failures of the holder with their unit and required flag`() {
        val holder = holder(
            units = listOf(main, test),
            payloads = listOf(unitPayload(main)),
            failures = listOf(
                KotlinImportModelFailure(
                    KotlinImportModelIds.COMPILATION_UNIT,
                    KotlinImportModelsCodec.compilationUnitParameters(unitId(test)),
                    required = true,
                    kind = KotlinImportModelFailure.Kind.MISSING,
                    message = "Gradle returned no model",
                ),
                KotlinImportModelFailure(
                    KotlinImportModelIds.DEPENDENCIES,
                    KotlinImportModelsCodec.dependenciesParameters(unitId(main), DEPENDENCY_SCOPE_COMPILER_PLUGIN, DEPENDENCY_COVERAGE_ALL),
                    required = false,
                    kind = KotlinImportModelFailure.Kind.UNSUPPORTED,
                    message = "ERROR_TYPE_UNSUPPORTED_MODEL_PARAMS: not served",
                ),
            ),
        )

        val imported = KotlinImportModelsDecoder.decode(holder)

        assertEquals(listOf(main), imported.units.map { it.id.value })
        assertEquals(
            listOf(
                KotlinImportedModelFailure(KotlinImportModelIds.COMPILATION_UNIT, test, required = true, message = "MISSING: Gradle returned no model"),
                KotlinImportedModelFailure(
                    KotlinImportModelIds.DEPENDENCIES,
                    main,
                    required = false,
                    message = "UNSUPPORTED: ERROR_TYPE_UNSUPPORTED_MODEL_PARAMS: not served",
                ),
            ),
            imported.failures,
            "the unit whose model failed is reported once",
        )
        assertEquals(
            "${KotlinImportModelIds.COMPILATION_UNIT} [$test]: MISSING: Gradle returned no model",
            imported.failures.first().toString(),
            "the sync issue names the unit of a per-unit model",
        )
    }

    @Test
    fun `a unit whose model was not requested is a required failure`() {
        val imported = KotlinImportModelsDecoder.decode(holder(units = listOf(main)))

        assertEquals(emptyList(), imported.units)
        assertEquals(
            listOf(KotlinImportedModelFailure(KotlinImportModelIds.COMPILATION_UNIT, main, required = true, message = "the model was not requested")),
            imported.failures,
        )
    }

    @Test
    fun `a per-unit model that does not decode is a failure of its unit only, required as its request`() {
        for ((scope, required) in listOf(DEPENDENCY_SCOPE_COMPILE to true, DEPENDENCY_SCOPE_COMPILER_PLUGIN to false)) {
            val brokenDependencies = KotlinImportModelPayload(
                KotlinImportModelIds.DEPENDENCIES,
                KotlinImportModelsCodec.dependenciesParameters(unitId(test), scope, DEPENDENCY_COVERAGE_ALL),
                required,
                byteArrayOf(0x7f, 0x1f),
            )
            val imported = KotlinImportModelsDecoder.decode(
                holder(units = listOf(main, test), payloads = listOf(unitPayload(main), unitPayload(test), brokenDependencies)),
            )

            assertEquals(listOf(main, test), imported.units.map { it.id.value }, "$scope")
            val failure = imported.failures.single()
            assertEquals(
                Triple(KotlinImportModelIds.DEPENDENCIES, test, required),
                Triple(failure.modelId, failure.compilationUnitId, failure.required),
                "$scope",
            )
        }
    }

    @Test
    fun `a model the IDE does not read is ignored`() {
        val unknown = KotlinImportModelPayload("executions", null, false, baseResult)

        val imported = KotlinImportModelsDecoder.decode(holder(units = listOf(main), payloads = listOf(unknown, unitPayload(main))))

        assertEquals(listOf(main), imported.units.map { it.id.value })
        assertEquals(emptyList(), imported.failures)
    }

    @Test
    fun `a holder whose base model does not decode fails the decode`() {
        val holder = KotlinImportModelsHolder(byteArrayOf(0x7f, 0x1f), projectResult(main), emptyList(), emptyList())

        // The Protobuf runtime is relocated inside the artifact; a malformed envelope fails with its parse exception.
        assertFailsWith<org.jetbrains.kotlin.importmodels.internal.protobuf.com.google.protobuf.InvalidProtocolBufferException> {
            KotlinImportModelsDecoder.decode(holder)
        }
    }

    private fun unitPayload(unit: String): KotlinImportModelPayload {
        val name = unit.substringAfterLast('|')
        val model = CompilationUnitModel.newBuilder()
            .setId(KotlinImportModelIds.COMPILATION_UNIT)
            .setParameters(CompilationUnitModel.Parameters.newBuilder().setCompilationUnitId(unitId(unit)))
            .setName(name)
            .setPlatform(CompilationUnitModel.Platform.PLATFORM_JVM)
            .apply { if (name == "main") setCompilerVersion(version("2.5.20-dev-1000")) }
            .build()
        return KotlinImportModelPayload(KotlinImportModelIds.COMPILATION_UNIT, KotlinImportModelsCodec.compilationUnitParameters(unitId(unit)), true, modelResult(model))
    }

    private fun dependenciesPayload(unit: String, scope: DependenciesModel.Scope, coverage: DependenciesModel.Coverage): KotlinImportModelPayload {
        val artifact = if (scope == DEPENDENCY_SCOPE_COMPILER_PLUGIN) "kotlin-compiler-plugin.jar" else "kotlin-stdlib.jar"
        val model = DependenciesModel.newBuilder()
            .setId(KotlinImportModelIds.DEPENDENCIES)
            .setParameters(DependenciesModel.Parameters.newBuilder().setCompilationUnitId(unitId(unit)).setScope(scope).setCoverage(coverage))
            .addArtifactRoots("/gradle/caches")
            .addClasspathEntries(
                DependenciesModel.ClasspathEntry.newBuilder().setBinary(
                    BinaryDependency.newBuilder().setArtifactPath(ArtifactPath.newBuilder().setRootIndex(0).setRelativePath(artifact))
                )
            )
            .build()
        return KotlinImportModelPayload(
            KotlinImportModelIds.DEPENDENCIES,
            KotlinImportModelsCodec.dependenciesParameters(unitId(unit), scope, coverage),
            scope == DEPENDENCY_SCOPE_COMPILE,
            modelResult(model),
        )
    }

    private fun DependenciesModel.artifactNames(): List<String> = classpathEntriesList.map { it.binary.artifactPath.relativePath }
}

private fun unitId(value: String): CompilationUnitId = CompilationUnitId.newBuilder().setValue(value).build()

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
