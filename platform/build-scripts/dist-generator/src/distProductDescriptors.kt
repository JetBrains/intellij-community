// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplacePutWithAssignment")

package com.intellij.platform.buildScripts.distGenerator

import org.jetbrains.annotations.ApiStatus
import java.nio.file.Files
import java.nio.file.Path
import java.util.TreeMap

/**
 * The files of [PRODUCT_DESCRIPTOR_PACKAGE], keyed by their project-relative paths: the `BUILD.bazel` of the package.
 *
 * A package of its own, so a product in `//build` is not analysed again when the content of one product changes. A plan
 * keeps its labels in the recorded form, and the `BUILD.bazel` spells them for a package of the half of [index], see
 * [DistBazelIndex.planLabel].
 */
internal fun renderProductDescriptorPackage(
  plans: List<ProductDescriptorPlan>,
  embeddedPlans: Map<String, EmbeddedProductDescriptorPlan> = emptyMap(),
  index: DistBazelIndex,
  half: DistHalf,
): Map<String, String> {
  return mapOf("$PRODUCT_DESCRIPTOR_PACKAGE/BUILD.bazel" to renderProductDescriptorBuildFile(plans, embeddedPlans, index, half))
}

private fun renderProductDescriptorBuildFile(
  plans: List<ProductDescriptorPlan>,
  embeddedPlans: Map<String, EmbeddedProductDescriptorPlan>,
  index: DistBazelIndex,
  half: DistHalf,
): String = buildString {
  append(half.generatedByHeader)
  append("#\n")
  append("# The generated entries of the application-info module jar of each product: the product descriptor and the\n")
  append("# application info. The application info target replaces the markers of `appInfoXmlReplacements`, and stamps the\n")
  append("# build number and the build date of an installer build. Without both, it gives the source itself. `dist_platform_jar`\n")
  append("# patches the outputs into the jar, see the `patches` of the residual jar in `build/dist_component_inputs.bzl`.\n")
  append("#\n")
  append("# A target states the Product DSL content of its product: the aliases, the deprecated includes, the top-level module\n")
  append("# sets with their loading overrides, and the additional modules. The macro walks `DIST_MODULE_SETS` as\n")
  append("# `processAndGetProductPluginContentModules` inlines the sets, and the descriptor writer composes the content. The\n")
  append("# macro takes the descriptor row of each set member from the table, and the row of each additional module from the\n")
  append("# record of the module that `content_modules` labels. `module_descriptors` states the other rows whose load path is\n")
  append("# the base name of the file, and `descriptors` states the rest. Every target is `manual`, which the macros add.\n")
  if (plans.isEmpty() && embeddedPlans.isEmpty()) {
    return@buildString
  }
  append("\n")
  // The load lines in the order buildifier sorts them: a file of an explicit repository before a file of this one.
  val loads = ArrayList<LoadStatement>()
  if (embeddedPlans.isNotEmpty()) {
    loads.add(LoadStatement(index.planLabel(DIST_EMBEDDED_PRODUCT_DESCRIPTOR_RULE), listOf("dist_embedded_product_descriptor")))
    loads.add(LoadStatement(index.planLabel(DIST_FRONTEND_APPLICATION_INFO_RULE), listOf("dist_frontend_application_info")))
  }
  if (plans.isNotEmpty()) {
    loads.add(LoadStatement(index.planLabel(PRODUCT_DESCRIPTOR_RULE), listOf("dist_product_application_info", "dist_product_descriptor")))
  }
  loads.add(LoadStatement(DIST_MODULE_SETS_BZL, listOf(DIST_MODULE_SETS_SYMBOL)))
  val loadOrder = BazelLabelComparator(forLoadStatements = true)
  for (load in loads.sortedWith { a, b -> loadOrder.compare(a.bzlFile, b.bzlFile) }) {
    append(load.render()).append("\n")
  }
  val targetsBody = buildString {
    if (embeddedPlans.isNotEmpty()) {
      val modelFiles = Target("filegroup")
      modelFiles.option("name", "embedded_descriptor_model_files")
      modelFiles.option("srcs", listOf("BUILD.bazel"))
      modelFiles.visibility(arrayOf("//build/dist-tools:__pkg__"))
      append(modelFiles.render())
    }
    for (plan in plans.sortedBy(ProductDescriptorPlan::name)) {
      if (isNotEmpty()) append("\n")
      // `name` first, then the attributes in buildifier's alphabetical order, so a regenerate leaves the file unchanged.
      val attributes = TreeMap(plan.content.attributes(DIST_MODULE_SETS_SYMBOL) { module ->
        productContentModuleLabel(index, module, dependentIsCommunity = index.planPackageIsCommunity, owner = plan.name)
      })
      putDescriptorRows(attributes, plan.descriptors.entries.associate { index.planLabel(it.key) to it.value })
      if (plan.libraryDescriptors.isNotEmpty()) {
        attributes.put("library_descriptors", plan.libraryDescriptors.entries.associateTo(LinkedHashMap()) { index.planLabel(it.key) to it.value })
      }
      attributes.put("main_module", plan.mainModule)
      if (plan.refusedContentModules.isNotEmpty()) {
        attributes.put("refused_content_modules", plan.refusedContentModules)
      }
      if (plan.scrambledContentModules.isNotEmpty()) {
        attributes.put("scrambled_content_modules", plan.scrambledContentModules)
      }
      val descriptor = Target("dist_product_descriptor")
      descriptor.option("name", "${plan.name}_product_descriptor")
      for ((key, value) in attributes) {
        descriptor.option(key, value)
      }
      append(descriptor.render())

      append("\n")
      val applicationInfo = Target("dist_product_application_info")
      applicationInfo.option("name", "${plan.name}_application_info")
      applicationInfo.option("product_code", plan.productCode)
      if (plan.replacements.isNotEmpty()) {
        applicationInfo.option("replacements", plan.replacements.unsorted())
      }
      applicationInfo.option("source", index.planLabel(plan.applicationInfo))
      append(applicationInfo.render())
    }
    if (embeddedPlans.isNotEmpty()) {
      val support = requireNotNull(half.embeddedFrontend) {
        "The ${half.name} half cannot render embedded product descriptors without embeddedFrontend support"
      }
      for ((product, embedded) in embeddedPlans.toSortedMap()) {
        val isBaseline = product == support.baselineProduct
        if (embedded.home == product) {
          if (isNotEmpty()) append("\n")
          val attributes = TreeMap(embedded.content.attributes(DIST_MODULE_SETS_SYMBOL) { module ->
            productContentModuleLabel(index, module, dependentIsCommunity = index.planPackageIsCommunity, owner = product)
          })
          putDescriptorRows(attributes, embedded.descriptors.entries.associate { index.planLabel(it.key) to it.value })
          if (embedded.libraryDescriptors.isNotEmpty()) {
            attributes.put("library_descriptors", embedded.libraryDescriptors.entries.associateTo(LinkedHashMap()) { index.planLabel(it.key) to it.value })
          }
          attributes.put("main_module", support.descriptorModule)
          if (!isBaseline) {
            attributes.put("product", product)
          }
          if (embedded.separateJar.isNotEmpty()) {
            attributes.put("separate_jar", embedded.separateJar)
          }
          val embeddedCall = Target("dist_embedded_product_descriptor")
          for ((key, value) in attributes) {
            embeddedCall.option(key, value)
          }
          append(embeddedCall.render())
        }
        val frontend = requireNotNull(embedded.frontendApplicationInfo) {
          "Product '$product' embeds the frontend without a frontend application info"
        }
        if (isNotEmpty()) append("\n")
        val frontendCall = Target("dist_frontend_application_info")
        frontendCall.option("client_application_info", index.planLabel(frontend.clientApplicationInfo))
        frontendCall.option("main_module", support.descriptorModule)
        if (!isBaseline) {
          frontendCall.option("product", product)
        }
        frontendCall.option("product_application_info", index.planLabel(frontend.productApplicationInfo))
        append(frontendCall.render())
      }
    }
  }
  append("\n")
  append(shareComplexPluginArguments(
    calls = targetsBody,
    callHeaders = setOf("dist_product_descriptor(", "dist_embedded_product_descriptor("),
  ))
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
 * The rule label of the additional module [module] of a product descriptor call, as a package of the given half writes
 * a dependency, see [DistBazelIndex.dependencyLabel]. [owner] names the call in a failure.
 */
internal fun productContentModuleLabel(index: DistBazelIndex, module: String, dependentIsCommunity: Boolean, owner: String): String {
  return checkNotNull(index.dependencyLabel(module = module, dependentIsCommunity = dependentIsCommunity)) {
    "The product descriptor of '$owner' names the additional module '$module', which its package cannot name"
  }
}

/** The `.bzl` file that exports `dist_product_descriptor` and `dist_product_application_info`. */
private const val PRODUCT_DESCRIPTOR_RULE: String = "@community//platform/build-scripts/bazel-rules:dist_product_descriptor.bzl"

/**
 * The `.xml` files of [PRODUCT_DESCRIPTOR_PACKAGE], as project-relative paths. The run writes none, because the macro
 * composes the content from the module-set table, so each one is stale.
 */
internal fun staleProductDescriptorSources(projectRoot: Path): List<String> {
  val directory = projectRoot.resolve(PRODUCT_DESCRIPTOR_PACKAGE)
  if (!Files.isDirectory(directory)) {
    return emptyList()
  }
  return Files.newDirectoryStream(directory, "*.xml").use { stream ->
    stream.map { "$PRODUCT_DESCRIPTOR_PACKAGE/${it.fileName}" }.sorted()
  }
}

/**
 * Puts the `descriptors` rows into the `module_descriptors` and `descriptors` attributes of a call, see
 * [splitDescriptorRows]. An empty attribute is left out.
 */
internal fun putDescriptorRows(attributes: MutableMap<String, Any>, rows: Map<String, String>) {
  val split = splitDescriptorRows(rows)
  if (split.descriptors.isNotEmpty()) {
    attributes.put("descriptors", LinkedHashMap(split.descriptors))
  }
  if (split.moduleDescriptors.isNotEmpty()) {
    attributes.put("module_descriptors", split.moduleDescriptors)
  }
}
