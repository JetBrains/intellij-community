// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight.typing

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiManager
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.QualifiedName
import com.intellij.python.community.helpersLocator.PythonBundledPyiStubsLocator
import com.jetbrains.python.PyNames
import com.jetbrains.python.psi.LanguageLevel
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import org.toml.lang.psi.TomlFile
import org.toml.lang.psi.TomlFileType
import org.toml.lang.psi.TomlKeyValue
import org.toml.lang.psi.TomlLiteral
import org.toml.lang.psi.ext.TomlLiteralKind
import org.toml.lang.psi.ext.kind
import java.io.File
import kotlin.io.path.absolutePathString

/**
 * Utilities for managing the bundled copy of the typeshed stubs: `stdlib` and `stubs`.
 *
 * The original Git repo is located [here](https://github.com/python/typeshed).
 */
object PyTypeShed {
  private const val METADATA_TOML = "METADATA.toml"
  private const val PARTIAL_STUB_KEY = "partial-stub"
  private val PARTIAL_THIRD_PARTY_STUB_PACKAGE_KEY =
    Key.create<CachedValue<Boolean>>("PyTypeShed.partialThirdPartyStubPackage")

  private const val STDLIB_VERSIONS = "VERSIONS"
  private val STDLIB_VERSIONS_LINE = Regex("""([\w.]+)\s*:\s*(\d+\.\d+)\s*-\s*(\d+\.\d+)?""")

  /**
   * The language levels from [min] to [max], both included. A `null` [max] means no upper bound.
   */
  @ApiStatus.Internal
  data class VersionRange(val min: LanguageLevel, val max: LanguageLevel?) {
    operator fun contains(level: LanguageLevel): Boolean = level.isAtLeast(min) && (max == null || max.isAtLeast(level))
  }

  // mapping of definitions that are in the incorrect place in typeshed
  val typingRedirections: Map<String, String> = mapOf(
    "typing.Hashable" to "_collections_abc.Hashable",
    "typing.Awaitable" to "_collections_abc.Awaitable",
    "typing.Coroutine" to "_collections_abc.Coroutine",
    "typing.AsyncIterable" to "_collections_abc.AsyncIterable",
    "typing.AsyncIterator" to "_collections_abc.AsyncIterator",
    "typing.Iterable" to "_collections_abc.Iterable",
    "typing.Iterator" to "_collections_abc.Iterator",
    "typing.Reversible" to "_collections_abc.Reversible",
    "typing.Sized" to "_collections_abc.Sized",
    "typing.Container" to "_collections_abc.Container",
    "typing.Collection" to "_collections_abc.Collection",
    "typing.Callable" to "_collections_abc.Callable",
    "typing.AbstractSet" to "_collections_abc.Set",
    "typing.MutableSet" to "_collections_abc.MutableSet",
    "typing.Mapping" to "_collections_abc.Mapping",
    "typing.MutableMapping" to "_collections_abc.MutableMapping",
    "typing.Sequence" to "_collections_abc.Sequence",
    "typing.MutableSequence" to "_collections_abc.MutableSequence",
    "typing.ByteString" to "_collections_abc.ByteString",
    "typing.Deque" to "_collections.deque",
    "typing.MappingView" to "_collections_abc.MappingView",
    "typing.KeysView" to "_collections_abc.KeysView",
    "typing.ItemsView" to "_collections_abc.ItemsView",
    "typing.ValuesView" to "_collections_abc.ValuesView",
    "typing.DefaultDict" to "_collections.defaultdict",
    "typing.Generator" to "_collections_abc.Generator",
    "typing.AsyncGenerator" to "_collections_abc.AsyncGenerator"
  )

  val typeshedModuleRedirections: Map<String, String> = mapOf(
    "collections.abc" to "_collections_abc",
  )

  /**
   * Returns true if we allow to search typeshed for a stub for [name].
   */
  fun maySearchForStubInRoot(name: QualifiedName, root: VirtualFile, currentLanguageLevel: LanguageLevel): Boolean {
    if (isInStandardLibrary(root)) {
      if (name.componentCount == 0) return true
      // Every stub in stdlib/@python2 is for Python 2. The shared stdlib stubs follow the VERSIONS of typeshed before it dropped Python 2.
      if (currentLanguageLevel.isPython2 && isInPython2StandardLibrary(root)) return true
      val versionRanges = if (currentLanguageLevel.isPython2) python2StdlibModuleVersionRanges else stdlibModuleVersionRanges
      // VERSIONS can list a submodule separately from its package, e.g. `asyncio.taskgroups`. The longest listed prefix wins.
      val moduleAvailability = versionRanges ?: return true
      val mostSpecificVersionRange = generateSequence(name) { prefix -> prefix.removeLastComponent().takeIf { it.componentCount > 0 } }
                                       .firstNotNullOfOrNull { moduleAvailability[it] } ?: return false
      return currentLanguageLevel in mostSpecificVersionRange
    }
    return isInThirdPartyLibraries(root)
  }

