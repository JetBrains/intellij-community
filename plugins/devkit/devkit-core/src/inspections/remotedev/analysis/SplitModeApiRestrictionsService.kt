// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections.remotedev.analysis

import com.intellij.codeInsight.intention.FileModifier.SafeTypeForPreview
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.module.Module
import com.intellij.openapi.progress.runBlockingCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.SimpleModificationTracker
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.psi.PsiModifierListOwner
import com.intellij.psi.xml.XmlFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.TestOnly
import org.jetbrains.idea.devkit.DevKitBundle
import org.jetbrains.idea.devkit.dom.IdeaPlugin
import org.jetbrains.idea.devkit.inspections.remotedev.SplitModeInspectionReloadableResource
import org.jetbrains.idea.devkit.inspections.remotedev.SplitModeInspectionResourceReadMode
import org.jetbrains.idea.devkit.inspections.remotedev.SplitModeInspectionResourceReader
import org.jetbrains.uast.UAnnotated
import org.jetbrains.uast.toUElementOfType
import tools.jackson.core.json.JsonReadFeature
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.json.JsonMapper
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@Service(Service.Level.PROJECT)
@ApiStatus.Internal
class SplitModeApiRestrictionsService(
  project: Project,
  private val coroutineScope: CoroutineScope,
) {

  companion object {
    private val LOG: Logger = logger<SplitModeApiRestrictionsService>()
    private const val API_RESTRICTIONS_RESOURCE_PATH = "remotedevInspectionData/ApiRestrictions.json5"
    private const val PREDEFINED_MODULE_KINDS_RESOURCE_PATH = "remotedevInspectionData/PredefinedModuleKinds.json5"
    private const val BACKEND_API_ANNOTATION = "com.intellij.util.remdev.BackendApi"
    private const val FRONTEND_API_ANNOTATION = "com.intellij.util.remdev.FrontendApi"

    @JvmStatic
    fun getInstance(project: Project): SplitModeApiRestrictionsService = project.service()
  }

  /**
   * The split-mode kind of a module.
   * A `light<X>` kind ([LIGHT_FRONTEND], [LIGHT_BACKEND], [LIGHT_MONOLITH]) loads where the kind `X` loads, and also in JetBrains Focus.
   *
   * @property id the name of the kind in the data files and in the answers of the MCP tools.
   */
  @SafeTypeForPreview
  sealed class ModuleKind(val id: String) {
    /**
     * The name of the kind in a text for the user. Each word of the name starts with a capital letter.
     * The kinds [LIGHT_FRONTEND] and [LIGHT_BACKEND] have the names "Unified IDE Frontend" and "Unified IDE Backend".
     * The kind [LIGHT_MONOLITH] has the name "Unified IDE". Each other kind shows its [id] with a capital first letter.
     */
    open val presentableName: @NlsSafe String
      get() = StringUtil.capitalize(id)

    /**
     * The split-mode rules do not apply to [MIXED] and [MONOLITH], so this kind accepts them.
     * A [LIGHT_MONOLITH] module loads in no backend, so each kind except [BACKEND] accepts it.
     */
    open fun accepts(actual: ModuleKind): Boolean {
      require(actual !is Composite) { "Actual module kind must not be composite" }
      return actual == MIXED || actual == MONOLITH || actual == LIGHT_MONOLITH && this != BACKEND || this == actual
    }

    object FRONTEND : ModuleKind("frontend")
    object BACKEND : ModuleKind("backend")

    /**
     * The kind of a module behind the marker module `intellij.platform.backend.baseline`.
     * The module loads where a backend module loads, and also in the local JetBrains Focus, the product mode `ProductMode.LIGHT_MONOLITH`.
     * The local JetBrains Focus has no IDE indexes.
     * An API restriction allows the kind only when its `targetModules` list `lightBackend`.
     * An API that reads or registers an IDE index never lists it.
     *
     * As a target, the kind also accepts a [BACKEND] module, because a backend module loads in a subset of the places of this kind.
     */
    object LIGHT_BACKEND : ModuleKind("lightBackend") {
      override val presentableName: String
        get() = DevKitBundle.message("split.mode.module.kind.light.backend")

      override fun accepts(actual: ModuleKind): Boolean {
        return actual == BACKEND || super.accepts(actual)
      }
    }

    /**
     * The kind of a module behind the marker module `intellij.platform.backend.baseline` that also has a frontend dependency.
     * The module loads only in the monolith IDE and in the local JetBrains Focus.
     * The kind is not the product mode `ProductMode.LIGHT_MONOLITH`: a module of this kind also loads in the monolith IDE.
     * The split-mode rules do not apply to it.
     * The rules of JetBrains Focus apply: a backend API is allowed only when its `targetModules` list `lightBackend`.
     */
    object LIGHT_MONOLITH : ModuleKind("lightMonolith") {
      override val presentableName: String
        get() = DevKitBundle.message("split.mode.module.kind.light.monolith")
    }

    /**
     * A frontend module that does not depend on `intellij.platform.rpc`.
     * It can work in any frontend, including a frontend without the regular RPC.
     */
    object LIGHT_FRONTEND : ModuleKind("lightFrontend") {
      override val presentableName: String
        get() = DevKitBundle.message("split.mode.module.kind.light.frontend")
    }

    object MONOLITH : ModuleKind("monolith")
    object MIXED : ModuleKind("mixed")
    object SHARED : ModuleKind("shared")

    data class Composite(val moduleKinds: List<ModuleKind>) : ModuleKind(
      moduleKinds.joinToString(" or ") { it.id }
    ) {
      init {
        require(moduleKinds.isNotEmpty()) { "Composite module kind must contain at least one module kind" }
        require(moduleKinds.none { it is Composite || it == MIXED }) { "Composite module kind must contain only singular module kinds" }
      }

      override val presentableName: String
        get() = moduleKinds.joinToString(" or ") { it.presentableName }

      override fun accepts(actual: ModuleKind): Boolean {
        return moduleKinds.any { it.accepts(actual) }
      }
    }

    companion object {
      fun compositeOf(moduleKinds: Collection<ModuleKind>): ModuleKind {
        val flattenedModuleKinds = mutableSetOf<ModuleKind>()
        for (moduleKind in moduleKinds) {
          when (moduleKind) {
            is Composite -> flattenedModuleKinds.addAll(moduleKind.moduleKinds)
            MIXED -> error("'mixed' is not supported inside composite module kinds")
            else -> flattenedModuleKinds.add(moduleKind)
          }
        }
        check(flattenedModuleKinds.isNotEmpty()) { "targetModules must not be empty" }
        return if (flattenedModuleKinds.size == 1) flattenedModuleKinds.single() else Composite(flattenedModuleKinds.toList())
      }
    }
  }

  enum class ApiRestrictionKind(val id: String) {
    GENERIC_PLATFORM_API("genericPlatformApi"),
    UI("ui"),
  }

  private enum class PredefinedModuleKindEntryKind(val id: String) {
    MODULE_ID("moduleId"),
    PLUGIN_ID("pluginId"),
    XML_DESCRIPTOR_FILE("xmlDescriptorFile"),
  }

  private val json = Json {
    ignoreUnknownKeys = true
    isLenient = true
  }
  private val json5: ObjectMapper = JsonMapper.builder()
    .enable(
      JsonReadFeature.ALLOW_JAVA_COMMENTS,
      JsonReadFeature.ALLOW_SINGLE_QUOTES,
      JsonReadFeature.ALLOW_UNQUOTED_PROPERTY_NAMES,
      JsonReadFeature.ALLOW_TRAILING_COMMA,
    )
    .build()

  private val resourceReader = SplitModeInspectionResourceReader.getInstance(project)
  private val backgroundLoadScheduled = AtomicBoolean(false)
  private val loadLock = Any()

  @Volatile
  private var loaded = false

  @Volatile
  private var restrictionsSnapshot = RestrictionsSnapshot()

  private val restrictionsModificationTracker = SimpleModificationTracker()

  private var apiRestrictionsResource = createApiRestrictionsResource(SplitModeAnalysisFlags.getApiRestrictionsReadMode())
  private var predefinedModuleKindsResource = createPredefinedModuleKindsResource(SplitModeAnalysisFlags.getPredefinedModuleKindsReadMode())

  fun isLoaded(): Boolean {
    return loaded
  }

  /**
   * Returns a tracker that changes when the service publishes different API restrictions or predefined module kinds.
   * A cached value that reads them must depend on this tracker.
   */
  fun getModificationTracker(): ModificationTracker {
    return restrictionsModificationTracker
  }

  fun ensureLoaded(timeout: Duration = 1.seconds): Boolean {
    val loadedInTime = runBlockingCancellable {
      loadRestrictions(timeout)
    }
    return loadedInTime == true
  }

  @TestOnly
  @Suppress("RAW_RUN_BLOCKING")
  fun ensureLoadedBlocking(timeout: Duration = 1.seconds): Boolean {
    val loadedInTime = runBlocking {
      loadRestrictions(timeout)
    }
    return loadedInTime == true
  }

  fun getCodeApiKind(apiName: String, apiOwner: PsiModifierListOwner?): ModuleKind? {
    return getCodeApiRestriction(apiName, apiOwner)?.targetModuleKind
  }

  internal fun getCodeApiRestriction(apiName: String, apiOwner: PsiModifierListOwner?): ApiRestrictionMatch? {
    val annotatedApiKind = getAnnotatedApiKind(apiOwner)
    if (annotatedApiKind != null) {
      return ApiRestrictionMatch(annotatedApiKind, ApiRestrictionKind.GENERIC_PLATFORM_API)
    }
    return getRestrictionsSnapshot().codeRestrictions[apiName]
  }

  internal fun getExtensionPointRestriction(extensionPointName: String): ApiRestrictionMatch? {
    val restrictions = getRestrictionsSnapshot()
    val apiName = restrictions.extensionPointToApiName[extensionPointName] ?: return null
    return restrictions.codeRestrictions[apiName]
  }

  fun getCodeApiHint(apiName: String): @Nls String? {
    return getRestrictionsSnapshot().apiHints[apiName]
  }

  fun getExtensionPointHint(extensionPointName: String): @Nls String? {
    val restrictions = getRestrictionsSnapshot()
    val apiName = restrictions.extensionPointToApiName[extensionPointName] ?: return null
    return restrictions.apiHints[apiName]
  }

  fun getPredefinedDependencyKind(dependencyId: String): ModuleKind? {
    val predefinedModuleKinds = getRestrictionsSnapshot().predefinedModuleKinds
    val moduleInfo = predefinedModuleKinds.moduleIds[dependencyId]
    if (moduleInfo != null) {
      return moduleInfo.moduleKind
    }
    return predefinedModuleKinds.pluginIds[dependencyId]?.moduleKind
  }

  internal fun getPredefinedModuleKind(
    module: Module,
    descriptorFile: XmlFile? = null,
    ideaPlugin: IdeaPlugin? = null,
  ): PredefinedModuleKindMatch? {
    val lookup = getRestrictionsSnapshot().predefinedModuleKinds
    val descriptorRelativePath = if (descriptorFile == null) null else computeDescriptorRelativePath(module, descriptorFile)
    if (descriptorRelativePath != null) {
      val selector = DescriptorPathSelector(module.name, descriptorRelativePath)
      val moduleInfo = lookup.descriptorPaths[selector]
      if (moduleInfo != null) {
        return PredefinedModuleKindMatch(
          moduleKind = moduleInfo.moduleKind,
          apiUsagePolicy = moduleInfo.apiUsagePolicy,
          cacheKey = "descriptor|${module.name}|$descriptorRelativePath",
          reasoning = "Predefined module kind for descriptor '$descriptorRelativePath' in module '${module.name}'",
          moduleName = module.name,
        )
      }
    }

    if (ideaPlugin != null) {
      val pluginSelectorIds = collectPluginSelectorIds(ideaPlugin)
      for (pluginSelectorId in pluginSelectorIds) {
        val moduleInfo = lookup.pluginIds[pluginSelectorId]
        if (moduleInfo != null) {
          return PredefinedModuleKindMatch(
            moduleKind = moduleInfo.moduleKind,
            apiUsagePolicy = moduleInfo.apiUsagePolicy,
            cacheKey = "plugin|$pluginSelectorId",
            reasoning = "Predefined module kind for plugin/module id '$pluginSelectorId'",
            moduleName = module.name,
          )
        }
      }
    }

    val moduleInfo = lookup.moduleIds[module.name] ?: return null
    return PredefinedModuleKindMatch(
      moduleKind = moduleInfo.moduleKind,
      apiUsagePolicy = moduleInfo.apiUsagePolicy,
      cacheKey = "module|${module.name}",
      reasoning = "Predefined module kind for module '${module.name}'",
      moduleName = module.name,
    )
  }

  @TestOnly
  fun assertApiRestrictionsCanBeReadForTest() {
    createApiRestrictionsResource(SplitModeAnalysisFlags.getApiRestrictionsReadMode(), strictTargetModules = true).getValue()
    createPredefinedModuleKindsResource(SplitModeAnalysisFlags.getPredefinedModuleKindsReadMode()).getValue()
  }

  @TestOnly
  fun reloadRestrictionsForTest() {
    apiRestrictionsResource = createApiRestrictionsResource(SplitModeAnalysisFlags.getApiRestrictionsReadMode())
    predefinedModuleKindsResource = createPredefinedModuleKindsResource(SplitModeAnalysisFlags.getPredefinedModuleKindsReadMode())
    publishRestrictionsSnapshot(buildRestrictionsSnapshot())
  }

  private suspend fun loadRestrictions(timeout: Duration): Boolean? {
    return withTimeoutOrNull(timeout) {
      withContext(Dispatchers.IO) {
        refreshRestrictionsSnapshot()
      }
    }
  }

  fun scheduleLoadRestrictions() {
    if (loaded || !backgroundLoadScheduled.compareAndSet(false, true)) {
      return
    }

    coroutineScope.launch {
      try {
        withContext(Dispatchers.IO) {
          refreshRestrictionsSnapshot()
        }
      }
      finally {
        backgroundLoadScheduled.set(false)
      }
    }
  }

  private fun getRestrictionsSnapshot(): RestrictionsSnapshot {
    return restrictionsSnapshot
  }

  private fun refreshRestrictionsSnapshot(): Boolean {
    synchronized(loadLock) {
      val previousSnapshot = restrictionsSnapshot
      val wasLoaded = loaded
      val newSnapshot = try {
        buildRestrictionsSnapshot()
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
        LOG.error("Failed to load API restrictions", e)
        return loaded
      }

      publishRestrictionsSnapshot(newSnapshot)
      if (!wasLoaded || previousSnapshot != newSnapshot) {
        LOG.info(
          "Loaded ${newSnapshot.codeRestrictions.size} API restrictions, " +
          "${newSnapshot.extensionPointToApiName.size} extension point restrictions, " +
          "and ${newSnapshot.predefinedModuleKinds.size()} predefined module kinds"
        )
      }
      return true
    }
  }

  private fun buildRestrictionsSnapshot(): RestrictionsSnapshot {
    val apiRestrictions = apiRestrictionsResource.getValue()
    val predefinedModuleKinds = predefinedModuleKindsResource.getValue()
    return RestrictionsSnapshot(
      codeRestrictions = apiRestrictions.codeRestrictions,
      extensionPointToApiName = apiRestrictions.extensionPointToApiName,
      apiHints = apiRestrictions.apiHints,
      predefinedModuleKinds = predefinedModuleKinds,
    )
  }

  private fun publishRestrictionsSnapshot(snapshot: RestrictionsSnapshot) {
    if (snapshot != restrictionsSnapshot) {
      restrictionsSnapshot = snapshot
      restrictionsModificationTracker.incModificationCount()
    }
    loaded = true
  }

  /**
   * @param strictTargetModules fail on an unknown id in `targetModules` instead of dropping it with a warning.
   */
  private fun createApiRestrictionsResource(
    readMode: SplitModeInspectionResourceReadMode,
    strictTargetModules: Boolean = false,
  ): SplitModeInspectionReloadableResource<RestrictionsLookup> {
    return object : SplitModeInspectionReloadableResource<RestrictionsLookup>(
      resourceReader = resourceReader,
      resourcePath = API_RESTRICTIONS_RESOURCE_PATH,
      readMode = readMode,
    ) {
      override fun parse(text: String): RestrictionsLookup {
        val normalizedJson = json5.readTree(text).toString()
        return buildApiRestrictionsLookup(json.decodeFromString<List<ApiRestriction>>(normalizedJson), strictTargetModules)
      }

      override fun getDefaultValue(): RestrictionsLookup {
        return RestrictionsLookup()
      }
    }
  }

  private fun createPredefinedModuleKindsResource(
    readMode: SplitModeInspectionResourceReadMode,
  ): SplitModeInspectionReloadableResource<PredefinedModuleKindsLookup> {
    return object : SplitModeInspectionReloadableResource<PredefinedModuleKindsLookup>(
      resourceReader = resourceReader,
      resourcePath = PREDEFINED_MODULE_KINDS_RESOURCE_PATH,
      readMode = readMode,
    ) {
      override fun parse(text: String): PredefinedModuleKindsLookup {
        val normalizedJson = json5.readTree(text).toString()
        return buildPredefinedModuleKindsLookup(json.decodeFromString<List<PredefinedModuleKind>>(normalizedJson))
      }

      override fun getDefaultValue(): PredefinedModuleKindsLookup {
        return PredefinedModuleKindsLookup()
      }
    }
  }

  private fun buildApiRestrictionsLookup(data: List<ApiRestriction>, strictTargetModules: Boolean): RestrictionsLookup {
    val codeRestrictions = mutableMapOf<String, ApiRestrictionMatch>()
    val extensionPointToApiName = mutableMapOf<String, String>()
    val apiHints = mutableMapOf<String, String>()

    for (restriction in data) {
      val targetModuleKind = toTargetModuleKind(restriction, strictTargetModules)
      if (targetModuleKind == null) {
        LOG.warn("Skipped the API restriction for '${restriction.apiName}': no known target module kind in ${restriction.targetModules}")
        continue
      }
      val apiRestriction = ApiRestrictionMatch(targetModuleKind, parseApiRestrictionKind(restriction.restrictionKind))
      val existingCodeRestriction = codeRestrictions.putIfAbsent(restriction.apiName, apiRestriction)
      check(existingCodeRestriction == null) {
        "Duplicate API restriction for '${restriction.apiName}'"
      }
      if (!restriction.hint.isNullOrBlank()) {
        apiHints[restriction.apiName] = restriction.hint
      }
      for (extensionPointName in restriction.extensionPointNames) {
        val existingApiName = extensionPointToApiName[extensionPointName]
        val existingExtensionPointRestriction = if (existingApiName == null) null else codeRestrictions[existingApiName]
        check(existingExtensionPointRestriction == null || existingExtensionPointRestriction == apiRestriction) {
          "Conflicting extension point restriction for '$extensionPointName'"
        }
        if (existingApiName == null) {
          extensionPointToApiName[extensionPointName] = restriction.apiName
        }
      }
    }

    return RestrictionsLookup(
      codeRestrictions = codeRestrictions,
      extensionPointToApiName = extensionPointToApiName,
      apiHints = apiHints,
    )
  }

  private fun buildPredefinedModuleKindsLookup(data: List<PredefinedModuleKind>): PredefinedModuleKindsLookup {
    val moduleIds = mutableMapOf<String, PredefinedModuleKindInfo>()
    val pluginIds = mutableMapOf<String, PredefinedModuleKindInfo>()
    val descriptorPaths = mutableMapOf<DescriptorPathSelector, PredefinedModuleKindInfo>()

    for ((entryKindId, entryId, moduleName, descriptorRelativePath, moduleKindId, apiUsagePolicyId) in data) {
      val moduleKind = parsePredefinedModuleKind(moduleKindId)
      val moduleInfo = PredefinedModuleKindInfo(moduleKind, parseApiUsagePolicy(apiUsagePolicyId))
      when (parsePredefinedModuleKindEntryKind(entryKindId)) {
        PredefinedModuleKindEntryKind.MODULE_ID -> {
          check(moduleName == null) { "Predefined moduleId entry must not specify moduleName" }
          check(descriptorRelativePath == null) { "Predefined moduleId entry must not specify descriptorRelativePath" }
          check(!entryId.isNullOrBlank()) { "Predefined moduleId entry must specify non-blank id" }
          val previousModuleKind = moduleIds.putIfAbsent(entryId, moduleInfo)
          check(previousModuleKind == null) {
            "Duplicate predefined module kind for module id '$entryId'"
          }
        }
        PredefinedModuleKindEntryKind.PLUGIN_ID -> {
          check(moduleName == null) { "Predefined pluginId entry must not specify moduleName" }
          check(descriptorRelativePath == null) { "Predefined pluginId entry must not specify descriptorRelativePath" }
          check(!entryId.isNullOrBlank()) { "Predefined pluginId entry must specify non-blank id" }
          val previousModuleKind = pluginIds.putIfAbsent(entryId, moduleInfo)
          check(previousModuleKind == null) {
            "Duplicate predefined module kind for plugin/module id '$entryId'"
          }
        }
        PredefinedModuleKindEntryKind.XML_DESCRIPTOR_FILE -> {
          check(entryId == null) { "Predefined xmlDescriptorFile entry must not specify id" }
          check(!moduleName.isNullOrBlank()) { "Predefined xmlDescriptorFile entry must specify non-blank moduleName" }
          check(!descriptorRelativePath.isNullOrBlank()) { "Predefined xmlDescriptorFile entry must specify non-blank descriptorRelativePath" }
          val selector = DescriptorPathSelector(moduleName, descriptorRelativePath)
          val previousModuleKind = descriptorPaths.putIfAbsent(selector, moduleInfo)
          check(previousModuleKind == null) {
            "Duplicate predefined module kind for descriptor '${selector.descriptorRelativePath}' in module '${selector.moduleName}'"
          }
        }
      }
    }

    return PredefinedModuleKindsLookup(
      moduleIds = moduleIds,
      pluginIds = pluginIds,
      descriptorPaths = descriptorPaths,
    )
  }

  private fun getAnnotatedApiKind(apiOwner: PsiModifierListOwner?): ModuleKind? {
    val uAnnotated = apiOwner?.toUElementOfType<UAnnotated>() ?: return null
    val isFrontendApi = uAnnotated.findAnnotation(FRONTEND_API_ANNOTATION) != null
    val isBackendApi = uAnnotated.findAnnotation(BACKEND_API_ANNOTATION) != null

    return when {
      isFrontendApi && isBackendApi -> ModuleKind.compositeOf(listOf(ModuleKind.FRONTEND, ModuleKind.BACKEND))
      isFrontendApi -> ModuleKind.FRONTEND
      isBackendApi -> ModuleKind.BACKEND
      else -> null
    }
  }

  /**
   * Returns null when [ApiRestriction.targetModules] holds only unknown ids.
   * An empty [ApiRestriction.targetModules] fails.
   */
  private fun toTargetModuleKind(apiRestriction: ApiRestriction, strict: Boolean): ModuleKind? {
    check(apiRestriction.targetModules.isNotEmpty()) { "targetModules must not be empty" }
    val moduleKinds = apiRestriction.targetModules.mapNotNull { parseApiTargetModuleKind(it, apiRestriction.apiName, strict) }
    return if (moduleKinds.isEmpty()) null else ModuleKind.compositeOf(moduleKinds)
  }

  /**
   * Returns null for an unknown id, so that an older reader keeps working with newer data.
   * With [strict], an unknown id fails.
   */
  private fun parseApiTargetModuleKind(moduleKindId: String, apiName: String, strict: Boolean): ModuleKind? {
    val moduleKind = if (strict) parseModuleKindId(moduleKindId) else findModuleKindById(moduleKindId)
    if (moduleKind == null) {
      LOG.warn("Unknown split-mode module kind '$moduleKindId' in targetModules of '$apiName'")
      return null
    }
    check(moduleKind != ModuleKind.MIXED) { "'mixed' is not supported in targetModules" }
    check(moduleKind != ModuleKind.LIGHT_MONOLITH) { "'lightMonolith' is not supported in targetModules" }
    return moduleKind
  }

  private fun parseApiRestrictionKind(restrictionKindId: String): ApiRestrictionKind {
    return ApiRestrictionKind.entries.firstOrNull { it.id.equals(restrictionKindId, ignoreCase = true) }
           ?: error("Unknown split-mode API restriction kind '$restrictionKindId'")
  }

  private fun parsePredefinedModuleKindEntryKind(entryKindId: String): PredefinedModuleKindEntryKind {
    return PredefinedModuleKindEntryKind.entries.firstOrNull { it.id == entryKindId }
           ?: error("Unknown predefined module kind entry kind '$entryKindId'")
  }

  private fun parseApiUsagePolicy(apiUsagePolicyId: String?): ApiUsagePolicy {
    if (apiUsagePolicyId == null) {
      return ApiUsagePolicy.DEFAULT
    }
    return when (apiUsagePolicyId) {
      ApiUsagePolicy.DEFAULT.id -> ApiUsagePolicy.DEFAULT
      ApiUsagePolicy.BACKEND_WITH_NON_UI_API_PERMIT.id -> ApiUsagePolicy.BACKEND_WITH_NON_UI_API_PERMIT
      else -> error("Unknown split-mode API usage policy '$apiUsagePolicyId'")
    }
  }

  private fun parsePredefinedModuleKind(moduleKindId: String): ModuleKind {
    val moduleKind = parseModuleKindId(moduleKindId)
    check(moduleKind != ModuleKind.MIXED) { "'mixed' is not supported in predefined module kinds" }
    check(moduleKind != ModuleKind.LIGHT_BACKEND) { "'lightBackend' is not supported in predefined module kinds" }
    check(moduleKind != ModuleKind.LIGHT_MONOLITH) { "'lightMonolith' is not supported in predefined module kinds" }
    return moduleKind
  }

  private fun parseModuleKindId(moduleKindId: String): ModuleKind {
    return findModuleKindById(moduleKindId) ?: error("Unknown split-mode module kind '$moduleKindId'")
  }

  private fun findModuleKindById(moduleKindId: String): ModuleKind? {
    return when (moduleKindId) {
      ModuleKind.FRONTEND.id -> ModuleKind.FRONTEND
      ModuleKind.BACKEND.id -> ModuleKind.BACKEND
      ModuleKind.LIGHT_BACKEND.id -> ModuleKind.LIGHT_BACKEND
      ModuleKind.LIGHT_MONOLITH.id -> ModuleKind.LIGHT_MONOLITH
      ModuleKind.MONOLITH.id -> ModuleKind.MONOLITH
      ModuleKind.SHARED.id -> ModuleKind.SHARED
      ModuleKind.MIXED.id -> ModuleKind.MIXED
      else -> null
    }
  }

  private fun collectPluginSelectorIds(ideaPlugin: IdeaPlugin): Sequence<String> {
    return sequence {
      val pluginId = ideaPlugin.pluginId
      if (!pluginId.isNullOrBlank()) {
        yield(pluginId)
      }

      for (pluginModule in ideaPlugin.modules) {
        val moduleValue = pluginModule.value.stringValue
        if (!moduleValue.isNullOrBlank()) {
          yield(moduleValue)
        }
      }
    }
      .distinct()
  }

  private fun computeDescriptorRelativePath(module: Module, descriptorFile: XmlFile): String? {
    val virtualFile = descriptorFile.virtualFile ?: return null
    val contentRoot = ProjectFileIndex.getInstance(module.project).getContentRootForFile(virtualFile) ?: return null
    return VfsUtilCore.getRelativePath(virtualFile, contentRoot, '/')
  }

  private data class RestrictionsLookup(
    val codeRestrictions: Map<String, ApiRestrictionMatch> = emptyMap(),
    val extensionPointToApiName: Map<String, String> = emptyMap(),
    val apiHints: Map<String, String> = emptyMap(),
  )

  private data class RestrictionsSnapshot(
    val codeRestrictions: Map<String, ApiRestrictionMatch> = emptyMap(),
    val extensionPointToApiName: Map<String, String> = emptyMap(),
    val apiHints: Map<String, String> = emptyMap(),
    val predefinedModuleKinds: PredefinedModuleKindsLookup = PredefinedModuleKindsLookup(),
  )

  /**
   * @property moduleName the module that the match is for. A match by a plugin id or an alias also gives the module of the descriptor.
   */
  internal data class PredefinedModuleKindMatch(
    val moduleKind: ModuleKind,
    val apiUsagePolicy: ApiUsagePolicy,
    val cacheKey: String,
    val reasoning: @NlsSafe String,
    val moduleName: String,
  )

  internal data class ApiRestrictionMatch(
    val targetModuleKind: ModuleKind,
    val restrictionKind: ApiRestrictionKind,
  )

  private data class DescriptorPathSelector(
    val moduleName: String,
    val descriptorRelativePath: String,
  )

  private data class PredefinedModuleKindsLookup(
    val moduleIds: Map<String, PredefinedModuleKindInfo> = emptyMap(),
    val pluginIds: Map<String, PredefinedModuleKindInfo> = emptyMap(),
    val descriptorPaths: Map<DescriptorPathSelector, PredefinedModuleKindInfo> = emptyMap(),
  ) {
    fun size(): Int {
      return moduleIds.size + pluginIds.size + descriptorPaths.size
    }
  }

  private data class PredefinedModuleKindInfo(
    val moduleKind: ModuleKind,
    val apiUsagePolicy: ApiUsagePolicy,
  )

  @Serializable
  private data class ApiRestriction(
    @SerialName("apiName")
    val apiName: String,

    @SerialName("extensionPointNames")
    val extensionPointNames: List<String> = emptyList(),

    @SerialName("targetModules")
    val targetModules: List<String>,

    @SerialName("restrictionKind")
    val restrictionKind: String = ApiRestrictionKind.GENERIC_PLATFORM_API.id,

    @SerialName("hint")
    val hint: @Nls String? = null,
  )

  @Serializable
  private data class PredefinedModuleKind(
    @SerialName("kind")
    val kind: String,

    @SerialName("id")
    val id: String? = null,

    @SerialName("moduleName")
    val moduleName: String? = null,

    @SerialName("descriptorRelativePath")
    val descriptorRelativePath: String? = null,

    @SerialName("moduleKind")
    val moduleKind: String,

    @SerialName("apiUsagePolicy")
    val apiUsagePolicy: String? = null,
  )
}
