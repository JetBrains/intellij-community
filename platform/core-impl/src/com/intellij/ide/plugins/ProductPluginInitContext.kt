// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.core.CoreBundle
import com.intellij.ide.plugins.PluginDependencyAnalysis.DependencyRef
import com.intellij.ide.plugins.PluginInitializationContext.EnvironmentConfiguredModuleData
import com.intellij.ide.plugins.PluginInitializationContext.RemainingCandidatesView
import com.intellij.ide.plugins.PluginManagerCore.CORE_ID
import com.intellij.ide.plugins.PluginManagerCore.JAVA_PLUGIN_ALIAS_ID
import com.intellij.ide.plugins.PluginManagerCore.JAVA_PLUGIN_ID
import com.intellij.ide.plugins.PluginManagerCore.getPluginNameAndVendor
import com.intellij.ide.plugins.PluginManagerCore.logger
import com.intellij.ide.plugins.ProductModeCapabilities.computeEssentialPlugins
import com.intellij.ide.plugins.ProductModeCapabilities.configureProductModeModules
import com.intellij.ide.plugins.ProductRulesImposedExclusion.ProductRulesImposedExclusionReason
import com.intellij.idea.AppMode
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.impl.ApplicationInfoImpl
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.util.BuildNumber
import com.intellij.platform.productMode.ProductMode
import com.intellij.ui.IconManager
import com.intellij.ui.PlatformIcons
import com.intellij.util.PlatformUtils
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import java.awt.GraphicsEnvironment
import javax.swing.JOptionPane

/**
 * TODO: in the end, the way PluginInitContext is supposed to be used is the following:
 *   * an instance of PluginInitContext is immutable and it provides a total configuration against which the plugin subsystem state can be definitively computed
 *   * plugin subsystem state is a function of (initContext, a set of available plugin descriptors)
 *   * in order to change the plugin subsystem state, one of the inputs needs to change, i.e., any change in the settings (be it disabled plugins set change,
 *     or licensing subsystem detects that license has expired and the ultimate module needs to be unloaded) generates a new instance of PluginInitContext
 *   * Dynamic plugin subsystem reconfiguration procedure takes in the current state of the plugin subsystem, the new expected one, determines
 *     if a dynamic transition is possible without a restart and performs it
 *
 *     Right now an instance of ProductPluginInitContext is not immutable and it is instantiated in quite a few places
 */
