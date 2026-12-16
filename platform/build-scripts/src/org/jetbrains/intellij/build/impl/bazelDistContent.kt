// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import org.jetbrains.annotations.ApiStatus
import tools.jackson.jr.ob.JSON
import java.nio.file.Files
import java.nio.file.Path
import java.util.TreeMap

/**
 * The jars of one Bazel distribution export, with the modules and the libraries that each jar merges, by plugin.
 *
 * Bazel writes it as the layout of the runtime module repository of the export, see `dist_runtime_module_repository.bzl`.
 * [core] holds the jars of the platform below `lib/`. [bundledPlugins] holds the plugins of the export, each by its main
 * module. A frontend-only plugin of the layout has no file in the export, so it is not here.
 */
@ApiStatus.Internal
class BazelDistContent(@JvmField val core: BazelDistPlugin, @JvmField val bundledPlugins: List<BazelDistPlugin>) {
  val plugins: Sequence<BazelDistPlugin>
    get() = sequenceOf(core) + bundledPlugins.asSequence()

  /** Each jar of the export with the modules that it merges, by the path relative to the home, in path order. */
  fun jarModules(): Map<String, List<String>> {
    val result = TreeMap<String, LinkedHashSet<String>>()
    for (entry in plugins.flatMap { it.entries }) {
      val modules = result.computeIfAbsent(entry.path) { LinkedHashSet() }
      if (entry.kind == BazelDistContentEntry.Kind.MODULE) {
        modules.add(entry.name)
      }
    }
    return result.mapValuesTo(LinkedHashMap()) { it.value.toList() }
  }

  /** The names of the modules of the export, in layout order, each once. */
  fun moduleNames(): Sequence<String> {
    return plugins.flatMap { it.entries }.filter { it.kind == BazelDistContentEntry.Kind.MODULE }.map { it.name }.distinct()
  }
}

/** A plugin of a [BazelDistContent]: the plugin of the descriptor module [mainModule], and its jar entries in layout order. */
@ApiStatus.Internal
class BazelDistPlugin(@JvmField val mainModule: String, @JvmField val entries: List<BazelDistContentEntry>)

/**
 * One module or one library that the jar [path] merges. [path] is relative to the home, with `/` as the separator.
 *
 * [name] is the module name of [Kind.MODULE], the library ID of [Kind.PROJECT_LIBRARY], and the name of the owning module of
 * [Kind.MODULE_LIBRARY]. A library has one entry for each of its files, and [libraryFile] is the file name of that file. A
 * library without a file has one entry without it. [label] is the Bazel label of the library container of a library entry,
 * which maps it to its library in the project model.
 */
@ApiStatus.Internal
class BazelDistContentEntry(
  @JvmField val kind: Kind,
  @JvmField val name: String,
  @JvmField val path: String,
  @JvmField val libraryFile: String? = null,
  @JvmField val label: String? = null,
) {
  /** The kinds of `PluginDistributionEntry` of the runtime module repository layout. */
  enum class Kind(@JvmField val id: String) {
    MODULE("module"),
    PROJECT_LIBRARY("projectLibrary"),
    MODULE_LIBRARY("moduleLibrary"),
  }
}

/**
 * Reads the [BazelDistContent] from the runtime module repository layout [file] of an export.
 *
 * The first plugin of the layout is the core plugin, whose jars are below `lib/`. A frontend-only plugin is left out.
 */
internal fun readBazelDistContent(file: Path): BazelDistContent {
  val root = JSON.std.mapFrom(Files.readString(file))
  val plugins = (root.get("plugins") as? List<*>)?.mapNotNull { plugin ->
    plugin as Map<*, *>
    if (plugin.get("additionalFrontendOnlyPlugin") == true) {
      return@mapNotNull null
    }
    val mainModule = plugin.get("descriptorModule") as String
    val entries = (plugin.get("entries") as List<*>).map { entry ->
      entry as Map<*, *>
      val kindId = entry.get("kind") as String
      BazelDistContentEntry(
        kind = checkNotNull(BazelDistContentEntry.Kind.entries.firstOrNull { it.id == kindId }) { "The entry kind '$kindId' of $file is unknown" },
        name = entry.get("name") as String,
        path = checkNotNull(entry.get("path") as String?) { "An entry of the plugin $mainModule of $file has no path" },
        libraryFile = entry.get("libraryFile") as String?,
        label = entry.get("label") as String?,
      )
    }
    BazelDistPlugin(mainModule = mainModule, entries = entries)
  }
  check(!plugins.isNullOrEmpty()) { "The layout $file has no plugin" }
  val core = plugins.first()
  check(core.entries.all { it.path.startsWith("$LIB_DIRECTORY/") }) { "The first plugin ${core.mainModule} of $file is not the core plugin: a jar is not below $LIB_DIRECTORY/" }
  return BazelDistContent(core = core, bundledPlugins = plugins.drop(1))
}
