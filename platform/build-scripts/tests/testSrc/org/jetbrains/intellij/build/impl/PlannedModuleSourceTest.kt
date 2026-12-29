// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.intellij.build.PlannedModuleOutput
import org.jetbrains.intellij.build.PlannedModuleSource
import org.jetbrains.intellij.build.Source
import org.jetbrains.intellij.build.ZipSource
import org.jetbrains.intellij.build.buildJar
import org.jetbrains.intellij.build.checkModuleManifests
import org.jetbrains.intellij.build.collectPresignedNativeFiles
import org.jetbrains.intellij.build.io.MANIFEST_ENTRY_NAME
import org.jetbrains.jps.model.JpsElementFactory
import org.jetbrains.jps.model.java.JavaResourceRootType
import org.jetbrains.jps.model.java.JpsJavaModuleType
import org.jetbrains.jps.model.module.JpsModule
import org.jetbrains.jps.util.JpsPathUtil
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.outputStream

/** A planned jar needs no compiled module, but it keeps each check that needs no class. A written jar needs the module jar. */
internal class PlannedModuleSourceTest {
  @Test
  fun `a module without any file in the runfiles gives one source`(@TempDir tempDir: Path) {
    val module = createModule(tempDir)
    val provider = provider(tempDir, module, BazelOutputMode.RUNFILES)

    val outputs = provider.getPlannedModuleOutputs(module)!!
    assertThat(outputs.map { it.label }).containsExactly(LABEL)
    assertThat(outputs.single().resources).isNull()

    val sources = createPlannedModuleSources(module = module, outputs = outputs, forTests = false, excludes = commonModuleExcludes, outputProvider = provider)
    assertThat(sources).hasSize(1)
    checkModuleManifests(sources = sources, targetFile = tempDir.resolve("demo.jar"), jarName = "demo.jar")
    assertThat(collectPresignedNativeFiles(sources)).isEmpty()
  }

  @Test
  fun `a written jar needs the module jar`(@TempDir tempDir: Path) {
    val module = createModule(tempDir)
    val provider = provider(tempDir, module, BazelOutputMode.RUNFILES)

    assertThatThrownBy { provider.getModuleOutputRoots(module) }.hasMessageContaining("is not in the Bazel runfiles").hasMessageContaining(LABEL)
    val source = PlannedModuleSource(moduleName = module.name, label = LABEL, resources = null, manifest = null, filter = { true })
    assertThatThrownBy { buildJar(tempDir.resolve("out/demo.jar"), listOf(source)) }.hasMessageContaining("planned jar")
  }

  @Test
  fun `outside Bazel a plan takes the module jar`(@TempDir tempDir: Path) {
    val module = createModule(tempDir)
    assertThat(provider(tempDir, module, BazelOutputMode.OUTSIDE_BAZEL).getPlannedModuleOutputs(module)).isNull()
  }

  @Test
  fun `the manifest comes from the sources and not from the resource jar`(@TempDir tempDir: Path) {
    val module = createModule(tempDir, manifest = "Manifest-Version: 1.0\nBoot-Class-Path: agent.jar\n")
    val other = createModule(tempDir.resolve("other"))
    val resources = writeZip(tempDir.resolve("demo_resource_jar.jar"), MANIFEST_ENTRY_NAME, content = "Manifest-Version: 1.0\nCreated-By: singlejar\n")

    // the resource jar of the other module has a manifest of `singlejar`, and that module has none
    val sources = plannedSources(tempDir, module, resources) + plannedSources(tempDir, other, resources)
    checkModuleManifests(sources = sources, targetFile = tempDir.resolve("agent.jar"), jarName = "agent.jar")

    assertThatThrownBy { checkModuleManifests(sources = sources, targetFile = tempDir.resolve("wrong.jar"), jarName = "wrong.jar") }
      .hasMessageContaining("Boot-Class-Path 'agent.jar'")
    assertThatThrownBy {
      checkModuleManifests(sources = plannedSources(tempDir, module, resources) + sources, targetFile = tempDir.resolve("agent.jar"), jarName = "agent.jar")
    }.hasMessageContaining("module manifest from two sources")
  }