@VisibleForTesting
@ApiStatus.Internal
class ProductPluginInitContext(
  override val productMode: ProductMode = CurrentProductMode.value,
  private val buildNumberOverride: BuildNumber? = null,
  private val disabledPluginsOverride: Set<PluginId>? = null,
  private val expiredPluginsOverride: Set<PluginId>? = null,
  private val brokenPluginVersionsOverride: Map<PluginId, Set<String>>? = null,
) : PluginInitializationContext {
  override val essentialPlugins: Set<PluginId> by lazy {
    computeEssentialPlugins(
      declaredEssentialPlugins = ApplicationInfoImpl.getShadowInstance().getEssentialPluginIds(),
      productMode = productMode,
    )
  }

  private val disabledPlugins: Set<PluginId> get() {
    if (disabledPluginsOverride != null) {
      return disabledPluginsOverride
    }
    if (explicitPluginSubsetToLoad != null) {
      return emptySet()
    }
    return DisabledPluginsState.getDisabledIds()
  }

  private val expiredPlugins: Set<PluginId> get() = expiredPluginsOverride ?: ExpiredPluginsState.expiredPluginIds
  private val brokenPluginVersions: Map<PluginId, Set<String>> get() = brokenPluginVersionsOverride ?: getBrokenPluginVersions()

  override val productBuildNumber: BuildNumber
    get() = buildNumberOverride ?: PluginManagerCore.buildNumber

  override fun isPluginDisabled(id: PluginId): Boolean {
    return CORE_ID != id && disabledPlugins.contains(id)
  }

  override fun isPluginBroken(id: PluginId, version: String?): Boolean {
    val set = brokenPluginVersions[id] ?: return false
    return set.contains(version)
  }

  override val requirePlatformAliasDependencyForLegacyPlugins: Boolean
    get() = !PlatformUtils.isIntelliJ()

  override val checkEssentialPlugins: Boolean
    get() = !PluginManagerCore.isUnitTestMode

  override val explicitPluginSubsetToLoad: Set<PluginId>? by lazy {
    System.getProperty("idea.load.plugins.id")
      ?.splitToSequence(',')
      ?.filter { it.isNotEmpty() }
      ?.map(PluginId::getId)
      ?.toHashSet()
  }

  override val disablePluginLoadingCompletely: Boolean
    get() = !System.getProperty("idea.load.plugins", "true").toBoolean()

  override val disableRequiredIfAvailable: Boolean =
    System.getProperty("idea.plugins.required.if.available.disabled").toBoolean()

  override val pluginsPerProjectConfig: PluginsPerProjectConfig? by lazy {
    if (java.lang.Boolean.getBoolean("ide.per.project.instance")) {
      PluginsPerProjectConfig(
        isMainProcess = !PathManager.getPluginsDir().fileName.toString().startsWith("perProject_")
      )
    }
    else null
  }

  /** Read once, so the flag stays the same for the whole life of this context. */
  private val aiEnabled: Boolean by lazy { AiEnabledState.isEnabled() }

  // Not lazy: the mode is a constructor input now, so there is no global read left to defer.
  override val environmentConfiguredModules: Map<PluginModuleId, EnvironmentConfiguredModuleData> =
    buildMap { configureProductModeModules(productMode) }

  override fun provideCompatibilityDependencies(descriptor: IdeaPluginDescriptorImpl, pluginSet: UnambiguousPluginSet): Sequence<DependencyRef> =
    defaultProductCompatibilityDependenciesProvider(descriptor, pluginSet)

  override fun provideCompatibilityDependenciesForRemainingCandidates(descriptor: IdeaPluginDescriptorImpl, remainingCandidates: RemainingCandidatesView): Sequence<DependencyRef> =
    defaultProductCompatibilityDependenciesForRemainingCandidatesProvider(descriptor, remainingCandidates)

  override fun provideModuleExclusionsImposedByProductRules(pluginSet: UnambiguousPluginSet): Sequence<Pair<PluginModuleDescriptor, ProductRulesImposedExclusionReason>> =
    defaultProductRulesImposedExclusions(pluginSet, expiredPlugins, thirdPartyPluginsWithoutConsentCheckResult, aiEnabled)

  override fun shouldIncludeContentModulesForDependsEdgeTarget(resolvedTarget: PluginMainDescriptor): Boolean =
    defaultShouldIncludeContentModulesForDependsEdgeTarget(resolvedTarget)

  override fun runConfigurationDuringStartup(candidateSubset: UnambiguousPluginSet) {
    if (checkEssentialPlugins && candidateSubset.resolvePluginId(CORE_ID) == null) {
      throw EssentialPluginMissingException(listOf("$CORE_ID (platform prefix: ${System.getProperty(PlatformUtils.PLATFORM_PREFIX_KEY)})"))
    }
    thirdPartyPluginsWithoutConsentCheckResult = checkThirdPartyPluginsPrivacyConsent(candidateSubset)
    thirdPartyPluginsWithoutConsentCheckResult?.let { result ->
      if (result.privacyNoteAccepted != null) {
        ThirdPartyPluginsPrivacyConsentState.setState(result.privacyNoteAccepted)
      }
    }
  }

  data class ThirdPartyPluginsWithoutConsentCheckResult(
    /** null if wasn't asked */
    val privacyNoteAccepted: Boolean?,
    val pluginsToExcludeFromLoading: List<PluginMainDescriptor>,
  )

  private var thirdPartyPluginsWithoutConsentCheckResult: ThirdPartyPluginsWithoutConsentCheckResult? = null

  /**
   * Processes postponed consent check from the previous run (e.g., when the previous run was headless)
   * see usages of [ThirdPartyPluginsWithoutConsentFile.appendAliens].
   *
   * Invoked only during startup initialization.
   */
  private fun checkThirdPartyPluginsPrivacyConsent(candidateSubset: UnambiguousPluginSet): ThirdPartyPluginsWithoutConsentCheckResult? {
    val aliens = ThirdPartyPluginsWithoutConsentFile.consumeAliensFile().mapNotNull { candidateSubset.resolvePluginId(it)?.getMainDescriptor() }
    if (aliens.isEmpty()) {
      return null
    }
    return checkThirdPartyPluginsPrivacyConsent(aliens)
  }

  /** This method mutates [DisabledPluginsState]! */
  private fun checkThirdPartyPluginsPrivacyConsent(aliens: List<PluginMainDescriptor>): ThirdPartyPluginsWithoutConsentCheckResult {
    if (GraphicsEnvironment.isHeadless()) {
      if (QODANA_PLUGINS_THIRD_PARTY_ACCEPT || FLEET_BACKEND_PLUGINS_THIRD_PARTY_ACCEPT) {
        return ThirdPartyPluginsWithoutConsentCheckResult(true, emptyList())
      }
      logger.info("3rd-party plugin privacy note not accepted yet; disabling plugins for this headless session")
      //write the list of third-party plugins back to ensure that the privacy note will be shown next time
      ThirdPartyPluginsWithoutConsentFile.appendAliens(aliens.map { it.pluginId })
      return ThirdPartyPluginsWithoutConsentCheckResult(null, aliens)
    }
    else if (AppMode.isRemoteDevHost()) {
      logger.warn("""
        |New third-party plugins were installed, they will be disabled because asking for consent to use third-party plugins during startup isn't supported in remote development mode:
        | ${aliens.joinToString(separator = "\n ") { it.name }} 
        |Use '--give-consent-to-use-third-party-plugins' option in 'installPlugins' option to approve installed third-party plugins automatically.
        |""".trimMargin())
      PluginEnabler.HEADLESS.disable(aliens)
      return ThirdPartyPluginsWithoutConsentCheckResult(null, aliens)
    }
    else if (!askThirdPartyPluginsPrivacyConsent(aliens)) {
      logger.info("3rd-party plugin privacy note declined; disabling plugins")
      PluginEnabler.HEADLESS.disable(aliens)
      return ThirdPartyPluginsWithoutConsentCheckResult(false, aliens)
    }
    else {
      return ThirdPartyPluginsWithoutConsentCheckResult(true, emptyList())
    }
  }

  private fun askThirdPartyPluginsPrivacyConsent(descriptors: List<IdeaPluginDescriptorImpl>): Boolean {
    val title = CoreBundle.message("third.party.plugins.privacy.note.title")
    val pluginList = descriptors.joinToString(separator = "<br>") { "&nbsp;&nbsp;&nbsp;${getPluginNameAndVendor(it)}" }
    val text = CoreBundle.message("third.party.plugins.privacy.note.text", pluginList, ApplicationInfoImpl.getShadowInstance().shortCompanyName)
    val buttons = arrayOf(CoreBundle.message("third.party.plugins.privacy.note.accept"), CoreBundle.message("third.party.plugins.privacy.note.disable"))
    val icon = IconManager.getInstance().getPlatformIcon(PlatformIcons.WarningDialog)
    val choice = JOptionPane.showOptionDialog(null, text, title, JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE, icon, buttons, buttons[0])
    return choice == 0
  }

  companion object {
    @VisibleForTesting
    fun defaultProductCompatibilityDependenciesProvider(descriptor: IdeaPluginDescriptorImpl, pluginSet: UnambiguousPluginSet): Sequence<DependencyRef> {
      suspend fun SequenceScope<DependencyRef>.yieldIfResolves(ref: DependencyRef) {
        if (pluginSet.resolveReference(ref) != null) {
          yield(ref)
        }
      }
      return sequence {
        if (descriptor.pluginId != CORE_ID) {
          yieldIfResolves(DependencyRef.of(CORE_ID))
        }
        if (descriptor is PluginModuleDescriptor && descriptor.pluginId != CORE_ID && isExternalNonBundledPlugin(descriptor)) {
          if (doesDependOnModule(descriptor, BACKEND_MODULE_ID) ||
              doesDependOnModule(descriptor, FRONTEND_MODULE_ID)) {
            yieldIfResolves(DependencyRef.of(RPC_MODULE_ID))
          }
        }

        // If a plugin does not include any module dependency tags in its plugin.xml, it's assumed to be a legacy plugin
        // and is loaded only in IntelliJ IDEA, so it may use classes from Java plugin.
        if (descriptor is PluginMainDescriptor &&
            pluginSet.resolvePluginId(PluginManagerCore.ALL_MODULES_MARKER) != null &&
            PluginCompatibilityUtils.isLegacyPluginWithoutPlatformAliasDependencies(descriptor)) {
          val java = pluginSet.resolvePluginId(JAVA_PLUGIN_ALIAS_ID)
          if (java != null && java !== descriptor) {
            yield(DependencyRef.of(JAVA_PLUGIN_ALIAS_ID))
            yieldIfResolves(DependencyRef.of(JAVA_BACKEND_MODULE_ID))
          }
        }

        if (descriptor.pluginId == CORE_ID && descriptor is ContentModuleDescriptor) {
          yieldIfResolves(DependencyRef.of(CORE_ID)) // all content modules of CORE are expected to be registered after its main module
        }

        // Check modules as well, for example, intellij.diagram.impl.vcs.
        // We are not yet ready to recommend adding a dependency on extracted VCS modules since the coordinates are not finalized.
        if ((descriptor is PluginMainDescriptor && descriptor.pluginId != CORE_ID) || descriptor is ContentModuleDescriptor) {
          val isExternalNonBundledDescriptor = isExternalNonBundledPlugin(descriptor)
          if (doesDependOnPluginAlias(descriptor, VCS_ALIAS_ID)) {
            for (vcsModule in vcsApiContentModules) {
              yieldIfResolves(DependencyRef.of(vcsModule))
            }
          }
          if (isExternalNonBundledDescriptor) {
            if (System.getProperty("enable.implicit.json.dependency").toBoolean()) {
              yieldIfResolves(DependencyRef.of(JSON_ALIAS_ID))
              yieldIfResolves(DependencyRef.of(JSON_BACKEND_MODULE_ID))
            }
            if (doesDependOnPluginAlias(descriptor, JSON_ALIAS_ID)) {
              yieldIfResolves(DependencyRef.of(JSON_BACKEND_MODULE_ID))
            }
            if (doesDependOnPluginAlias(descriptor, CWM_PLUGIN_ID)) {
              yieldIfResolves(DependencyRef.of(REMOTE_DEVELOPMENT_MODULE_ID))
            }
            if (doesDependOnPluginAlias(descriptor, CWM_RIDER_PLUGIN_ID)) {
              yieldIfResolves(DependencyRef.of(REMOTE_DEVELOPMENT_RIDER_MODULE_ID))
            }
            if (doesDependOnPluginAlias(descriptor, XDEBUGGER_PLUGIN_ALIAS_ID)) {
              for (moduleId in XDEBUGGER_MODULE_IDS) {
                yieldIfResolves(DependencyRef.of(moduleId))
              }
            }
            if (doesDependOnPluginAlias(descriptor, GIT4IDEA_PLUGIN_ALIAS_ID)) {
              for (moduleId in GIT4IDEA_MODULE_IDS) {
                yieldIfResolves(DependencyRef.of(moduleId))
              }
            }
            if (doesDependOnPluginAlias(descriptor, PluginManagerCore.ULTIMATE_PLUGIN_ID)) {
              for (moduleId in LSP_MODULE_IDS) {
                yieldIfResolves(DependencyRef.of(moduleId))
              }
            }
          }

          /* Compatibility Layer */

          if (isExternalNonBundledDescriptor && doesRequirePlugin(descriptor, PHP_PLUGIN_ID)) {
            yieldIfResolves(DependencyRef.of(PHP_BACKEND_MODULE_ID))
          }

          if (doesDependOnPluginAlias(descriptor, JAVA_PLUGIN_ALIAS_ID)) {
            yieldIfResolves(DependencyRef.of(JAVA_BACKEND_MODULE_ID))
          }

          if (doesDependOnPluginAlias(descriptor, RIDER_ALIAS_ID)) {
            yieldIfResolves(DependencyRef.of(RIDER_MODULE_ID))
          }

          if (PlatformUtils.isGateway() && doesDependOnPluginAlias(descriptor, PluginId.getId("com.jetbrains.gateway"))) {
            contentModulesExtractedInCorePluginInGateway.forEach { module ->
              yieldIfResolves(DependencyRef.of(module))
            }
          }
        }

        if (descriptor is DependsSubDescriptor && descriptor.dependsTargetId == PHP_PLUGIN_ID && isExternalNonBundledPlugin(descriptor)) {
          yieldIfResolves(DependencyRef.of(PHP_BACKEND_MODULE_ID))
        }
      }
    }

    @VisibleForTesting
    fun defaultProductCompatibilityDependenciesForRemainingCandidatesProvider(
      descriptor: IdeaPluginDescriptorImpl,
      remainingCandidates: RemainingCandidatesView,
    ): Sequence<DependencyRef> {
      if (System.getProperty("disable.implicit.soft.compatibility.dependencies").toBoolean()) {
        return emptySequence()
      }
      return sequence {
        suspend fun SequenceScope<DependencyRef>.yieldIfResolves(ref: DependencyRef) {
          if (remainingCandidates.resolveReference(ref) != null) {
            yield(ref)
          }
        }
        suspend fun SequenceScope<DependencyRef>.yieldPlatformAliasCompatibilityDependencies() {
          for (contentModuleId in contentModulesExtractedInCorePluginWhichCanBeUsedFromExternalPlugins) {
            yieldIfResolves(DependencyRef.of(contentModuleId))
          }
        }
        if (descriptor is PluginModuleDescriptor && descriptor.pluginId != CORE_ID && isExternalNonBundledPlugin(descriptor)) {
          for (dependencyRef in externalNonBundledPluginCompatibilityDependencies) {
            yieldIfResolves(dependencyRef)
          }
          for (vcsModule in vcsApiContentModules) {
            yieldIfResolves(DependencyRef.of(vcsModule))
          }
          yieldIfResolves(DependencyRef.of(COLLABORATION_TOOLS_MODULE_ID))
          if (javaBasicModulesExtractedFromJavaPlugin.any { doesDependOnModule(descriptor, it) }) {
            yieldIfResolves(DependencyRef.of(JAVA_PLUGIN_ID))
          }
          if (phpBasicModulesExtractedFromPhpPlugin.any { doesDependOnModule(descriptor, it) }) {
            yieldIfResolves(DependencyRef.of(PHP_PLUGIN_ID))
          }
          if (javaScriptBasicModulesExtractedFromJavaScriptPlugin.any { doesDependOnModule(descriptor, it) }) {
            yieldIfResolves(DependencyRef.of(JAVASCRIPT_PLUGIN_ID))
          }
          if (cssBasicModulesExtractedFromCssPlugin.any { doesDependOnModule(descriptor, it) }) {
            yieldIfResolves(DependencyRef.of(CSS_PLUGIN_ID))
          }
          if (sassBasicModulesExtractedFromSassPlugin.any { doesDependOnModule(descriptor, it) }) {
            yieldIfResolves(DependencyRef.of(SASS_PLUGIN_ID))
          }
          if (descriptor.moduleDependencies.modules.any(::isDatabaseBasicModuleExtractedFromDatabasePlugin)) {
            yieldIfResolves(DependencyRef.of(DATABASE_PLUGIN_ID))
          }
        }
        for (depends in descriptor.pluginDependencies) {
          if (depends.subDescriptor != null) { // will be processed when invoked for the sub-descriptor
            continue
          }
          if ((depends.pluginId == PLATFORM_PLUGIN_ALIAS_ID || depends.pluginId == LANG_PLUGIN_ALIAS_ID) && remainingCandidates.resolvePluginId(depends.pluginId) != null) {
            yieldPlatformAliasCompatibilityDependencies()
            break
          }
        }

        if (descriptor is DependsSubDescriptor) {
          if ((descriptor.dependsTargetId == PLATFORM_PLUGIN_ALIAS_ID || descriptor.dependsTargetId == LANG_PLUGIN_ALIAS_ID) && remainingCandidates.resolvePluginId(descriptor.pluginId) != null) {
            yieldPlatformAliasCompatibilityDependencies()
          }
        }
      }
    }

    @VisibleForTesting
    fun defaultProductRulesImposedExclusions(
      pluginSet: UnambiguousPluginSet,
      expiredPlugins: Set<PluginId>,
      thirdPartyPluginsWithoutConsentCheckResult: ThirdPartyPluginsWithoutConsentCheckResult?,
      aiEnabled: Boolean,
    ): Sequence<Pair<PluginModuleDescriptor, ProductRulesImposedExclusionReason>> {
      return sequence {
        for (expiredPluginId in expiredPlugins) {
          val plugin = pluginSet.resolvePluginId(expiredPluginId)
                       ?: continue
          yield(plugin to PluginHasExpiredLicense)
        }
        thirdPartyPluginsWithoutConsentCheckResult?.let {
          for (plugin in it.pluginsToExcludeFromLoading) {
            yield(plugin to ThirdPartyPrivacyNoticeIsNotAccepted)
          }
        }
        if (!aiEnabled) {
          // Every module that depends on the marker goes out with it.
          pluginSet.resolveContentModuleId(AIR_AI_MARKER_MODULE_ID)?.let { yield(it to AiIsDisabled) }
        }
      }
    }

    @VisibleForTesting
    fun defaultShouldIncludeContentModulesForDependsEdgeTarget(target: PluginMainDescriptor): Boolean {
      return target.pluginId != CORE_ID // `com.intellij` is handled by compatibility dependencies provider
    }
  }
}

