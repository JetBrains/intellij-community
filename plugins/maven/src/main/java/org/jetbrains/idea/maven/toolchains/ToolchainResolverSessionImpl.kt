// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.maven.toolchains

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.JdkUtil
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.impl.JavaHomeFinder
import com.intellij.openapi.projectRoots.impl.SdkConfigurationUtil
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.getOrCreateUserData
import com.intellij.platform.eel.fs.getPath
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.util.EnvironmentUtil
import com.intellij.util.lang.JavaVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jdom.Element
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import org.jetbrains.idea.maven.buildtool.MavenSyncSession
import org.jetbrains.idea.maven.buildtool.getDiscoveredJdkCacheFile
import org.jetbrains.idea.maven.buildtool.getToolchainsFile
import org.jetbrains.idea.maven.utils.MavenUtil.getJdkForImporter
import org.jetbrains.idea.maven.utils.MavenJDOMUtil
import org.jetbrains.jps.model.java.JdkVersionDetector
import java.io.IOException
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.TreeMap
import kotlin.io.path.absolutePathString
import kotlin.io.path.isRegularFile


class ToolchainResolverSession private constructor(
  private val myProject: Project,
  private val myToolchainsFile: Path,
  private val myDiscoveredJdkCacheFile: Path,
) {

  companion object {
    fun forSession(syncSession: MavenSyncSession): ToolchainResolverSession {
      val project = syncSession.project
      return syncSession.syncContext.getOrCreateUserData(TOOLCHAIN_SESSION_KEY) {
        ToolchainResolverSession(project,
                                 syncSession.getToolchainsFile(),
                                 syncSession.getDiscoveredJdkCacheFile())
      }
    }

    val TOOLCHAIN_SESSION_KEY: Key<ToolchainResolverSession> = Key.create("Sync.ToolchainResolverSession.cache")
  }

  private var cachedToolchains: List<ToolchainModel>? = null
  private var cachedDiscoveredJdks: List<ToolchainModel>? = null

  @set:TestOnly
  @get:ApiStatus.Internal
  var environment: () -> Map<String, String> = { EnvironmentUtil.getEnvironmentMap() }

  private val resolvedSdks = HashMap<ToolchainRequirement, Sdk>()
  private val unresolvedSdks = HashSet<ToolchainRequirement>()

  fun unresolved(): List<ToolchainRequirement> = unresolvedSdks.toList()
  fun resolvedCount(): Int = resolvedSdks.size

  private suspend fun toolchainsFromFile(): List<ToolchainModel> {
    var result = cachedToolchains
    if (result == null) {
      result = readToolchains(myToolchainsFile)
      cachedToolchains = result
    }
    return result
  }

  private suspend fun discoveredJdks(): List<ToolchainModel> {
    var result = cachedDiscoveredJdks
    if (result == null) {
      result = readDiscoveredJdks()
      cachedDiscoveredJdks = result
    }
    return result
  }

  private suspend fun findToolchains(requirement: ToolchainRequirement): List<ToolchainModel> {
    val descriptors = if (requirement.discoverJdks) {
      toolchainsFromFile() + discoveredJdks()
    }
    else {
      toolchainsFromFile()
    }
    return descriptors.filter { it.matches(requirement) }
  }

  suspend fun descriptorToSdk(descriptor: ToolchainModel?): Sdk? {
    if (descriptor == null) return null
    if (descriptor.type != "jdk") return null
    val jdkHome = descriptor.jdkHome ?: return null
    // Compare home paths directly. A VFS lookup can return null for an existing directory.
    val homePath = myProject.getEelDescriptor().getPath(jdkHome).asNioPath()
    val projectJdkTable = ProjectJdkTable.getInstance()
    val sdkType = ExternalSystemJdkUtil.getJavaSdkType()
    return projectJdkTable.getSdksOfType(sdkType)
      .firstOrNull { sdk -> sdk.homePath?.let(::pathOrNull) == homePath }
  }

  suspend fun installSdkFromDescriptor(descriptor: ToolchainModel): Sdk? {
    // Registering a JDK runs `bin/java` of the path. The toolchains file of an untrusted project can point to any program.
    if (!TrustedProjects.isProjectTrusted(myProject)) return null
    if (descriptor.type != "jdk") return null
    val jdkHome = descriptor.jdkHome ?: return null
    val eelDescriptor = myProject.getEelDescriptor()
    val ideaPath = eelDescriptor.getPath(jdkHome).asNioPath()
    if (!withContext(Dispatchers.IO) { JdkUtil.checkForJdk(ideaPath) }) return null

    return withContext(Dispatchers.EDT + ModalityState.defaultModalityState().asContextElement()) {
      SdkConfigurationUtil.createAndAddSDK(ideaPath.absolutePathString(), JavaSdk.getInstance())
    }
  }

  private suspend fun readDiscoveredJdks(): List<ToolchainModel> {
    val eelDescriptor = myProject.getEelDescriptor()
    val cachedModels = readToolchains(myDiscoveredJdkCacheFile)
    val order = defaultToolchainOrder(importerJdkHome())
    val registeredJdks = readRegisteredJdks()
    return withContext(Dispatchers.IO) {
      // Maven validates the cached JDK homes during discovery. A cache entry can be stale.
      val cachedJdks = cachedModels
        .filter { model -> model.jdkHome?.let { JdkUtil.checkForJdk(eelDescriptor.getPath(it).asNioPath()) } == true }
      // A registered SDK is explicit IDE configuration. It wins over a machine scan result.
      val candidates = registeredJdks.sortedWith(order) + (cachedJdks + environmentJdks() + detectJdks()).sortedWith(order)
      candidates.distinctBy { model -> model.jdkHome?.let(::pathOrNull) ?: model }
    }
  }

  private fun importerJdkHome(): String? {
    return ToolchainModel.fromSdk(getJdkForImporter(myProject))?.jdkHome
  }

  private fun environmentJdks(): List<ToolchainModel> {
    return jdkModelsFromEnvironment(environment()) {
      JdkVersionDetector.getInstance().detectJdkVersionInfo(it.toString())
    }
  }

  private suspend fun readToolchains(toolchainsFile: Path): List<ToolchainModel> {
    if (!toolchainsFile.isRegularFile()) return emptyList()
    val toolchains = MavenJDOMUtil.read(toolchainsFile, Charsets.UTF_8, null) ?: return emptyList()
    return toolchains.children.filter { it.name == "toolchain" }
      .mapNotNull { readToolchain(it) }

  }

  private fun readRegisteredJdks(): List<ToolchainModel> {
    val sdkType = ExternalSystemJdkUtil.getJavaSdkType()
    return ProjectJdkTable.getInstance().getSdksOfType(sdkType)
      .mapNotNull { ToolchainModel.fromSdk(it) }
  }

  private fun detectJdks(): List<ToolchainModel> {
    return JavaHomeFinder.findJdks(myProject.getEelDescriptor(), false)
      .mapNotNull {
        val versionInfo = it.versionInfo() ?: return@mapNotNull null
        val provides = HashMap<String, String>()
        provides["version"] = versionInfo.version.toString()
        if (versionInfo.variant != JdkVersionDetector.Variant.Unknown) {
          provides["vendor"] = versionInfo.variant.displayName
        }
        ToolchainModel(
          type = "jdk",
          providesMap = provides,
          configurationMap = mapOf("jdkHome" to it.path()),
        )
      }
  }

  private fun readToolchain(element: Element): ToolchainModel? {
    val type = MavenJDOMUtil.findChildValueByPath(element, "type") ?: return null
    val provides = element.getChild("provides")?.children?.associate { it.name to it.textTrim } ?: emptyMap()
    val configuration = element.getChild("configuration")?.children?.associate { it.name to it.textTrim } ?: emptyMap()
    return ToolchainModel(type, provides, configuration)
  }


  suspend fun findOrInstallJdk(requirement: ToolchainRequirement?): Sdk? {
    if (requirement == null) return null
    resolvedSdks[requirement]?.let { return it }
    findImporterJdk(requirement)?.let {
      resolvedSdks[requirement] = it
      return it
    }
    if (unresolvedSdks.contains(requirement)) return null

    val foundSdk = doFindOrInstall(requirement)

    if (foundSdk == null) {
      unresolvedSdks.add(requirement)
    }
    else {
      resolvedSdks[requirement] = foundSdk
    }
    return foundSdk;
  }

  private suspend fun doFindOrInstall(requirement: ToolchainRequirement): Sdk? {
    for (descriptor in findToolchains(requirement)) {
      val foundSdk = descriptorToSdk(descriptor) ?: installSdkFromDescriptor(descriptor)
      if (foundSdk != null) return foundSdk
    }
    return null
  }

  private fun findImporterJdk(requirement: ToolchainRequirement): Sdk? {
    if (!requirement.useImporterJdkIfMatches) return null
    val jdk = getJdkForImporter(myProject)
    val model = ToolchainModel.fromSdk(jdk) ?: return null
    return if (model.matches(requirement)) jdk else null
  }
}

