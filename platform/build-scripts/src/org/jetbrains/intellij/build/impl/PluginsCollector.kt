// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplacePutWithAssignment", "ReplaceGetOrSet")

package org.jetbrains.intellij.build.impl

import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.Pair
import com.intellij.platform.pluginSystem.parser.impl.elements.ModuleVisibilityValue
import com.intellij.platform.pluginSystem.parser.impl.parseContentAndXIncludes
import com.intellij.platform.runtime.product.impl.ProductModeLoadingRules
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import org.jdom.Element
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.ModuleOutputProvider
import org.jetbrains.intellij.build.PLUGIN_XML_RELATIVE_PATH
import org.jetbrains.intellij.build.PluginBundlingRestrictions
import org.jetbrains.intellij.build.PluginDistribution
import org.jetbrains.intellij.build.ProductProperties
import org.jetbrains.intellij.build.classPath.DescriptorResolveContext
import org.jetbrains.intellij.build.classPath.DescriptorSearchScope
import org.jetbrains.intellij.build.classPath.XIncludeElementResolverImpl
import org.jetbrains.intellij.build.classPath.descriptorResolveContext
import org.jetbrains.intellij.build.classPath.resolveIncludes
import org.jetbrains.intellij.build.isTestModule
import org.jetbrains.intellij.build.mapConcurrent
import org.jetbrains.intellij.build.productLayout.ProductModulesLayout
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.use
import org.jetbrains.jps.model.module.JpsModule
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

private const val CORE_PLUGIN_ID = "com.intellij"

/** The `META-INF/plugin.xml` of one module, with the text it holds. */
@ApiStatus.Internal
class PluginDescriptorFile(@JvmField val path: Path, @JvmField val text: CharSequence)

/**
 * The plugin descriptor of a module, or `null` when the module declares no plugin, and the plugin aliases of a content
 * module.
 *
 * A derivation walks the whole project once per product, and each walk finds and reads the descriptor of every module
 * again. Both answers depend on the module alone, so a derivation of 22 products read the same file 22 times. One
 * cache per derivation reads it once.
 *
 * The cache holds the text and not a parsed element, because a reader resolves the includes of its element in place,
 * and that resolution reads the layout of one product.
 */
@ApiStatus.Internal
class PluginDescriptorFileCache(private val outputProvider: ModuleOutputProvider) {
  private val files = ConcurrentHashMap<String, Optional<PluginDescriptorFile>>()
  private val contentModuleInfos = ConcurrentHashMap<String, Optional<ContentModuleInfo>>()

  fun find(moduleName: String): PluginDescriptorFile? {
    return files.computeIfAbsent(moduleName) {
      val path = outputProvider.findFileInModuleSources(
        module = outputProvider.findRequiredModule(it),
        relativePath = PLUGIN_XML_RELATIVE_PATH,
        onlyProductionSources = true,
      )
      Optional.ofNullable(path?.let { file -> PluginDescriptorFile(path = file, text = Files.readString(file)) })
    }.orElse(null)
  }

  /**
   * The descriptor data of one content module: the plugin aliases, the dependencies, and the visibility.
   * The descriptor file is in the production sources of the JPS module that owns the content module.
   * Returns null when the owning JPS module or its descriptor file is absent.
   */
  fun contentModuleInfo(contentModuleName: String): ContentModuleInfo? {
    return contentModuleInfos.computeIfAbsent(contentModuleName) {
      Optional.ofNullable(readContentModuleInfo(it))
    }.orElse(null)
  }

  private fun readContentModuleInfo(contentModuleName: String): ContentModuleInfo? {
    val jpsContentModule = outputProvider.findModule(contentModuleName.substringBeforeLast('/')) ?: return null
    val moduleFile = outputProvider.findFileInModuleSources(
      module = jpsContentModule,
      relativePath = contentModuleNameToDescriptorFileName(contentModuleName),
      onlyProductionSources = true,
    ) ?: return null
    return parseContentModuleInfo(Files.readAllBytes(moduleFile), moduleFile.toString())
  }
}

