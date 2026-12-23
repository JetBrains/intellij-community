// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")

package com.intellij.platform.buildScripts.distGenerator

import org.jetbrains.annotations.ApiStatus

private const val FRONTEND_PRODUCT_SUFFIX = "JetBrainsClient"

/** The descriptor facts of the products of one half, see [productDescriptorFacts]. */
internal class ProductDescriptorFacts(
  /** The `content` of each product with a descriptor of its own. */
  @JvmField val contents: Map<String, StarlarkCall>,
  /** The product whose content each other product has. */
  @JvmField val contentOf: Map<String, String>,
  /** The `platform_lib` payload of each product without the values that the content gives. */
  @JvmField val payloads: Map<String, ComponentPayload>,
  @JvmField val productCodes: Map<String, String>,
)

/**
 * The `content` of the product files: the Product DSL content of each product and the inputs of its descriptor action.
 * `dist_product_descriptor_targets` of `dist_product_descriptors.bzl` declares the targets from it.
 *
 * The content also gives the `platform_lib` payload its module sets and the jars of the additional modules, see
 * `component_inputs` of `dist_product.bzl`. So a product file states a module once. A label of `content_modules` names the
 * packing target of the module when it is in the package of the module, and the module target otherwise. `content_module_jars`
 * states the jar of a module whose packing target is in another package, and `None` for a module without a jar in `lib/`.
 *
 * A plugin embeds the content of a frontend without the refusals of the frontend product, see [embeddedFacts]. A product
 * without a descriptor of its own names the product with the same content in `content_of`.
 *
 * [embeddedPlans] are the embedded descriptors by product, [moduleSets] is the module-set table of the run, and [contentModuleJarLabel] gives the packing label of a module.
 */
internal fun productDescriptorFacts(
  products: List<ProductComponentPlan>,
  embeddedPlans: Map<String, EmbeddedProductDescriptorPlan>,
  embeddedFrontend: DistEmbeddedFrontendSupport?,
  index: DistBazelIndex,
  contentModuleJarLabel: (String) -> String?,
  moduleSets: List<ModuleSetData>,
): ProductDescriptorFacts {
  val moduleSetsByName = moduleSets.associateBy(ModuleSetData::name)
  fun packedBySets(names: List<String>): Set<String> = walkModuleSets(names, moduleSetsByName).flatMapTo(HashSet()) { it.packed.values }

  val embeddedByFrontend = embeddedPlans.entries.filter { it.key == it.value.home }.associate { it.key + FRONTEND_PRODUCT_SUFFIX to it.value }
  val contents = LinkedHashMap<String, StarlarkCall>()
  val payloads = LinkedHashMap<String, ComponentPayload>()
  val productCodes = LinkedHashMap<String, String>()
  val packedByContent = LinkedHashMap<String, ComponentPayload>()
  for (product in products) {
    val name = product.platformPrefix
    val plan = product.productDescriptor?.takeIf { it.name == product.caseSafeName } ?: continue
    val payload = platformPayload(product)
    val modules = contentModuleLabels(plan, payload, index, contentModuleJarLabel)
    checkModuleSystemLoaded(name, plan.content, modules, payload)
    val embedded = embeddedByFrontend.get(name)
    contents.put(name, contentFacts(plan, modules, embedded?.let { embeddedFacts(name, plan, it, embeddedFrontend, index) }, index))
    checkApplicationInfo(product, plan, index)
    productCodes.put(name, plan.productCode)
    packedByContent.put(name, payload)
    val derived = modules.jars.toHashSet()
    payloads.put(name, payload.copy(
      // The payload leaves out a set without a jar, and such a set of the content adds no jar.
      moduleSets = if (packedBySets(payload.moduleSets) == packedBySets(plan.content.moduleSets)) emptyList() else payload.moduleSets,
      packedContentModuleJars = payload.packedContentModuleJars.filterNot(derived::contains),
      moduleSystemLoaded = payload.moduleSystemLoaded.filterNot(derived::contains),
    ))
  }
  val unknown = embeddedByFrontend.keys - contents.keys
  check(unknown.isEmpty()) { "A plugin embeds the content of the frontends $unknown, which have no product descriptor" }
  checkFrontendApplicationInfos(products, embeddedPlans, index)

  val contentOf = LinkedHashMap<String, String>()
  for (product in products) {
    val payload = product.payloads.singleOrNull { it.name == PLATFORM_LIB_COMPONENT } ?: continue
    if (product.platformPrefix in contents) {
      continue
    }
    val home = packedByContent.entries.firstOrNull { (_, other) ->
      other.moduleSets.toSet() == payload.moduleSets.toSet() &&
      other.packedContentModuleJars.toSet() == payload.packedContentModuleJars.toSet() &&
      other.moduleSystemLoaded.toSet() == payload.moduleSystemLoaded.toSet()
    } ?: continue
    contentOf.put(product.platformPrefix, home.key)
    val rest = payloads.getValue(home.key)
    payloads.put(product.platformPrefix, payload.copy(
      moduleSets = rest.moduleSets,
      packedContentModuleJars = rest.packedContentModuleJars,
      moduleSystemLoaded = rest.moduleSystemLoaded,
    ))
  }
  return ProductDescriptorFacts(contents = contents, contentOf = contentOf, payloads = payloads, productCodes = productCodes)
}