/**
 * Orders discovery candidates like the default comparator of the Maven toolchains plugin: `lts,current,env,version,vendor`.
 * The `current` JDK of a Maven build maps to the importer JDK of the sync.
 * A custom `comparator` parameter is not supported and is ignored.
 */
@ApiStatus.Internal
fun defaultToolchainOrder(currentJdkHome: String?): Comparator<ToolchainModel> {
  return compareBy<ToolchainModel> { !isLtsVersion(it.provides["version"]) }
    .thenBy { currentJdkHome == null || it.jdkHome != currentJdkHome }
    .thenBy { !it.provides.containsKey("env") }
    .thenByDescending { JavaVersion.tryParse(it.provides["version"]) ?: JavaVersion.compose(0) }
    .thenBy { it.provides["vendor"] ?: "" }
}

private fun pathOrNull(path: String): Path? {
  return try {
    Path.of(path)
  }
  catch (_: InvalidPathException) {
    null
  }
}

private fun isLtsVersion(version: String?): Boolean {
  if (version == null) return false
  return sequenceOf("1.8", "8", "11", "17", "21", "25").any { version == it || version.startsWith("$it.") }
}

/**
 * Builds toolchain models from `JAVA*_HOME` environment variables, as the Maven toolchains plugin discovery does.
 * The `env` provide holds the variable names that point to the JDK home.
 */
@ApiStatus.Internal
fun jdkModelsFromEnvironment(
  env: Map<String, String>,
  versionInfoProvider: (Path) -> JdkVersionDetector.JdkVersionInfo?,
): List<ToolchainModel> {
  val namesByHome = TreeMap<String, MutableList<String>>()
  for ((name, value) in env) {
    if (!name.startsWith("JAVA") || !name.endsWith("_HOME") || value.isBlank()) continue
    val home = try {
      Path.of(value.trim()).toRealPath()
    }
    catch (_: IOException) {
      continue
    }
    catch (_: InvalidPathException) {
      continue
    }
    namesByHome.computeIfAbsent(home.toString()) { ArrayList() }.add(name)
  }

  return namesByHome.mapNotNull { (home, names) ->
    val versionInfo = versionInfoProvider(Path.of(home)) ?: return@mapNotNull null
    val provides = HashMap<String, String>()
    provides["version"] = versionInfo.version.toString()
    if (versionInfo.variant != JdkVersionDetector.Variant.Unknown) {
      provides["vendor"] = versionInfo.variant.displayName
    }
    provides["env"] = names.sorted().joinToString(",")
    ToolchainModel(type = "jdk", providesMap = provides, configurationMap = mapOf("jdkHome" to home))
  }
}
