// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet")

package org.jetbrains.intellij.build.impl.sbom

import com.intellij.openapi.util.SystemInfoRt
import com.intellij.platform.buildScripts.concurrency.Joiner
import com.intellij.platform.buildScripts.concurrency.taskScope
import com.intellij.platform.buildScripts.licenses.LibraryLicense
import com.intellij.platform.buildScripts.licenses.LibraryUpstream
import com.intellij.platform.buildScripts.licenses.SoftwareBillOfMaterials
import com.intellij.platform.buildScripts.licenses.SoftwareBillOfMaterials.Companion.Suppliers
import com.intellij.platform.buildScripts.licenses.SoftwareBillOfMaterials.Options
import com.intellij.util.io.DigestUtil.sha1Hex
import com.intellij.util.io.sha256Hex
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import kotlinx.coroutines.CancellationException
import org.apache.maven.model.Model
import org.apache.maven.model.io.xpp3.MavenXpp3Reader
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildHttpSession
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.LibcImpl
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.dependencies.BuildDependenciesDownloader.HttpStatusException
import org.jetbrains.intellij.build.downloadAsText
import org.jetbrains.intellij.build.getLibraryFileName
import org.jetbrains.intellij.build.impl.BundledRuntime
import org.jetbrains.intellij.build.impl.Checksums
import org.jetbrains.intellij.build.impl.DistributionForOsTaskResult
import org.jetbrains.intellij.build.impl.Docker
import org.jetbrains.intellij.build.impl.getOsAndArchSpecificDistDirectory
import org.jetbrains.intellij.build.impl.maven.MavenCoordinates
import org.jetbrains.intellij.build.impl.projectStructureMapping.DistributionFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.LibraryFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ModuleLibraryFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ProjectLibraryEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.getIncludedModules
import org.jetbrains.intellij.build.impl.sharedLazy
import org.jetbrains.intellij.build.impl.supportedAndRequestedDistributions
import org.jetbrains.intellij.build.io.ZipEntryProcessorResult
import org.jetbrains.intellij.build.io.readZipFile
import org.jetbrains.intellij.build.io.runProcess
import org.jetbrains.intellij.build.mapConcurrent
import org.jetbrains.intellij.build.retryWithExponentialBackOff
import org.jetbrains.jps.model.jarRepository.JpsRemoteRepositoryService
import org.jetbrains.jps.model.java.JpsJavaClasspathKind
import org.jetbrains.jps.model.java.JpsJavaExtensionService
import org.jetbrains.jps.model.library.JpsLibrary
import org.jetbrains.jps.model.library.JpsMavenRepositoryLibraryDescriptor
import org.jetbrains.jps.model.library.JpsRepositoryLibraryType
import org.jetbrains.jps.util.JpsPathUtil
import org.jsoup.Jsoup
import org.spdx.jacksonstore.MultiFormatStore
import org.spdx.library.ModelCopyManager
import org.spdx.library.SpdxConstants
import org.spdx.library.Version
import org.spdx.library.model.Checksum
import org.spdx.library.model.ExternalRef
import org.spdx.library.model.ExternalSpdxElement
import org.spdx.library.model.ModelObject
import org.spdx.library.model.ReferenceType
import org.spdx.library.model.SpdxDocument
import org.spdx.library.model.SpdxElement
import org.spdx.library.model.SpdxFile
import org.spdx.library.model.SpdxModelFactory
import org.spdx.library.model.SpdxPackage
import org.spdx.library.model.SpdxPackage.SpdxPackageBuilder
import org.spdx.library.model.enumerations.ChecksumAlgorithm
import org.spdx.library.model.enumerations.ReferenceCategory
import org.spdx.library.model.enumerations.RelationshipType
import org.spdx.library.model.license.AnyLicenseInfo
import org.spdx.library.model.license.ExtractedLicenseInfo
import org.spdx.library.model.license.InvalidLicenseStringException
import org.spdx.library.model.license.LicenseInfoFactory
import org.spdx.library.model.license.SpdxNoAssertionLicense
import org.spdx.storage.IModelStore.IdType
import org.spdx.storage.ISerializableModelStore
import org.spdx.storage.simple.InMemSpdxStore
import java.io.Reader
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Date
import java.util.Properties
import java.util.concurrent.TimeUnit
import kotlin.io.path.bufferedReader
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.outputStream

