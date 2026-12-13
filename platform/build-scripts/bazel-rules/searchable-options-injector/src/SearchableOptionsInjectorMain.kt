// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("SearchableOptionsInjectorMain")

package com.intellij.platform.buildScripts.searchableOptionsInjector

import org.w3c.dom.Element
import tools.jackson.jr.ob.JSON
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.TreeMap
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo
import kotlin.system.exitProcess

/** The main module of the built-in help plugin. Its jar gets no searchable options, as `JarPackager` states. */
private const val BUILT_IN_HELP_MODULE = "intellij.platform.builtInHelp"

/**
 * Writes the jars of one Bazel distribution export with their searchable options, as a tree of files that replace the
 * jars of the export (see `intellij_dist.bzl`, `replacement_trees`).
 *
 * Options, each `--name=value`:
 * - `--options`: the output directory of `traverseUI`, with `content.json`;
 * - `--layout`: the runtime module repository layout of the export, see `dist_runtime_module_repository.bzl`;
 * - `--application-info-module`: the module of the core plugin whose jar gets the options of `com.intellij`;
 * - `--home`: the home of the export, which holds the jars without searchable options;
 * - `--base`: optional and repeatable, a tree of files that replace files of the export already, with paths relative to
 *   the home. Two trees never have the same path;
 * - `--out`: the tree to write, with paths relative to the home.
 *
 * The rules are the ones of `JarPackager.addSearchableOptionSources`. The jar of the application info module gets the
 * options of `com.intellij`. The jar of the main module of a bundled plugin gets the options of the plugin id. The jar of
 * each other module of a bundled plugin gets the options of that module. The built-in help plugin gets none. The plugin
 * id is the `id`, or else the `name`, of `META-INF/plugin.xml` in the jar of the main module, as
 * `JarPackagerDependencyHelper.getPluginIdByModule` reads it.
 *
 * A jar takes its bytes from a `--base` tree when the tree has its path, else from the export. The output holds each file
 * of each `--base` tree too, so the export takes one tree for all.
 */
fun main(args: Array<String>) {
  val options = HashMap<String, String>()
  val bases = ArrayList<Path>()
  for (arg in args) {
    val name = arg.substringBefore('=', "")
    require(arg.startsWith("--") && name.isNotEmpty()) { "Expected --name=value, got '$arg'" }
    if (name == "--base") {
      bases.add(Path.of(arg.substringAfter('=')))
    }
    else {
      options[name.removePrefix("--")] = arg.substringAfter('=')
    }
  }
  fun required(name: String): String = options[name] ?: run {
    System.err.println("The option --$name is required")
    exitProcess(2)
  }

  val optionsDir = Path.of(required("options"))
  val home = Path.of(required("home"))
  val out = Path.of(required("out"))

  val jarEntries = computeInjections(
    index = readSearchableOptionIndex(optionsDir),
    layout = Path.of(required("layout")),
    applicationInfoModule = required("application-info-module"),
    jarOfHome = { home.resolve(it) },
  )

  for (base in bases) {
    Files.walk(base).use { paths ->
      for (file in paths.filter { it.isRegularFile() }) {
        // `Files.copy` fails on a path that an earlier tree has, so each path has one owner.
        copy(file, out.resolve(file.relativeTo(base).toString()))
      }
    }
  }
  val injections = ArrayList<SearchableOptionsInjection>(jarEntries.size)
  for ((jar, entries) in jarEntries) {
    val target = out.resolve(jar)
    if (!target.exists()) {
      copy(home.resolve(jar), target)
    }
    injections.add(SearchableOptionsInjection(jar = target, entries = entries.map { (name, file) -> SearchableOptionsEntry(name, optionsDir.resolve(file)) }))
  }
  injectSearchableOptions(injections)
}

private fun copy(source: Path, target: Path) {
  Files.createDirectories(target.parent)
  Files.copy(source, target, StandardCopyOption.COPY_ATTRIBUTES)
}

/** The files of each key of `content.json`: a plugin id or a module name. */
private fun readSearchableOptionIndex(optionsDir: Path): Map<String, List<String>> {
  return JSON.std.mapFrom(Files.readString(optionsDir.resolve("content.json"))).mapValues { (_, items) ->
    (items as List<*>).map { (it as Map<*, *>).get("file") as String }
  }
}

/**
 * The searchable options files of each jar, by the jar path relative to the home, in path order. Each value maps an entry
 * name to the file name in the `traverseUI` output.
 */
fun computeInjections(
  index: Map<String, List<String>>,
  layout: Path,
  applicationInfoModule: String,
  jarOfHome: (String) -> Path,
): Map<String, Map<String, String>> {
  val plugins = (JSON.std.mapFrom(Files.readString(layout)).get("plugins") as List<*>)
    .map { it as Map<*, *> }
    .filter { it.get("additionalFrontendOnlyPlugin") != true }
  check(plugins.isNotEmpty()) { "The layout $layout has no plugin" }

  val result = TreeMap<String, LinkedHashMap<String, String>>()
  fun inject(jar: String, key: String) {
    val files = index[key] ?: return
    val entries = result.computeIfAbsent(jar) { LinkedHashMap() }
    for (file in files) {
      entries.putIfAbsent(file, file)
    }
  }

  for ((position, plugin) in plugins.withIndex()) {
    val mainModule = plugin.get("descriptorModule") as String
    val modules = (plugin.get("entries") as List<*>).map { it as Map<*, *> }.filter { it.get("kind") == "module" }
    if (position == 0) {
      for (entry in modules) {
        if (entry.get("name") == applicationInfoModule) {
          inject(entry.get("path") as String, "com.intellij")
        }
      }
      continue
    }
    if (mainModule == BUILT_IN_HELP_MODULE) {
      continue
    }
    for (entry in modules) {
      val jar = checkNotNull(entry.get("path") as String?) { "An entry of the plugin $mainModule of $layout has no path" }
      inject(jar, if (entry.get("name") == mainModule) readPluginId(jarOfHome(jar)) else entry.get("name") as String)
    }
  }
  return result
}

private fun readPluginId(jar: Path): String {
  val root = ZipFile(jar.toFile()).use { zip ->
    val entry = checkNotNull(zip.getEntry("META-INF/plugin.xml")) { "The main module jar $jar has no META-INF/plugin.xml" }
    zip.getInputStream(entry).use { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).documentElement }
  }
  return checkNotNull(childText(root, "id") ?: childText(root, "name")) { "META-INF/plugin.xml of $jar has no id and no name" }
}

private fun childText(element: Element, name: String): String? {
  var node = element.firstChild
  while (node != null) {
    if (node is Element && node.tagName == name) {
      return node.textContent.trim()
    }
    node = node.nextSibling
  }
  return null
}