/** The descriptor data of one content module that the compatibility resolution reads. */
@ApiStatus.Internal
class ContentModuleInfo(
  @JvmField val aliases: Set<String>,
  /** The `<dependencies><module name>` entries. A dependency behind an `xi:include` is not seen. */
  @JvmField val moduleDependencies: List<String>,
  /** The `<dependencies><plugin id>` entries. */
  @JvmField val pluginDependencies: List<String>,
  /** The `visibility` attribute of the descriptor root. An absent attribute means private. */
  @JvmField val visibility: ModuleVisibilityValue,
)

private fun parseContentModuleInfo(data: ByteArray, locationSource: String?): ContentModuleInfo {
  val parsed = parseContentAndXIncludes(data, locationSource)
  return ContentModuleInfo(
    aliases = java.util.Set.copyOf(parsed.pluginAliases),
    moduleDependencies = parsed.moduleDependencies,
    pluginDependencies = parsed.pluginDependencies,
    visibility = parsed.moduleVisibility,
  )
}

/**
 * Computes bundled plugins from the product declaration, including modular loader includes.
 * Inside the build scripts use [BuildContext::getBundledPluginModules] instead. Otherwise, if it's called often, use [BundledPluginModulesResolver] instead to cache the results.
 */
@ApiStatus.Internal
fun computeBundledPluginModulesForProduct(productProperties: ProductProperties, outputProvider: ModuleOutputProvider,
                                          descriptorFiles: PluginDescriptorFileCache = PluginDescriptorFileCache(outputProvider)): List<String> {
  if (productProperties.loadAllBundledPluginsWithModularLoader) {
    return filterBundledPluginsByProductMode(productProperties.productLayout.bundledPluginModules, productProperties, outputProvider, descriptorFiles)
  }
  val rootModule = productProperties.rootModuleForModularLoader ?: return productProperties.productLayout.bundledPluginModules
  return loadRawProductModules(rootModule, outputProvider).bundledPluginMainModules.map { it.name }
}

/**
 * Computes and caches lists of bundled modules for products.
 */
@ApiStatus.Internal
class BundledPluginModulesResolver(private val outputProvider: ModuleOutputProvider) {
  private val bundledPluginModulesByProduct = ConcurrentHashMap<ProductProperties, List<String>>()
  private val embeddedFrontendByProduct = ConcurrentHashMap<ProductProperties, Optional<ProductProperties>>()
  private val descriptorFiles = PluginDescriptorFileCache(outputProvider)

  /**
   * Returns the list of bundled plugins for [productProperties] and caches the result.
   */
  fun getBundledPluginModules(productProperties: ProductProperties): List<String> {
    return bundledPluginModulesByProduct.computeIfAbsent(productProperties) { computeBundledPluginModulesForProduct(it, outputProvider, descriptorFiles) }
  }

  /**
   * Returns the embedded frontend of [productProperties], or `null` when the product has none.
   * The same instance for each call, so the result can be passed to [getBundledPluginModules] to avoid recomputations.
   */
  fun getEmbeddedFrontendProperties(productProperties: ProductProperties): ProductProperties? {
    return embeddedFrontendByProduct.computeIfAbsent(productProperties) {
      Optional.ofNullable(it.embeddedFrontendProperties?.invoke())
    }.orElse(null)
  }
}

/**
 * Returns [bundledPluginModules] without the plugins that the product mode of [productProperties] cannot load.
 *
 * The function reads the source descriptors with [readPluginDescriptor] and checks them with [isPluginCompatible].
 * A name that no bundled plugin declares belongs to the platform, so the function treats it as available.
 * A module from [ProductModeLoadingRules.getIncompatibleRootModules] is never available.
 */
