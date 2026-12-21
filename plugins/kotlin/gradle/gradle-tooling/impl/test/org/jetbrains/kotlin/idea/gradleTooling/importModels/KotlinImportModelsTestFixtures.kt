// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.gradleTooling.importModels

import com.intellij.gradle.toolingExtension.modelAction.GradleModelController
import com.intellij.gradle.toolingExtension.modelAction.GradleModelController.GradleModelFetchRequest.GradleExecutionMode
import org.gradle.api.Action
import org.gradle.tooling.model.BuildIdentifier
import org.gradle.tooling.model.Model
import org.gradle.tooling.model.ProjectIdentifier
import org.gradle.tooling.model.gradle.BasicGradleProject
import org.gradle.tooling.model.gradle.GradleBuild
import org.gradle.tooling.model.internal.ImmutableDomainObjectSet
import org.jetbrains.kotlin.importmodels.KotlinGradleModel
import org.jetbrains.kotlin.importmodels.KotlinImportModelIds
import org.jetbrains.kotlin.importmodels.ModelRequest
import org.jetbrains.kotlin.importmodels.proto.ArtifactPath
import org.jetbrains.kotlin.importmodels.proto.BaseModel
import org.jetbrains.kotlin.importmodels.proto.BinaryDependency
import org.jetbrains.kotlin.importmodels.proto.CompilationUnitId
import org.jetbrains.kotlin.importmodels.proto.CompilationUnitModel
import org.jetbrains.kotlin.importmodels.proto.DependenciesModel
import org.jetbrains.kotlin.importmodels.proto.MavenCoordinates
import org.jetbrains.kotlin.importmodels.proto.ProjectModel
import org.jetbrains.kotlin.importmodels.proto.Result
import org.jetbrains.kotlin.importmodels.proto.SourceRoot
import org.jetbrains.kotlin.importmodels.proto.Version
import org.jetbrains.kotlin.tooling.core.KotlinToolingVersion
import org.jetbrains.plugins.gradle.model.ProjectImportModelProvider.GradleModelConsumer
import org.jetbrains.plugins.gradle.tooling.ModelBuilderService
import java.io.File
import java.lang.reflect.Proxy
import org.jetbrains.kotlin.importmodels.proto.Error as ImportError
import org.jetbrains.kotlin.importmodels.internal.protobuf.com.google.protobuf.Any as ProtoAny
import org.jetbrains.kotlin.importmodels.internal.protobuf.com.google.protobuf.Message as ProtoMessage

internal const val KGP_VERSION_WITH_MODELS = "2.5.20-dev-8861"

internal fun modelResult(model: ProtoMessage): ByteArray =
    Result.newBuilder().setModel(ProtoAny.pack(model)).build().toByteArray()

internal fun errorResult(type: ImportError.Type, message: String = type.name): ByteArray =
    Result.newBuilder().setError(ImportError.newBuilder().setErrorType(type).setErrorMessage(message)).build().toByteArray()

internal fun version(version: String): Version {
    val parsed = KotlinToolingVersion(version)
    return Version.newBuilder()
        .setMajor(parsed.major)
        .setMinor(parsed.minor)
        .setPatch(parsed.patch)
        .apply { parsed.classifier?.let { setClassifier(it) } }
        .build()
}

internal fun baseModel(
    kgpVersion: String = KGP_VERSION_WITH_MODELS,
    capabilities: List<BaseModel.Capability> = listOf(BaseModel.Capability.CAPABILITY_KOTLIN_JVM),
): BaseModel = BaseModel.newBuilder()
    .setId(KotlinImportModelIds.BASE)
    .setPluginVersion(version(kgpVersion))
    .addAllCapabilities(capabilities)
    .build()

internal fun unitId(value: String): CompilationUnitId = CompilationUnitId.newBuilder().setValue(value).build()

internal fun projectModel(vararg unitIds: String): ProjectModel = ProjectModel.newBuilder()
    .setId(KotlinImportModelIds.PROJECT_INFORMATION)
    .addAllCompilationUnitIds(unitIds.map(::unitId))
    .build()

internal fun unitRequest(unit: String): KotlinImportModelRequest = KotlinImportModelRequest.compilationUnit(unitId(unit))

internal fun dependenciesRequest(unit: String, scope: DependenciesModel.Scope, coverage: DependenciesModel.Coverage): KotlinImportModelRequest =
    KotlinImportModelRequest.dependencies(unitId(unit), scope, coverage)

