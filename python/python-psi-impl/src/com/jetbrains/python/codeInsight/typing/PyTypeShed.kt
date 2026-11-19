// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight.typing

import com.intellij.openapi.application.PathManager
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

  private val stdlibNamesAvailableOnlyInSubsetOfSupportedLanguageLevels = mapOf(
    // name to python versions when this name was introduced and removed
    "_compression" to (LanguageLevel.PYTHON35 to LanguageLevel.PYTHON313),
    "_contextvars" to (LanguageLevel.PYTHON37 to null),
    "_interpchannels" to (LanguageLevel.PYTHON313 to null),
    "_interpqueues" to (LanguageLevel.PYTHON313 to null),
    "_interpreters" to (LanguageLevel.PYTHON313 to null),
    "_msi" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "_py_abc" to (LanguageLevel.PYTHON37 to null),
    "_queue" to (LanguageLevel.PYTHON37 to null),
    "_remote_debugging" to (LanguageLevel.PYTHON315 to null),
    "_zstd" to (LanguageLevel.PYTHON314 to null),
    "aifc" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "annotationlib" to (LanguageLevel.PYTHON314 to null),
    "asynchat" to (LanguageLevel.PYTHON27 to LanguageLevel.PYTHON311),
    "asyncio.exceptions" to (LanguageLevel.PYTHON38 to null),  // likely it is ignored now
    "asyncio.format_helpers" to (LanguageLevel.PYTHON37 to null),  // likely it is ignored now
    "asyncio.graph" to (LanguageLevel.PYTHON314 to null),
    "asyncio.mixins" to (LanguageLevel.PYTHON310 to null),  // likely it is ignored now
    "asyncio.runners" to (LanguageLevel.PYTHON37 to null),  // likely it is ignored now
    "asyncio.staggered" to (LanguageLevel.PYTHON38 to null),  // likely it is ignored now
    "asyncio.taskgroups" to (LanguageLevel.PYTHON311 to null),  // likely it is ignored now
    "asyncio.threads" to (LanguageLevel.PYTHON39 to null),  // likely it is ignored now
    "asyncio.timeouts" to (LanguageLevel.PYTHON311 to null),  // likely it is ignored now
    "asyncio.tools" to (LanguageLevel.PYTHON314 to null),
    "asyncio.trsock" to (LanguageLevel.PYTHON38 to null),  // likely it is ignored now
    "asyncore" to (LanguageLevel.PYTHON27 to LanguageLevel.PYTHON311),
    "audioop" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "binhex" to (LanguageLevel.PYTHON27 to LanguageLevel.PYTHON310),
    "cgi" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "cgitb" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "chunk" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "compression" to (LanguageLevel.PYTHON314 to null),
    "concurrent.futures.interpreter" to (LanguageLevel.PYTHON314 to null),
    "concurrent.interpreters" to (LanguageLevel.PYTHON314 to null),
    "contextvars" to (LanguageLevel.PYTHON37 to null),
    "crypt" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "dataclasses" to (LanguageLevel.PYTHON37 to null),
    "dbm.sqlite3" to (LanguageLevel.PYTHON313 to null),
    "distutils" to (LanguageLevel.PYTHON27 to LanguageLevel.PYTHON311),
    "distutils.command.bdist_msi" to (LanguageLevel.PYTHON27 to LanguageLevel.PYTHON310),  // likely it is ignored now
    "graphlib" to (LanguageLevel.PYTHON39 to null),
    "imghdr" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "imp" to (LanguageLevel.PYTHON27 to LanguageLevel.PYTHON311),
    "importlib._abc" to (LanguageLevel.PYTHON310 to null),
    "importlib.metadata" to (LanguageLevel.PYTHON38 to null),  // likely it is ignored now
    "importlib.metadata._meta" to (LanguageLevel.PYTHON310 to null),  // likely it is ignored now
    "importlib.metadata.diagnose" to (LanguageLevel.PYTHON313 to null),
    "importlib.readers" to (LanguageLevel.PYTHON310 to null),
    "importlib.resources" to (LanguageLevel.PYTHON37 to null),  // likely it is ignored now
    "importlib.resources._common" to (LanguageLevel.PYTHON311 to null),
    "importlib.resources._functional" to (LanguageLevel.PYTHON313 to null),
    "importlib.resources.abc" to (LanguageLevel.PYTHON311 to null),
    "importlib.resources.readers" to (LanguageLevel.PYTHON311 to null),
    "importlib.resources.simple" to (LanguageLevel.PYTHON311 to null),
    "importlib.simple" to (LanguageLevel.PYTHON311 to null),
    "lib2to3" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "mailcap" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "math.integer" to (LanguageLevel.PYTHON315 to null),
    "msilib" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "multiprocessing.resource_tracker" to (LanguageLevel.PYTHON38 to null), // likely it is ignored now
    "multiprocessing.shared_memory" to (LanguageLevel.PYTHON38 to null),  // likely it is ignored now
    "nis" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "nntplib" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "ossaudiodev" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "pathlib.types" to (LanguageLevel.PYTHON314 to null),
    "pipes" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "profiling" to (LanguageLevel.PYTHON315 to null),
    "pydoc_data.module_docs" to (LanguageLevel.PYTHON313 to null),
    "smtpd" to (LanguageLevel.PYTHON27 to LanguageLevel.PYTHON311),
    "sndhdr" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "spwd" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "sre_compile" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON314),
    "sre_constants" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON314),
    "sre_parse" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON314),
    "string.templatelib" to (LanguageLevel.PYTHON314 to null),
    "sunau" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "sys.__jit" to (LanguageLevel.PYTHON314 to null),
    "sys._monitoring" to (LanguageLevel.PYTHON312 to null),
    "telnetlib" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "tkinter.tix" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "tomllib" to (LanguageLevel.PYTHON311 to null),
    "unittest._log" to (LanguageLevel.PYTHON39 to null),  // likely it is ignored now
    "unittest.async_case" to (LanguageLevel.PYTHON38 to null),  // likely it is ignored now
    "uu" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "wsgiref.types" to (LanguageLevel.PYTHON311 to null),  // likely it is ignored now
    "xdrlib" to (LanguageLevel.PYTHON30 to LanguageLevel.PYTHON312),
    "xml.utils" to (LanguageLevel.PYTHON315 to null),
    "zipfile._path" to (LanguageLevel.PYTHON312 to null),
    "zoneinfo" to (LanguageLevel.PYTHON39 to null)
  ) // Modified by script 2026-11-19 13:56:14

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
      val head = name.firstComponent ?: return true
      val languageLevels = stdlibNamesAvailableOnlyInSubsetOfSupportedLanguageLevels[head] ?: return true
      val maxLanguageLevel = languageLevels.second
      return currentLanguageLevel.isAtLeast(languageLevels.first) &&
             (maxLanguageLevel == null || maxLanguageLevel.isAtLeast(currentLanguageLevel))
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
    return if (level.isPython2) listOfNotNull(stdlib.findChild("@python2"), stdlib) else listOf(stdlib)
  }

  /**
   * Returns the names of the top-level stdlib modules that Typeshed has stubs for at the Python language [level].
   */
  fun findStdlibModuleNames(level: LanguageLevel): List<String> {
    val stdlib = stdlibRoot ?: return emptyList()
    return stdlib.children
      .mapNotNull { child ->
        when {
          child.isDirectory -> child.name.takeIf { child.findChild(PyNames.INIT_DOT_PYI) != null }
          child.extension == "pyi" -> child.nameWithoutExtension
          else -> null
        }
      }
      .filter { maySearchForStubInRoot(QualifiedName.fromComponents(it), stdlib, level) }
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
