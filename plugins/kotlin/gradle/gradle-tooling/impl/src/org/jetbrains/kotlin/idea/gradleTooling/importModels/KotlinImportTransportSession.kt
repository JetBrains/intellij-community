// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.gradleTooling.importModels

import com.intellij.gradle.toolingExtension.modelAction.GradleModelController
import org.gradle.tooling.model.gradle.BasicGradleProject
import org.jetbrains.kotlin.importmodels.proto.BaseModel
import org.jetbrains.kotlin.importmodels.proto.ProjectModel
import org.slf4j.LoggerFactory
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Which import path handles one Gradle project. */
sealed interface KotlinImportTransportDecision {
    class Legacy(val reason: String) : KotlinImportTransportDecision

    class ImportModels(
        val baseResult: ByteArray,
        val baseModel: BaseModel,
        val projectResult: ByteArray,
        val projectModel: ProjectModel,
        val loaders: List<KotlinImportModelsLoader>,
    ) : KotlinImportTransportDecision
}

/**
 * Kotlin model providers share this session through the [GradleModelController] for a sync.
 * [decisionFor] selects the import path per project. Loaders reuse models fetched during selection.
 */
class KotlinImportTransportSession internal constructor(
    controller: GradleModelController,
    private val enabledLoaders: (KotlinImportTransportOptions) -> List<KotlinImportModelsLoader>,
) {
    private val controllerRef: WeakReference<GradleModelController> = WeakReference(controller)

    private val controller: GradleModelController
        get() = controllerRef.get() ?: error("the sync that created this session is gone")

    private val decisions = HashMap<ProjectKey, KotlinImportTransportDecision>()
    private val cache = HashMap<Pair<ProjectKey, KotlinImportModelRequest>, KotlinImportModelFetchResult>()

    @Synchronized
    fun decisionFor(project: BasicGradleProject, options: KotlinImportTransportOptions): KotlinImportTransportDecision {
        if (!options.enabled) return KotlinImportTransportDecision.Legacy("the Kotlin import models transport is disabled")
        return decisions.getOrPut(project.key) { decide(project, options) }
    }

    @Synchronized
    private fun fetch(project: BasicGradleProject, request: KotlinImportModelRequest): KotlinImportModelFetchResult =
        cache.getOrPut(project.key to request) { controller.fetchKotlinImportModel(project, request) }

    private fun decide(project: BasicGradleProject, options: KotlinImportTransportOptions): KotlinImportTransportDecision {
        val path = project.path

        fun legacy(reason: String, expected: Boolean): KotlinImportTransportDecision.Legacy {
            if (expected) LOG.debug("Kotlin import models: '{}' uses the legacy import: {}", path, reason)
            else LOG.warn("Kotlin import models: '$path' uses the legacy import: $reason")
            return KotlinImportTransportDecision.Legacy(reason)
        }

        val baseResult = when (val fetched = fetch(project, KotlinImportModelRequest.BASE)) {
            is KotlinImportModelFetchResult.Model -> fetched.result
            KotlinImportModelFetchResult.Missing -> return legacy("no Kotlin import model builder", expected = true)
            is KotlinImportModelFetchResult.Error -> return legacy("'base' answered ${fetched.type}: ${fetched.message}", fetched.isCompatibilityError)
            is KotlinImportModelFetchResult.Failure -> return legacy("'base' request failed: ${fetched.cause}", expected = false)
        }
        val baseModel = try {
            KotlinImportModelsCodec.parseModel<BaseModel>(baseResult)
        } catch (e: Exception) {
            return legacy("'base' could not be decoded: $e", expected = false)
        }
        val kgpVersion = KotlinImportTransportSupport.kgpVersionOrNull(baseModel)
            ?: return legacy("'base' carries no Kotlin Gradle plugin version", expected = false)
        if (kgpVersion < KotlinImportTransportSupport.MIN_KGP_VERSION) {
            return legacy("Kotlin Gradle plugin $kgpVersion is older than ${KotlinImportTransportSupport.MIN_KGP_VERSION}", expected = true)
        }
        val loaders = enabledLoaders(options).filter { it.supports(baseModel, kgpVersion) }
        if (loaders.isEmpty()) {
            return legacy("the IDE maps none of the capabilities ${baseModel.capabilitiesList}", expected = true)
        }

        val projectResult = when (val fetched = fetch(project, KotlinImportModelRequest.PROJECT_INFORMATION)) {
            is KotlinImportModelFetchResult.Model -> fetched.result
            KotlinImportModelFetchResult.Missing -> return legacy("'projectInformation' returned no model", expected = false)
            is KotlinImportModelFetchResult.Error ->
                return legacy("'projectInformation' answered ${fetched.type}: ${fetched.message}", fetched.isCompatibilityError)
            is KotlinImportModelFetchResult.Failure -> return legacy("'projectInformation' request failed: ${fetched.cause}", expected = false)
        }
        val projectModel = try {
            KotlinImportModelsCodec.parseModel<ProjectModel>(projectResult)
        } catch (e: Exception) {
            return legacy("'projectInformation' could not be decoded: $e", expected = false)
        }

        LOG.debug("Kotlin import models: '{}' (KGP {}) uses the import models transport with {}", path, kgpVersion, loaders)
        return KotlinImportTransportDecision.ImportModels(baseResult, baseModel, projectResult, projectModel, loaders)
    }

    fun load(project: BasicGradleProject, decision: KotlinImportTransportDecision.ImportModels): KotlinImportModelsHolder {
        val requests = KotlinImportProjectRequests({ request -> fetch(project, request) }, decision.projectModel)
        for (loader in decision.loaders) {
            loader.load(requests)
        }
        return requests.toHolder(decision.baseResult, decision.projectResult)
    }

    private data class ProjectKey(val rootDir: String, val path: String)

    private val BasicGradleProject.key: ProjectKey
        get() = ProjectKey(projectIdentifier.buildIdentifier.rootDir.path, path)

    companion object {
        private val LOG = LoggerFactory.getLogger(KotlinImportTransportSession::class.java)

        private val sessions = WeakHashMap<GradleModelController, KotlinImportTransportSession>()

        /**
         * The session of the sync that [controller] belongs to. The [enabledLoaders] resolution is a parameter so the
         * unit tests can run the session with a plan of their own; the production call sites pass nothing and get
         * [KotlinImportTransportOptions.enabledLoaders].
         */
        fun of(
            controller: GradleModelController,
            enabledLoaders: (KotlinImportTransportOptions) -> List<KotlinImportModelsLoader> =
                KotlinImportTransportOptions::enabledLoaders,
        ): KotlinImportTransportSession = synchronized(sessions) {
            sessions.getOrPut(controller) { KotlinImportTransportSession(controller, enabledLoaders) }
        }
    }
}