internal fun filterBundledPluginsByProductMode(
  bundledPluginModules: List<String>,
  productProperties: ProductProperties,
  outputProvider: ModuleOutputProvider,
  descriptorFiles: PluginDescriptorFileCache,
): List<String> {
  val incompatibleModules = ProductModeLoadingRules.getIncompatibleRootModules(productProperties.productMode).mapTo(HashSet()) { it.name }

  val resolveContext = descriptorResolveContext(outputProvider, productProperties.javaClass.simpleName, sourceOnly = true)
  val allBundledPlugins = bundledPluginModules.toSet()
  val nonTrivialPlugins = groupPluginLayoutsByMainModule(productProperties.productLayout)
  val descriptors = bundledPluginModules.mapNotNull { moduleName ->
    readPluginDescriptor(
      moduleName = moduleName,
      skipImplementationDetails = false,
      applyPublishFilters = false,
      allBundledPlugins = allBundledPlugins,
      nonTrivialPlugins = nonTrivialPlugins,
      productProperties = productProperties,
      resolveContext = resolveContext,
      descriptorFiles = descriptorFiles,
      incompatibleModules = incompatibleModules,
    )
  }

  val providers = PluginProviders(descriptors)
  val bundledNames = HashSet<String>()
  for (descriptor in descriptors) {
    bundledNames.add(descriptor.id)
    bundledNames.addAll(descriptor.declaredModules)
    bundledNames.addAll(descriptor.refusedContentModules)
  }
  val availableModulesAndPlugins = HashSet<String>()
  val incompatiblePlugins = descriptors.filterNotTo(HashSet()) { descriptor ->
    availableModulesAndPlugins.contains(descriptor.id) || isPluginCompatible(
      plugin = descriptor,
      availableModulesAndPlugins = availableModulesAndPlugins,
      providers = providers,
      bundledPluginIds = emptySet(),
      isProvidedByPlatform = { it !in bundledNames && it !in incompatibleModules },
    )
  }.mapTo(HashSet()) { it.mainModule }
  if (incompatiblePlugins.isNotEmpty()) {
    Span.current().addEvent("bundled plugins that product mode '${productProperties.productMode.id}' cannot load: ${incompatiblePlugins.sorted()}")
  }
  return bundledPluginModules.filter { it !in incompatiblePlugins }
}

fun collectCompatiblePluginsToPublish(pluginsToPublish: MutableSet<PluginLayout>, platformLayout: PlatformLayout, context: BuildContext) {
  collectCompatiblePluginsToPublish(
    pluginsToPublish = pluginsToPublish,
    platformLayout = platformLayout,
    productProperties = context.productProperties,
    outputProvider = context.outputProvider,
    bundledPluginModules = context.getBundledPluginModules(),
    modules = context.project.modules,
    sourceOnly = false,
  )
}

@ApiStatus.Internal
fun collectCompatiblePluginsToPublish(
  pluginsToPublish: MutableSet<PluginLayout>,
  platformLayout: PlatformLayout,
  productProperties: ProductProperties,
  outputProvider: ModuleOutputProvider,
  bundledPluginModules: List<String> = computeBundledPluginModulesForProduct(productProperties, outputProvider),
  modules: List<JpsModule> = outputProvider.getAllModules(),
  sourceOnly: Boolean = true,
  descriptorFiles: PluginDescriptorFileCache = PluginDescriptorFileCache(outputProvider),
) {
  val resolveContext = descriptorResolveContext(outputProvider, productProperties.javaClass.simpleName, sourceOnly)
  val availableModulesAndPlugins = HashSet(collectBundledLayoutNames(
    platformLayout = platformLayout,
    productProperties = productProperties,
    bundledPluginModules = bundledPluginModules,
    resolveContext = resolveContext,
    descriptorFiles = descriptorFiles,
  ))

  // One walk over the project serves both maps. The walk reads every plugin descriptor once, and the two maps
  // differ only in the bundled plugins and in the implementation-detail plugins, which a filter states.
  val allDescriptors = collectPluginDescriptors(
    skipImplementationDetails = false,
    skipBundled = false,
    honorCompatiblePluginsToIgnore = true,
    productProperties = productProperties,
    bundledPluginModules = bundledPluginModules,
    resolveContext = resolveContext,
    modules = modules,
    descriptorFiles = descriptorFiles,
    incompatibleModules = emptySet(),
  )
  val allBundledPluginModules = java.util.Set.copyOf(bundledPluginModules)
  val descriptorMap = allDescriptors.filterValuesTo { it.mainModule !in allBundledPluginModules && !it.isImplementationDetail }
  val descriptorMapWithBundled = allDescriptors.filterValuesTo { !it.isImplementationDetail }
  val productModuleAliases = productProperties.getProductContentDescriptor()?.productModuleAliases?.map { it.value } ?: emptyList()
  val bundledPluginIds = descriptorMapWithBundled.values
    .asSequence().map { it.id }
    .plus(productModuleAliases)
    .minus(descriptorMap.values.asSequence().map { it.id }.toSet())
    .toSet()
  val providers = PluginProviders(descriptorMapWithBundled.values)
  for (descriptor in descriptorMap.values) {
    if (isPluginCompatible(
        plugin = descriptor,
        availableModulesAndPlugins = availableModulesAndPlugins,
        providers = providers,
        bundledPluginIds = bundledPluginIds,
      )) {
      val layouts = descriptor.pluginLayouts.toMutableList()
      if (layouts.size == 2 && layouts.get(0).bundlingRestrictions != layouts.get(1).bundlingRestrictions) {
        layouts.retainAll { it.bundlingRestrictions == PluginBundlingRestrictions.MARKETPLACE }
      }
      layouts.retainAll { it.bundlingRestrictions.includeInDistribution != PluginDistribution.CROSS_PLATFORM_DIST_ONLY }
      pluginsToPublish.addAll(layouts)
      if (layouts.size > 1) {
        Span.current().addEvent("Module '${descriptor.mainModule}' have ${layouts.size} layouts: $layouts")
      }
    }
  }
}