  @Test
  fun `an exclude of the layout drops the manifest`(@TempDir tempDir: Path) {
    val module = createModule(tempDir, manifest = "Manifest-Version: 1.0\nBoot-Class-Path: agent.jar\n")
    val excludes = listOf(tempDir.fileSystem.getPathMatcher("glob:$MANIFEST_ENTRY_NAME"))
    val sources = createPlannedModuleSources(
      module = module,
      outputs = listOf(PlannedModuleOutput(label = LABEL, resources = null)),
      forTests = false,
      excludes = excludes,
      outputProvider = provider(tempDir, module, BazelOutputMode.RUNFILES),
    )
    checkModuleManifests(sources = sources, targetFile = tempDir.resolve("other.jar"), jarName = "other.jar")
  }

  @Test
  fun `a native resource of a module shadows a presigned native file`(@TempDir tempDir: Path) {
    val module = createModule(tempDir)
    val resources = writeZip(tempDir.resolve("demo_resource_jar.jar"), "native/mac/libshadowed.dylib")
    val library = writeZip(tempDir.resolve("sqlite-3.0.jar"), "native/mac/libshadowed.dylib", "native/mac/libkept.dylib")
    val candidate = ZipSource(file = library, isPreSignedAndExtractedCandidate = true, distributionFileEntryProducer = null, moduleName = null, filter = { true })

    assertThat(collectPresignedNativeFiles(plannedSources(tempDir, module, resources) + candidate))
      .isEqualTo(mapOf(candidate to listOf("native/mac/libkept.dylib")))
  }
}

private const val LABEL = "@absent//demo:demo.jar"

private fun plannedSources(tempDir: Path, module: JpsModule, resources: Path): List<Source> {
  return createPlannedModuleSources(
    module = module,
    outputs = listOf(PlannedModuleOutput(label = LABEL, resources = resources)),
    forTests = false,
    excludes = commonModuleExcludes,
    outputProvider = provider(tempDir, module, BazelOutputMode.RUNFILES),
  )
}

private fun createModule(dir: Path, manifest: String? = null): JpsModule {
  val module = JpsElementFactory.getInstance().createModel().project.addModule("intellij.demo", JpsJavaModuleType.INSTANCE)
  val resourceRoot = dir.resolve("resources").createDirectories()
  module.addSourceRoot(JpsPathUtil.pathToUrl(resourceRoot.toString()), JavaResourceRootType.RESOURCE)
  if (manifest != null) {
    val file = resourceRoot.resolve(MANIFEST_ENTRY_NAME)
    file.parent.createDirectories()
    Files.writeString(file, manifest)
  }
  return module
}

private fun provider(tempDir: Path, module: JpsModule, mode: BazelOutputMode): BazelModuleOutputProvider {
  val state = BazelModuleOutputProviderState(
    modules = listOf(module),
    projectHome = tempDir,
    bazelOutputRootResolver = { tempDir.resolve("output-base") },
    bazelTargetsLoader = {
      BazelTargetsInfo.TargetsFile(
        modules = mapOf(module.name to moduleDescription(targets = listOf(LABEL), jars = listOf("out/bazel-out/demo/demo.jar"))),
        projectLibraries = emptyMap(),
        pluginDistributionTargets = emptyMap(),
      )
    },
    outputMode = mode,
  )
  return BazelModuleOutputProvider(state = state, lifetime = null, useTestCompilationOutput = false)
}

private fun writeZip(file: Path, vararg names: String, content: String = "data"): Path {
  ZipOutputStream(file.outputStream()).use { out ->
    for (name in names) {
      out.putNextEntry(ZipEntry(name))
      out.write(content.toByteArray())
      out.closeEntry()
    }
  }
  return file
}