/** The JVM compilation [unit], named after the last segment of its id, as KGP serves it. */
internal fun compilationUnitModel(unit: String, kgpVersion: String = KGP_VERSION_WITH_MODELS): CompilationUnitModel {
    val name = unit.substringAfterLast('|')
    return CompilationUnitModel.newBuilder()
        .setId(KotlinImportModelIds.COMPILATION_UNIT)
        .setParameters(CompilationUnitModel.Parameters.newBuilder().setCompilationUnitId(unitId(unit)))
        .setName(name)
        .setTargetName("jvm")
        .setPlatform(CompilationUnitModel.Platform.PLATFORM_JVM)
        .setPurpose(if (name == "test") CompilationUnitModel.Purpose.COMPILATION_PURPOSE_TEST else CompilationUnitModel.Purpose.COMPILATION_PURPOSE_MAIN)
        .addOutputs(CompilationUnitModel.Output.newBuilder().setPath("build/classes/kotlin/$name").setKind(CompilationUnitModel.Output.Kind.OUTPUT_KIND_CLASSES))
        .addSourceRoots(SourceRoot.newBuilder().setPath("src/$name/kotlin").setKind(SourceRoot.Kind.SOURCE_ROOT_KIND_SOURCE).setIsPureKotlin(true))
        .setCompilerVersion(version(kgpVersion))
        .build()
}

/** The [scope] classpath of [unit]: one binary artifact under one root. */
internal fun dependenciesModel(
    unit: String,
    scope: DependenciesModel.Scope,
    coverage: DependenciesModel.Coverage = DependenciesModel.Coverage.DEPENDENCY_COVERAGE_ALL,
): DependenciesModel {
    val module = if (scope == DependenciesModel.Scope.DEPENDENCY_SCOPE_COMPILER_PLUGIN) "kotlin-allopen-compiler-plugin-embeddable" else "kotlin-stdlib"
    return DependenciesModel.newBuilder()
        .setId(KotlinImportModelIds.DEPENDENCIES)
        .setParameters(DependenciesModel.Parameters.newBuilder().setCompilationUnitId(unitId(unit)).setScope(scope).setCoverage(coverage))
        .addArtifactRoots("/gradle/caches/modules-2")
        .addClasspathEntries(
            DependenciesModel.ClasspathEntry.newBuilder().setBinary(
                BinaryDependency.newBuilder()
                    .setCoordinates(MavenCoordinates.newBuilder().setGroup("org.jetbrains.kotlin").setModule(module).setVersion("2.4.20"))
                    .setArtifactPath(ArtifactPath.newBuilder().setRootIndex(0).setRelativePath("$module-2.4.20.jar"))
            )
        )
        .build()
}

/** A Gradle project of the root build at [rootDir] with the given Gradle [path]. */
internal fun fakeGradleProject(path: String, rootDir: File = File("/builds/root")): BasicGradleProject {
    val classLoader = BasicGradleProject::class.java.classLoader
    val buildIdentifier = Proxy.newProxyInstance(classLoader, arrayOf(BuildIdentifier::class.java)) { _, method, _ ->
        when (method.name) {
            "getRootDir" -> rootDir
            "toString" -> "build ${rootDir.path}"
            "hashCode" -> rootDir.hashCode()
            "equals" -> error("not used")
            else -> error("unexpected call BuildIdentifier.${method.name}")
        }
    } as BuildIdentifier
    val projectIdentifier = Proxy.newProxyInstance(classLoader, arrayOf(ProjectIdentifier::class.java)) { _, method, _ ->
        when (method.name) {
            "getBuildIdentifier" -> buildIdentifier
            "getProjectPath" -> path
            "toString" -> "project $path"
            "hashCode" -> path.hashCode()
            else -> error("unexpected call ProjectIdentifier.${method.name}")
        }
    } as ProjectIdentifier
    val name = path.substringAfterLast(':').ifEmpty { rootDir.name }
    return Proxy.newProxyInstance(classLoader, arrayOf(BasicGradleProject::class.java)) { proxy, method, args ->
        when (method.name) {
            "getPath" -> path
            "getName" -> name
            "getProjectIdentifier" -> projectIdentifier
            "getProjectDirectory" -> if (path == ":") rootDir else File(rootDir, path.trimStart(':').replace(':', '/'))
            "toString" -> "project '$path'"
            "hashCode" -> path.hashCode()
            "equals" -> proxy === args!![0]
            else -> error("unexpected call BasicGradleProject.${method.name}")
        }
    } as BasicGradleProject
}

