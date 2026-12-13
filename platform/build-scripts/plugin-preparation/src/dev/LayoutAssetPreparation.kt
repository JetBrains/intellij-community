package org.jetbrains.intellij.build.dev

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import org.jetbrains.annotations.ApiStatus
import java.nio.file.FileSystems

/**
 * A semantic source that the dev-plugin generator resolves to declared Bazel inputs.
 * A source names a label and never a pinned version. The dev-launch extension writes each pinned value into its own
 * repository, so a version bump changes no plan file.
 */
@ApiStatus.Internal
sealed interface LayoutAssetSource {
  /** A checkout directory of a module. The generator gives a directory with [exclusions] a filegroup of its own. */
  data class ModuleDirectory(
    @JvmField val moduleName: String,
    @JvmField val path: String,
    @JvmField val exclusions: DevPluginResourceExclusions = DevPluginResourceExclusions.NONE,
  ) : LayoutAssetSource

  /** A debugger egg prepared in Kotlin from two raw checkout directories. Paths are relative to the project root. */
  data class DebuggerEgg(
    @JvmField val pydevModule: String,
    @JvmField val pydevPath: String,
    @JvmField val metadataModule: String,
    @JvmField val metadataPath: String,
    @JvmField val buildNumber: String,
    @JvmField val fileName: String,
  ) : LayoutAssetSource

  /** Declares Jupyter configuration and frontend inputs. Paths are relative to the project root. */
  data class JupyterFrontend(
    @JvmField val configurationModule: String,
    @JvmField val remoteConfigurationPath: String,
    /** A null path disables local configuration. A missing file permits a later override. */
    @JvmField val localConfigurationPath: String?,
    @JvmField val frontendModule: String,
    @JvmField val frontendPath: String,
    /** Files and directories relative to [frontendPath], including the declarations of tool versions. */
    @JvmField val buildInputPaths: List<String>,
    @JvmField val optionalLicensePath: String,
    @JvmField val resourceDirectory: String,
    @JvmField val licenseMetadataFileName: String,
    @JvmField val skipStep: String,
    @JvmField val operation: JupyterFrontendOperation,
  ) : LayoutAssetSource

  data class BazelTarget(
    @JvmField val label: String,
    @JvmField val kind: String,
    /** A concrete name without a version. */
    @JvmField val fileName: String,
    @JvmField val prefix: String? = null,
    /**
     * The label of a `config_setting`, or null for a source that every distribution holds. When the setting does not
     * match, the distribution reads no file of the source and omits each asset that copies it. Such an asset must
     * copy the whole source and nothing else.
     */
    @JvmField val condition: String? = null,
  ) : LayoutAssetSource

  data class ProjectLibrary(
    @JvmField val name: String,
  ) : LayoutAssetSource

  data class ModuleLibrary(
    @JvmField val module: String,
    @JvmField val name: String,
  ) : LayoutAssetSource

  /**
   * One CIDR dependency archive, as a `<name>-dependencies.json` file under `CIDR/` declares it for one platform and architecture.
   * [name] is the `name` of that configuration, such as `cmake` or `LLDBFrontend`. [platform] is a CIDR platform
   * token: `any`, `cygwin`, `linux`, `mac`, `win`, or `wsl`. [arch] is a CIDR architecture token: `any`, `aarch64`,
   * `x64`, or `x86`. The generator binds the source to the `cidr_<name>_<platform>_<arch>` repository
   * that `CIDR/cidr-build/downloads.bzl` declares from the same configuration. The archive is a `.zip` for `win`
   * and a `.tar.gz` otherwise. An asset extracts it with an `archive-tree` transform, whose `includes` carry the
   * `filePatterns` and whose `executables` carry the `executablePatterns` of the configuration entry.
   */
  data class CidrDependency(
    @JvmField val name: String,
    @JvmField val platform: String,
    @JvmField val arch: String,
  ) : LayoutAssetSource

  /**
   * A directory below `out/bundle-plugins` that a local backend build may create. The distribution declares its
   * files when present and writes an empty tree when absent. Both states have different action keys.
   */
  data class OptionalLocalDirectory(
    @JvmField val path: String,
  ) : LayoutAssetSource
}

/**
 * The files and directories that a checkout directory source leaves out. Production and the generated Bazel glob read
 * the same patterns.
 *
 * A pattern has one or more `/`-separated segments. A segment is literal text, and `*` in it matches any text without
 * `/`. A pattern matches the last segments of a path relative to the directory, at any depth. So `tests` matches
 * `tests` and `a/b/tests`. A file pattern leaves out a matching file. A directory pattern leaves out a matching
 * directory and everything below it, and it keeps a file of that name.
 */
