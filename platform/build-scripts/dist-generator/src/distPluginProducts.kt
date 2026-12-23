// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")

package com.intellij.platform.buildScripts.distGenerator

import org.jetbrains.intellij.build.productLayout.discovery.DiscoveredProduct
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.TreeMap
import java.util.TreeSet

/** The section name prefix of the `dist_plugin_products` call of a plugin. The module name follows it. */
internal const val PRODUCTS_SECTION_PREFIX: String = "products "

/** The macro file of `dist_plugin_products`, in the ultimate spelling. */
internal const val DIST_PLUGIN_PRODUCTS_RULE: String = "@community//build:dist_plugin_products.bzl"

/**
 * The package with the calls of the community plugins for the products of the ultimate half. A community package cannot
 * name such a product. The `extra_packages` of `dist_plugins_scan` in `MODULE.bazel` names this package.
 */
internal const val COMMUNITY_PLUGIN_PRODUCTS_PACKAGE: String = "build/dist-content/community-plugins"

private const val GENERATED_FILE_LIST_RELATIVE_PATH: String = "build/bazel-generated-file-list.txt"

/** The groups of [products], see `groups` in `build/dev-build.json`: the group name to its products, both sorted. */
internal fun distProductGroups(products: List<DiscoveredProduct>): Map<String, Set<String>> {
  val result = TreeMap<String, TreeSet<String>>()
  for (product in products) {
    for (group in product.config.groups) {
      result.computeIfAbsent(group) { TreeSet() }.add(product.name)
    }
  }
  return Collections.unmodifiableMap(result)
}

/** Fails when `updatesPlugins` of `build/dev-build.json` does not name exactly [updaterProducts], the updater products of the half. */
internal fun checkUpdaterProducts(products: List<DiscoveredProduct>, updaterProducts: Set<String>) {
  val declared = products.filter { it.config.updatesPlugins }.mapTo(TreeSet()) { it.name }
  check(declared == updaterProducts) {
    "build/dev-build.json has updatesPlugins for $declared, and the updater products of the half are ${updaterProducts.sorted()}"
  }
}

/**
 * The `dist_plugin_products` call of each plugin of [components], by main module and sorted.
 *
 * [components] are the components of each product and tier. A product of [communityProducts] states only its additional
 * tier. Its distribution composes the bundled tier of the community half, see [distCommunityProducts].
 *
 * A call states the component only when it is not the `ij_plugin` target of the plugin. The component of the most products
 * is the component of the plugin, and the smallest label wins a tie. A product with another component states it in
 * `product_components`.
 *
 * [callPackage] is the label of the package of the call, and [pluginPackage] is the label of the package of the plugin,
 * both by main module. [planLabel] spells a recorded label for the package of the call. [groups] are the product groups,
 * see [distProductGroups]. [testPlugins] and [updatePlugins] are the main modules by product. The run fails when an
 * update plugin is not in the additional tier of the product.
 */
internal fun renderPluginProducts(
  components: Map<String, Map<DistPluginTier, List<GeneratedPluginComponent>>>,
  communityProducts: Set<String>,
  groups: Map<String, Set<String>>,
  testPlugins: Map<String, List<String>>,
  updatePlugins: Map<String, List<String>>,
  callPackage: (String) -> String,
  pluginPackage: (String) -> String,
  planLabel: (String) -> String,
): Map<String, String> {
  val plugins = TreeMap<String, PluginMembership>()
  for ((product, tiers) in components) {
    for (tier in DIST_COMPONENT_TIERS) {
      if (product in communityProducts && tier == DistPluginTier.BUNDLED) {
        continue
      }
      for (component in tiers.getValue(tier)) {
        val membership = plugins.computeIfAbsent(component.mainModule) { PluginMembership() }
        membership.productsByTier.computeIfAbsent(tier) { TreeSet() }.add(product)
        membership.components.put(product, component)
      }
    }
  }
  for ((product, modules) in testPlugins) {
    for (module in modules) {
      plugins.getValue(module).testProducts.add(product)
    }
  }
  for ((product, modules) in updatePlugins) {
    val updated = modules.toHashSet()
    val additional = plugins.filterValues { product in it.products(DistPluginTier.ADDITIONAL) }
    val missing = modules.filterNot(additional::containsKey)
    check(missing.isEmpty()) { "The update plugins $missing of '$product' are not in its additional tier" }
    for ((module, membership) in additional) {
      if (module !in updated && product !in membership.testProducts) {
        membership.notUpdated.add(product)
      }
    }
  }
  return Collections.unmodifiableMap(plugins.mapValuesTo(TreeMap()) { (mainModule, membership) ->
    renderPluginProductsCall(
      mainModule = mainModule,
      membership = membership,
      groups = groups,
      callPackage = callPackage(mainModule),
      pluginPackage = pluginPackage(mainModule),
      planLabel = planLabel,
    )
  })
}