internal fun fakeGradleBuild(vararg projects: BasicGradleProject): GradleBuild {
    val classLoader = GradleBuild::class.java.classLoader
    return Proxy.newProxyInstance(classLoader, arrayOf(GradleBuild::class.java)) { proxy, method, args ->
        when (method.name) {
            "getProjects" -> ImmutableDomainObjectSet.of(projects.toList())
            "getRootProject" -> projects.first()
            "toString" -> "build"
            "hashCode" -> 1
            "equals" -> proxy === args!![0]
            else -> error("unexpected call GradleBuild.${method.name}")
        }
    } as GradleBuild
}

/** Records the models a provider publishes. */
internal class RecordingModelConsumer : GradleModelConsumer {
    val projectModels = ArrayList<Triple<String, kotlin.Any, Class<*>>>()

    override fun consumeBuildModel(buildModel: org.gradle.tooling.model.BuildModel, `object`: kotlin.Any, clazz: Class<*>) {
        error("build models are not expected")
    }

    override fun consumeProjectModel(projectModel: BasicGradleProject, `object`: kotlin.Any, clazz: Class<*>) {
        projectModels += Triple(projectModel.path, `object`, clazz)
    }

    inline fun <reified T> modelsOf(): List<T> = projectModels.map { it.second }.filterIsInstance<T>()
}

/**
 * A controller that answers Kotlin import model requests from a script and records every request, including the
 * requests of the legacy models.
 */
@Suppress("NonExtendableApiUsage")
internal class FakeKotlinModelController : GradleModelController {
    private val answers = HashMap<Pair<String, KotlinImportModelRequest>, ByteArray>()
    private val exceptions = HashMap<Pair<String, KotlinImportModelRequest>, RuntimeException>()

    /** Every import model request, as (project path, request). */
    val importModelRequests = ArrayList<Pair<String, KotlinImportModelRequest>>()

    /** Every non-parameterized model request, as (project path, model class). */
    val legacyModelRequests = ArrayList<Pair<String, Class<*>>>()

    /** The number of times [request] of [project] was sent. */
    fun requestCount(project: BasicGradleProject, request: KotlinImportModelRequest): Int =
        importModelRequests.count { it.first == project.path && it.second == request }

    fun answer(project: BasicGradleProject, request: KotlinImportModelRequest, result: ByteArray): FakeKotlinModelController {
        answers[project.path to request] = result
        return this
    }

    fun answerWith(project: BasicGradleProject, request: KotlinImportModelRequest, model: ProtoMessage): FakeKotlinModelController =
        answer(project, request, modelResult(model))

    fun answerWithError(project: BasicGradleProject, request: KotlinImportModelRequest, type: ImportError.Type): FakeKotlinModelController =
        answer(project, request, errorResult(type))

    fun failWith(project: BasicGradleProject, request: KotlinImportModelRequest, exception: RuntimeException): FakeKotlinModelController {
        exceptions[project.path to request] = exception
        return this
    }

    /**
     * A Kotlin project with the compilation units [unitIds], served as the KGP of [KGP_VERSION_WITH_MODELS] does:
     * `base`, `projectInformation`, and per unit `compilationUnit` and the `ALL` coverage of the `COMPILE` and
     * `COMPILER_PLUGIN` dependencies; the `LOCAL` coverage answers `UNSUPPORTED_MODEL_PARAMS`.
     * A later answer for the same request replaces the served one.
     */
    fun serveKotlinProject(
        project: BasicGradleProject,
        vararg unitIds: String,
        kgpVersion: String = KGP_VERSION_WITH_MODELS,
        capabilities: List<BaseModel.Capability> = listOf(BaseModel.Capability.CAPABILITY_KOTLIN_JVM),
    ): FakeKotlinModelController {
        answerWith(project, KotlinImportModelRequest.BASE, baseModel(kgpVersion, capabilities))
        answerWith(project, KotlinImportModelRequest.PROJECT_INFORMATION, projectModel(*unitIds))
        for (unit in unitIds) {
            answerWith(project, unitRequest(unit), compilationUnitModel(unit, kgpVersion))
            for (scope in listOf(DependenciesModel.Scope.DEPENDENCY_SCOPE_COMPILE, DependenciesModel.Scope.DEPENDENCY_SCOPE_COMPILER_PLUGIN)) {
                answerWithError(project, dependenciesRequest(unit, scope, DependenciesModel.Coverage.DEPENDENCY_COVERAGE_LOCAL), ImportError.Type.ERROR_TYPE_UNSUPPORTED_MODEL_PARAMS)
                answerWith(project, dependenciesRequest(unit, scope, DependenciesModel.Coverage.DEPENDENCY_COVERAGE_ALL), dependenciesModel(unit, scope))
            }
        }
        return this
    }