/**
 * Returns the names that the product reports as its own layout.
 *
 * The set holds the core plugin id, the plugin aliases and the content module names of the product descriptor,
 * the plugin aliases of each product content module, and the id, the plugin aliases and the content module names
 * of each bundled plugin.
 *
 * The build reads every name from a declaration. It does not start the headless IDE for this answer any more.
 * The answer is now independent of the host OS. The IDE dropped each plugin that needs another OS.
 */
private fun collectBundledLayoutNames(
  platformLayout: PlatformLayout,
  productProperties: ProductProperties,
  bundledPluginModules: List<String>,
  resolveContext: DescriptorResolveContext,
  descriptorFiles: PluginDescriptorFileCache,
): Set<String> {
  return spanBuilder("collect bundled layout names").use { span ->
    val result = LinkedHashSet<String>()
    result.add(CORE_PLUGIN_ID)

    val productDescriptorData = requireNotNull(platformLayout.descriptorCacheContainer.forPlatform(platformLayout).getCachedFileData(PRODUCT_DESCRIPTOR_META_PATH)) {
      "The platform layout holds no product descriptor under '$PRODUCT_DESCRIPTOR_META_PATH'"
    }
    val productDescriptor = JDOMUtil.load(productDescriptorData.decodeToString())
    addPluginAliases(productDescriptor, result)
    for (content in productDescriptor.getChildren("content")) {
      for (module in content.getChildren("module")) {
        val contentModuleName = module.getAttributeValue("name")
        if (contentModuleName.isNullOrEmpty()) {
          continue
        }

        descriptorFiles.contentModuleInfo(contentModuleName)?.let { result.addAll(it.aliases) }
        result.add(contentModuleName)
      }
    }

    // the DSL declares an alias that the generated product descriptor can omit
    val productModuleAliases = productProperties.getProductContentDescriptor()?.productModuleAliases
    if (productModuleAliases != null) {
      for (alias in productModuleAliases) {
        result.add(alias.value)
      }
    }

    val allBundledPlugins = java.util.Set.copyOf(bundledPluginModules)
    val nonTrivialPlugins = groupPluginLayoutsByMainModule(productProperties.productLayout)
    for (moduleName in bundledPluginModules) {
      // the runtime enables an implementation-detail plugin too, so this walk does not skip one
      val descriptor = readPluginDescriptor(
        moduleName = moduleName,
        skipImplementationDetails = false,
        applyPublishFilters = false,
        allBundledPlugins = allBundledPlugins,
        nonTrivialPlugins = nonTrivialPlugins,
        productProperties = productProperties,
        resolveContext = resolveContext,
        descriptorFiles = descriptorFiles,
        incompatibleModules = emptySet(),
      ) ?: continue

      result.add(descriptor.id)
      result.addAll(descriptor.declaredModules)
    }

    span.setAttribute("count", result.size.toLong())
    result
  }
}

