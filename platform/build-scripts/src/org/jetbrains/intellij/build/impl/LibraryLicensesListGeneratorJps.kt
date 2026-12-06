// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")

package org.jetbrains.intellij.build.impl

import com.intellij.platform.buildScripts.licenses.LibraryLicense
import com.intellij.platform.buildScripts.licenses.LibraryLicensesListGenerator
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.trace.Span
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.ProductProperties
import org.jetbrains.intellij.build.getLibraryFileName
import org.jetbrains.jps.model.JpsProject
import org.jetbrains.jps.model.java.JpsJavaClasspathKind
import org.jetbrains.jps.model.java.JpsJavaExtensionService
import org.jetbrains.jps.model.library.JpsLibrary
import org.jetbrains.jps.model.library.JpsRepositoryLibraryType
import org.jetbrains.jps.model.module.JpsModule
import java.io.ByteArrayOutputStream

internal fun createLibraryLicensesListGenerator(
  context: BuildContext,
  licenseList: List<LibraryLicense>,
  usedModulesNames: Set<String>,
  allowEmpty: Boolean = false,
): LibraryLicensesListGenerator {
  val generator = createLibraryLicensesListGenerator(context.project, licenseList, usedModulesNames, allowEmpty)
  checkLibraryUrls(generator.libraryLicenses, context)
  return generator
}

fun createLibraryLicensesListGenerator(
  project: JpsProject,
  licenseList: List<LibraryLicense>,
  usedModulesNames: Set<String>,
  allowEmpty: Boolean = false,
): LibraryLicensesListGenerator {
  val licences = generateLicenses(project = project, licensesList = licenseList, usedModulesNames = usedModulesNames).licenses
  check(allowEmpty || !licences.isEmpty()) {
    "Empty licenses table for ${licenseList.size} licenses and ${usedModulesNames.size} used modules names"
  }
  return LibraryLicensesListGenerator(licences)
}

/**
 * The table of the third-party libraries of an installer product, as the distribution plan generator states it.
 *
 * A version of a repository library has one owner: the declaration of the library. So the table names the library in
 * place of its version, and a library update leaves the table unchanged.
 */
@ApiStatus.Internal
class ThirdPartyLibrariesTable(
  /**
   * The JSON of `createBuildThirdPartyLibraryListJob`, with `library` in place of `version` for each entry whose version
   * a repository library gives. The product files action reads that version from the declaration of the library.
   */
  @JvmField val json: String,
  /** The module whose `.iml` file declares each library that [json] names, by the library name. A project library has `null`. */
  @JvmField val declarations: Map<String, String?>,
)

/** The [ThirdPartyLibrariesTable] that `createBuildThirdPartyLibraryListJob` writes for [properties] and [usedModulesNames]. */
@ApiStatus.Internal
fun computeThirdPartyLibrariesTable(
  project: JpsProject,
  properties: ProductProperties,
  usedModulesNames: Set<String>,
): ThirdPartyLibrariesTable {
  val licenses = generateLicenses(project = project, licensesList = properties.allLibraryLicenses, usedModulesNames = usedModulesNames)
  check(!licenses.licenses.isEmpty()) {
    "Empty licenses table for ${properties.allLibraryLicenses.size} licenses and ${usedModulesNames.size} used modules names"
  }
  val declarations = LinkedHashMap<String, String?>()
  val out = ByteArrayOutputStream()
  LibraryLicensesListGenerator(licenses.licenses).writeJson(out) { license ->
    val library = licenses.versionLibraries.get(license) ?: return@writeJson null
    declarations.put(library.name, library.module)
    library.name
  }
  return ThirdPartyLibrariesTable(json = out.toString(Charsets.UTF_8), declarations = declarations)
}

/** A repository library: its name, the version of its Maven coordinates, and its module, or `null` for a project library. */
private class RepositoryLibraryVersion(@JvmField val name: String, @JvmField val version: String, @JvmField val module: String?)

/** The licenses of a table, sorted, and the repository library that gives the version of each license that states none. */
private class GeneratedLicenses(
  @JvmField val licenses: List<LibraryLicense>,
  @JvmField val versionLibraries: Map<LibraryLicense, RepositoryLibraryVersion>,
)

private fun generateLicenses(project: JpsProject, licensesList: List<LibraryLicense>, usedModulesNames: Set<String>): GeneratedLicenses {
  Span.current().setAttribute(AttributeKey.stringArrayKey("modules"), usedModulesNames.toList())
  val usedModules = project.modules.filterTo(HashSet()) { usedModulesNames.contains(it.name) }
  val usedLibraries = HashMap<String, Pair<JpsLibrary, JpsModule>>()
  for (module in usedModules) {
    for (item in JpsJavaExtensionService.dependencies(module).includedIn(JpsJavaClasspathKind.PRODUCTION_RUNTIME).libraries) {
      usedLibraries.put(getLibraryFileName(item), item to module)
    }
  }

  val librariesWithKnownLicences = licensesList.flatMapTo(HashSet()) { it.getLibraryNames() }
  val missing = usedLibraries.entries.asSequence().filterNot { (libraryName, _) ->
    librariesWithKnownLicences.contains(libraryName)
  }.filter {
    val mavenDescriptor = it.value.first.asTyped(JpsRepositoryLibraryType.INSTANCE)?.properties?.data
    mavenDescriptor != null && !LibraryLicense.isJetBrainsOwnLibrary(mavenDescriptor.groupId)
  }.toList()
  check(missing.none()) {
    "Missing licenses for libraries:\n" +
    missing.joinToString(separator = "\n") {
      "${it.key}: " +
      (it.value.first.asTyped(JpsRepositoryLibraryType.INSTANCE)?.properties?.data ?: it.value.first.name) +
      " used in the module ${it.value.second.name}"
    }
  }

  // A later library of one name wins: the module libraries win over the project libraries.
  val libraryVersions = (project.libraryCollection.libraries.asSequence().map { it to null } +
                         project.modules.asSequence().flatMap { module -> module.libraryCollection.libraries.map { it to module.name } })
    .mapNotNull { (library, module) ->
      library.asTyped(JpsRepositoryLibraryType.INSTANCE)?.let {
        RepositoryLibraryVersion(name = it.name, version = it.properties.data.version, module = module)
      }
    }
    .associateBy { it.name }

  val result = HashSet<LibraryLicense>()
  val versionLibraries = HashMap<LibraryLicense, RepositoryLibraryVersion>()

  for (item in licensesList) {
    if (item.license == LibraryLicense.JETBRAINS_OWN) {
      continue
    }

    @Suppress("NAME_SHADOWING") var item = item
    val versionLibrary = if (item.libraryName != null && item.version == null) libraryVersions.get(item.libraryName) else null
    if (versionLibrary != null) {
      item = LibraryLicense(name = item.name,
                            url = item.url,
                            version = versionLibrary.version,
                            libraryName = item.libraryName,
                            additionalLibraryNames = item.additionalLibraryNames,
                            attachedTo = item.attachedTo,
                            transitiveDependency = item.transitiveDependency,
                            license = item.license,
                            licenseUrl = item.licenseUrl)
      versionLibraries.put(item, versionLibrary)
    }

    if (usedModulesNames.contains(item.attachedTo)) {
      // item.attachedTo
      result.add(item)
    }
    else {
      for (name in item.getLibraryNames()) {
        if (usedLibraries.containsKey(name)) {
          result.add(item)
        }
      }
    }
  }
  return GeneratedLicenses(licenses = result.sortedBy { it.presentableName }, versionLibraries = versionLibraries)
}