// alias in most cases points to Core plugin, so we cannot use computed dependencies to check
private fun doesDependOnPluginAlias(plugin: IdeaPluginDescriptorImpl, aliasId: PluginId): Boolean =
  plugin.dependencies.any { it.pluginId == aliasId } || plugin.moduleDependencies.plugins.any { it == aliasId }

private fun doesDependOnModule(plugin: IdeaPluginDescriptorImpl, moduleId: PluginModuleId): Boolean =
  plugin.moduleDependencies.modules.any { it == moduleId }

/**
 * Returns `true` when [plugin] declares a mandatory `<depends>` or a `<plugin>` dependency on [pluginId].
 * An optional `<depends>` does not count.
 */
private fun doesRequirePlugin(plugin: IdeaPluginDescriptorImpl, pluginId: PluginId): Boolean =
  plugin.dependencies.any { it.pluginId == pluginId && !it.isOptional } || plugin.moduleDependencies.plugins.any { it == pluginId }

private fun isExternalNonBundledPlugin(plugin: IdeaPluginDescriptorImpl): Boolean =
  !plugin.isBundled && !PluginManagerCore.isVendorJetBrains(plugin.vendor) ||
  plugin.pluginId.idString == "com.intellij.monorepo.devkit"

private val JAVA_BACKEND_MODULE_ID = PluginModuleId("intellij.java.backend", PluginModuleId.JETBRAINS_NAMESPACE)
private val VCS_ALIAS_ID = PluginId.getId("com.intellij.modules.vcs")
private val RIDER_ALIAS_ID = PluginId.getId("com.intellij.modules.rider")
private val RIDER_MODULE_ID = PluginModuleId("intellij.rider", PluginModuleId.JETBRAINS_NAMESPACE)
private val JSON_ALIAS_ID = PluginId.getId("com.intellij.modules.json")
private val CWM_PLUGIN_ID = PluginId.getId("com.jetbrains.codeWithMe")
private val CWM_RIDER_PLUGIN_ID = PluginId.getId("intellij.rider.plugins.cwm")
private val JSON_BACKEND_MODULE_ID = PluginModuleId("intellij.json.backend", PluginModuleId.JETBRAINS_NAMESPACE)
private val REMOTE_DEVELOPMENT_MODULE_ID = PluginModuleId("intellij.remoteDevelopment.plugin", PluginModuleId.JETBRAINS_NAMESPACE)
private val REMOTE_DEVELOPMENT_RIDER_MODULE_ID = PluginModuleId("intellij.rider.plugins.cwm", PluginModuleId.JETBRAINS_NAMESPACE)
private val PLATFORM_PLUGIN_ALIAS_ID = PluginId.getId("com.intellij.modules.platform")
private val LANG_PLUGIN_ALIAS_ID = PluginId.getId("com.intellij.modules.lang")
private val XDEBUGGER_PLUGIN_ALIAS_ID = PluginId.getId("com.intellij.modules.xdebugger")
private val XDEBUGGER_MODULE_IDS = listOf(
  PluginModuleId("intellij.platform.debugger", PluginModuleId.JETBRAINS_NAMESPACE),
  PluginModuleId("intellij.platform.debugger.impl", PluginModuleId.JETBRAINS_NAMESPACE),
  PluginModuleId("intellij.platform.debugger.impl.shared", PluginModuleId.JETBRAINS_NAMESPACE),
  PluginModuleId("intellij.platform.debugger.impl.ui", PluginModuleId.JETBRAINS_NAMESPACE),
)
private val GIT4IDEA_PLUGIN_ALIAS_ID = PluginId.getId("Git4Idea")
private val GIT4IDEA_MODULE_IDS = listOf(
  PluginModuleId("intellij.vcs.git.backend", PluginModuleId.JETBRAINS_NAMESPACE),
  PluginModuleId("intellij.vcs.git.shared", PluginModuleId.JETBRAINS_NAMESPACE),
)
private val LSP_MODULE_IDS = listOf(
  PluginModuleId("intellij.platform.lsp", PluginModuleId.JETBRAINS_NAMESPACE),
  PluginModuleId("intellij.platform.lsp.impl", PluginModuleId.JETBRAINS_NAMESPACE),
)
private val externalNonBundledPluginCompatibilityDependencies = listOf(
  "intellij.libraries.groovy",
  "intellij.platform.structureView",
  "intellij.platform.todo",
  "intellij.platform.bookmarks",
  "intellij.platform.smRunner",
  "intellij.platform.scratch",
).map { DependencyRef.of(PluginModuleId(it, PluginModuleId.JETBRAINS_NAMESPACE)) }

