// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.project

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.project.IntelliJProjectConfiguration.Companion.getLocalMavenRepo
import com.intellij.testFramework.common.BazelTestUtil
import com.intellij.testFramework.reportSoftAssertFailure
import com.intellij.util.PathUtil
import org.jetbrains.jps.model.JpsProject
import org.jetbrains.jps.model.jarRepository.JpsRemoteRepositoryDescription
import org.jetbrains.jps.model.jarRepository.JpsRemoteRepositoryService
import org.jetbrains.jps.model.java.JpsJavaExtensionService
import org.jetbrains.jps.model.library.JpsLibraryCollection
import org.jetbrains.jps.model.library.JpsOrderRootType
import org.jetbrains.jps.model.serialization.JpsMavenSettings.getMavenRepositoryPath
import org.jetbrains.jps.model.serialization.JpsProjectConfigurationLoading
import org.jetbrains.jps.model.serialization.JpsSerializationManager
import org.jetbrains.jps.util.JpsPathUtil
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/**
 * Provides access to IntelliJ project configuration so the tests from IntelliJ project sources may locate project and module libraries
 * without hard-coding paths to their JARs.
 */
class IntelliJProjectConfiguration {
  private val projectHome = PathManager.getHomeDir()
  private val projectLibraries: Map<String, LibraryRoots>
  private val moduleLibraries: Map<String, Map<String, LibraryRoots>>
  private val remoteRepositoryDescriptions: List<JpsRemoteRepositoryDescription>

  init {
    val project = loadIntelliJProject(projectHome)
    fun extractLibrariesRoots(collection: JpsLibraryCollection): Map<@NlsSafe String, LibraryRoots> =
      collection.libraries.associateBy(keySelector = { it.name }, valueTransform = {
        LibraryRoots(
          classes = java.util.List.copyOf(it.getFiles(JpsOrderRootType.COMPILED)),
          sources = java.util.List.copyOf(it.getFiles(JpsOrderRootType.SOURCES)),
        )
      })
    projectLibraries = extractLibrariesRoots(project.libraryCollection)
    moduleLibraries = project.modules.associateBy(keySelector = {it.name}, valueTransform = {
      extractLibrariesRoots(it.libraryCollection).ifEmpty { emptyMap() }
    })
    remoteRepositoryDescriptions = JpsRemoteRepositoryService.getInstance().getRemoteRepositoriesConfiguration(project)!!.repositories
  }

  companion object {
    private val instance by lazy { IntelliJProjectConfiguration() }

    @JvmStatic
    fun getRemoteRepositoryDescriptions() : List<JpsRemoteRepositoryDescription> = instance.remoteRepositoryDescriptions

    @JvmStatic
    fun getProjectLibraryClassesRootPaths(libraryName: String): List<String> = getProjectLibrary(libraryName).classesPaths

    @JvmStatic
    fun getProjectLibraryClassesRootUrls(libraryName: String): List<String> = getProjectLibrary(libraryName).classesUrls

    @JvmStatic
    fun getProjectLibrary(libraryName: String): LibraryRoots =
      instance.projectLibraries[libraryName]
      ?: throw IllegalArgumentException("Cannot find project library '$libraryName' in ${instance.projectHome}")

    @JvmStatic
    fun getModuleLibrary(moduleName: String, libraryName: String): LibraryRoots {
      return (instance.moduleLibraries[moduleName]
              ?: throw IllegalArgumentException("Cannot find module '$moduleName' in ${instance.projectHome}")).let {
        it[libraryName] ?: throw IllegalArgumentException("Cannot find module library '$libraryName' in $moduleName")
      }
    }

    @JvmStatic
    fun getJarFromSingleJarModuleLibrary(moduleName: String, libraryName: String): VirtualFile =
      getVirtualFile(getModuleLibrary(moduleName, libraryName))

    @JvmStatic
    fun getVirtualFile(lib: LibraryRoots): VirtualFile {
      return lib.classesUrls.single().let { url ->
        VirtualFileManager.getInstance().refreshAndFindFileByUrl(url)
        ?: throw IllegalStateException("Cannot find virtual file by $url (nio file exists: ${lib.classes.single().exists()})")
      }
    }

    @JvmStatic
    fun getJarPathFromSingleJarProjectLibrary(libName: String): Path = getProjectLibrary(libName).classes.single().toPath()

    fun loadIntelliJProject(projectHome: String): JpsProject {
      return loadIntelliJProject(Path.of(projectHome))
    }

    @JvmStatic
    fun getLocalMavenRepo(): Path = Path.of(getMavenRepositoryPath())
  }

  class LibraryRoots(val classes: List<java.io.File>, val sources: List<java.io.File>) {
    val classesPaths: List<String>
      get() = classes.map { FileUtil.toSystemIndependentName(it.absolutePath) }

    val classesUrls: List<String>
      get() = classes.map { JpsPathUtil.getLibraryRootUrl(it) }

    val sourcesUrls: List<String>
      get() = sources.map { JpsPathUtil.getLibraryRootUrl(it) }
  }
}

fun loadIntelliJProject(projectHome: Path): JpsProject {
  if (BazelTestUtil.isUnderBazelTest) {
    reportSoftAssertFailure(
      "Loading IntelliJ project configuration under Bazel",
      AssertionError("Tests must declare their dependencies in Bazel instead of loading the IntelliJ project configuration."),
    )
  }
  val project = JpsSerializationManager.getInstance().loadProject(
    /* projectPath = */ projectHome,
    /* externalConfigurationDirectory = */ JpsProjectConfigurationLoading.getExternalConfigurationDirectoryFromSystemProperty(),
    /* pathVariables = */ mapOf("MAVEN_REPOSITORY" to getLocalMavenRepo().invariantSeparatorsPathString),
    /* loadUnloadedModules = */ true
  )
  val pathUtilJarPath = Path.of(PathUtil.getJarPathForClass(PathUtil::class.java))
  val jpsJavaProjectExtension = JpsJavaExtensionService.getInstance().getOrCreateProjectExtension(project)
  if (Files.isDirectory(pathUtilJarPath)) {
    val outPath = pathUtilJarPath.parent.parent
    jpsJavaProjectExtension.outputUrl = outPath.toString()
  }
  else {
    println("Running from jars, would not change JpsJavaExtensionService.outputUrl, current is '${jpsJavaProjectExtension.outputUrl}'")
  }
  return project
}