@ApiStatus.Internal
data class DevPluginResourceExclusions(
  @JvmField val files: List<String> = emptyList(),
  @JvmField val directories: List<String> = emptyList(),
) {
  init {
    for (pattern in files + directories) {
      val segments = pattern.split('/')
      require(pattern.none { it in "?[]{}\\" } && segments.none { it.isEmpty() || it == "." || it == ".." || it == "**" }) {
        "A resource exclusion requires segments of literal text and '*': '$pattern'"
      }
    }
  }

  fun isEmpty(): Boolean = files.isEmpty() && directories.isEmpty()

  /** The java.nio globs over a path relative to the directory, for the files. */
  fun fileGlobs(): List<String> = files.flatMap { listOf(it, "**/$it") }

  /** The java.nio globs over a path relative to the directory, for the directories. */
  fun directoryGlobs(): List<String> = directories.flatMap { listOf(it, "**/$it") }

  /**
   * The `exclude` patterns of a Bazel `glob` over the package-relative [directory], sorted. A trailing Bazel double star
   * also matches zero segments and would leave out a file named like a directory pattern. So a directory pattern ends
   * with a double star and then a single star, which match one or more segments.
   */
  fun bazelExcludes(directory: String): List<String> {
    return (files.map { "$directory/**/$it" } + directories.map { "$directory/**/$it/**/*" }).sorted()
  }

  companion object {
    @JvmField
    val NONE: DevPluginResourceExclusions = DevPluginResourceExclusions()
  }
}

@ApiStatus.Internal
enum class JupyterFrontendOperation {
  RESOURCES_AND_LICENSES,
  LICENSES_ONLY,
}

/** States whether the classic dev build runs the production callback of a layout asset slot. */
@ApiStatus.Internal
enum class ClassicDevRun {
  /** [SKIP] for an omitted slot, [RUN] for a declared slot. */
  DERIVED,

  /** The classic dev build runs the callback. */
  RUN,

  /** The classic dev build skips the callback. */
  SKIP,
}

/**
 * Declares one callback's development layout as data.
 * Source indices refer to [sources] and preserve their declaration order.
 *
 * An [omitted] slot has no files in the distribution. [classicDev] states whether the classic dev build runs the
 * callback, see [runsInClassicDev].
 */
@ApiStatus.Internal
data class LayoutAssetSpec(
  @JvmField val sources: List<LayoutAssetSource> = emptyList(),
  @JvmField val assets: List<LayoutAsset> = emptyList(),
  @JvmField val omitted: Boolean = false,
  @JvmField val classicDev: ClassicDevRun = ClassicDevRun.DERIVED,
) {
  init {
    require(!omitted || sources.isEmpty() && assets.isEmpty()) {
      "An omitted layout asset slot must not declare sources or assets"
    }
  }

  /** Whether the classic dev build runs the callback. The classic dev build skips an omitted slot unless [classicDev] is [ClassicDevRun.RUN]. */
  fun runsInClassicDev(): Boolean {
    return when (classicDev) {
      ClassicDevRun.DERIVED -> !omitted
      ClassicDevRun.RUN -> true
      ClassicDevRun.SKIP -> false
    }
  }

  companion object {
    @JvmField
    val OMITTED: LayoutAssetSpec = LayoutAssetSpec(omitted = true)
  }
}

/** Exposes the typed development layout while its wrapper retains the production callback. */
@ApiStatus.Internal
interface LayoutAssetOwner {
  val layoutAssetSpec: LayoutAssetSpec
}

/**
 * One file or tree contribution to a prepared plugin tree.
 * A null [transform] is a direct copy. A [mode] of a direct directory copy sets its regular files, and its directories get
 * 0755. Mode zero keeps the source modes.
 *
 * [hostPlatforms] names the `HOST_PLATFORMS` entries the asset serves, such as `darwin_aarch64`. An empty list serves
 * every platform. The generator keeps the asset in the plan of a named platform and drops it from every other plan,
 * so a source only such assets use is never bound there. The payload never carries the list: the plan of one platform
 * is already selected when the payload is written.
 */
@ApiStatus.Internal
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class LayoutAsset(
  @JvmField val destination: String,
  @JvmField val sources: List<Int> = emptyList(),
  @EncodeDefault(EncodeDefault.Mode.NEVER) @JvmField val transform: LayoutAssetTransform? = null,
  @EncodeDefault(EncodeDefault.Mode.NEVER) @JvmField val mode: Int = 0,
  @Transient @JvmField val hostPlatforms: List<String> = emptyList(),
)

/** One ordered path mapping. The first contribution to a destination wins. */
@ApiStatus.Internal
@Serializable
data class LayoutAssetMapping(
  @JvmField val pattern: String = "**",
  @JvmField val stripComponents: Int = 0,
  @JvmField val destination: String = "",
)