private class PluginMembership {
  @JvmField val productsByTier: MutableMap<DistPluginTier, MutableSet<String>> = HashMap()
  @JvmField val components: MutableMap<String, GeneratedPluginComponent> = TreeMap()
  @JvmField val testProducts: MutableSet<String> = TreeSet()
  @JvmField val notUpdated: MutableSet<String> = TreeSet()

  fun products(tier: DistPluginTier): Set<String> = productsByTier.get(tier).orEmpty()
}

private fun renderPluginProductsCall(
  mainModule: String,
  membership: PluginMembership,
  groups: Map<String, Set<String>>,
  callPackage: String,
  pluginPackage: String,
  planLabel: (String) -> String,
): String {
  val forms = membership.components.mapValuesTo(TreeMap()) { (_, component) -> componentForm(component, callPackage, planLabel) }
  val form = forms.values.groupingBy { it }.eachCount().entries.minWith(compareBy({ -it.value }, { it.key.label })).key
  val otherForms = forms.filterValues { it != form }
  check(!form.ijPlugin || otherForms.isEmpty()) { "The plugin '$mainModule' has its ij_plugin target as the component of some products only" }
  val platforms = forms.values.mapNotNullTo(HashSet()) { it.platforms }
  check(platforms.size < 2) { "The components of the plugin '$mainModule' have different host platforms: $platforms" }
  val test = membership.testProducts.isNotEmpty()
  check(!test || membership.testProducts == membership.components.keys) {
    "The plugin '$mainModule' is a test plugin only for ${membership.testProducts}, and ${membership.components.keys} have it"
  }
  if (form.ijPlugin) {
    val label = membership.components.values.first().label!!
    check(planLabel(label).substringBeforeLast(':') == pluginPackage) { "The ij_plugin target '$label' of '$mainModule' is not in '$pluginPackage'" }
  }

  // The order of the arguments is the order of buildifier: the name, then the alphabet.
  return buildString {
    append("dist_plugin_products(\n")
    append("    name = \"").append(mainModule).append("\",\n")
    appendNames("additional", groupedProducts(membership.products(DistPluginTier.ADDITIONAL), groups))
    appendNames("bundled", groupedProducts(membership.products(DistPluginTier.BUNDLED), groups))
    if (!form.ijPlugin) {
      append("    component = \"").append(form.label).append("\",\n")
    }
    appendNames("not_updated", groupedProducts(membership.notUpdated, groups))
    if (form.ijPlugin && pluginPackage != callPackage) {
      append("    package = \"").append(pluginPackage).append("\",\n")
    }
    platforms.singleOrNull()?.takeIf { it != HOST_PLATFORMS.toSortedSet() }?.let { appendNames("platforms", it.toList()) }
    if (otherForms.isNotEmpty()) {
      append("    product_components = {\n")
      for ((product, other) in otherForms) {
        append("        \"").append(product).append("\": \"").append(other.label).append("\",\n")
      }
      append("    },\n")
    }
    if (test) {
      append("    test = True,\n")
    }
    append(")\n")
  }
}

