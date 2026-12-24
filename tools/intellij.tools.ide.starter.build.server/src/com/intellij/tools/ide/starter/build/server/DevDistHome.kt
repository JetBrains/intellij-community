// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tools.ide.starter.build.server

import com.intellij.openapi.util.SystemInfoRt
import com.intellij.platform.devIdeConfig.DevIdeConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.name

/** The file of a local launch that names the runfile of each file of the distribution. The composer writes it. */
internal const val LOCAL_LAYOUT_FILE: String = "local-layout.json"

private const val LOCAL_LAYOUT_VERSION = 1

/** `LocalLayout` of `community/build/dist-tools/crates/component/src/layout.rs`. */
@Serializable
private class LocalLayout(@JvmField val version: Int, @JvmField val files: List<LocalLayoutFile>, @JvmField val metadata: List<String>)

@Serializable
private class LocalLayoutFile(
  @JvmField val path: String,
  @JvmField val runfile: String? = null,
  @JvmField val symlinkTarget: String? = null,
  @JvmField val executable: Boolean = false,
  @JvmField val kind: String? = null,
)

/**
 * The directories of the launchers and of the start scripts. Such a file finds its home from its own path without links, so
 * the home gets a copy of it. These directories have a few megabytes.
 */
private val COPIED_DIRECTORIES = listOf("bin/", "MacOS/")

private val json = Json { ignoreUnknownKeys = true }

/**
 * Returns the home of the distribution at [declaredHome]: [declaredHome] itself for an export, and a new home of links below
 * [parent] for the metadata of a local launch.
 *
 * The metadata has the size of a few megabytes, and the export has several gigabytes. A home of links takes no space, and
 * the bytes stay in the runfiles of the test. Bazel changes no input of a running test, so the files cannot change under the
 * IDE. Each link of the home points to a runfile, and only the launchers and the scripts are copies. The JVM and the platform keep the path of the home, because they do not
 * resolve the links of a class path entry.
 */
internal fun materializeDevDistHome(
  declaredHome: Path,
  parent: Path,
  resolveRunfile: (String) -> Path = runfileResolver(),
): Path {
  val layoutFile = declaredHome.resolve(LOCAL_LAYOUT_FILE)
  if (!layoutFile.exists()) {
    return declaredHome
  }

  val layout = json.decodeFromString<LocalLayout>(Files.readString(layoutFile))
  check(layout.version == LOCAL_LAYOUT_VERSION) { "$layoutFile has the version ${layout.version}, not $LOCAL_LAYOUT_VERSION" }
  Files.createDirectories(parent)
  val root = Files.createTempDirectory(parent, "dev-dist-")
  // On macOS the home is the `Contents` directory of the distribution.
  val home = if (declaredHome.name == "Contents") root.resolve("Contents") else root
  Files.createDirectories(home)

  val directories = HashSet<Path>()
  fun place(path: String): Path {
    val destination = home.resolve(path).normalize()
    check(destination.startsWith(home) && destination != home) { "$layoutFile names the path '$path' outside the home" }
    if (directories.add(destination.parent)) {
      Files.createDirectories(destination.parent)
    }
    return destination
  }

  for (file in layout.files) {
    val destination = place(file.path)
    when {
      file.kind == "directory" -> Files.createDirectories(destination)
      file.symlinkTarget != null -> link(destination, Path.of(file.symlinkTarget), source = { destination.parent.resolve(file.symlinkTarget) })
      else -> {
        val source = resolveRunfile(checkNotNull(file.runfile) { "$layoutFile names neither a runfile nor a link for '${file.path}'" })
        if (COPIED_DIRECTORIES.any(file.path::startsWith)) {
          copy(source, destination, file.executable)
        }
        else {
          link(destination, source, source = { source })
        }
      }
    }
  }
  // The composer writes these files beside the layout, for example `core-classpath.txt`.
  for (path in layout.metadata) {
    val source = declaredHome.resolve(path)
    val destination = place(path)
    if (!Files.exists(destination)) {
      link(destination, source, source = { source })
    }
  }
  return home
}

/** Creates the link [destination] to [target]. Windows allows a link only in the Developer Mode, so it gets a hard link or a copy of [source]. */
private fun link(destination: Path, target: Path, source: () -> Path) {
  if (!SystemInfoRt.isWindows) {
    Files.createSymbolicLink(destination, target)
    return
  }
  val file = source().toRealPath()
  if (file.isDirectory()) {
    file.toFile().copyRecursively(destination.toFile())
    return
  }
  try {
    Files.createLink(destination, file)
  }
  catch (_: IOException) {
    // The runfile is on another volume.
    Files.copy(file, destination)
  }
}

private fun copy(source: Path, destination: Path, executable: Boolean) {
  Files.copy(source, destination)
  if (executable && !SystemInfoRt.isWindows) {
    check(destination.toFile().setExecutable(true)) { "Cannot make $destination executable" }
  }
}

/** Resolves a runfiles path in the runfiles tree, or in the runfiles manifest of Windows, which it reads once. */
private fun runfileResolver(): (String) -> Path {
  val manifest = System.getenv("RUNFILES_MANIFEST_FILE")?.takeIf { it.isNotEmpty() && SystemInfoRt.isWindows }
                 ?: return DevIdeConfig::resolveConfigFile
  val files by lazy {
    Files.readAllLines(Path.of(manifest)).filter { it.indexOf(' ') > 0 }.associate { it.substringBefore(' ') to Path.of(it.substringAfter(' ')) }
  }
  return { runfile -> files.get(runfile) ?: DevIdeConfig.resolveConfigFile(runfile) }
}

/** The directory for the homes of this test process. Bazel cleans `TEST_TMPDIR` before each test. */
internal fun devDistHomesDirectory(): Path {
  return Path.of(System.getenv("TEST_TMPDIR")?.takeIf { it.isNotEmpty() } ?: System.getProperty("java.io.tmpdir")).resolve("dev-dist-homes")
}
