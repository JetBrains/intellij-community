// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl.maven

import org.apache.maven.model.io.xpp3.MavenXpp3Reader
import org.jetbrains.intellij.build.BuildContext
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.io.path.absolutePathString
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.name

/**
 * Publishes specified nightly versions of Intellij modules as a Maven artifacts using the output of [MavenArtifactsBuilder].
 *
 * <p>
 * Note: Requires `mvn` to be installed.
 * </p>
 */
class IntellijModulesPublication(
  private val context: BuildContext,
  private val options: Options,
) : AutoCloseable {
  private val mavenSettings: Path = mavenSettings()

  override fun close() {
    mavenSettings.deleteExisting()
  }

  constructor(context: BuildContext) : this(context = context, options = Options(version = context.options.buildNumber!!))

  class Options(
    val version: String,
    var modulesToPublish: List<String> = listProperty("intellij.modules.publication.list"),
    /**
     * Maven coordinates of extra pom-only artifacts to publish, as `"groupId:artifactId"` strings.
     * Version is taken from [version]. These artifacts are expected to be pre-built by
     * [MavenArtifactsBuilder.generateAggregatorPom] (or any compatible producer) and placed under
     * [outputDir] at the standard Maven repo layout.
     */
    var aggregatorPomsToPublish: List<String> = listProperty("intellij.modules.publication.aggregator.poms.list"),
    /**
     * Output of [MavenArtifactsBuilder]
     */
    var outputDir: Path = property("intellij.modules.publication.prebuilt.artifacts.dir")!!.let { Path.of(it).normalize() },
  ) {
    companion object {
      private fun property(property: String) = System.getProperty(property)

      private fun listProperty(propertyName: String): List<String> {
        return property(propertyName)?.splitToSequence(',')?.map { it.trim() }?.filter { !it.isEmpty() }?.toList() ?: emptyList()
      }
    }

    var uploadRetryCount: Int = 3
    var repositoryUser: String? = property("intellij.modules.publication.repository.user")
    /**
     * Read from the file `intellij.modules.publication.repository.credentialsFile` names, if set: a short-lived token, which
     * TeamCity does not mask, must not reach the build log as a system property.
     */
    var repositoryPassword: String? = property("intellij.modules.publication.repository.credentialsFile")?.let { Files.readString(Path.of(it)).trim() }
                                      ?: property("intellij.modules.publication.repository.password")

    /**
     * URL where the artifacts will be deployed
     */
    var repositoryUrl: String? = property("intellij.modules.publication.repository.url")

    /**
     * Base for url to check if an artifact was already published.
     * Check [artifactExists] for the details.
     */
    var checkArtifactExistsUrl: String = property("intellij.modules.publication.repository.existsUrl").trimEnd('/')
  }

  /**
   * Publishes the artifacts of [Options.modulesToPublish] with each artifact of [Options.outputDir] that their POM files name.
   * The POM files state what the build published, so this entry point does not read the dependencies of a module again.
   */
  fun publish() {
    val builder = MavenArtifactsBuilder(context)
    val artifacts = if (options.modulesToPublish == listOf("*")) {
      listMavenArtifacts(options.outputDir)
    }
    else {
      withArtifactDependencies(options.modulesToPublish.map { builder.generateMavenCoordinates(it, options.version) }, options.outputDir)
    }
    if (artifacts.isEmpty() && options.aggregatorPomsToPublish.isEmpty()) {
      context.messages.warning("Nothing to publish")
    }
    val deployedLibraries = LinkedHashSet<MavenCoordinates>()
    for (coordinates in artifacts) {
      if (deployedLibraries.add(coordinates)) {
        deployModuleArtifact(coordinates)
      }

      val squashedCoordinates = coordinates.copy(artifactId = "${coordinates.artifactId}-squashed")
      if (Files.exists(options.outputDir.resolve(squashedCoordinates.directoryPath)) && deployedLibraries.add(squashedCoordinates)) {
        deployModuleArtifact(squashedCoordinates)
      }
    }
    deployAggregatorPoms(deployedLibraries)
  }

  private fun deployAggregatorPoms(deployedLibraries: MutableSet<MavenCoordinates>) {
    for (entry in options.aggregatorPomsToPublish) {
      val parts = entry.split(':')
      require(parts.size == 2) {
        "Invalid aggregator pom coordinates '$entry' — expected 'groupId:artifactId'"
      }
      val coordinates = MavenCoordinates(groupId = parts[0], artifactId = parts[1], version = options.version)
      if (!deployedLibraries.add(coordinates)) continue
      val pom = options.outputDir
        .resolve(coordinates.directoryPath)
        .resolve(coordinates.getFileName(packaging = "pom"))
      if (!pom.exists()) {
        context.messages.warning("Aggregator pom $coordinates not found at $pom")
        continue
      }

      for (depCoordinates in withArtifactDependencies(listOf(coordinates), options.outputDir)) {
        if (depCoordinates != coordinates && deployedLibraries.add(depCoordinates)) {
          deployModuleArtifact(depCoordinates)
        }
      }

      deployFile(pom, coordinates, "", "-DpomFile=${pom.absolutePathString()}")
    }
  }

  private fun deployModuleArtifact(coordinates: MavenCoordinates) {
    val dir = options.outputDir.resolve(coordinates.directoryPath)
    val pom = dir.resolve(coordinates.getFileName(packaging = "pom"))
    val jar = dir.resolve(coordinates.getFileName(packaging = "jar"))
    val sources = dir.resolve(coordinates.getFileName("sources", "jar"))
    if (jar.exists()) {
      deployJar(jar, pom, coordinates)
    }
    else if (isPomOnlyArtifact(pom)) {
      deployFile(pom, coordinates, "", "-DpomFile=${pom.absolutePathString()}")
      return
    }
    else {
      context.messages.warning("$coordinates $jar is not found")
    }
    if (sources.exists()) {
      deploySources(sources, coordinates)
    }
    else {
      context.messages.warning("$coordinates $sources is not found")
    }
  }

  /**
   * A POM-only artifact has `packaging=pom` and no JAR, see [org.jetbrains.intellij.build.MavenArtifactsProperties.isPomOnlyArtifact].
   */
  private fun isPomOnlyArtifact(pom: Path): Boolean {
    if (!pom.exists()) {
      return false
    }
    val model = Files.newInputStream(pom).use { MavenXpp3Reader().read(it) }
    return model.packaging == MavenPackaging.POM.id
  }

  private fun deployJar(jar: Path, pom: Path, coordinates: MavenCoordinates) {
    deployFile(jar, coordinates, "", "-DpomFile=${pom.absolutePathString()}")
  }

  private fun deploySources(sources: Path, coordinates: MavenCoordinates) {
    deployFile(sources, coordinates, "sources",
               "-DgroupId=${coordinates.groupId}",
               "-DartifactId=${coordinates.artifactId}",
               "-Dversion=${coordinates.version}",
               "-Dpackaging=java-source",
               "-DgeneratePom=false"
    )
  }

  private fun deployFile(file: Path, coordinates: MavenCoordinates, classifier: String, vararg args: String) {
    if (artifactExists(coordinates, classifier, file.name.split('.').last())) {
      context.messages.info("Artifact $coordinates was already published.")
    }
    else {
      context.messages.info("Upload of ${file.name}")
      val process = ProcessBuilder(
        "mvn", "--settings", mavenSettings.absolutePathString(),
        "deploy:deploy-file",
        "-DrepositoryId=server-id",
        "-Dfile=${file.absolutePathString()}",
        "-Durl=${options.repositoryUrl}",
        "-DretryFailedDeploymentCount=${options.uploadRetryCount}",
        *args)
        .inheritIO()
        .start()
      val exitCode = process.waitFor()
      if (exitCode != 0) {
        context.messages.logErrorAndThrow("Upload of ${file.name} failed with exit code $exitCode")
      }
    }
  }

  private fun artifactExists(coordinates: MavenCoordinates, classifier: String, packaging: String): Boolean {
    val url = URL("${options.checkArtifactExistsUrl}/${coordinates.directoryPath}/${coordinates.getFileName(classifier, packaging)}")

    val connection = url.openConnection() as HttpURLConnection
    connection.requestMethod = "HEAD"
    connection.instanceFollowRedirects = true
    // a private repository answers 403 to an anonymous request
    val user = options.repositoryUser
    val password = options.repositoryPassword
    if (!user.isNullOrEmpty() && !password.isNullOrEmpty()) {
      connection.setRequestProperty("Authorization", "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray()))
    }

    val responseCode = connection.responseCode
    if (responseCode == 302) {
      // Redirect will not be performed in case of protocol change. E.g. http -> https.
      context.messages.warning("Redirect code was returned, but no redirect was performed. Please check url $url")
    }
    return responseCode == 200
  }

  private fun mavenSettings(): Path {
    var server = ""
    val password = options.repositoryPassword
    val user = options.repositoryUser
    if (password != null && user != null && !password.isEmpty() && !user.isEmpty()) {
      server = """<server>
        <id>server-id</id>
        <username>$user</username>
        <password>$password</password>
      </server>"""
    }

    val file = Files.createTempFile("settings", ".xml")
    Files.writeString(file, """
      <settings xmlns="https://maven.apache.org/SETTINGS/1.0.0"
       xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
       xsi:schemaLocation="https://maven.apache.org/SETTINGS/1.0.0
                    https://maven.apache.org/xsd/settings-1.0.0.xsd">
        <servers>
           $server
        </servers>
       </settings>
        """.trimIndent())
    return file
  }
}

/**
 * Returns [roots] with each artifact that their POM files name directly or through another POM file of [repository].
 * A dependency without a POM file in [repository] is a library, and its own repository has it. It fails for such a dependency
 * with the group and the version of this build, because no repository has it.
 */
internal fun withArtifactDependencies(roots: List<MavenCoordinates>, repository: Path): Set<MavenCoordinates> {
  val result = LinkedHashSet<MavenCoordinates>()
  val queue = ArrayDeque(roots)
  while (true) {
    val coordinates = queue.removeFirstOrNull() ?: return result
    // The upload reports a root without files.
    if (!result.add(coordinates) || !pomFile(coordinates, repository).exists()) {
      continue
    }
    val model = Files.newInputStream(pomFile(coordinates, repository)).use { MavenXpp3Reader().read(it) }
    for (dependency in model.dependencies) {
      val artifact = MavenCoordinates(groupId = dependency.groupId, artifactId = dependency.artifactId, version = dependency.version)
      if (pomFile(artifact, repository).exists()) {
        queue.add(artifact)
      }
      else {
        check(!artifact.groupId.startsWith(INTELLIJ_GROUP) || artifact.version != coordinates.version) {
          "$coordinates depends on $artifact, and $repository has no POM file of it"
        }
      }
    }
  }
}

/** The start of the group of each artifact of an IntelliJ module, see [MavenArtifactsBuilder.generateMavenCoordinates]. */
private const val INTELLIJ_GROUP = "com.jetbrains.intellij"

private fun pomFile(coordinates: MavenCoordinates, repository: Path): Path {
  return repository.resolve(coordinates.directoryPath).resolve(coordinates.getFileName(packaging = "pom"))
}

/** Returns each artifact of [repository], a directory in the layout of a Maven repository. */
internal fun listMavenArtifacts(repository: Path): Set<MavenCoordinates> {
  return Files.walk(repository).use { files ->
    files.filter { it.name.endsWith(".pom") }
      .sorted()
      .map { pomFile ->
        val version = pomFile.parent
        val artifact = version.parent
        val group = repository.relativize(artifact.parent).joinToString(".")
        MavenCoordinates(groupId = group, artifactId = artifact.name, version = version.name)
      }
      .toList()
      .toCollection(LinkedHashSet())
  }
}