/**
 * List of content modules from the core plugin which should be automatically added as dependencies third-party plugins and plugins with dependency on `com.intellij.modules.vcs`
 * plugin alias for compatibility.
 */
private val vcsApiContentModules = arrayOf(
  "intellij.platform.vcs.core",
  "intellij.platform.vcs.shared",
  "intellij.platform.vcs",
  "intellij.platform.vcs.impl",
  "intellij.platform.vcs.dvcs",
  "intellij.platform.vcs.dvcs.impl",
  "intellij.platform.vcs.log",
  "intellij.platform.vcs.log.graph",
  "intellij.platform.vcs.log.impl",
).map { PluginModuleId(it, PluginModuleId.JETBRAINS_NAMESPACE) }

/**
 * Content modules that moved from the Java plugin `com.intellij.java` to the plugin `com.intellij.java.basic`.
 * The Java plugin embedded them, so a dependency on one of them gave the class loader of the Java main module.
 * To keep compatibility, an external plugin that depends on one of them gets a soft dependency on the Java plugin.
 */
private val javaBasicModulesExtractedFromJavaPlugin = arrayOf(
  "intellij.java.syntax",
  "intellij.java.frontback.psi",
  "intellij.java.frontback.psi.impl",
  "intellij.java.psi",
  "intellij.java.psi.impl",
  "intellij.java.frontback.impl",
).map { PluginModuleId(it, PluginModuleId.JETBRAINS_NAMESPACE) }