@ApiStatus.Internal
class SoftwareBillOfMaterialsImpl(
  private val context: BuildContext,
  private val distributions: List<DistributionForOsTaskResult>,
  private val distributionFiles: List<DistributionFileEntry>,
  private val runtimeArchiveChecksums: Map<String, RuntimeArchiveChecksums> = emptyMap(),
  private val precomputedJarChecksums: Map<String, JarChecksums> = emptyMap(),
) : SoftwareBillOfMaterials {
  /** Precomputed checksums of a bundled JBR archive supplied by Bazel so SBOM generation does not download the archive again. */
  @ApiStatus.Internal
  class RuntimeArchiveChecksums(
    @JvmField val archiveName: String,
    @JvmField val sha256sum: String,
    @JvmField val sha1sum: String,
  )

  /** Precomputed SHA-256 and SHA-1 checksums of a distribution jar supplied by Bazel so SBOM generation needs no `.dist` copy. */
  @ApiStatus.Internal
  class JarChecksums(
    @JvmField val sha256sum: String,
    @JvmField val sha1sum: String,
  )

  private companion object {
    /**
     * Cannot be enabled by default because the Maven resolver doesn't resolve pom.xml reproducibly, see IJI-1882.
     * It may resolve nothing, hence no metadata like a supplier value, hence sporadic failures of [checkNtiaConformance].
     *
     * Also, the full verification is required, see IJI-2119.
     */
    val STRICT_MODE: Boolean = System.getProperty("intellij.build.sbom.strictMode", "false").toBoolean()
  }

  private val specVersion: String = Version.TWO_POINT_THREE_VERSION

  private val creator: String
    get() = context.productProperties.sbomOptions.creator ?: error("Creator isn't specified")

  private val version: String
    get() = "${context.applicationInfo.productCode}-${context.buildNumber}"

  private val baseDownloadUrl: String?
    get() = context.productProperties.baseDownloadUrl?.removeSuffix("/")

  private val documentNamespace: String?
    get() = context.productProperties.sbomOptions.documentNamespace ?: baseDownloadUrl

  private val license: Options.DistributionLicense by lazy {
    when (val license = context.productProperties.sbomOptions.license) {
      null -> throw IllegalArgumentException("Distribution license isn't specified")
      Options.DistributionLicense.JETBRAINS -> jetBrainsOwnLicense
      else -> license
    }
  }

  /**
   * See https://github.com/JetBrains/intellij-community/blob/master/platform/platform-impl/src/com/intellij/ide/gdpr/EndUserAgreement.java
   */
  private val jetBrainsOwnLicense: Options.DistributionLicense by lazy {
    val eula = context.paths.communityHomeDir
      .resolve("platform/platform-resources/src")
      .resolve(
        when {
          context.applicationInfo.isEAP -> "euaEap.html"
          else -> "eua.html"
        }
      )
    check(Files.exists(eula)) {
      "$eula is missing"
    }
    val currentYear = Instant.ofEpochSecond(context.options.buildDateInSeconds)
      .let { ZonedDateTime.ofInstant(it, ZoneOffset.UTC) }
      .year
    @Suppress("HardCodedStringLiteral")
    Options.DistributionLicense(
      name = "JetBrains User Agreement",
      text = Jsoup.parse(Files.readString(eula)).text(),
      url = "https://www.jetbrains.com/legal/docs/toolbox/user/",
      copyrightText = "Copyright 2000-$currentYear ${Suppliers.JETBRAINS} and contributors",
    )
  }

  private val repositories by lazy {
    JpsRemoteRepositoryService.getInstance()
      .getOrCreateRemoteRepositoriesConfiguration(context.project)
      .repositories
  }

  private fun getFiles(distributionForOsTaskResult: DistributionForOsTaskResult): List<Path> {
    return distributionForOsTaskResult.builder.distributionFilesBuilt(distributionForOsTaskResult.arch)
  }

  private fun spdxDocument(name: String): SpdxDocument {
    val uri = "$documentNamespace/$specVersion/$name.spdx"
    val modelStore = MultiFormatStore(InMemSpdxStore(), MultiFormatStore.Format.JSON_PRETTY)
    val document = SpdxModelFactory.createSpdxDocument(modelStore, uri, ModelCopyManager())
    val creationDate = Date(TimeUnit.SECONDS.toMillis(context.options.buildDateInSeconds))
    document.creationInfo = document.createCreationInfo(
      listOf(creator),
      SimpleDateFormat(SpdxConstants.SPDX_DATE_FORMAT).format(creationDate)
    )
    document.specVersion = specVersion
    document.dataLicense = parseLicense(document, SpdxConstants.SPDX_DATA_LICENSE_ID)
    document.setName(name)
    document.setComment(
      "This document represents the ongoing effort in providing the complete SBOM for IntelliJ-based IDEs. " +
      "At the moment, it should be considered a work in progress. " +
      "The content may lack important details and therefore should not be used to draw any conclusions from it."
    )
    return document
  }

  private val SpdxDocument.outputFile: Path
    get() = context.paths.artifactDir.resolve("${name.get()}.spdx.json")

  private fun SpdxDocument.write() {
    outputFile.outputStream().use {
      (modelStore as ISerializableModelStore).serialize(documentUri, it)
    }
  }

  override fun generate() {
    val skipReason = when {
      !context.shouldBuildDistributions() -> "No distribution was built"
      documentNamespace == null -> "Document namespace isn't specified"
      context.productProperties.sbomOptions.creator == null -> "Document creator isn't specified"
      context.productProperties.sbomOptions.license == null -> "Distribution license isn't specified"
      else -> null
    }
    if (skipReason != null) {
      Span.current().addEvent("$skipReason, skipping")
      return
    }

    check(distributionFiles.any()) {
      "No distribution was built"
    }
    val documents = if (distributions.any { getFiles(it).any() }) {
      generateFromDistributions()
    }
    else {
      generateFromContentReport()
    }
    check(documents.any()) {
      "No SBOM documents were generated"
    }
    for (doc in documents) {
      Span.current().addEvent("SBOM document generated", Attributes.of(AttributeKey.stringKey("file"), doc.toString()))
      context.notifyArtifactBuilt(doc)
    }
    checkNtiaConformance(documents, context)
  }

  private fun generateFromDistributions(): List<Path> {
    return distributions.associateWith { distribution ->
      getFiles(distribution).mapConcurrent { file ->
        Checksums.compute(file)
      }
    }.flatMap { (distribution, filesWithChecksums) ->
      filesWithChecksums.map {
        val document = spdxDocument(it.path.name)
        val rootPackage = spdxPackageForFile(document, it.path.name, sha256sum = it.sha256sum, sha1sum = it.sha1sum) {
          setVersionInfo(version)
            .setDownloadLocation(baseDownloadUrl?.let { url ->
              "$url/${it.path.name}"
            } ?: SpdxConstants.NOASSERTION_VALUE)
        }
        document.documentDescribes.add(rootPackage)
        val runtimePackage = if (distribution.builder.isRuntimeBundled(it.path)) {
          document.runtimePackage(distribution.builder.targetOs, distribution.arch, libc = distribution.libc)
        }
        else {
          null
        }
        generate(
          document = document,
          rootPackage = rootPackage,
          runtimePackage = runtimePackage,
          distributionDir = distribution.outDir
        )
      }
    }
  }

  /**
   * Used until external document reference for Runtime is supplied,
   * then should be replaced with [addRuntimeDocumentRef]
   */
  private fun SpdxDocument.runtimePackage(os: OsFamily, arch: JvmArchitecture, libc: LibcImpl): SpdxPackage {
    val checksums = resolveRuntimeArchiveChecksums(
      bundledRuntime = context.bundledRuntime,
      os = os,
      arch = arch,
      libc = libc,
      precomputed = runtimeArchiveChecksums,
    )
    val version = context.bundledRuntime.build
    val runtimeArchivePackage = spdxPackageForFile(
      this,
      name = checksums.archiveName,
      sha256sum = checksums.sha256sum,
      sha1sum = checksums.sha1sum
    ) {
      setVersionInfo(version)
      setDownloadLocation(context.bundledRuntime.downloadUrlFor(os = os, arch = arch, libc = libc))
    }
    claimContainedFiles(spdxPackage = runtimeArchivePackage, document = this, license = license)
    /**
     * See [BundledRuntime.extract]
     */
    val extractedRuntimePackage = spdxPackage(this, name = "./jbr/**") {
      setVersionInfo(version)
      setDownloadLocation(SpdxConstants.NOASSERTION_VALUE)
    }
    claimOwnership(spdxPackage = extractedRuntimePackage, document = this, license = license)
    extractedRuntimePackage.relatesTo(runtimeArchivePackage, RelationshipType.EXPANDED_FROM_ARCHIVE)
    addRuntimeUpstreams(runtimeArchivePackage, os, arch)
    validate(runtimeArchivePackage)
    return extractedRuntimePackage
  }

  private fun SpdxDocument.addRuntimeUpstreams(runtimeArchivePackage: SpdxPackage, os: OsFamily, arch: JvmArchitecture) {
    val cefVersion = context.dependenciesProperties["cef.version"]

    @Suppress("SpellCheckingInspection")
    val cefSuffix = when (os) {
      OsFamily.LINUX -> when (arch) {
        JvmArchitecture.aarch64 -> "linuxarm64"
        JvmArchitecture.x64 -> "linux64"
      }
      OsFamily.MACOS -> when (arch) {
        JvmArchitecture.aarch64 -> "macosarm64"
        JvmArchitecture.x64 -> "macosx64"
      }
      OsFamily.WINDOWS -> when (arch) {
        JvmArchitecture.aarch64 -> "windowsarm64"
        JvmArchitecture.x64 -> "windows64"
      }
      OsFamily.OHOS -> error("An OHOS distribution has no bundled runtime")
    }
    val cefArchive = "cef_binary_${cefVersion}_$cefSuffix.tar.bz2"
    val cefPackage = spdxPackage(this, name = cefArchive) {
      setVersionInfo(cefVersion)
      setSupplier("Organization: The Chromium Embedded Framework Authors")
      setDownloadLocation("https://cef-builds.spotifycdn.com/$cefArchive")
    }
    val jcefUpstream = spdxPackage(this, "Java Chromium Embedded Framework") {
      val revision = context.dependenciesProperties["jcef.commit"]
      setVersionInfo(revision)
      setSourceInfo("Revision $revision of https://github.com/chromiumembedded/java-cef")
      setSupplier("Organization: The Chromium Embedded Framework Authors")
      setDownloadLocation(SpdxConstants.NOASSERTION_VALUE)
    }
    val openJdkUpstream = spdxPackage(this, "OpenJDK") {
      val tag = context.dependenciesProperties["openjdk.tag"]
      setVersionInfo(tag)
      setSourceInfo("Tag $tag of https://github.com/openjdk/jdk17u")
      setSupplier("Organization: Oracle Corporation and/or its affiliates")
      setDownloadLocation(SpdxConstants.NOASSERTION_VALUE)
    }
    runtimeArchivePackage.relatesTo(cefPackage, RelationshipType.DEPENDS_ON, "repacked from")
    runtimeArchivePackage.relatesTo(openJdkUpstream, RelationshipType.VARIANT_OF)
    runtimeArchivePackage.relatesTo(jcefUpstream, RelationshipType.VARIANT_OF)
  }

  /**
   * @param runtimeDocumentId expected format: https://github.com/JetBrains/JetBrainsRuntime/[specVersion]/${[BundledRuntime.prefix] + [BundledRuntime.build]}.spdx
   * @param runtimeRootPackageId expected format: ${[SpdxConstants.SPDX_ELEMENT_REF_PRENUM] + [InMemSpdxStore.GENERATED] + 0}
   */
  @Suppress("unused")
  private fun SpdxDocument.addRuntimeDocumentRef(
    rootPackage: SpdxPackage,
    runtimeDocumentId: String,
    runtimeDocumentChecksum: Checksum,
    runtimeRootPackageId: String,
  ) {
    val runtimeRef = createExternalDocumentRef(
      modelStore.getNextId(IdType.DocumentRef, documentUri),
      runtimeDocumentId, runtimeDocumentChecksum
    )
    externalDocumentRefs.add(runtimeRef)
    val runtimePackage = ExternalSpdxElement(modelStore, documentUri, "${runtimeRef.id}:$runtimeRootPackageId", copyManager, true)
    validate(runtimePackage)
    rootPackage.relatesTo(runtimePackage, RelationshipType.CONTAINS)
  }

  /**
   * [org.jetbrains.intellij.build.BuildOptions.OS_SPECIFIC_DISTRIBUTIONS_STEP] step is skipped,
   * but documents with every distribution content specified will be built anyway.
   */
  private fun generateFromContentReport(): List<Path> {
    return supportedAndRequestedDistributions(context)
      .filter { (os, arch) -> context.shouldBuildDistributionForOS(os, arch) }
      .map { (os, arch, libc) ->
        val distributionDir = getOsAndArchSpecificDistDirectory(osFamily = os, arch = arch, libc = libc, context = context)
        val name = context.productProperties.getBaseArtifactName(context) + "-${distributionDir.name}"
        val document = spdxDocument(name)
        val rootPackage = spdxPackage(document, name) {
          setVersionInfo(version)
            .setDownloadLocation(SpdxConstants.NOASSERTION_VALUE)
            .setSupplier(creator)
        }
        document.documentDescribes.add(rootPackage)
        generate(
          document = document,
          rootPackage = rootPackage,
          // an OHOS distribution has no bundled runtime
          runtimePackage = if (os == OsFamily.OHOS) null else document.runtimePackage(os, arch, libc),
          distributionDir = distributionDir,
          // distributions weren't built
          claimContainedFiles = false,
        )
      }
  }

  private fun generate(
    document: SpdxDocument,
    rootPackage: SpdxPackage,
    runtimePackage: SpdxPackage?,
    distributionDir: Path,
    claimContainedFiles: Boolean = true,
  ): Path {
    val filePackages = generatePackagesForDistributionFiles(document, distributionDir)
    if (claimContainedFiles) {
      val containedPackages = filePackages.values
        .asSequence()
        .plus(runtimePackage)
        .filterNotNull()
        .toList()
      for (spdxPackage in containedPackages) {
        rootPackage.relatesTo(spdxPackage, RelationshipType.CONTAINS)
      }
      claimContainedFiles(
        spdxPackage = rootPackage,
        files = rootPackage.files.asSequence()
          .plus(containedPackages.asSequence().flatMap { it.files })
          .toList(),
        document = document,
        license = license,
      )
    }

    val mavenLibraries = getMavenLibraries()
    if (STRICT_MODE) {
      checkCopyrightTextForLibraries(mavenLibraries)
    }
    val libraryPackages = mavenLibraries.mapNotNull { lib ->
      val libraryPackage = spdxPackage(document, lib)
      val filePackage = filePackages[lib.entry.path] ?: return@mapNotNull null
      filePackage.relatesTo(libraryPackage, RelationshipType.DEPENDS_ON, "repacked from")
      libraryPackage
    }
    val duplicates = libraryPackages.asSequence().filter {
      it.externalRefs.any()
    }.groupBy {
      checkNotNull(it.externalRefs.singleOrNull()?.referenceLocator) {
        "Single external reference is expected for ${it.name.get()} but got " +
        it.externalRefs.joinToString(separator = "\n")
      }
    }.filterValues { it.count() > 1 }
    check(duplicates.isEmpty()) {
      duplicates.entries.joinToString(separator = "\n") { (refLocator, packages) ->
        packages.joinToString(prefix = "Duplicated library locator $refLocator\n\t", separator = "\n\t") {
          it.name.get()
        }
      }
    }
    document.write()
    validate(document)
    return document.outputFile
  }

  private val distributionFilesChecksums = sharedLazy(context.lifetime, "distribution files checksums") {
    distributionFiles.asSequence()
      .filterIsInstance<LibraryFileEntry>()
      .map { it.path }.distinct()
      // non-bundled plugins, for example
      .filterNot { it.startsWith(context.paths.tempDir) }
      .toList()
      .mapConcurrent {
        Checksums.compute(it)
      }
  }

  private fun generatePackagesForDistributionFiles(document: SpdxDocument, distributionDir: Path): Map<Path, SpdxPackage?> {
    return resolveDistributionFileChecksums(
      distributionFiles = distributionFiles,
      distributionDir = distributionDir,
      distAllDir = context.paths.distAllDir,
      tempDir = context.paths.tempDir,
      precomputedJarChecksums = precomputedJarChecksums,
      computeFromDisk = distributionFilesChecksums::get,
    ).associate { (path, resolved) ->
      if (resolved == null) {
        return@associate path to null
      }
      val filePackage = spdxPackageForFile(document, "./${resolved.relativePath}", sha256sum = resolved.sha256sum, sha1sum = resolved.sha1sum) {
        setVersionInfo(version)
          .setDownloadLocation(SpdxConstants.NOASSERTION_VALUE)
      }
      claimContainedFiles(spdxPackage = filePackage, document = document, license = license)
      validate(filePackage)
      path to filePackage
    }
  }

  private fun SpdxPackage.relatesTo(other: SpdxElement, type: RelationshipType, comment: String? = null) {
    val relationship = createRelationship(other, type, comment)
    addRelationship(relationship)
  }

  private fun getMavenLibraries(): List<MavenLibrary> {
    val usedModulesNames = getIncludedModules(distributionFiles.asSequence()).toHashSet()
    val usedModules = context.project.modules.filterTo(LinkedHashSet()) {
      usedModulesNames.contains(it.name)
    }
    val librariesBundledInDistributions = distributionFiles.asSequence()
      .filterIsInstance<LibraryFileEntry>()
      .associateBy {
        when (it) {
          is ProjectLibraryEntry -> it.data.libraryName
          is ModuleLibraryFileEntry -> it.libraryName
        }
      }
    return usedModules.asSequence().flatMap { module ->
      JpsJavaExtensionService.dependencies(module)
        .includedIn(JpsJavaClasspathKind.PRODUCTION_RUNTIME)
        .libraries.asSequence()
    }.distinctBy {
      it.mavenDescriptor?.mavenId ?: it.name
    }.toList().mapConcurrent { library ->
      val libraryName = getLibraryFileName(library)
      val libraryEntry = librariesBundledInDistributions.get(libraryName)
      val libraryFile = libraryEntry?.libraryFile ?: return@mapConcurrent null
      val libraryLicense = context.productProperties.allLibraryLicenses.firstOrNull {
        it.getLibraryNames().contains(libraryName)
      } ?: return@mapConcurrent null
      val mavenDescriptor = library.mavenDescriptor
      if (mavenDescriptor != null) {
        mavenLibrary(mavenDescriptor = mavenDescriptor, libraryFile = libraryFile, libraryEntry = libraryEntry, libraryLicense = libraryLicense)
      }
      else {
        MavenLibrary(
          path = libraryFile,
          library = libraryLicense,
          entry = libraryEntry,
          sha256Checksum = sha256Hex(libraryFile),
        ).takeIf { it.coordinates != null }
      }
    }.mapNotNull { it }
  }

  private val JpsLibrary.mavenDescriptor: JpsMavenRepositoryLibraryDescriptor?
    get() = asTyped(JpsRepositoryLibraryType.INSTANCE)?.properties?.data

  private fun mavenLibrary(
    mavenDescriptor: JpsMavenRepositoryLibraryDescriptor,
    libraryFile: Path,
    libraryEntry: LibraryFileEntry,
    libraryLicense: LibraryLicense,
  ): MavenLibrary {
    val coordinates = MavenCoordinates(mavenDescriptor.groupId, mavenDescriptor.artifactId, mavenDescriptor.version)
    val repositoryUrl = if (mavenDescriptor.jarRepositoryId != null) {
      repositories
        .firstOrNull { it.id == mavenDescriptor.jarRepositoryId }
        ?.let { translateRepositoryUrl(it.url) }
        ?.removeSuffix("/")
      ?: error("Unknown jar repository ID: ${mavenDescriptor.jarRepositoryId}")
    }
    else null
    val libraryName = coordinates.getFileName(packaging = mavenDescriptor.packaging)
    val checksums = mavenDescriptor.artifactsVerification.filter {
      Path.of(JpsPathUtil.urlToOsPath(it.url)).name == libraryName
    }
    check(checksums.count() == 1) {
      "Missing checksum for $coordinates: ${checksums.map { it.url }}"
    }
    val pomName = coordinates.getFileName(packaging = "pom")
    return MavenLibrary(
      path = libraryFile,
      coordinates = coordinates,
      repositoryUrl = repositoryUrl,
      downloadUrl = repositoryUrl?.let { "$it/${coordinates.directoryPath}/$libraryName" },
      pomUrl = repositoryUrl?.let { "$it/${coordinates.directoryPath}/$pomName" },
      sha256Checksum = checksums.single().sha256sum,
      library = libraryLicense,
      entry = libraryEntry,
    )
  }

  private class MetaInfo(jarFile: Path) {
    var coordinates: MavenCoordinates? = null
    var pomFile: String? = null
    var pomModel: Model? = null

    fun getReader(byteBuffer: ByteBuffer): Reader {
      val byteArray = ByteArray(byteBuffer.remaining())
      byteBuffer.get(byteArray)
      return byteArray.inputStream().bufferedReader()
    }

    init {
      // FIXME IJI-1882: this logic is not correct since multiple pom.xml and pom.properties may be present
      readZipFile(jarFile) { name, data ->
        when {
          !name.startsWith("META-INF/") -> {}
          name.endsWith("/pom.xml") -> getReader(data()).use {
            pomFile = "$jarFile!$name"
            pomModel = MavenXpp3Reader().read(it, false)
          }
          name.endsWith("/pom.properties") -> {
            val pom = Properties()
            getReader(data()).use(pom::load)
            coordinates = MavenCoordinates(
              groupId = pom.getProperty("groupId"),
              artifactId = pom.getProperty("artifactId"),
              version = pom.getProperty("version")
            )
          }
        }
        ZipEntryProcessorResult.CONTINUE
      }
    }
  }

  private fun MavenCoordinates.externalRef(document: SpdxDocument, repositoryUrl: String?): ExternalRef {
    val (refType, locator) = when (repositoryUrl) {
      "https://repo1.maven.org/maven2" -> "maven-central" to "$groupId:$artifactId:$version"
      else -> "purl" to "pkg:maven/$groupId/$artifactId@$version" + (repositoryUrl?.let { "?repository_url=$it" } ?: "")
    }
    return document.createExternalRef(
      ReferenceCategory.PACKAGE_MANAGER,
      ReferenceType(SpdxConstants.SPDX_LISTED_REFERENCE_TYPES_PREFIX + refType),
      locator, null
    )
  }

  private fun translateSupplier(supplier: String): String {
    return when (supplier) {
      "JetBrains" -> Suppliers.JETBRAINS
      "Google" -> Suppliers.GOOGLE
      else -> supplier
    }
  }

  // cache-redirector serves an upstream either under its own host (".../repo1.maven.org/maven2") or under an
  // alias (".../maven/ultimate-public"). Only the first names a host to point the SBOM at; an alias is itself the
  // public download URL.
  private fun translateRepositoryUrl(url: String): String {
    val path = url.removePrefix("https://cache-redirector.jetbrains.com/")
    return if (path != url && '.' in path.substringBefore('/')) "https://$path" else url
  }

  private inner class MavenLibrary(
    path: Path,
    coordinates: MavenCoordinates? = null,
    val repositoryUrl: String? = null,
    val downloadUrl: String? = null,
    val sha256Checksum: String,
    val library: LibraryLicense,
    val entry: LibraryFileEntry,
    val pomUrl: String? = null,
  ) {
    val metaInfo by lazy {
      MetaInfo(path)
    }

    val coordinates: MavenCoordinates? = coordinates ?: metaInfo.coordinates

    val standalonePomFile: Path =
      path.resolveSibling(path.nameWithoutExtension + ".pom")

    val pomModelSource: String? =
      standalonePomFile
        .takeIf { it.exists() }
        ?.toString() ?: metaInfo.pomFile

    val pomModel: Model? =
      standalonePomFile
        .takeIf { it.exists() }
        ?.bufferedReader()?.use {
          MavenXpp3Reader().read(it, false)
        } ?: metaInfo.pomModel

    val organizations = (pomModel?.organization?.name?.let { sequenceOf(it) }
                         ?: pomModel?.developers?.asSequence()?.mapNotNull { it.organization })
      ?.filter { it.isNotBlank() }
      ?.map { htmlContent ->
        @Suppress("HardCodedStringLiteral")
        Jsoup.parse(htmlContent).wholeText().takeIf { it.isNotBlank() } ?: htmlContent
      }?.distinct()
      ?.joinToString(transform = ::translateSupplier)
      ?.takeIf { it.isNotBlank() }
      ?.let { "Organization: $it" }

    val developers = pomModel?.developers?.asSequence()
      ?.mapNotNull {
        when {
          it.name?.isNotBlank() == true && it.email?.isNotBlank() == true -> "${translateSupplier(it.name)} <${it.email}>"
          it.name?.isNotBlank() == true -> translateSupplier(it.name)
          it.email?.isNotBlank() == true -> "<${it.email}>"
          else -> return@mapNotNull null
        }
      }?.distinct()
      ?.joinToString()
      ?.takeIf { it.isNotBlank() }
      ?.let { "Person: $it" }

    val supplier: String? by lazy {
      val supplierFromPom = organizations ?: developers
      check(!STRICT_MODE || supplierFromPom == null || library.supplier == null) {
        "Library '${library.name ?: library.libraryName}' ($coordinates): the explicitly specified supplier '${library.supplier}' is excessive " +
        "because the library already has the supplier '$supplierFromPom' specified in $pomModelSource"
      }
      supplierFromPom ?: library.supplier
    }

    val copyrightText: String? by lazy {
      check(!isSupplierJetBrains || library.copyrightText == null) {
        "Library '${library.name ?: library.libraryName}' ($coordinates): the explicitly specified copyrightText '${library.copyrightText}' is excessive " +
        "because the library is supplied by JetBrains and the copyrightText '${jetBrainsOwnLicense.copyrightText}' " +
        "will be used automatically"
      }
      val inferredCopyrightText = if (pomModel?.inceptionYear != null && supplier != null) {
        "Copyright (C) ${pomModel.inceptionYear} " + supplier
          ?.removePrefix("Organization: ")
          ?.removePrefix("Person: ")
      }
      else {
        null
      }
      check(!STRICT_MODE || inferredCopyrightText == null || library.copyrightText == null) {
        "Library '$coordinates': the explicitly specified copyrightText '${library.copyrightText}' is excessive " +
        "because the library already has the copyrightText '$inferredCopyrightText' inferred from $pomModelSource"
      }
      when {
        isSupplierJetBrains -> jetBrainsOwnLicense.copyrightText
        inferredCopyrightText != null -> inferredCopyrightText
        library.copyrightText != null -> library.copyrightText
        isSupplierApache -> "Copyright (C) ${Suppliers.APACHE}"
        else -> null
      }
    }

    fun checkCopyrightText(session: BuildHttpSession) {
      if (copyrightText != null) return
      var licenseUrl = library.licenseUrl ?: return
      if (licenseUrl.startsWith("https://github.com/") && !licenseUrl.contains("/raw/")) {
        licenseUrl = "https://raw.githubusercontent.com/" +
                     licenseUrl.removePrefix("https://github.com/")
                       .replace("blob/", "")
      }
      @Suppress("HardCodedStringLiteral")
      val licenseHtml = try {
        downloadAsText(licenseUrl, session)
      }
      catch (e: HttpStatusException) {
        if (e.statusCode !in 400..499) throw e
        error(
          "'copyrightText' for '$library' library is missing, please specify it. " +
          "Unable to suggest anything due to '${e.message}'"
        )
      }
      val candidates = Jsoup.parse(licenseHtml)
        .wholeText().lineSequence()
        .filter { it.contains("Copyright") }
        .map { it.trim() }
        .map { "'$it'" }
        .toList()
      error(
        buildString {
          append("'copyrightText' for '$library' library is missing, please specify it")
          if (candidates.any()) {
            append(
              candidates.joinToString(
                prefix = ". Suggested options:\n\t",
                separator = "\t\n"
              )
            )
          }
          else {
            append(". No suggested options.")
          }
        }
      )
    }

    val isSupplierJetBrains: Boolean by lazy {
      LibraryLicense.isJetBrainsOwnLibrary(library)
    }

    val isSupplierApache: Boolean by lazy {
      library.url?.startsWith("https://github.com/apache/") == true ||
      library.licenseUrl?.startsWith("https://github.com/apache/") == true
    }

    fun license(document: SpdxDocument): AnyLicenseInfo {
      return when {
        library.license == LibraryLicense.JETBRAINS_OWN -> getJetBrainsOwnLicense(document)
        library.licenseUrl == null || library.spdxIdentifier == null -> SpdxNoAssertionLicense()
        else -> parseLicense(document, checkNotNull(library.spdxIdentifier))
      }
    }
  }

  private fun getJetBrainsOwnLicense(document: SpdxDocument): AnyLicenseInfo {
    return extractedLicenseInfo(
      spdxDocument = document,
      name = jetBrainsOwnLicense.name,
      text = jetBrainsOwnLicense.text,
      url = jetBrainsOwnLicense.url,
    )
  }

  /**
   * @param id one of [SpdxConstants.LISTED_LICENSE_URL]
   */
  private fun parseLicense(spdxDocument: SpdxDocument, id: String): AnyLicenseInfo {
    return try {
      LicenseInfoFactory.parseSPDXLicenseString(id, spdxDocument.modelStore, spdxDocument.documentUri, spdxDocument.copyManager)
    }
    catch (e: InvalidLicenseStringException) {
      throw IllegalArgumentException(id).apply { addSuppressed(e) }
    }
  }

  private fun spdxPackage(document: SpdxDocument, library: MavenLibrary): SpdxPackage {
    val upstreamPackage = document.spdxPackageUpstream(library.library.forkedFrom)
    checkNotNull(library.coordinates) {
      "Missing coordinates for library ${library.library}"
    }
    val libPackage = spdxPackage(
      spdxDocument = document,
      name = "${library.coordinates.groupId}:${library.coordinates.artifactId}",
      licenseDeclared = library.license(document),
      copyrightText = library.copyrightText,
    ) {
      setVersionInfo(checkNotNull(library.coordinates.version) {
        "Missing version for ${library.coordinates}"
      })
      setDownloadLocation(library.downloadUrl ?: SpdxConstants.NOASSERTION_VALUE)
      setOrigin(spdxPackageBuilder = this, library = library, upstreamPackage = upstreamPackage)
      addChecksum(document.createChecksum(ChecksumAlgorithm.SHA256, library.sha256Checksum))
      addExternalRef(library.coordinates.externalRef(document, library.repositoryUrl))
    }
    if (upstreamPackage != null) {
      libPackage.relatesTo(upstreamPackage, RelationshipType.VARIANT_OF)
    }
    return libPackage
  }

  private fun SpdxDocument.spdxPackageUpstream(upstream: LibraryUpstream?): SpdxPackage? {
    if (upstream?.version == null || upstream.mavenRepositoryUrl == null) {
      return null
    }

    return spdxPackage(spdxDocument = this, name = "${upstream.groupId}:${upstream.artifactId}", copyrightText = upstream.license.copyrightText) {
      setVersionInfo(upstream.version)
      setSupplier(upstream.license.supplier ?: SpdxConstants.NOASSERTION_VALUE)
      val coordinates = MavenCoordinates(
        groupId = upstream.groupId,
        artifactId = upstream.artifactId,
        version = checkNotNull(upstream.version) {
          "Missing version for ${upstream.groupId}:${upstream.artifactId}"
        }
      )
      val repositoryUrl = checkNotNull(upstream.mavenRepositoryUrl) {
        "Missing Maven repository url for ${upstream.groupId}:${upstream.artifactId}"
      }.removeSuffix("/")
      val jarName = coordinates.getFileName(packaging = "jar")
      setDownloadLocation("$repositoryUrl/${coordinates.directoryPath}/$jarName")
      addExternalRef(coordinates.externalRef(this@spdxPackageUpstream, repositoryUrl))
    }
  }

  private fun setOrigin(spdxPackageBuilder: SpdxPackageBuilder, library: MavenLibrary, upstreamPackage: SpdxPackage?) {
    when {
      library.supplier != null -> spdxPackageBuilder.setSupplier(library.supplier)
      library.isSupplierJetBrains -> spdxPackageBuilder.setSupplier("Organization: ${Suppliers.JETBRAINS}")
      library.isSupplierApache -> spdxPackageBuilder.setSupplier("Organization: ${Suppliers.APACHE}")
      library.library.url?.startsWith("https://github.com/google/") == true ||
      library.library.licenseUrl?.startsWith("https://github.com/google/") == true -> {
        spdxPackageBuilder.setSupplier("Organization: ${Suppliers.GOOGLE}")
      }
      else -> {
        spdxPackageBuilder.setSupplier(SpdxConstants.NOASSERTION_VALUE)
        if (library.pomUrl != null) {
          spdxPackageBuilder.setSourceInfo("Supplier information is not available in ${library.pomUrl}")
        }
      }
    }
    val upstream = library.library.forkedFrom
    when {
      upstreamPackage != null -> spdxPackageBuilder.setOriginator(upstreamPackage.supplier.get())
      upstream?.revision != null && upstream.sourceCodeUrl != null -> {
        spdxPackageBuilder.setSourceInfo("Forked from a revision ${upstream.revision} of ${upstream.sourceCodeUrl}")
      }
      upstream?.sourceCodeUrl != null -> {
        spdxPackageBuilder.setSourceInfo("Forked from ${upstream.sourceCodeUrl}, exact revision is not available")
      }
    }
  }

  private fun spdxPackageForFile(
    spdxDocument: SpdxDocument,
    name: String,
    sha256sum: String, sha1sum: String,
    init: SpdxPackageBuilder.() -> Unit,
  ): SpdxPackage {
    return spdxPackage(spdxDocument, name) {
      addFile(
        spdxDocument.createSpdxFile(
          spdxDocument.modelStore.getNextId(IdType.SpdxId, spdxDocument.documentUri),
          name, SpdxNoAssertionLicense(), null, SpdxConstants.NONE_VALUE,
          spdxDocument.createChecksum(ChecksumAlgorithm.SHA1, sha1sum)
        ).addChecksum(spdxDocument.createChecksum(ChecksumAlgorithm.SHA256, sha256sum)).build()
      )
      init()
    }
  }

  private fun extractedLicenseInfo(spdxDocument: SpdxDocument, name: String, text: String, url: String?): ExtractedLicenseInfo {
    // must only contain letters, numbers, "." and "-" and must begin with "LicenseRef-"
    val licenseRefId = "LicenseRef-$name"
      .replace(' ', '-')
      .replace('/', '-')
      .replace('+', '-')
      .replace('_', '-')
    val licenseInfo = ExtractedLicenseInfo(
      spdxDocument.modelStore, spdxDocument.documentUri, licenseRefId,
      spdxDocument.copyManager, true
    )
    licenseInfo.extractedText = text
    if (url != null) licenseInfo.seeAlso.add(url)
    validate(licenseInfo)
    spdxDocument.addExtractedLicenseInfos(licenseInfo)
    return licenseInfo
  }

  private fun claimOwnership(
    spdxPackage: SpdxPackage,
    document: SpdxDocument,
    license: Options.DistributionLicense,
  ) {
    spdxPackage.setSupplier(creator)
    spdxPackage.copyrightText = license.copyrightText
    val licenseInfo = extractedLicenseInfo(
      spdxDocument = document,
      name = license.name,
      text = license.text,
      url = license.url
    )
    spdxPackage.licenseDeclared = licenseInfo
    spdxPackage.licenseConcluded = licenseInfo
  }

  private fun claimContainedFiles(
    spdxPackage: SpdxPackage,
    files: Collection<SpdxFile> = spdxPackage.files,
    document: SpdxDocument,
    license: Options.DistributionLicense,
  ) {
    claimOwnership(spdxPackage, document, license)
    val licenseInfo = spdxPackage.licenseConcluded
    for (file in files) {
      file.copyrightText = license.copyrightText
      file.licenseConcluded = licenseInfo
    }
    spdxPackage.setPackageVerificationCode(
      document.createPackageVerificationCode(
        packageVerificationCode(files),
        emptyList()
      )
    )
    spdxPackage.setFilesAnalyzed(true)
  }

  private fun validate(modelObject: ModelObject) {
    val errors = modelObject.verify()
    if (STRICT_MODE && errors.any()) {
      throw Exception("Cannot validate $modelObject").apply {
        errors.forEach { addSuppressed(Exception(it)) }
      }
    }
    else {
      errors.forEach {
        context.messages.warning("Cannot validate $modelObject: $it")
      }
    }
  }

  private fun spdxPackage(
    spdxDocument: SpdxDocument,
    name: String,
    licenseDeclared: AnyLicenseInfo = SpdxNoAssertionLicense(),
    copyrightText: String? = null,
    init: SpdxPackageBuilder.() -> Unit,
  ): SpdxPackage {
    return spdxDocument.createPackage(
      spdxDocument.modelStore.getNextId(IdType.SpdxId, spdxDocument.documentUri), name,
      SpdxNoAssertionLicense(spdxDocument.modelStore, spdxDocument.documentUri),
      copyrightText ?: SpdxConstants.NOASSERTION_VALUE,
      licenseDeclared
    ).setFilesAnalyzed(false).apply(init).build()
  }

  /**
   * See https://spdx.github.io/spdx-spec/v2.3/package-information/#79-package-verification-code-field
   */
  private fun packageVerificationCode(files: Collection<SpdxFile>): String {
    check(files.any())
    return files.asSequence()
      .map { it.sha1 }.sorted()
      .joinToString(separator = "")
      .let(::sha1Hex)
  }

  /**
   * See https://pypi.org/project/ntia-conformance-checker/
   */
  private fun checkNtiaConformance(documents: List<Path>, context: BuildContext) {
    if (!STRICT_MODE || !Docker.isAvailable || SystemInfoRt.isWindows) {
      return
    }

    val ntiaChecker = "ntia-checker"
    retryWithExponentialBackOff {
      // the free runner, because the retry takes a plain action and the `BuildContext` member still suspends
      runProcess(
        args = listOf("docker", "build", ".", "--tag", ntiaChecker),
        workingDir = context.paths.communityHomeDir.resolve("platform/build-scripts/resources/sbom/$ntiaChecker"),
        stdOutConsumer = context.messages::info,
        stdErrConsumer = context.messages::warning,
      )
    }
    taskScope(joiner = Joiner.awaitAllOrThrow()) {
      for (document in documents) {
        fork("NTIA conformance check for ${document.name}") {
          try {
            context.runProcess(
              args = listOf(
                "docker", "run", "--rm",
                "--volume=${document.parent}:${document.parent}:ro",
                ntiaChecker, "--file", "${document.toAbsolutePath()}", "--verbose"
              ),
              attachStdOutToException = true,
            )
          }
          catch (e: CancellationException) {
            throw e
          }
          catch (e: Exception) {
            context.messages.logErrorAndThrow(
              """
             Generated SBOM $document is not NTIA-conformant. 
             Please look for 'Components missing a supplier' in the suppressed exceptions and specify all missing suppliers.
             You may use https://package-search.jetbrains.com/ to search for them.
            """.trimIndent(), e
            )
          }
        }
      }
      join()
    }
  }

  private fun checkCopyrightTextForLibraries(mavenLibraries: List<MavenLibrary>) {
    val sortedLibraries = mavenLibraries.sortedBy {
      it.library.name ?: it.library.libraryName
    }
    val errors = sortedLibraries.slice(50..100).mapConcurrent {
      try {
        it.checkCopyrightText(context.httpSession)
        null
      }
      catch (e: IllegalStateException) {
        e.message
      }
    }.filterNotNull()
    if (errors.any()) {
      throw RuntimeException(
        errors.joinToString(
          prefix = "Some copyright texts for software bill of materials are missing:\n\n",
          separator = "\n\n"
        )
      )
    }
  }
}