/** A list in the form of buildifier: one value stays on the line of the argument, and several values have one line each. */
private fun StringBuilder.appendNames(name: String, values: List<String>) {
  if (values.isEmpty()) {
    return
  }
  append("    ").append(name).append(" = [")
  if (values.size == 1) {
    append('"').append(values.single()).append('"')
  }
  else {
    append('\n')
    for (value in values) {
      append("        \"").append(value).append("\",\n")
    }
    append("    ")
  }
  append("],\n")
}

/**
 * [products] with each group of [groups] that they contain in full, then the other products. The largest group comes
 * first. A group takes no product that another group has taken.
 */
internal fun groupedProducts(products: Set<String>, groups: Map<String, Set<String>>): List<String> {
  val rest = TreeSet(products)
  val result = ArrayList<String>()
  for ((group, members) in groups.entries.sortedWith(compareBy({ -it.value.size }, { it.key }))) {
    if (members.size > 1 && rest.containsAll(members)) {
      result.add(group)
      rest.removeAll(members)
    }
  }
  return result + rest
}

/** The spelled component. [platforms] are the host platforms of the `{platform}` placeholder of [label]. */
private data class ComponentForm(@JvmField val label: String, @JvmField val ijPlugin: Boolean, @JvmField val platforms: Set<String>?)

private const val PLATFORM_PLACEHOLDER = "{platform}"

private fun componentForm(component: GeneratedPluginComponent, callPackage: String, planLabel: (String) -> String): ComponentForm {
  fun spell(label: String): String {
    val spelled = planLabel(label)
    return if (spelled.substringBeforeLast(':') == callPackage) ":" + spelled.substringAfterLast(':') else spelled
  }
  component.label?.let { return ComponentForm(label = spell(it), ijPlugin = component.ijPlugin, platforms = null) }
  val labels = component.labels.mapValuesTo(TreeMap()) { (_, label) -> spell(label) }
  val (firstPlatform, firstLabel) = labels.firstEntry()
  val template = firstLabel.replace(firstPlatform, PLATFORM_PLACEHOLDER)
  check(labels.all { (platform, label) -> template.replace(PLATFORM_PLACEHOLDER, platform) == label && PLATFORM_PLACEHOLDER in template }) {
    "The platform labels of '${component.mainModule}' have no common form: $labels"
  }
  return ComponentForm(label = template, ijPlugin = false, platforms = TreeSet(labels.keys))
}

/** The `BUILD.bazel` of [COMMUNITY_PLUGIN_PRODUCTS_PACKAGE] with [calls], sorted by main module. */
internal fun renderCommunityPluginProducts(calls: Map<String, String>, half: DistHalf): String = buildString {
  append(half.generatedByHeader)
  append("#\n")
  append("# The products of the ultimate half that have each community plugin. The package of a community plugin cannot name such\n")
  append("# a product. The call of each other plugin is in the `BUILD.bazel` of the plugin.\n")
  append("\n")
  append("load(\"").append(DIST_PLUGIN_PRODUCTS_RULE).append("\", \"dist_plugin_products\")\n")
  for (call in calls.values) {
    append("\n").append(call)
  }
}

/**
 * Fails when the `dist_plugins_scan` repository rule does not read the package of a plugin of [modules]. The rule reads
 * the directories with a plugin module of `build/bazel-generated-file-list.txt`, see `isPluginModule` of the converter.
 */
internal fun checkPluginModulesAreListed(projectRoot: Path, modules: Collection<String>) {
  val file = projectRoot.resolve(GENERATED_FILE_LIST_RELATIVE_PATH)
  if (modules.isEmpty() || !Files.isRegularFile(file)) {
    return
  }
  val listed = HashSet<String>()
  for (line in Files.readAllLines(file)) {
    line.split(' ').drop(1).filter { it.endsWith('*') }.mapTo(listed) { it.removeSuffix("*") }
  }
  val missing = modules.filterNot(listed::contains)
  check(missing.isEmpty()) { "$file does not mark the plugin modules $missing. Run ./build/jpsModelToBazel.cmd" }
}