private val PHP_PLUGIN_ID = PluginId.getId("com.jetbrains.php")

/**
 * The backend module of the PHP plugin `com.jetbrains.php`. It loads only when `intellij.platform.backend` is available.
 * An external plugin that requires the PHP plugin gets a hard dependency on it.
 */
private val PHP_BACKEND_MODULE_ID = PluginModuleId("intellij.php.backend", PluginModuleId.JETBRAINS_NAMESPACE)

/**
 * Content modules that moved from the PHP plugin `com.jetbrains.php` to the plugin `com.jetbrains.php.basic`.
 * The PHP plugin embedded them, so a dependency on one of them gave the class loader of the PHP main module.
 * To keep compatibility, an external plugin that depends on one of them gets a soft dependency on the PHP plugin.
 */
private val phpBasicModulesExtractedFromPhpPlugin = arrayOf(
  "intellij.php.frontback.impl",
).map { PluginModuleId(it, PluginModuleId.JETBRAINS_NAMESPACE) }

/**
 * Content modules that moved from the plugin `JavaScript` to the plugin `com.intellij.javascript.basic`.
 * `JavaScript` embedded them, so a dependency on one of them gave the class loader of the main module of `JavaScript`.
 * To keep compatibility, an external plugin that depends on one of them gets a soft dependency on `JavaScript`.
 */
