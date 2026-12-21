// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.gradleTooling.importModels

import com.intellij.gradle.toolingExtension.modelAction.GradleModelController.GradleModelFetchRequest.GradleExecutionMode
import org.gradle.api.invocation.Gradle
import org.gradle.tooling.model.gradle.BasicGradleProject
import org.jetbrains.kotlin.idea.gradleTooling.AndroidAwareGradleModelProvider
import org.jetbrains.kotlin.idea.gradleTooling.IdeaMppProjectProvider
import org.jetbrains.kotlin.idea.gradleTooling.KotlinMPPGradleModel
import org.jetbrains.kotlin.importmodels.KotlinImportModelIds
import org.jetbrains.kotlin.importmodels.proto.BaseModel
import org.jetbrains.kotlin.importmodels.proto.DependenciesModel.Coverage.DEPENDENCY_COVERAGE_ALL
import org.jetbrains.kotlin.importmodels.proto.DependenciesModel.Coverage.DEPENDENCY_COVERAGE_LOCAL
import org.jetbrains.kotlin.importmodels.proto.DependenciesModel.Scope.DEPENDENCY_SCOPE_COMPILE
import org.jetbrains.kotlin.importmodels.proto.DependenciesModel.Scope.DEPENDENCY_SCOPE_COMPILER_PLUGIN
import org.jetbrains.kotlin.importmodels.proto.ProjectModel
import org.jetbrains.plugins.gradle.tooling.MessageReporter
import org.jetbrains.plugins.gradle.tooling.ModelBuilderContext
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.util.concurrent.CancellationException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.jetbrains.kotlin.idea.gradleTooling.KotlinGradleModel as LegacyKotlinGradleModel
import org.jetbrains.kotlin.importmodels.proto.Error as ImportError

/**
 * Tests per-project import selection, model requests, and the projects the legacy requests exclude with a scripted KGP.
 * All providers share a session configured with [KotlinJvmImportModelsLoader] because the production loader registry is still empty.
 */
class KotlinImportTransportSessionTest {
    private val options = KotlinImportTransportOptions(enabled = true)
    private val app = fakeGradleProject(":app")
    private val lib = fakeGradleProject(":lib")
    private val appMain = ":app|jvm|main"
    private val appTest = ":app|jvm|test"

    private fun sessionWithPlan(controller: FakeKotlinModelController): KotlinImportTransportSession =
        KotlinImportTransportSession.of(controller) { listOf(KotlinJvmImportModelsLoader) }