/**
 * The transform for one layout asset. `archive-tree` is the one kind: it extracts an archive. Use the factory function
 * to create it. A tree needs no transform, because a plain copy places it.
 *
 * [includes] are ordered java.nio globs over the stripped entry path before mapping. A pattern with a leading `!`
 * excludes. The last matching pattern decides an entry. An entry no pattern matches is written when every pattern
 * excludes, and dropped otherwise. These are the `filePatterns` rules of a CIDR dependency.
 * [executables] are java.nio globs over the same path. A regular file that matches gets the executable bits.
 */
@ApiStatus.Internal
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class LayoutAssetTransform(
  @JvmField val kind: String,
  @EncodeDefault(EncodeDefault.Mode.NEVER) @JvmField val stripComponents: Int = 0,
  @EncodeDefault(EncodeDefault.Mode.NEVER) @JvmField val mappings: List<LayoutAssetMapping> = emptyList(),
  @EncodeDefault(EncodeDefault.Mode.NEVER) @JvmField val includes: List<String> = emptyList(),
  @EncodeDefault(EncodeDefault.Mode.NEVER) @JvmField val executables: List<String> = emptyList(),
) {
  companion object {
    fun archiveTree(
      stripComponents: Int = 0,
      mappings: List<LayoutAssetMapping> = emptyList(),
      includes: List<String> = emptyList(),
      executables: List<String> = emptyList(),
    ): LayoutAssetTransform {
      return LayoutAssetTransform(
        kind = "archive-tree",
        stripComponents = stripComponents,
        mappings = mappings,
        includes = includes,
        executables = executables,
      )
    }
  }
}

/** The concrete operation payload after the generator resolves semantic sources. */
@ApiStatus.Internal
@Serializable
data class LayoutAssetPreparation(
  @JvmField val format: String,
  @JvmField val root: String = "",
  @JvmField val assets: List<LayoutAsset>,
)

/**
 * Validates one layout-assets payload at generation time. The packer ports these rules to `plan.rs` of the `pluginpack` crate.
 */
internal fun validateLayoutAssetPreparation(
  preparation: LayoutAssetPreparation,
  inputs: List<DevPluginReference>,
) {
  require(preparation.format in setOf("entries", "tree")) { "Unknown layout asset format '${preparation.format}'" }
  require(preparation.assets.isNotEmpty()) { "A layout asset preparation requires assets" }
  if (preparation.format == "tree" && preparation.root.isNotEmpty()) {
    validatePreparationPath(preparation.root)
  }
  else if (preparation.format == "entries") {
    require(preparation.root.isEmpty()) { "An entry preparation must not declare a tree root" }
  }
  for (asset in preparation.assets) {
    val transform = asset.transform
    require(asset.hostPlatforms.isEmpty()) { "A layout asset payload must not name host platforms: ${asset.destination}" }
    if (asset.destination.isEmpty()) {
      // An entry asset writes its output root when every entry brings its own relative path: an extracted archive or
      // a copied directory. The packer checks the directory kind.
      require(preparation.format == "tree" ||
              preparation.format == "entries" && transform?.kind in setOf("archive-tree", null)) {
        "Only a tree, an extracted archive, or a copied directory can use its output root"
      }
    }
    else {
      validatePreparationPath(asset.destination)
    }
    require(asset.mode == 0 || asset.mode in 1..511) { "Unsupported layout asset mode ${asset.mode}" }
    require(asset.sources.all { it in inputs.indices }) { "A layout asset has an invalid source index: ${asset.sources}" }
    if (transform == null) {
      require(asset.sources.size == 1) { "A direct layout asset requires one source" }
      continue
    }
    require(transform.kind == "archive-tree") {
      "Unknown layout asset transform '${transform.kind}'"
    }
    require(transform.stripComponents >= 0) { "A layout asset strip count must not be negative" }
    for (pattern in transform.includes) {
      val glob = pattern.removePrefix("!")
      require(glob.isNotEmpty()) { "A layout asset include requires a pattern" }
      FileSystems.getDefault().getPathMatcher("glob:$glob")
    }
    for (pattern in transform.executables) {
      require(pattern.isNotEmpty()) { "A layout asset executable pattern requires a pattern" }
      FileSystems.getDefault().getPathMatcher("glob:$pattern")
    }
    for (mapping in transform.mappings) {
      require(mapping.pattern.isNotEmpty() && mapping.stripComponents >= 0) { "A layout asset mapping requires a pattern and a valid strip count" }
      if (mapping.destination.isNotEmpty()) validatePreparationPath(mapping.destination)
      FileSystems.getDefault().getPathMatcher("glob:${mapping.pattern}")
    }
    require(asset.sources.size == 1) {
      "An archive-tree transform requires one archive"
    }
  }
}