private fun platformPayload(product: ProductComponentPlan): ComponentPayload {
  return product.payloads.single { it.name == PLATFORM_LIB_COMPONENT }
}

private class ContentModuleLabels(
  @JvmField val labels: Map<String, String>,
  /** The jar of each module that [labels] does not give, or `null` for a module without a jar. */
  @JvmField val otherJars: Map<String, String?>,
) {
  /** The packing labels that the content gives. */
  val jars: List<String>
    get() = labels.mapNotNull { (module, label) -> if (module in otherJars) otherJars.get(module) else label }
}

private fun contentModuleLabels(
  plan: ProductDescriptorPlan,
  payload: ComponentPayload,
  index: DistBazelIndex,
  contentModuleJarLabel: (String) -> String?,
): ContentModuleLabels {
  val packed = payload.packedContentModuleJars.toHashSet()
  val packingLabels = plan.content.contentModules.associateWith { module -> contentModuleJarLabel(module)?.takeIf { it in packed } }
  val unclaimed = packed - packingLabels.values.filterNotNull().toSet()
  val labels = LinkedHashMap<String, String>()
  val otherJars = LinkedHashMap<String, String?>()
  for ((module, packingLabel) in packingLabels) {
    val target = productContentModuleLabel(index, module, dependentIsCommunity = index.planPackageIsCommunity, owner = plan.name)
    // The jar of a frontend root module is a jar of its own for each home, so no index names it.
    val jar = packingLabel ?: unclaimed.singleOrNull { labelPackage(it) == labelPackage(target) }
    if (jar != null && labelPackage(jar) == labelPackage(target)) {
      labels.put(module, jar)
    }
    else {
      labels.put(module, target)
      otherJars.put(module, jar)
    }
  }
  return ContentModuleLabels(labels, otherJars)
}

/** The package of [label], such as `@community//java` for `@community//java:java` and for `@community//java`. */
internal fun labelPackage(label: String): String = label.substringBefore("//") + "//" + label.substringAfter("//").substringBefore(':')

/** Fails when the loading rule of an additional module does not tell whether the module system loads its jar. */
private fun checkModuleSystemLoaded(product: String, content: ProductContentPlan, modules: ContentModuleLabels, payload: ComponentPayload) {
  val loaded = payload.moduleSystemLoaded.toHashSet()
  val wrong = modules.labels.keys.filter { module ->
    val jar = if (module in modules.otherJars) modules.otherJars.get(module) else modules.labels.get(module)
    jar != null && (jar in loaded) == (content.contentModuleLoading.get(module) == EMBEDDED_LOADING)
  }
  check(wrong.isEmpty()) {
    "'$product': an additional module with the loading rule '$EMBEDDED_LOADING' is on the core classpath, and the module system loads" +
    " each other one. The layout states something else for $wrong"
  }
}

/** The loading rule of a module whose jar is on the core classpath. */
internal const val EMBEDDED_LOADING: String = "embedded"

private fun contentFacts(plan: ProductDescriptorPlan, modules: ContentModuleLabels, embedded: StarlarkValue?, index: DistBazelIndex): StarlarkCall {
  val content = plan.content
  val descriptors = splitDescriptorRows(plan.descriptors.entries.associate { index.planLabel(it.key) to it.value })
  return starlarkStruct(
    "main_module" to starlarkText(plan.mainModule),
    "aliases" to stringsOrNull(content.aliases),
    "includes" to stringDictOrNull(content.includes),
    "module_sets" to stringsOrNull(content.moduleSets),
    "loading_overrides" to stringDictOrNull(content.loadingOverrides),
    "content_modules" to stringDictOrNull(modules.labels),
    "content_module_jars" to if (modules.otherJars.isEmpty()) null else StarlarkDict(modules.otherJars.mapValues { (_, jar) ->
      jar?.let(::starlarkText) ?: StarlarkExpression("None")
    }),
    "private_content_modules" to stringsOrNull(content.privateContentModules),
    "content_module_loading" to stringDictOrNull(content.contentModuleLoading),
    "content_module_required_if_available" to stringDictOrNull(content.contentModuleRequiredIfAvailable),
    "descriptors" to stringDictOrNull(descriptors.descriptors),
    "module_descriptors" to stringsOrNull(descriptors.moduleDescriptors),
    "library_descriptors" to stringDictOrNull(plan.libraryDescriptors.entries.associate { index.planLabel(it.key) to it.value }),
    "refused_content_modules" to stringsOrNull(plan.refusedContentModules),
    "scrambled_content_modules" to stringsOrNull(plan.scrambledContentModules),
    "embedded" to embedded,
  )
}