    @Test
    fun `a disabled transport leaves every project to the legacy models without a request`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain)

        val decision = KotlinImportTransportSession.of(controller).decisionFor(app, KotlinImportTransportOptions.DISABLED)

        assertIs<KotlinImportTransportDecision.Legacy>(decision)
        assertEquals(emptyList(), controller.importModelRequests)
    }

    @Test
    fun `a project without the Kotlin import model builder stays on the legacy import`() {
        val controller = FakeKotlinModelController()

        assertIs<KotlinImportTransportDecision.Legacy>(sessionWithPlan(controller).decisionFor(app, options))
        assertEquals(listOf(":app" to KotlinImportModelRequest.BASE), controller.importModelRequests)
    }

    @Test
    fun `a KGP that does not know the base model stays on the legacy import`() {
        val controller = FakeKotlinModelController()
            .answerWithError(app, KotlinImportModelRequest.BASE, ImportError.Type.ERROR_TYPE_UNKNOWN_MODEL_ID)

        assertIs<KotlinImportTransportDecision.Legacy>(sessionWithPlan(controller).decisionFor(app, options))
    }

    @Test
    fun `a KGP that fails on the base model stays on the legacy import`() {
        val controller = FakeKotlinModelController()
            .answerWithError(app, KotlinImportModelRequest.BASE, ImportError.Type.ERROR_TYPE_INTERNAL_ERROR)

        assertIs<KotlinImportTransportDecision.Legacy>(sessionWithPlan(controller).decisionFor(app, options))
    }

    @Test
    fun `a base model request that fails stays on the legacy import`() {
        val controller = FakeKotlinModelController()
            .failWith(app, KotlinImportModelRequest.BASE, IllegalStateException("daemon failure"))

        assertIs<KotlinImportTransportDecision.Legacy>(sessionWithPlan(controller).decisionFor(app, options))
    }

    @Test
    fun `a base model that cannot be decoded stays on the legacy import`() {
        val controller = FakeKotlinModelController()
            .answer(app, KotlinImportModelRequest.BASE, byteArrayOf(0x7f, 0x1f))

        assertIs<KotlinImportTransportDecision.Legacy>(sessionWithPlan(controller).decisionFor(app, options))
    }

    @Test
    fun `a base model without a plugin version stays on the legacy import`() {
        val baseWithoutVersion = BaseModel.newBuilder()
            .addAllCapabilities(listOf(BaseModel.Capability.CAPABILITY_KOTLIN_JVM))
            .build()
        val controller = FakeKotlinModelController()
            .answerWith(app, KotlinImportModelRequest.BASE, baseWithoutVersion)

        assertIs<KotlinImportTransportDecision.Legacy>(sessionWithPlan(controller).decisionFor(app, options))
    }

    @Test
    fun `a KGP older than the supported line stays on the legacy import`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain, kgpVersion = "2.4.20")

        assertIs<KotlinImportTransportDecision.Legacy>(sessionWithPlan(controller).decisionFor(app, options))
        assertEquals(1, controller.importModelRequests.size, "the version gate must not request anything else")
    }

    @Test
    fun `a KGP that reports no capability the plan serves stays on the legacy import`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain, capabilities = emptyList())

        val decision = sessionWithPlan(controller).decisionFor(app, options)

        assertIs<KotlinImportTransportDecision.Legacy>(decision)
        assertEquals(1, controller.importModelRequests.size, "the capability gate must not request anything else")
    }

    @Test
    fun `the production registry serves no plan, so a supporting KGP keeps the legacy import`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain)

        // No plan passed: this is the session every provider of a sync builds, with KotlinImportTransportOptions.enabledLoaders.
        val decision = KotlinImportTransportSession.of(controller).decisionFor(app, options)

        assertIs<KotlinImportTransportDecision.Legacy>(decision)
        assertEquals(1, controller.importModelRequests.size, "no plan means no projectInformation request")
    }

    @Test
    fun `a KGP that serves base but not projectInformation stays on the legacy import`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain)
        controller.answerWithError(app, KotlinImportModelRequest.PROJECT_INFORMATION, ImportError.Type.ERROR_TYPE_UNSUPPORTED_MODEL_ID)

        assertIs<KotlinImportTransportDecision.Legacy>(sessionWithPlan(controller).decisionFor(app, options))
    }

    @Test
    fun `a projectInformation model that cannot be decoded stays on the legacy import`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain)
        controller.answer(app, KotlinImportModelRequest.PROJECT_INFORMATION, byteArrayOf(0x7f, 0x1f))

        assertIs<KotlinImportTransportDecision.Legacy>(sessionWithPlan(controller).decisionFor(app, options))
    }

    @Test
    fun `the transport takes a project whose base and projectInformation serve`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain)

        val decision = assertIs<KotlinImportTransportDecision.ImportModels>(sessionWithPlan(controller).decisionFor(app, options))

        assertEquals(listOf(KotlinJvmImportModelsLoader), decision.loaders)
        assertEquals(baseModel(), KotlinImportModelsCodec.parseModel<BaseModel>(decision.baseResult))
        assertEquals(projectModel(appMain), KotlinImportModelsCodec.parseModel<ProjectModel>(decision.projectResult))
        assertEquals(
            listOf(":app" to KotlinImportModelRequest.BASE, ":app" to KotlinImportModelRequest.PROJECT_INFORMATION),
            controller.importModelRequests,
        )
    }

    @Test
    fun `the decision is made once per project and sync`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain)
        val session = sessionWithPlan(controller)

        val first = session.decisionFor(app, options)
        val second = session.decisionFor(app, options)

        assertTrue(first === second)
        assertEquals(1, controller.requestCount(app, KotlinImportModelRequest.BASE))
        assertTrue(sessionWithPlan(controller) === session, "one session per controller")
    }

    @Test
    fun `the JVM plan collects the unit and its dependencies, and reuses the models fetched during the decision`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain, appTest)
        val session = sessionWithPlan(controller)

        val holder = session.load(app, assertIs(session.decisionFor(app, options)))

        assertEquals(
            listOf(appMain, appTest).flatMap { unit ->
                listOf(
                    unitRequest(unit) to true,
                    dependenciesRequest(unit, DEPENDENCY_SCOPE_COMPILE, DEPENDENCY_COVERAGE_ALL) to true,
                    dependenciesRequest(unit, DEPENDENCY_SCOPE_COMPILER_PLUGIN, DEPENDENCY_COVERAGE_ALL) to false,
                )
            },
            holder.payloads.map { KotlinImportModelRequest(it.modelId, it.parameters) to it.required },
        )
        assertEquals(emptyList(), holder.failures)
        assertEquals(1, controller.requestCount(app, KotlinImportModelRequest.PROJECT_INFORMATION), "the decision answer is reused")
        assertEquals(baseModel(), KotlinImportModelsCodec.parseModel<BaseModel>(holder.baseResult))
        assertEquals(projectModel(appMain, appTest), KotlinImportModelsCodec.parseModel<ProjectModel>(holder.projectResult))
    }

    @Test
    fun `the JVM plan names the unit, the scope and the coverage in the parameters of its requests`() {
        val unit = unitRequest(appMain)
        val dependencies = dependenciesRequest(appMain, DEPENDENCY_SCOPE_COMPILER_PLUGIN, DEPENDENCY_COVERAGE_ALL)

        assertEquals(KotlinImportModelIds.COMPILATION_UNIT, unit.modelId)
        assertEquals(appMain, KotlinImportModelsCodec.parseCompilationUnitParameters(unit.parameters!!).compilationUnitId.value)
        assertEquals(KotlinImportModelIds.DEPENDENCIES, dependencies.modelId)
        val parameters = KotlinImportModelsCodec.parseDependenciesParameters(dependencies.parameters!!)
        assertEquals(
            Triple(appMain, DEPENDENCY_SCOPE_COMPILER_PLUGIN, DEPENDENCY_COVERAGE_ALL),
            Triple(parameters.compilationUnitId.value, parameters.scope, parameters.coverage),
        )
    }

    @Test
    fun `the JVM plan asks for the ALL coverage only, even when KGP serves LOCAL`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain)
        for (scope in listOf(DEPENDENCY_SCOPE_COMPILE, DEPENDENCY_SCOPE_COMPILER_PLUGIN)) {
            controller.answerWith(app, dependenciesRequest(appMain, scope, DEPENDENCY_COVERAGE_LOCAL), dependenciesModel(appMain, scope, DEPENDENCY_COVERAGE_LOCAL))
        }
        val session = sessionWithPlan(controller)

        val holder = session.load(app, assertIs(session.decisionFor(app, options)))

        for (scope in listOf(DEPENDENCY_SCOPE_COMPILE, DEPENDENCY_SCOPE_COMPILER_PLUGIN)) {
            assertEquals(0, controller.requestCount(app, dependenciesRequest(appMain, scope, DEPENDENCY_COVERAGE_LOCAL)), "$scope LOCAL")
            assertEquals(1, controller.requestCount(app, dependenciesRequest(appMain, scope, DEPENDENCY_COVERAGE_ALL)), "$scope ALL")
        }
        assertEquals(emptyList(), holder.failures)
    }

    @Test
    fun `compile dependencies KGP does not serve are a required failure`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain)
        val all = dependenciesRequest(appMain, DEPENDENCY_SCOPE_COMPILE, DEPENDENCY_COVERAGE_ALL)
        controller.answerWithError(app, all, ImportError.Type.ERROR_TYPE_UNSUPPORTED_MODEL_PARAMS)
        val session = sessionWithPlan(controller)

        val holder = session.load(app, assertIs(session.decisionFor(app, options)))

        val failure = holder.failures.single()
        assertEquals(all, KotlinImportModelRequest(failure.modelId, failure.parameters))
        assertEquals(true to KotlinImportModelFailure.Kind.UNSUPPORTED, failure.required to failure.kind)
    }

    @Test
    fun `a required model KGP answers with an error is a required failure, an optional one is not`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain)
        controller.answerWithError(app, unitRequest(appMain), ImportError.Type.ERROR_TYPE_INTERNAL_ERROR)
        controller.answerWithError(
            app,
            dependenciesRequest(appMain, DEPENDENCY_SCOPE_COMPILER_PLUGIN, DEPENDENCY_COVERAGE_ALL),
            ImportError.Type.ERROR_TYPE_UNSUPPORTED_MODEL_PARAMS,
        )
        val session = sessionWithPlan(controller)

        val holder = session.load(app, assertIs(session.decisionFor(app, options)))

        assertEquals(
            listOf(
                Triple(KotlinImportModelIds.COMPILATION_UNIT, true, KotlinImportModelFailure.Kind.ERROR),
                Triple(KotlinImportModelIds.DEPENDENCIES, false, KotlinImportModelFailure.Kind.UNSUPPORTED),
            ),
            holder.failures.map { Triple(it.modelId, it.required, it.kind) },
        )
    }

    @Test
    fun `WRONG_MODEL_PARAMS is a failure of the request, not a model this KGP lacks`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain)
        controller.answerWithError(
            app,
            dependenciesRequest(appMain, DEPENDENCY_SCOPE_COMPILER_PLUGIN, DEPENDENCY_COVERAGE_ALL),
            ImportError.Type.ERROR_TYPE_WRONG_MODEL_PARAMS,
        )
        val session = sessionWithPlan(controller)

        val holder = session.load(app, assertIs(session.decisionFor(app, options)))

        assertFalse(KotlinImportTransportSupport.isCompatibilityError(ImportError.Type.ERROR_TYPE_WRONG_MODEL_PARAMS))
        assertEquals(listOf(false to KotlinImportModelFailure.Kind.ERROR), holder.failures.map { it.required to it.kind })
    }

    @Test
    fun `a failed Tooling API call during the plan is a failure of that model only`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain, appTest)
        controller.failWith(app, unitRequest(appTest), IllegalStateException("boom"))
        val session = sessionWithPlan(controller)

        val holder = session.load(app, assertIs(session.decisionFor(app, options)))

        val failure = holder.failures.single()
        assertEquals(unitRequest(appTest), KotlinImportModelRequest(failure.modelId, failure.parameters))
        assertEquals(KotlinImportModelFailure.Kind.FETCH_FAILURE, failure.kind)
        assertEquals(5, holder.payloads.size, "the other models of the project are collected")
    }

    @Test
    fun `the provider serves no plan and publishes nothing for a supporting KGP`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain)
        val consumer = RecordingModelConsumer()

        KotlinImportModelsProvider(options).populateModels(controller, listOf(fakeGradleBuild(app, lib)), consumer)

        assertEquals(emptyList(), consumer.projectModels)
        assertEquals(
            listOf(":app" to KotlinImportModelRequest.BASE, ":lib" to KotlinImportModelRequest.BASE),
            controller.importModelRequests,
            "every project is decided, and the decision serves no plan",
        )
    }

    @Test
    fun `a disabled provider sends nothing`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain)
        val consumer = RecordingModelConsumer()

        KotlinImportModelsProvider(KotlinImportTransportOptions.DISABLED).populateModels(controller, listOf(fakeGradleBuild(app)), consumer)

        assertEquals(emptyList(), controller.importModelRequests)
        assertEquals(emptyList(), consumer.projectModels)
    }

    @Test
    fun `the legacy JVM provider keeps its batch request and excludes the projects the transport imports`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain)
        sessionWithPlan(controller) // the session every provider of this sync shares
        val provider = AndroidAwareGradleModelProvider(
            androidPluginIsRequestingVariantSpecificModels = false,
            executionMode = GradleExecutionMode.PARALLEL,
            importModelsOptions = options,
        )

        provider.populateModels(controller, listOf(fakeGradleBuild(app, lib)), RecordingModelConsumer())

        val request = controller.batchModelRequests.single()
        assertEquals(LegacyKotlinGradleModel::class.java to GradleExecutionMode.PARALLEL, request.modelClass to request.executionMode)
        assertTrue(app.isListedIn(request.parameterValue), "the builder answers no model for the project the transport takes")
        assertFalse(lib.isListedIn(request.parameterValue), "the builder builds the model of a project the transport does not take")
        assertEquals(emptyList(), controller.legacyModelRequests, "no project is fetched on its own")
    }

    @Test
    fun `the legacy multiplatform provider keeps its batch request and excludes the projects the transport imports`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain)
        sessionWithPlan(controller)

        IdeaMppProjectProvider(GradleExecutionMode.SEQUENTIAL, options)
            .populateModels(controller, listOf(fakeGradleBuild(app, lib)), RecordingModelConsumer())

        val request = controller.batchModelRequests.single()
        assertEquals(KotlinMPPGradleModel::class.java to GradleExecutionMode.SEQUENTIAL, request.modelClass to request.executionMode)
        assertTrue(app.isListedIn(request.parameterValue))
        assertFalse(lib.isListedIn(request.parameterValue))
    }

    @Test
    fun `the order of the providers does not change the decisions or their cost`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain)
        sessionWithPlan(controller)
        val build = listOf(fakeGradleBuild(app, lib))

        IdeaMppProjectProvider(GradleExecutionMode.PARALLEL, options).populateModels(controller, build, RecordingModelConsumer())
        val consumer = RecordingModelConsumer()
        KotlinImportModelsProvider(options).populateModels(controller, build, consumer)

        assertTrue(app.isListedIn(controller.batchModelRequests.single().parameterValue), "the legacy provider ran first and still excludes :app")
        assertEquals(listOf(":app"), consumer.projectModels.map { it.first })
        assertEquals(1, controller.requestCount(app, KotlinImportModelRequest.BASE), "the decision is made once and shared")
        assertEquals(1, controller.requestCount(lib, KotlinImportModelRequest.BASE))
    }

    @Test
    fun `the legacy providers send no parameter when the transport imports no project or is disabled`() {
        val noPlan = FakeKotlinModelController().serveKotlinProject(app, appMain) // the production loader registry serves no plan
        AndroidAwareGradleModelProvider(false, GradleExecutionMode.PARALLEL, options)
            .populateModels(noPlan, listOf(fakeGradleBuild(app, lib)), RecordingModelConsumer())
        val disabled = FakeKotlinModelController().serveKotlinProject(app, appMain)
        IdeaMppProjectProvider(GradleExecutionMode.PARALLEL, KotlinImportTransportOptions.DISABLED)
            .populateModels(disabled, listOf(fakeGradleBuild(app, lib)), RecordingModelConsumer())

        assertEquals(null, noPlan.batchModelRequests.single().parameterValue)
        assertEquals(null, disabled.batchModelRequests.single().parameterValue)
        assertEquals(emptyList(), disabled.importModelRequests, "a disabled transport decides nothing")
    }

    @Test
    fun `the Android request keeps its parameter and excludes no project next to it`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain)
        sessionWithPlan(controller)

        AndroidAwareGradleModelProvider(true, GradleExecutionMode.PARALLEL, options)
            .populateModels(controller, listOf(fakeGradleBuild(app)), RecordingModelConsumer())

        assertEquals("*", controller.batchModelRequests.single().parameterValue)
        assertEquals(emptyList(), controller.importModelRequests)
    }

    @Test
    fun `the parameter tells the projects of a composite build apart and is not a list of Android variants`() {
        val includedApp = fakeGradleProject(":app", rootDir = File("/builds/included"))
        val value = ProjectsImportedByTransportParameter.valueOf(listOf(app.path to app.projectDirectory))

        assertTrue(app.isListedIn(value))
        assertFalse(includedApp.isListedIn(value), "the same path in another build is another project")
        assertTrue(ProjectsImportedByTransportParameter.hasParameter(value))
        assertFalse(ProjectsImportedByTransportParameter.hasParameter("*"))
        assertFalse(ProjectsImportedByTransportParameter.hasParameter("debug,release"))
        assertFalse(app.isListedIn("*"))
        assertFalse(app.isListedIn(null))
    }

    @Test
    fun `the builders of one build parse a parameter value once and share the entries`() {
        val value = ProjectsImportedByTransportParameter.valueOf(listOf(app.path to app.projectDirectory))
        val context = RecordingModelBuilderContext()
        val includedApp = fakeGradleProject(":app", rootDir = File("/builds/included"))

        val answers = listOf(app, lib, includedApp).map { it.isListedIn(value, context) }

        assertEquals(listOf(true, false, false), answers)
        val parsed = assertIs<Map<*, *>>(context.data.values.single())
        assertEquals(setOf<Any?>(value), parsed.keys, "the value is parsed once for the whole build")
        assertEquals(ProjectsImportedByTransportParameter.parseForTests(value), parsed[value])
    }

    private fun BasicGradleProject.isListedIn(parameterValue: String?, context: ModelBuilderContext? = null): Boolean =
        ProjectsImportedByTransportParameter.includes(parameterValue, path, projectDirectory, context)

    /** The [ModelBuilderContext.getData] cache of one build, as `DefaultModelBuilderContext` keeps it. */
    private class RecordingModelBuilderContext : ModelBuilderContext {
        val data = HashMap<ModelBuilderContext.DataProvider<*>, kotlin.Any>()

        override fun getGradle(): Gradle = error("not used")

        override fun getMessageReporter(): MessageReporter = error("not used")

        @Suppress("UNCHECKED_CAST")
        override fun <T : kotlin.Any> getData(provider: ModelBuilderContext.DataProvider<T>): T =
            data.getOrPut(provider) { provider.create(this) } as T
    }

    @Test
    fun `a later required ask upgrades a memoized optional failure, and a later optional ask does not downgrade`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain)
        val optionalFirst = KotlinImportModelRequest("planSharedOptional", null)
        val requiredFirst = KotlinImportModelRequest("planSharedRequired", null)
        controller.answerWithError(app, optionalFirst, ImportError.Type.ERROR_TYPE_UNSUPPORTED_MODEL_ID)
        controller.answerWithError(app, requiredFirst, ImportError.Type.ERROR_TYPE_INTERNAL_ERROR)
        val session = sessionWithOppositeAsks(controller, optionalFirst, requiredFirst)

        val holder = session.load(app, assertIs(session.decisionFor(app, options)))

        assertEquals(
            listOf(
                Triple("planSharedOptional", true, KotlinImportModelFailure.Kind.UNSUPPORTED),
                Triple("planSharedRequired", true, KotlinImportModelFailure.Kind.ERROR),
            ),
            holder.failures.map { Triple(it.modelId, it.required, it.kind) },
        )
    }

    @Test
    fun `a later required ask upgrades a memoized optional payload, and a later optional ask does not downgrade`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain)
        val optionalFirst = dependenciesRequest(appMain, DEPENDENCY_SCOPE_COMPILER_PLUGIN, DEPENDENCY_COVERAGE_ALL)
        val requiredFirst = dependenciesRequest(appMain, DEPENDENCY_SCOPE_COMPILE, DEPENDENCY_COVERAGE_ALL)
        val session = sessionWithOppositeAsks(controller, optionalFirst, requiredFirst)

        val holder = session.load(app, assertIs(session.decisionFor(app, options)))

        assertEquals(
            listOf(optionalFirst to true, requiredFirst to true),
            holder.payloads.map { KotlinImportModelRequest(it.modelId, it.parameters) to it.required },
        )
        assertEquals(1, controller.requestCount(app, optionalFirst), "the second ask reuses the payload")
    }

    /** Two loaders: the first asks [optionalFirst] as optional and [requiredFirst] as required, the second the other way round. */
    private fun sessionWithOppositeAsks(
        controller: FakeKotlinModelController,
        optionalFirst: KotlinImportModelRequest,
        requiredFirst: KotlinImportModelRequest,
    ): KotlinImportTransportSession {
        fun asker(optional: KotlinImportModelRequest, required: KotlinImportModelRequest) = object : KotlinImportModelsLoader(
            BaseModel.Capability.CAPABILITY_KOTLIN_JVM,
            KotlinImportTransportSupport.MIN_KGP_VERSION,
        ) {
            override fun load(requests: KotlinImportProjectRequests) {
                requests.optional(optional)
                requests.required(required)
            }
        }
        return KotlinImportTransportSession.of(controller) { listOf(asker(optionalFirst, requiredFirst), asker(requiredFirst, optionalFirst)) }
    }

    @Test
    fun `a cancelled fetch aborts the sync instead of falling back to the legacy import`() {
        val controller = FakeKotlinModelController()
        controller.failWith(app, KotlinImportModelRequest.BASE, CancellationException("sync cancelled"))
        val session = sessionWithPlan(controller)

        assertFailsWith<CancellationException> { session.decisionFor(app, options) }

        // And during the plan, after some models were already fetched:
        val controllerDuringPlan = FakeKotlinModelController().serveKotlinProject(app, appMain)
        controllerDuringPlan.failWith(app, dependenciesRequest(appMain, DEPENDENCY_SCOPE_COMPILE, DEPENDENCY_COVERAGE_ALL), CancellationException("sync cancelled"))
        val sessionDuringPlan = sessionWithPlan(controllerDuringPlan)

        val decision = assertIs<KotlinImportTransportDecision.ImportModels>(sessionDuringPlan.decisionFor(app, options))

        assertFailsWith<CancellationException> { sessionDuringPlan.load(app, decision) }
    }

    @Test
    fun `the holder survives Java serialization`() {
        val controller = FakeKotlinModelController().serveKotlinProject(app, appMain)
        controller.answerWithError(app, dependenciesRequest(appMain, DEPENDENCY_SCOPE_COMPILER_PLUGIN, DEPENDENCY_COVERAGE_ALL), ImportError.Type.ERROR_TYPE_UNSUPPORTED_MODEL_ID)
        val session = sessionWithPlan(controller)
        val holder = session.load(app, assertIs(session.decisionFor(app, options)))

        val bytes = ByteArrayOutputStream().also { ObjectOutputStream(it).use { out -> out.writeObject(holder) } }.toByteArray()
        val restored = ObjectInputStream(ByteArrayInputStream(bytes)).use { it.readObject() } as KotlinImportModelsHolder

        assertEquals(holder.payloads.map { it.modelId }, restored.payloads.map { it.modelId })
        assertTrue(holder.payloads.zip(restored.payloads).all { (a, b) -> a.result.contentEquals(b.result) && a.parameters.contentEquals(b.parameters) && a.required == b.required })
        assertEquals(holder.failures.map { it.kind to it.message }, restored.failures.map { it.kind to it.message })
        assertTrue(holder.baseResult.contentEquals(restored.baseResult))
    }
}
