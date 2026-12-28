// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl.sbom

import com.intellij.openapi.util.io.NioFiles
import com.intellij.platform.buildScripts.licenses.SoftwareBillOfMaterials.Options.DistributionLicense
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.LibcImpl
import org.jetbrains.intellij.build.NativeBinaryDownloader
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.impl.DistributionForOsTaskResult
import org.jetbrains.intellij.build.impl.bazelDistPlatform
import org.jetbrains.intellij.build.mapConcurrent
import tools.jackson.jr.ob.JSON
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

/**
 * The files of one platform that the `sbom` tool reads.
 *
 * [libraryMetadata] is the output of the Bazel rule `library_metadata`. [content] is the layout of the runtime module
 * repository. [jarChecksums] is the table of `dist-installer jar-checksums`. [runtimeChecksums] is `archive-checksums.json`
 * of the bundled runtime. Without it, the tool reads the archive of the runtime.
 */
internal class SbomInputs(
  @JvmField val libraryMetadata: Path,
  @JvmField val content: Path,
  @JvmField val jarChecksums: Path,
  @JvmField val runtimeChecksums: Path?,
)

/**
 * Writes one SPDX document for each file that [distribution] built, or one document for a distribution without files.
 * The tool `sbom` of the `dist-tools` archive writes it, see `community/build/dist-tools/bins/sbom/API.md`.
 */
internal fun writeSoftwareBillOfMaterials(distribution: DistributionForOsTaskResult, inputs: SbomInputs, context: BuildContext): List<Path> {
  val sbomOptions = context.productProperties.sbomOptions
  val baseDownloadUrl = context.productProperties.baseDownloadUrl?.removeSuffix("/")
  val namespace = sbomOptions.documentNamespace ?: baseDownloadUrl
  val creator = sbomOptions.creator
  val license = sbomOptions.license
  if (namespace == null || creator == null || license == null) {
    Span.current().addEvent("skip the software bill of materials: the product states no document namespace, creator or license")
    return emptyList()
  }

  val tool = NativeBinaryDownloader.getDistTool(context, "sbom")
  val directory = Files.createDirectories(context.paths.tempDir).let { Files.createTempDirectory(it, "sbom") }
  try {
    val commonOptions = buildList {
      add("--version=${context.applicationInfo.productCode}-${context.buildNumber}")
      add("--namespace=$namespace")
      add("--creator=$creator")
      add("--created=${Instant.ofEpochSecond(context.options.buildDateInSeconds)}")
      val eula = if (context.applicationInfo.isEAP) "euaEap.html" else "eua.html"
      add("--eula=${context.paths.communityHomeDir.resolve("platform/platform-resources/src").resolve(eula)}")
      if (license !== DistributionLicense.JETBRAINS) {
        add("--license=${writeLicense(license, directory.resolve("license.json"))}")
      }
      add("--library-metadata=${inputs.libraryMetadata}")
      add("--content=${inputs.content}")
      add("--jar-checksums=${inputs.jarChecksums}")
    }
    val runtimeOptions by lazy {
      runtimeOptions(distribution.builder.targetOs, distribution.arch, distribution.libc, inputs.runtimeChecksums, context)
    }

    fun write(name: String, options: List<String>): Path {
      val document = context.paths.artifactDir.resolve("$name.spdx.json")
      context.runProcess(args = listOf(tool.toString()) + options + commonOptions + "--output=$document", attachStdOutToException = true)
      Span.current().addEvent("SBOM document generated", Attributes.of(AttributeKey.stringKey("file"), document.toString()))
      context.notifyArtifactBuilt(document)
      return document
    }

    val files = distribution.builder.distributionFilesBuilt(distribution.arch)
    if (files.isEmpty()) {
      val name = "${context.productProperties.getBaseArtifactName(context)}-${distribution.outDir.fileName}"
      return listOf(write(name, listOf("--name=$name") + runtimeOptions))
    }
    return files.mapConcurrent { file ->
      write(name = file.fileName.toString(), options = buildList {
        add("--artifact=$file")
        if (baseDownloadUrl != null) {
          add("--download-url=$baseDownloadUrl/${file.fileName}")
        }
        if (distribution.builder.isRuntimeBundled(file)) {
          addAll(runtimeOptions)
        }
      })
    }
  }
  finally {
    NioFiles.deleteRecursively(directory)
  }
}

private fun writeLicense(license: DistributionLicense, file: Path): Path {
  val content = mapOf("name" to license.name, "text" to license.text, "url" to license.url, "copyrightText" to license.copyrightText)
  return Files.writeString(file, JSON.std.with(JSON.Feature.WRITE_NULL_PROPERTIES).asString(content))
}

private fun runtimeOptions(os: OsFamily, arch: JvmArchitecture, libc: LibcImpl, checksums: Path?, context: BuildContext): List<String> {
  // an OHOS distribution has no bundled runtime
  if (os == OsFamily.OHOS) {
    return emptyList()
  }
  val runtime = context.bundledRuntime
  val dependencies = context.dependenciesProperties
  return listOf(
    if (checksums == null) "--runtime-archive=${runtime.resolveArchive(os = os, arch = arch, libc = libc).file}" else "--runtime-checksums=$checksums",
    "--runtime-platform=${bazelDistPlatform(os, arch)}",
    "--runtime-version=${runtime.build}",
    "--runtime-url=${runtime.downloadUrlFor(os = os, arch = arch, libc = libc)}",
    "--cef-version=${dependencies["cef.version"]}",
    "--jcef-revision=${dependencies["jcef.commit"]}",
    "--openjdk-tag=${dependencies["openjdk.tag"]}",
  )
}