private val javaScriptBasicModulesExtractedFromJavaScriptPlugin = arrayOf(
  "intellij.javascript.parser",
  "intellij.javascript.psi.impl",
  "intellij.javascript.common",
).map { PluginModuleId(it, PluginModuleId.JETBRAINS_NAMESPACE) }

private val JAVASCRIPT_PLUGIN_ID = PluginId.getId("JavaScript")

/**
 * Content modules that moved from the plugin `com.intellij.css` to the plugin `com.intellij.css.basic`.
 * `com.intellij.css` embedded them, so a dependency on one of them gave the class loader of the main module of `com.intellij.css`.
 * To keep compatibility, an external plugin that depends on one of them gets a soft dependency on `com.intellij.css`.
 */
private val cssBasicModulesExtractedFromCssPlugin = arrayOf(
  "intellij.css",
  "intellij.css.common",
  "intellij.css.common.psi",
).map { PluginModuleId(it, PluginModuleId.JETBRAINS_NAMESPACE) }

private val CSS_PLUGIN_ID = PluginId.getId("com.intellij.css")

/**
 * Content modules that moved from the plugin `org.jetbrains.plugins.sass` to the plugin `org.jetbrains.plugins.sass.basic`.
 * `org.jetbrains.plugins.sass` embedded them, so a dependency on one of them gave the class loader of the main module of `org.jetbrains.plugins.sass`.
 * To keep compatibility, an external plugin that depends on one of them gets a soft dependency on `org.jetbrains.plugins.sass`.
 */