internal fun isPluginCompatible(
  plugin: PluginDescriptor,
  availableModulesAndPlugins: MutableSet<String>,
  providers: PluginProviders,
  bundledPluginIds: Set<String>,
  isProvidedByPlatform: (String) -> Boolean = { false },
): Boolean {
  val includedModules = plugin.pluginLayouts.asSequence()
    .flatMap { it.includedModules.asSequence() }
    .mapTo(HashSet()) { it.moduleName }
  providers.markChecked(plugin)
  for (requiredDependency in plugin.requiredDependencies) {
    if (availableModulesAndPlugins.contains(requiredDependency)
        || includedModules.contains(requiredDependency)
        || isProvidedByPlatform(requiredDependency)
        || requiredDependency.startsWith("com.intellij.modules.os.")
        || requiredDependency.startsWith("com.intellij.modules.arch.")) {
      continue
    }

    val containingPlugins = providers.getProviders(requiredDependency)
    if (containingPlugins.any {
        !providers.isChecked(it) && isPluginCompatible(it, availableModulesAndPlugins, providers, bundledPluginIds, isProvidedByPlatform)
      }) {
      continue
    }

    Span.current().addEvent("${plugin.id} is not compatible because no required dependency is available: $requiredDependency")
    return false
  }
  for (incompatiblePlugin in plugin.incompatiblePlugins) {
    if (bundledPluginIds.contains(incompatiblePlugin)) {
      Span.current().addEvent("${plugin.id} is not compatible because it is incompatible with a bundled plugin: $incompatiblePlugin")
      return false
    }
  }
  availableModulesAndPlugins.add(plugin.id)
  availableModulesAndPlugins.addAll(plugin.declaredModules)
  return true
}

/**
 * The plugins that declare each plugin ID, plugin alias and content module name.
 * One name can have more than one provider. For example, a Rider plugin and a CLion plugin can declare the same content module.
 * [isPluginCompatible] marks each plugin that it checks, and it does not check a marked plugin again.
 */
internal class PluginProviders(descriptors: Iterable<PluginDescriptor>) {
  private val providers = HashMap<String, MutableList<PluginDescriptor>>()
  private val checkedPlugins = Collections.newSetFromMap(IdentityHashMap<PluginDescriptor, Boolean>())

  init {
    val seen = Collections.newSetFromMap(IdentityHashMap<PluginDescriptor, Boolean>())
    for (descriptor in descriptors) {
      if (!seen.add(descriptor)) {
        continue
      }
      providers.getOrPut(descriptor.id) { ArrayList() }.add(descriptor)
      for (module in descriptor.declaredModules) {
        providers.getOrPut(module) { ArrayList() }.add(descriptor)
      }
    }
  }

  fun getProviders(name: String): List<PluginDescriptor> = providers.get(name) ?: emptyList()

  fun isChecked(plugin: PluginDescriptor): Boolean = checkedPlugins.contains(plugin)

  fun markChecked(plugin: PluginDescriptor) {
    checkedPlugins.add(plugin)
  }
}

fun collectPluginDescriptors(
  skipImplementationDetails: Boolean,
  skipBundled: Boolean,
  honorCompatiblePluginsToIgnore: Boolean,
  context: BuildContext,
): MutableMap<String, PluginDescriptor> {
  return collectPluginDescriptors(
    skipImplementationDetails = skipImplementationDetails,
    skipBundled = skipBundled,
    honorCompatiblePluginsToIgnore = honorCompatiblePluginsToIgnore,
    productProperties = context.productProperties,
    bundledPluginModules = context.getBundledPluginModules(),
    resolveContext = descriptorResolveContext(context),
    modules = context.project.modules,
    descriptorFiles = PluginDescriptorFileCache(context.outputProvider),
    incompatibleModules = emptySet(),
  )
}