internal fun resolveRuntimeArchiveChecksums(
  bundledRuntime: BundledRuntime,
  os: OsFamily,
  arch: JvmArchitecture,
  libc: LibcImpl,
  precomputed: Map<String, SoftwareBillOfMaterialsImpl.RuntimeArchiveChecksums>,
): SoftwareBillOfMaterialsImpl.RuntimeArchiveChecksums {
  val archiveName = bundledRuntime.archiveName(os = os, arch = arch, libc = libc)
  precomputed[archiveName]?.let { return it }
  val checksums = Checksums.compute(bundledRuntime.resolveArchive(os = os, arch = arch, libc = libc).file)
  return SoftwareBillOfMaterialsImpl.RuntimeArchiveChecksums(
    archiveName = archiveName,
    sha256sum = checksums.sha256sum,
    sha1sum = checksums.sha1sum,
  )
}

internal class ResolvedDistributionFileChecksum(
  @JvmField val relativePath: Path,
  @JvmField val sha256sum: String,
  @JvmField val sha1sum: String,
)

internal fun resolveDistributionFileChecksums(
  distributionFiles: List<DistributionFileEntry>,
  distributionDir: Path,
  distAllDir: Path,
  tempDir: Path,
  precomputedJarChecksums: Map<String, SoftwareBillOfMaterialsImpl.JarChecksums>,
  computeFromDisk: () -> List<Checksums>,
): List<Pair<Path, ResolvedDistributionFileChecksum?>> {
  if (precomputedJarChecksums.isNotEmpty()) {
    return distributionFiles.asSequence()
      .filterIsInstance<LibraryFileEntry>()
      .map { it.path }.distinct()
      .filterNot { it.startsWith(tempDir) }
      .map { path ->
        val filePath = when {
          path.startsWith(distributionDir) -> distributionDir.relativize(path)
          path.startsWith(distAllDir) -> distAllDir.relativize(path)
          else -> return@map path to null
        }
        val key = filePath.toString().replace('\\', '/')
        val checksums = checkNotNull(precomputedJarChecksums[key]) {
          "Missing precomputed jar checksum for '$key'"
        }
        path to ResolvedDistributionFileChecksum(relativePath = filePath, sha256sum = checksums.sha256sum, sha1sum = checksums.sha1sum)
      }
      .toList()
  }
  return computeFromDisk().map {
    val filePath = when {
      it.path.startsWith(distributionDir) -> distributionDir.relativize(it.path)
      it.path.startsWith(distAllDir) -> distAllDir.relativize(it.path)
      else -> return@map it.path to null
    }
    it.path to ResolvedDistributionFileChecksum(relativePath = filePath, sha256sum = it.sha256sum, sha1sum = it.sha1sum)
  }
}