private val sassBasicModulesExtractedFromSassPlugin = arrayOf(
  "intellij.sass",
  "intellij.sass.common",
).map { PluginModuleId(it, PluginModuleId.JETBRAINS_NAMESPACE) }

private val SASS_PLUGIN_ID = PluginId.getId("org.jetbrains.plugins.sass")

private val COLLABORATION_TOOLS_MODULE_ID = PluginModuleId("intellij.platform.collaborationTools", PluginModuleId.JETBRAINS_NAMESPACE)

internal val BACKEND_MODULE_ID = PluginModuleId("intellij.platform.backend", PluginModuleId.JETBRAINS_NAMESPACE)

/**
 * The empty marker module that the Air plugin declares. The IDE takes it out of the plugin set while
 * [AiEnabledState] says that AI is off, and every module that depends on it goes out too.
 */
@ApiStatus.Internal
val AIR_AI_MARKER_MODULE_ID: PluginModuleId = PluginModuleId("intellij.air.aiEnabled", PluginModuleId.JETBRAINS_NAMESPACE)

internal val FRONTEND_MODULE_ID = PluginModuleId("intellij.platform.frontend", PluginModuleId.JETBRAINS_NAMESPACE)
private val RPC_MODULE_ID = PluginModuleId("intellij.platform.rpc", PluginModuleId.JETBRAINS_NAMESPACE)

/**
 * Specifies the list of content modules which was recently extracted from the main module of the core plugin and may have external usages.
 * Since such modules were loaded by the core classloader before, it wasn't necessary to specify any dependencies to use classes from them.
 * To avoid breaking compatibility, dependencies on these modules are automatically added to plugins which define dependency on the platform using
 * `<depends>com.intellij.modules.platform</depends>` or `<depends>com.intellij.modules.lang</depends>` tags.
 * See [this article](https://youtrack.jetbrains.com/articles/IJPL-A-956#keep-compatibility-with-external-plugins) for more details.
 */