    override fun <M : kotlin.Any> fetchModelOrNull(modelClass: Class<M>): M? = null

    override fun <Target : Model, M : kotlin.Any> fetchModelOrNull(target: Target, modelClass: Class<M>): M? {
        legacyModelRequests += (target as BasicGradleProject).path to modelClass
        return null
    }

    override fun <Target : Model, M : kotlin.Any, Parameter : kotlin.Any> fetchModelOrNull(
        target: Target,
        modelClass: Class<M>,
        modelParameterClass: Class<Parameter>,
        modelParameterInitializer: Action<in Parameter>,
    ): M? {
        if (modelClass != KotlinGradleModel::class.java) {
            legacyModelRequests += (target as BasicGradleProject).path to modelClass
            return null
        }
        check(modelParameterClass == ModelRequest::class.java) { "unexpected parameter type $modelParameterClass" }
        val parameters = CapturingModelRequest()
        @Suppress("UNCHECKED_CAST")
        modelParameterInitializer.execute(parameters as Parameter)
        val key = (target as BasicGradleProject).path to KotlinImportModelRequest(
            parameters.kotlinModelId ?: error("the model id is not set"),
            parameters.kotlinModelParameters,
        )
        importModelRequests += key
        exceptions[key]?.let { throw it }
        val result = answers[key] ?: return null
        @Suppress("UNCHECKED_CAST")
        return KotlinGradleModelResult(result) as M
    }

    /** Every batch request executed: its model class, execution mode and the value of its [ModelBuilderService.Parameter]. */
    val batchModelRequests = ArrayList<BatchModelRequest>()

    data class BatchModelRequest(val modelClass: Class<*>, val executionMode: GradleExecutionMode, val parameterValue: String?)

    override fun <M : kotlin.Any> fetchRequest(
        buildModels: Collection<GradleBuild>,
        modelClass: Class<M>,
    ): GradleModelController.GradleModelFetchRequest<M> = RecordingModelFetchRequest(this, modelClass)

    private class RecordingModelFetchRequest<Model : kotlin.Any>(
        private val controller: FakeKotlinModelController,
        private val modelClass: Class<Model>,
    ) : GradleModelController.GradleModelFetchRequest<Model> {
        private var executionMode = GradleExecutionMode.DEFAULT
        private var parameterValue: String? = null

        override fun modelLevel(targetLevel: GradleModelController.GradleModelFetchRequest.GradleModelLevel) = this

        override fun executionMode(executionMode: GradleExecutionMode): GradleModelController.GradleModelFetchRequest<Model> {
            this.executionMode = executionMode
            return this
        }

        override fun traversalMode(traversalMode: GradleModelController.GradleModelFetchRequest.GradleTraversalMode) = this

        override fun <Parameter : kotlin.Any> parameter(
            parameterClass: Class<Parameter>,
            parameterInitializer: Action<in Parameter>,
        ): GradleModelController.GradleModelFetchRequest<Model> {
            check(parameterClass == ModelBuilderService.Parameter::class.java) { "unexpected parameter type $parameterClass" }
            val parameter = object : ModelBuilderService.Parameter {
                private var value: String? = null
                override fun getValue(): String? = value
                override fun setValue(value: String?) {
                    this.value = value
                }
            }
            @Suppress("UNCHECKED_CAST")
            parameterInitializer.execute(parameter as Parameter)
            parameterValue = parameter.value
            return this
        }

        override fun optionalModel(optionalModel: Boolean) = this

        override fun suppressFailures(suppressFailures: Boolean) = this

        override fun execute(modelConsumer: GradleModelConsumer) {
            controller.batchModelRequests += BatchModelRequest(modelClass, executionMode, parameterValue)
        }
    }

    private class CapturingModelRequest : ModelRequest {
        override var kotlinModelId: String? = null
        override var kotlinModelParameters: ByteArray? = null
    }

    private class KotlinGradleModelResult(private val result: ByteArray) : KotlinGradleModel {
        override val kotlinModelResult: ByteArray get() = result
    }
}