private fun collectPluginDescriptors(
  skipImplementationDetails: Boolean,
  skipBundled: Boolean,
  honorCompatiblePluginsToIgnore: Boolean,
  productProperties: ProductProperties,
  bundledPluginModules: List<String>,
  resolveContext: DescriptorResolveContext,
  modules: List<JpsModule>,
  descriptorFiles: PluginDescriptorFileCache,
  incompatibleModules: Set<String>,
): MutableMap<String, PluginDescriptor> {
  return spanBuilder("collect plugin descriptors")
    .setAttribute("skip.implementation.details", skipImplementationDetails)
    .setAttribute("skip.bundled", skipBundled)
    .setAttribute("honor.compatible.plugins.to.ignore", honorCompatiblePluginsToIgnore)
    .use {
      val productLayout = productProperties.productLayout
      val nonTrivialPlugins = groupPluginLayoutsByMainModule(productLayout)
      val allBundledPlugins = java.util.Set.copyOf(bundledPluginModules)

      val candidates = modules.filter { jpsModule ->
        val moduleName = jpsModule.name
        !(skipBundled && allBundledPlugins.contains(moduleName)) &&
        !(honorCompatiblePluginsToIgnore && productLayout.compatiblePluginsToIgnore.contains(moduleName))
      }
      // Each read parses one descriptor and resolves its includes, so the reads run in parallel. The map keeps the
      // project order, because a later duplicate key must win the same way it did in a sequential loop.
      val descriptors = candidates.mapConcurrent { jpsModule ->
        readPluginDescriptor(
          moduleName = jpsModule.name,
          skipImplementationDetails = skipImplementationDetails,
          applyPublishFilters = true,
          allBundledPlugins = allBundledPlugins,
          nonTrivialPlugins = nonTrivialPlugins,
          productProperties = productProperties,
          resolveContext = resolveContext,
          descriptorFiles = descriptorFiles,
          incompatibleModules = incompatibleModules,
        )
      }

      val pluginDescriptors = LinkedHashMap<String, PluginDescriptor>()
      for (pluginDescriptor in descriptors) {
        if (pluginDescriptor == null) {
          continue
        }
        pluginDescriptors.put(pluginDescriptor.id, pluginDescriptor)
        for (module in pluginDescriptor.declaredModules) {
          pluginDescriptors.put(module, pluginDescriptor)
        }
      }
      pluginDescriptors
    }
}

/** The entries whose descriptor passes [predicate], in the order of this map. Every key of a kept descriptor stays. */
private fun Map<String, PluginDescriptor>.filterValuesTo(predicate: (PluginDescriptor) -> Boolean): MutableMap<String, PluginDescriptor> {
  val result = LinkedHashMap<String, PluginDescriptor>()
  for ((key, descriptor) in this) {
    if (predicate(descriptor)) {
      result.put(key, descriptor)
    }
  }
  return result
}

private fun groupPluginLayoutsByMainModule(productLayout: ProductModulesLayout): Map<String, List<PluginLayout>> {
  val result = HashMap<String, MutableList<PluginLayout>>(productLayout.pluginLayouts.value.size)
  for (pluginLayout in productLayout.pluginLayouts.value) {
    result.getOrPut(pluginLayout.mainModule) { mutableListOf() }.add(pluginLayout)
  }
  return result
}

/**
 * Reads the plugin descriptor of one JPS module and resolves its xi:includes.
 *
 * Returns null when the module declares no plugin, or when the descriptor is not a plugin the build can publish.
 * Each such case adds a "skip module" event to the current span.
 *
 * [applyPublishFilters] turns on the filters that find a module which the build must not publish as a plugin.
 * A walk over the bundled plugins sets it to false, because the list of the bundled plugins is the authority.
 */