private val contentModulesExtractedInCorePluginWhichCanBeUsedFromExternalPlugins = arrayOf(
  "intellij.platform.buildView",
  "intellij.platform.collaborationTools.auth",
  "intellij.platform.collaborationTools.auth.base",
  "intellij.platform.debugger",
  "intellij.platform.debugger.impl",
  "intellij.platform.debugger.impl.shared",
  "intellij.platform.debugger.impl.ui",
  "intellij.platform.execution.dashboard",
  "intellij.platform.feedback",
  "intellij.platform.ide.socketConnection",
  "intellij.platform.ide.colorPicker",
  "intellij.platform.ide.hprof",
  "intellij.platform.ide.errorTreeView",
  "intellij.platform.ide.filterField",
  "intellij.platform.ide.migLayout",
  "intellij.platform.ide.learnIde",
  "intellij.platform.ide.playback",
  "intellij.platform.ide.fileChooser.universal",
  "intellij.platform.lsp",
  "intellij.platform.lsp.impl",
  "intellij.platform.execution",
  "intellij.platform.execution.impl",
  "intellij.platform.externalSystem",
  "intellij.platform.externalSystem.impl",
  "intellij.platform.tasks",
  "intellij.platform.tasks.impl",
  "intellij.platform.remoteServers",
  "intellij.platform.remoteServers.impl",
  "intellij.platform.scratch",
  "intellij.platform.scriptDebugger.ui",
  "intellij.platform.scriptDebugger.backend",
  "intellij.platform.scriptDebugger.protocolReaderRuntime",
  "intellij.spellchecker.xml",
  "intellij.relaxng",
  "intellij.spellchecker",
  "intellij.platform.structuralSearch",
  "intellij.xml.emmet",
  "intellij.xml.impl",
  "intellij.xml.analysis",
  "intellij.xml.analysis.impl",
  "intellij.xml.dom",
  "intellij.xml.dom.impl",
  "intellij.xml.parser",
  "intellij.xml.psi",
  "intellij.xml.psi.impl",
  "intellij.regexp",
  "intellij.xml.syntax",
  "intellij.xml.ui.common",
  "intellij.platform.webide",
  "intellij.platform.webide.impl",
  "intellij.platform.wsl.impl",
  "intellij.platform.ide.favoritesTreeView",
  "intellij.platform.ssh",
  "intellij.platform.ssh.core",
  "intellij.platform.ssh.core.ui",
  "intellij.platform.ssh.attach",
  "intellij.platform.graph",
  "intellij.platform.graph.impl",
).map { PluginModuleId(it, PluginModuleId.JETBRAINS_NAMESPACE) }

/**
 * Specifies the list of content modules which was recently extracted from the Gateway main module of the core plugin.
 * See [contentModulesExtractedInCorePluginWhichCanBeUsedFromExternalPlugins]
 */
private val contentModulesExtractedInCorePluginInGateway = arrayOf(
  "intellij.gateway.core",
  "intellij.gateway.ssh",
  "intellij.gateway.standalone",
).map { PluginModuleId(it, PluginModuleId.JETBRAINS_NAMESPACE) }

private val DATABASE_PLUGIN_ID = PluginId.getId("com.intellij.database")

private val databaseBasicBaseModulesExtractedFromDatabasePlugin = arrayOf(
  "intellij.database.dbms",
  "intellij.database.util",
  "intellij.database.dasModel",
  "intellij.database.dbPsi",
  "intellij.database.basicModel",
  "intellij.database.basicModel.type",
  "intellij.database.sql.syntax",
  "intellij.database.sql.psi",
).map { PluginModuleId(it, PluginModuleId.JETBRAINS_NAMESPACE) }

private val databaseBasicDialectModuleSuffixes = arrayOf(".syntax", ".model", ".psi")

/**
 * Tells if the module moved from the database plugin `com.intellij.database` to the plugin `com.intellij.database.basic`.
 * The moved modules are the base modules and the `syntax`, `model` and `psi` modules of the SQL dialects.
 * They were required content modules of the database plugin, so a dependency on one of them implied the database plugin.
 * To keep compatibility, an external plugin that depends on one of them gets a soft dependency on the database plugin.
 */
private fun isDatabaseBasicModuleExtractedFromDatabasePlugin(moduleId: PluginModuleId): Boolean =
  moduleId in databaseBasicBaseModulesExtractedFromDatabasePlugin ||
  moduleId.namespace == PluginModuleId.JETBRAINS_NAMESPACE &&
  moduleId.name.startsWith("intellij.database.dialects.") &&
  databaseBasicDialectModuleSuffixes.any { moduleId.name.endsWith(it) }