/**
 * What an embedded descriptor has beyond the content of the frontend product [frontend]: the descriptors of the modules that
 * only the frontend product refuses, and the modules with a separate jar.
 */
private fun embeddedFacts(
  frontend: String,
  plan: ProductDescriptorPlan,
  embedded: EmbeddedProductDescriptorPlan,
  support: DistEmbeddedFrontendSupport?,
  index: DistBazelIndex,
): StarlarkValue {
  val own = splitDescriptorRows(plan.descriptors)
  val other = splitDescriptorRows(embedded.descriptors)
  check(
    embedded.content == plan.content && embedded.libraryDescriptors == plan.libraryDescriptors && own.descriptors == other.descriptors &&
    other.moduleDescriptors.containsAll(own.moduleDescriptors) && requireNotNull(support).descriptorModule == plan.mainModule
  ) {
    "The embedded descriptor of '${embedded.home}' must have the content of the product '$frontend'"
  }
  return starlarkStruct(
    "module_descriptors" to stringsOrNull((other.moduleDescriptors - own.moduleDescriptors.toSet()).map(index::planLabel)),
    "separate_jar" to stringsOrNull(embedded.separateJar),
  )
}

/** Fails when the descriptor action of [product] reads another application info than its product file states. */
private fun checkApplicationInfo(product: ProductComponentPlan, plan: ProductDescriptorPlan, index: DistBazelIndex) {
  val sources = product.applicationInfoSources
  check(index.planLabel(plan.applicationInfo) == sources.source && plan.replacements == sources.replacements) {
    "The application info of '${product.platformPrefix}' is ${sources.source} ${sources.replacements}," +
    " and its action reads ${plan.applicationInfo} ${plan.replacements}"
  }
}

/** Fails when the application info sources of the frontend products do not give the ones of [embeddedPlans]. */
private fun checkFrontendApplicationInfos(
  products: List<ProductComponentPlan>,
  embeddedPlans: Map<String, EmbeddedProductDescriptorPlan>,
  index: DistBazelIndex,
) {
  if (embeddedPlans.isEmpty()) {
    return
  }
  val sources = products.associate { it.platformPrefix to it.applicationInfoSources.source }
  val stated = sources.keys.filter { it.endsWith(FRONTEND_PRODUCT_SUFFIX) }
    .mapNotNull { frontend ->
      val ide = frontend.removeSuffix(FRONTEND_PRODUCT_SUFFIX)
      sources.get(ide)?.let { ide to (sources.getValue(frontend) to it) }
    }
    .toMap()
  val planned = embeddedPlans.mapValues { (product, plan) ->
    val info = requireNotNull(plan.frontendApplicationInfo) { "Product '$product' embeds the frontend without a frontend application info" }
    index.planLabel(info.clientApplicationInfo) to index.planLabel(info.productApplicationInfo)
  }
  check(stated == planned) { "The frontend products give the application infos $stated, and the plugins embed $planned" }
}

private fun stringsOrNull(values: Collection<String>): StarlarkValue? = if (values.isEmpty()) null else starlarkStrings(values)

private fun stringDictOrNull(values: Map<String, String>): StarlarkValue? {
  return if (values.isEmpty()) null else StarlarkDict(values.mapValues { starlarkText(it.value) })
}

/** The label of the embedded product descriptor target of [product] in [PRODUCT_DESCRIPTOR_PACKAGE]. */
@ApiStatus.Internal
fun embeddedProductDescriptorLabel(support: DistEmbeddedFrontendSupport, product: String): String {
  return "//$PRODUCT_DESCRIPTOR_PACKAGE:${embeddedProductDescriptorTargetName(support, product)}"
}

/** The label of the frontend application info target of [product] in [PRODUCT_DESCRIPTOR_PACKAGE]. */
internal fun frontendApplicationInfoLabel(support: DistEmbeddedFrontendSupport, product: String): String {
  return "//$PRODUCT_DESCRIPTOR_PACKAGE:${frontendApplicationInfoTargetName(support, product)}"
}

/**
 * The rule label of the additional module [module] of a product, as a package of the given half writes a dependency, see
 * [DistBazelIndex.dependencyLabel]. [owner] names the product in a failure.
 */
internal fun productContentModuleLabel(index: DistBazelIndex, module: String, dependentIsCommunity: Boolean, owner: String): String {
  return checkNotNull(index.dependencyLabel(module = module, dependentIsCommunity = dependentIsCommunity)) {
    "The product descriptor of '$owner' names the additional module '$module', which its package cannot name"
  }
}