private fun readPluginDescriptor(
  moduleName: String,
  skipImplementationDetails: Boolean,
  applyPublishFilters: Boolean,
  allBundledPlugins: Set<String>,
  nonTrivialPlugins: Map<String, List<PluginLayout>>,
  productProperties: ProductProperties,
  resolveContext: DescriptorResolveContext,
  descriptorFiles: PluginDescriptorFileCache,
  incompatibleModules: Set<String>,
): PluginDescriptor? {
  if (resolveContext.outputProvider.findRequiredModule(moduleName).isTestModule() && !allBundledPlugins.contains(moduleName)) {
    return null
  }

  // not a plugin
  if (productProperties.platformPrefix != "FleetBackend" && moduleName.startsWith("fleet.plugins.")) {
    return null
  }

  val descriptorFile = descriptorFiles.find(moduleName) ?: return null
  val pluginXml = descriptorFile.path

  val xml = JDOMUtil.load(descriptorFile.text)
  check(!xml.isEmpty) {
    "Module '$moduleName': '$pluginXml' is empty"
  }

  if (applyPublishFilters &&
      (xml.getChildTextTrim("id") == CORE_PLUGIN_ID || hasPluginAliasThatIndicatesThatItIsAProduct(xml))) {
    Span.current().addEvent(
      "skip module",
      Attributes.of(
        AttributeKey.stringKey("name"), moduleName,
        AttributeKey.stringKey("reason"), "product descriptor",
        AttributeKey.stringKey("pluginXml"), pluginXml.toString(),
      ),
    )
    return null
  }

  val isImplementationDetail = xml.getAttributeValue("implementation-detail") == "true"
  if (skipImplementationDetails && isImplementationDetail) {
    Span.current().addEvent(
      "skip module",
      Attributes.of(
        AttributeKey.stringKey("name"), moduleName,
        AttributeKey.stringKey("reason"), "'implementation-detail' == 'true'",
        AttributeKey.stringKey("pluginXml"), pluginXml.toString(),
      )
    )
    return null
  }

  // a non-product plugin cannot include VCS and other such platform modules in the content
  if (applyPublishFilters && xml.getChildren("content").any { contentElement ->
      contentElement.getChildren("module").any {
        val contentModuleName = it.getAttributeValue("name", "")
        // intellij.platform.vcs.*.split modules are currently included in the Remote Development plugin.
        contentModuleName.startsWith("intellij.platform.vcs.") && !contentModuleName.endsWith(".split") || contentModuleName == "intellij.ide.startup.importSettings"
      }
    }) {
    Span.current().addEvent(
      "skip module",
      Attributes.of(
        AttributeKey.stringKey("name"), moduleName,
        AttributeKey.stringKey("reason"), "product descriptor",
        AttributeKey.stringKey("pluginXml"), pluginXml.toString(),
      ),
    )
    return null
  }

  val pluginLayouts = nonTrivialPlugins.get(moduleName) ?: listOf(PluginLayout.pluginAuto(listOf(moduleName)))
  val descriptorCacheContainer = DescriptorCacheContainer()
  resolveIncludes(
    element = xml,
    elementResolver = XIncludeElementResolverImpl(
      searchPath = listOf(
        DescriptorSearchScope(
          modules = pluginLayouts.flatMap { it.includedModules }.mapTo(LinkedHashSet()) { it.moduleName },
          descriptorCache = descriptorCacheContainer.forPlugin(pluginXml),
          searchInDependencies = DescriptorSearchScope.SearchMode.PLUGIN_COLLECTOR,
        ),
      ),
      context = resolveContext,
    )
  )

  val id = xml.getChildTextTrim("id") ?: xml.getChildTextTrim("name")
  if (id.isNullOrEmpty()) {
    Span.current().addEvent(
      "skip module", Attributes.of(
        AttributeKey.stringKey("name"), moduleName,
        AttributeKey.stringKey("reason"), "does not contain <id/> element",
        AttributeKey.stringKey("pluginXml"), pluginXml.toString(),
      )
    )
    return null
  }

  if (applyPublishFilters) {
    if (id == "com.intellij.modules.ultimate" && !allBundledPlugins.contains(id)) {
      // if the 'ultimate' module is not mentioned in the list of bundled plugins,
      // then this module does not exist in a form of plugin in this distribution and should be ignored
      return null
    }

    // Even though Database plugin does not depend on Ultimate anymore,
    // we do not include it in the Community IDEs
    if (id == "com.intellij.database" && !allBundledPlugins.contains("com.intellij.modules.ultimate")) {
      return null
    }
  }

  val declaredModules = HashSet<String>()
  val refusedContentModules = HashSet<String>()
  val contentModuleDependencies = LinkedHashSet<String>()
  addPluginAliases(xml, declaredModules)
  // one `<content>` block per namespace, so every block counts
  for (content in xml.getChildren("content")) {
    for (module in content.getChildren("module")) {
      val contentModuleName = module.getAttributeValue("name")
      if (contentModuleName.isNullOrEmpty()) {
        continue
      }

      val info = descriptorFiles.contentModuleInfo(contentModuleName)
      val loading = module.getAttributeValue("loading")
      if (loading == "required" || loading == "embedded") {
        // the plugin cannot load without a required or embedded module, so the plugin requires each dependency of the module
        info?.let {
          contentModuleDependencies.addAll(it.moduleDependencies)
          contentModuleDependencies.addAll(it.pluginDependencies)
        }
      }
      else if (info != null && info.moduleDependencies.any { it in incompatibleModules }) {
        refusedContentModules.add(contentModuleName)
        continue
      }
      info?.let { declaredModules.addAll(it.aliases) }
      declaredModules.add(contentModuleName)
    }
  }

  val requiredDependencies = HashSet<String>()
  val optionalDependencies = ArrayList<Pair<String, String>>()
  for (dependency in xml.getChildren("depends")) {
    if (dependency.getAttributeValue("optional") != "true") {
      requiredDependencies.add(dependency.textTrim)
    }
    else {
      optionalDependencies.add(Pair(dependency.textTrim, dependency.getAttributeValue("config-file")))
    }
  }
  val dependencies = xml.getChild("dependencies")
  if (dependencies != null) {
    for (plugin in dependencies.getChildren("plugin")) {
      val pluginId = plugin.getAttributeValue("id")
      if (pluginId != null) {
        requiredDependencies.add(pluginId)
      }
    }
    for (module in dependencies.getChildren("module")) {
      val name = module.getAttributeValue("name")
      if (name != null && !name.isEmpty()) {
        requiredDependencies.add(name)
      }
    }
  }
  contentModuleDependencies.filterNotTo(requiredDependencies) { it == id || it in declaredModules }

  val incompatiblePlugins = HashSet<String>()
  for (pluginId in xml.getChildren("incompatible-with")) {
    incompatiblePlugins.add(pluginId.textTrim)
  }

  return PluginDescriptor(
    id = id,
    description = xml.getChildTextTrim("description"),
    declaredModules = declaredModules,
    requiredDependencies = requiredDependencies,
    incompatiblePlugins = incompatiblePlugins,
    optionalDependencies = optionalDependencies,
    mainModule = moduleName,
    pluginLayouts = pluginLayouts,
    isImplementationDetail = isImplementationDetail,
    refusedContentModules = refusedContentModules,
  )
}

