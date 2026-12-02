package com.intellij.ide.starter.buildTool

import com.intellij.ide.starter.ide.IDETestContext
import com.intellij.ide.starter.process.findAndKillProcessesByName
import com.intellij.ide.starter.runner.events.IdeAfterLaunchEvent
import com.intellij.ide.starter.utils.FileSystem.deleteRecursivelyQuietly
import com.intellij.ide.starter.utils.HttpClient
import com.intellij.ide.starter.utils.editXmlConfig
import com.intellij.ide.starter.utils.orCreateChildElement
import com.intellij.ide.starter.utils.orCreateComponentOption
import com.intellij.openapi.diagnostic.LogLevel
import com.intellij.tools.ide.performanceTesting.commands.dto.MavenArchetypeInfo
import com.intellij.tools.ide.starter.bus.EventsBus
import com.intellij.tools.ide.util.common.logOutput
import com.intellij.util.io.delete
import org.jetbrains.jps.model.serialization.JpsMavenSettings.getMavenRepositoryPath
import java.nio.file.Path
import kotlin.io.path.bufferedReader
import kotlin.io.path.bufferedWriter
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.div
import kotlin.io.path.fileSize
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.walk
import kotlin.time.Duration.Companion.minutes

open class MavenBuildTool(testContext: IDETestContext) : BuildTool(BuildToolType.MAVEN, testContext) {
  companion object {
    /**
     * ~/.m2
     */
    val MAVEN_M2_REPO_PATH: Path
      get() = Path.of(getMavenRepositoryPath())

    private const val MAVEN_DAEMON_NAME = "MavenServerIndexerMain"
    private suspend fun destroyMavenIndexerProcessIfExists() {
      findAndKillProcessesByName(MAVEN_DAEMON_NAME)
    }
  }

  init {
    EventsBus.subscribe(GradleBuildTool::class.java, 1.minutes) { event: IdeAfterLaunchEvent ->
      if (event.runContext.testContext === testContext) {
        destroyMavenIndexerProcessIfExists()
      }
    }
  }

  private val temporaryMavenM3CachePath: Path
    get() = testContext.paths.tempDir.resolve(".m3")

  val temporaryMavenM3UserSettingsPath: Path
    get() = temporaryMavenM3CachePath.resolve("settings.xml")

  val temporaryMavenM3RepoPath: Path
    get() = temporaryMavenM3CachePath.resolve("repository")


  fun useNewMavenLocalRepository(): MavenBuildTool {
    temporaryMavenM3RepoPath.createDirectories()
    testContext.applyVMOptionsPatch { addSystemProperty("maven.repo.local", temporaryMavenM3RepoPath.toString()) }
    return this
  }

  /**
   * Turns off the download of library sources after a Maven sync.
   * The download can run longer than the wait for the indicators, and each new sources jar starts a scan in dumb mode.
   * The setting goes into `.idea/workspace.xml`, so call this before the IDE starts.
   * The other content of `workspace.xml` stays, and a file that does not exist is created.
   */
  fun disableSourcesDownload(): MavenBuildTool {
    // the workspace config of a project can grow large, so the result does not go to the log
    editXmlConfig(testContext.resolvedProjectHome / ".idea" / "workspace.xml", "project", logContent = false) {
      it.orCreateComponentOption("MavenImportPreferences", "importingSettings", "MavenImportingSettings")
        .orCreateChildElement("option", "downloadSourcesAutomatically")
        .setAttribute("value", "false")
    }
    logOutput("Maven download of library sources is disabled in ${testContext.resolvedProjectHome}")
    return this
  }

  fun removeMavenConfigFiles(): MavenBuildTool {
    logOutput("Removing Maven config files in ${testContext.resolvedProjectHome} ...")
    for (file in testContext.resolvedProjectHome.walk()) {
      if (file.isRegularFile() && file.name == "pom.xml") {
        file.delete()
        logOutput("File ${file} is deleted")
      }
    }

    return this
  }

  /**
   * Deletes the projects trees that the IDE saves in `MavenProjectsManager.getProjectsTreesDir()`.
   * [IDETestContext.wipeProjectsDir] keeps them, because they are outside the `projects` directory.
   */
  fun removeProjectsTrees(): MavenBuildTool {
    val projectsTreesDir = testContext.paths.systemDir.resolve("Maven").resolve("Projects")
    logOutput("Removing Maven projects trees in $projectsTreesDir ...")
    projectsTreesDir.deleteRecursivelyQuietly()
    return this
  }

  fun setLogLevel(logLevel: LogLevel) {
    testContext.applyVMOptionsPatch {
      configureLoggers(logLevel, "org.jetbrains.idea.maven")
    }
  }

  fun setPropertyInPomXml(
    propertyName: String,
    propertyValue: String,
    modulePath: Path = testContext.resolvedProjectHome,
  ): MavenBuildTool {
    val pomXml = modulePath.resolve("pom.xml")
    val propertiesTag = "<properties>"
    val closePropertiesTag = "</properties>"
    val newProperty = "<$propertyName>$propertyValue</$propertyName>"
    val text = pomXml.bufferedReader().use { it.readText() }
      .run {
        if (contains(propertiesTag)) {
          if (contains(propertyName)) {
            replace("(?<=<$propertyName>)(.*)(?=</$propertyName>)".toRegex(), propertyValue)
          }
          else {
            replace(propertiesTag, "$propertiesTag\n$newProperty")
          }
        }
        else {
          val closeModelVersionTag = "</modelVersion>"
          replace(closeModelVersionTag, "$closeModelVersionTag\n$propertiesTag\n$newProperty$closePropertiesTag")
        }
      }
    pomXml.bufferedWriter().use { it.write(text) }
    return this
  }

  fun downloadArtifactFromMavenCentral(data: MavenArchetypeInfo, repoPath: Path) {
    for (extension in listOf("pom", "jar")) {
      val fileName = "${data.artefactId}-${data.version}.$extension"
      val filePath = "${data.groupId.replace('.', '/')}/${data.artefactId}/${data.version}"
      val file = repoPath.resolve(filePath).resolve(fileName)
      val url = "https://cache-redirector.jetbrains.com/maven-central/$filePath/$fileName"
      check(HttpClient.downloadIfMissing(url, file) && file.isRegularFile() && file.fileSize() > 0) {
        "Failed to download $url to $file"
      }
    }
  }
}