  /**
   * Returns the stdlib roots in Typeshed for the specified Python language [level].
   *
   * For Python 2, there are two entries: typeshed/stdlib and typeshed/stdlib/@python2.
   */
  fun findStdlibRootsForLanguageLevel(level: LanguageLevel): List<VirtualFile> {
    val dir = directory ?: return emptyList()

    val stdlib = stdlibRoot ?: return emptyList()
    return if (level.isPython2) listOfNotNull(python2StdlibRoot, stdlib) else listOf(stdlib)
  }

  /**
   * Returns the names of the top-level stdlib modules that Typeshed has stubs for at the Python language [level].
   */
  fun findStdlibModuleNames(level: LanguageLevel): List<String> {
    return findStdlibRootsForLanguageLevel(level)
      .flatMap { root ->
        root.children
          .mapNotNull { child ->
            when {
              child.isDirectory -> child.name.takeIf { child.findChild(PyNames.INIT_DOT_PYI) != null }
              child.extension == "pyi" -> child.nameWithoutExtension
              else -> null
            }
          }
          .filter { maySearchForStubInRoot(QualifiedName.fromComponents(it), root, level) }
      }
      .distinct()
      .sorted()
  }

  /**
   * Returns both stdlib and third-party stub roots in Typeshed for the specified Python language [level].
   */
  fun findAllRootsForLanguageLevel(level: LanguageLevel): List<VirtualFile> {
    // We no longer include Python 2 stubs for third-party packages, only for stdlib
    return findStdlibRootsForLanguageLevel(level) + thirdPartyStubRoot?.children?.toList().orEmpty()
  }

  /**
   * Checks if the [file] is located inside the typeshed directory.
   */
  fun isInside(file: VirtualFile): Boolean {
    val dir = directory
    return dir != null && VfsUtilCore.isAncestor(dir, file, true)
  }

  /**
   * The actual typeshed directory.
   */
  val directory: VirtualFile? by lazy {
    val path = directoryPath ?: return@lazy null
    StandardFileSystems.local().findFileByPath(path)
  }

  val thirdPartyStubRoot: VirtualFile? by lazy {
    directory?.findChild("stubs")
  }

  private val stdlibRoot: VirtualFile? by lazy {
    directory?.findChild("stdlib")
  }

  private val python2StdlibRoot: VirtualFile? by lazy {
    stdlibRoot?.findChild("@python2")
  }

  private val directoryPath: String?
    get() {
      val paths = listOf("${PathManager.getConfigPath()}/typeshed",
                         "${PathManager.getConfigPath()}/../typeshed",
                         PythonBundledPyiStubsLocator.findPath("typeshed").absolutePathString())
      return paths.asSequence()
        .filter { File(it).exists() }
        .firstOrNull()
    }

  fun isInThirdPartyLibraries(file: VirtualFile): Boolean =
    thirdPartyStubRoot?.let { VfsUtilCore.isAncestor(it, file, false) } == true

  fun isInStandardLibrary(file: VirtualFile): Boolean =
    stdlibRoot?.let { VfsUtilCore.isAncestor(it, file, false) } == true

  private fun isInPython2StandardLibrary(file: VirtualFile): Boolean =
    python2StdlibRoot?.let { VfsUtilCore.isAncestor(it, file, false) } == true

  fun isInPartialThirdPartyStubPackage(element: PsiElement): Boolean {
    val file = (element as? PsiFileSystemItem)?.virtualFile ?: element.containingFile?.virtualFile ?: return false
    val distributionRoot = getThirdPartyDistributionRoot(file) ?: return false
    return isPartialThirdPartyStubPackage(element.project, distributionRoot)
  }

  private fun getThirdPartyDistributionRoot(file: VirtualFile): VirtualFile? {
    val stubsRoot = thirdPartyStubRoot ?: return null
    if (!VfsUtilCore.isAncestor(stubsRoot, file, false)) return null

    var current = if (file.isDirectory) file else file.parent
    while (current != null && current.parent != stubsRoot) {
      current = current.parent
    }

    return current?.takeIf { it.parent == stubsRoot }
  }

  /**
   * Find the directory containing .pyi stubs for the package [packageName] under `typeshed/stubs`.
   *
   * [packageName] should match the name of the package on PyPI.
   */
  fun getStubRootForPackage(packageName: String): VirtualFile? {
    return thirdPartyStubRoot?.findChild(packageName)
  }