private fun addPluginAliases(element: Element, result: MutableSet<String>) {
  for (moduleElement in element.getChildren("module")) {
    val value = moduleElement.getAttributeValue("value")
    if (value != null) {
      result.add(value)
    }
  }
}

private fun hasPluginAliasThatIndicatesThatItIsAProduct(xml: Element): Boolean {
  return xml.getChildren("module").any {
    val alias = it.getAttributeValue("value")
    alias == "com.intellij.marketplace" || alias == "com.jetbrains.gateway"
  }
}

class PluginDescriptor(
  @JvmField val id: String,
  @JvmField val description: String?,
  @JvmField val declaredModules: Set<String>,
  @JvmField val requiredDependencies: Set<String>,
  @JvmField val incompatiblePlugins: Set<String>,
  @JvmField val optionalDependencies: List<Pair<String, String>>,
  @JvmField val mainModule: String,
  @JvmField val pluginLayouts: List<PluginLayout>,
  /** Whether the descriptor states `implementation-detail="true"`. A user cannot disable such a plugin. */
  @JvmField val isImplementationDetail: Boolean = false,
  /**
   * The optional and on-demand content modules that the product mode does not load.
   * Such a module depends directly on a module from [ProductModeLoadingRules.getIncompatibleRootModules].
   * [declaredModules] does not hold these modules.
   */
  @JvmField val refusedContentModules: Set<String> = emptySet(),
)