  private fun isPartialThirdPartyStubPackage(project: Project, distributionRoot: VirtualFile): Boolean {
    val psiDirectory = PsiManager.getInstance(project).findDirectory(distributionRoot) ?: return false
    val metadataFile = distributionRoot.findChild(METADATA_TOML)
    return CachedValuesManager.getManager(project).getCachedValue(psiDirectory, PARTIAL_THIRD_PARTY_STUB_PACKAGE_KEY, {
      val metadataPsiFile = metadataFile?.let { PsiManager.getInstance(project).findFile(it) as? TomlFile }
      val isPartial = when {
        metadataPsiFile != null -> hasPartialStubMarker(metadataPsiFile)
        metadataFile != null -> readPartialStubMarker(project, metadataFile)
        else -> false
      }
      CachedValueProvider.Result.create(
        isPartial,
        metadataPsiFile ?: metadataFile ?: psiDirectory,
        VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS,
      )
    }, false)
  }

  /**
   * The version ranges of the modules and packages in the stdlib of Python 3, or `null` if `stdlib/VERSIONS` is not available.
   */
  private val stdlibModuleVersionRanges: Map<QualifiedName, VersionRange>? by lazy(LazyThreadSafetyMode.PUBLICATION) {
    stdlibRoot?.findChild(STDLIB_VERSIONS)?.let(::parseStdlibVersions)
  }

  /**
   * The version ranges of the shared stdlib stubs for Python 2, or `null` if `stdlib/@python2/VERSIONS` is not available.
   *
   * The file is the `stdlib/VERSIONS` of typeshed at 4e0aaccdabffdf717d45113bbd7eddc2484c56ea, the last commit with Python 2 support.
   */
  private val python2StdlibModuleVersionRanges: Map<QualifiedName, VersionRange>? by lazy(LazyThreadSafetyMode.PUBLICATION) {
    python2StdlibRoot?.findChild(STDLIB_VERSIONS)?.let(::parseStdlibVersions)
  }

  /**
   * Parses the lines of the form `module: 3.7-` or `module: 2.7-3.12` in `stdlib/VERSIONS` or `stdlib/@python2/VERSIONS`.
   */
  @ApiStatus.Internal
  @VisibleForTesting
  fun parseStdlibVersions(versionsFile: VirtualFile): Map<QualifiedName, VersionRange> {
    val text = FileDocumentManager.getInstance().getCachedDocument(versionsFile)?.text ?: VfsUtilCore.loadText(versionsFile)
    return text.lineSequence()
      .map { it.substringBefore('#').trim() }
      .filter { it.isNotEmpty() }
      .mapNotNull { line ->
        val match = STDLIB_VERSIONS_LINE.matchEntire(line)
        if (match == null) {
          thisLogger().warn("Unexpected line '$line' in typeshed stdlib/$STDLIB_VERSIONS")
          return@mapNotNull null
        }
        val [module, minVersion, maxVersion] = match.destructured
        val min = findLanguageLevel(minVersion) ?: return@mapNotNull null
        val max = if (maxVersion.isEmpty()) null else (findLanguageLevel(maxVersion) ?: return@mapNotNull null)
        QualifiedName.fromDottedString(module) to VersionRange(min, max)
      }
      .toMap()
  }

  private fun findLanguageLevel(version: String): LanguageLevel? {
    val level = LanguageLevel.fromPythonVersionSafe(version)?.takeIf { it.toPythonVersion() == version }
    if (level == null) {
      thisLogger().warn("No LanguageLevel for Python $version in typeshed stdlib/$STDLIB_VERSIONS")
    }
    return level
  }

  private fun readPartialStubMarker(project: Project, metadataFile: VirtualFile): Boolean {
    val metadataText = FileDocumentManager.getInstance().getCachedDocument(metadataFile)?.text ?: VfsUtilCore.loadText(metadataFile)
    val psiFile =
      PsiFileFactory.getInstance(project).createFileFromText(METADATA_TOML, TomlFileType, metadataText) as? TomlFile ?: return false
    return hasPartialStubMarker(psiFile)
  }

  private fun hasPartialStubMarker(metadataFile: TomlFile): Boolean {
    val partialStubEntry = metadataFile.children
                             .filterIsInstance<TomlKeyValue>()
                             .firstOrNull { it.key.segments.singleOrNull()?.name == PARTIAL_STUB_KEY } ?: return false
    val literal = partialStubEntry.value as? TomlLiteral ?: return false

    return literal.kind is TomlLiteralKind.Boolean && literal.text == "true"
  }
}
