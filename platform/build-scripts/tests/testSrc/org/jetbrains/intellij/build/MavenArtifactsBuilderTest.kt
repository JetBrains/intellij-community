// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import kotlinx.coroutines.runBlocking
import org.jetbrains.intellij.build.BuildPaths.Companion.COMMUNITY_ROOT
import org.jetbrains.intellij.build.BuildPaths.Companion.ULTIMATE_HOME
import org.jetbrains.intellij.build.impl.createBuildContext
import org.jetbrains.intellij.build.impl.maven.DependencyScope
import org.jetbrains.intellij.build.impl.maven.MavenArtifactDependency
import org.jetbrains.intellij.build.impl.maven.MavenArtifactsBuilder
import org.jetbrains.intellij.build.impl.maven.MavenCoordinates
import org.jetbrains.jps.model.java.JpsJavaDependencyScope
import org.jetbrains.jps.model.java.JpsJavaExtensionService
import org.jetbrains.jps.model.module.JpsModuleDependency
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

class MavenArtifactsBuilderTest {
  private val lifetime = BuildLifetime()

  @AfterEach
  fun closeBuildLifetime() {
    lifetime.close()
  }

  private val context by lazy {
    runBlocking {
      createBuildContext(
        projectHome = ULTIMATE_HOME,
        productProperties = IdeaCommunityProperties(COMMUNITY_ROOT.communityRoot),
        setupTracer = false, lifetime = lifetime,
      )
    }
  }

  private val builder by lazy { MavenArtifactsBuilder(context) }

  @Test
  fun `maven coordinates`() {
    checkCoordinates("intellij.xml.impl", "com.jetbrains.intellij.xml", "xml-impl")
    checkCoordinates("intellij.java.debugger", "com.jetbrains.intellij.java", "java-debugger")
    checkCoordinates("intellij.platform.util", "com.jetbrains.intellij.platform", "util")
    checkCoordinates("intellij.platform.testFramework.common", "com.jetbrains.intellij.platform", "test-framework-common")
    checkCoordinates("intellij.platform.testFramework.junit5", "com.jetbrains.intellij.platform", "test-framework-junit5")
    checkCoordinates("intellij.platform.testFramework.teamCity", "com.jetbrains.intellij.platform", "test-framework-team-city")
    checkCoordinates("intellij.platform.testFramework", "com.jetbrains.intellij.platform", "test-framework")
    checkCoordinates("intellij.platform.testFramework.structureView", "com.jetbrains.intellij.platform", "test-framework-structure-view")
    checkCoordinates("intellij.platform.testFramework.buildView", "com.jetbrains.intellij.platform", "test-framework-build-view")
    checkCoordinates("intellij.java.compiler.antTasks", "com.jetbrains.intellij.java", "java-compiler-ant-tasks")
    checkCoordinates("intellij.platform.vcs.log", "com.jetbrains.intellij.platform", "vcs-log")
    checkCoordinates("intellij.spring", "com.jetbrains.intellij.spring", "spring")
    checkCoordinates("intellij.spring.boot", "com.jetbrains.intellij.spring", "spring-boot")
    checkCoordinates("intellij.junit.v5.rt", "com.jetbrains.intellij.junit", "junit-v5-rt")
    checkCoordinates("intellij.standaloneAnalysis.platform", "com.jetbrains.intellij.standaloneAnalysis", "platform")
    checkCoordinates("intellij.standaloneAnalysis.java.impl", "com.jetbrains.intellij.standaloneAnalysis", "java-impl")
  }

  private fun checkCoordinates(moduleName: String, expectedGroupId: String, expectedArtifactId: String) {
    val coordinates = builder.generateMavenCoordinates(moduleName, "snapshot")
    Assertions.assertEquals(expectedGroupId, coordinates.groupId, "Incorrect groupId generated for $moduleName")
    Assertions.assertEquals(expectedArtifactId, coordinates.artifactId, "Incorrect artifactId generated for $moduleName")
  }

  /**
   * The platform icons modules are published to Maven Central transitively as dependencies of the Jewel
   * `jewel-ui` artifact, and Sonatype requires `-javadoc.jar` for them too. Keep the local Maven Central
   * validation in sync so missing Javadocs fail before the real publication step.
   */
  @Test
  fun `icons platform dependencies require javadocs`() {
    val isJavadocJarRequired = context.productProperties.mavenArtifacts.isJavadocJarRequired
    val validateForMavenCentralPublication = context.productProperties.mavenArtifacts.validateForMavenCentralPublication
    for (moduleName in listOf("intellij.platform.icons.api", "intellij.platform.icons.api.rendering", "intellij.platform.icons.impl")) {
      val module = context.outputProvider.findRequiredModule(moduleName)
      Assertions.assertTrue(validateForMavenCentralPublication(module), "POM for $moduleName is not validated for Maven Central publication")
      Assertions.assertTrue(isJavadocJarRequired(module), "Javadocs are not required for $moduleName")
    }
  }

  /**
   * The Icons API modules are part of Jewel's public API surface (e.g. `Icon(...)` and the `iconKey(...)` DSL),
   * so the published Jewel POMs must declare them as compile dependencies. Otherwise consumers of the standalone
   * artifacts hit `NoClassDefFoundError: com/intellij/platform/icons/IconManager` at `IntUiTheme` startup.
   * See JEWEL-1374.
   */
  @Test
  fun `jewel poms declare icons api dependencies`() {
    val jewelUi = context.outputProvider.findRequiredModule("intellij.platform.jewel.ui")
    val iconsDependencies = listOf("icons-api", "icons-api-rendering", "icons-impl").map { artifactId ->
      MavenArtifactDependency(
        coordinates = MavenCoordinates("com.jetbrains.intellij.platform", artifactId, "SNAPSHOT"),
        includeTransitiveDeps = false,
        excludedDependencies = emptyList(),
        scope = null,
      )
    }

    val patched = context.productProperties.mavenArtifacts.patchDependencies(jewelUi, iconsDependencies)

    Assertions.assertEquals(
      iconsDependencies.map { it.coordinates.artifactId },
      patched.map { it.coordinates.artifactId },
      "The Icons API dependencies must be kept in the jewel-ui POM",
    )
    for (dependency in patched) {
      Assertions.assertEquals(DependencyScope.COMPILE, dependency.scope, "${dependency.coordinates} must be a compile dependency")
      Assertions.assertTrue(dependency.includeTransitiveDeps, "${dependency.coordinates} must include transitive dependencies")
    }
  }

  /**
   * `build-scripts-downloader` is consumed as a plain Maven artifact by `platform/jps-bootstrap/pom.xml` and by jps-to-bazel, where
   * [org.jetbrains.intellij.build.dependencies.BuildDependenciesDownloader] unpacks `.zst` archives. The JPS edge to
   * `intellij.libraries.zstd.jni` is compile-only on purpose (IJPL-125), so the POM generator has to declare the library explicitly —
   * otherwise consumers hit `NoClassDefFoundError: com/github/luben/zstd/ZstdInputStreamNoFinalizer`.
   */
  @Test
  fun `build-scripts-downloader pom declares zstd-jni`() {
    val moduleName = "intellij.platform.buildScripts.downloader"
    val artifactData = builder.generateMavenArtifactData(listOf(moduleName), ignoreNonMavenizable = false)
    val dependencies = artifactData.entries.single { it.key.name == moduleName }.value.dependencies
    Assertions.assertTrue(
      dependencies.any { it.coordinates.groupId == "com.github.luben" && it.coordinates.artifactId == "zstd-jni" },
      "$moduleName must declare com.github.luben:zstd-jni, but declares ${dependencies.map { it.coordinates }}",
    )
  }

  /**
   * Jewel Standalone calls the macOS APIs through FFM, so its POM must not declare JNA.
   * The artifacts go to Maven Central, so they also must not depend on a `com.jetbrains.intellij.libraries` artifact.
   */
  @Test
  fun `jewel int-ui-standalone pom does not depend on jna`() {
    val moduleName = "intellij.platform.jewel.intUi.standalone"
    val artifactData = builder.generateMavenArtifactData(listOf(moduleName), ignoreNonMavenizable = false)
    val dependencies = artifactData.entries.single { it.key.name == moduleName }.value.dependencies
    val coordinates = dependencies.map { it.coordinates }
    Assertions.assertTrue(
      coordinates.none { it.groupId == "net.java.dev.jna" },
      "$moduleName must not depend on net.java.dev.jna, but declares $coordinates",
    )
    Assertions.assertTrue(
      coordinates.none { it.groupId == "com.jetbrains.intellij.libraries" },
      "$moduleName must not depend on a com.jetbrains.intellij.libraries artifact, but declares $coordinates",
    )
  }

  /**
   * Every entry of the allowlist must correspond to an existing compile-only edge, otherwise it is dead and must be removed.
   */
  @Test
  fun `compile-only dependencies to publish are still compile-only`() {
    val javaExtensionService = JpsJavaExtensionService.getInstance()
    for ((moduleName, dependencyNames) in MavenArtifactsBuilder.compileOnlyDependenciesToPublish()) {
      val module = context.outputProvider.findRequiredModule(moduleName)
      for (dependencyName in dependencyNames) {
        val dependency = module.dependenciesList.dependencies
          .filterIsInstance<JpsModuleDependency>()
          .singleOrNull { it.moduleReference.moduleName == dependencyName }
        Assertions.assertNotNull(dependency, "Module '$moduleName' has no dependency on '$dependencyName' anymore")
        Assertions.assertEquals(
          JpsJavaDependencyScope.PROVIDED,
          javaExtensionService.getDependencyExtension(dependency!!)?.scope,
          "Dependency of '$moduleName' on '$dependencyName' is not compile-only anymore, so the allowlist entry must be removed",
        )
      }
    }
  }

  /**
   * The benchmark module depends on the code owner resolver directly.
   * Its artifact must stay published, but no artifact of [CODE_OWNER_MODULES] may appear in the result or in a `pom.xml`.
   */
  @Test
  fun `code owner modules are neither published nor declared in a pom`() {
    val benchmarkModule = "intellij.tools.ide.metrics.benchmark"
    val artifacts = builder.generateMavenArtifactData(listOf(benchmarkModule), ignoreNonMavenizable = false).values
    Assertions.assertTrue(artifacts.any { it.module.name == benchmarkModule }, "Module '$benchmarkModule' is not published anymore")
    Assertions.assertEquals(emptyList<String>(), artifacts.map { it.module.name }.filter { it in CODE_OWNER_MODULES })
    val codeOwnerDependencies = artifacts.flatMap { artifact ->
      artifact.dependencies.filter { it.coordinates.groupId == "com.jetbrains.intellij.codeowners" }.map { "${artifact.module.name} -> ${it.coordinates}" }
    }
    Assertions.assertEquals(emptyList<String>(), codeOwnerDependencies)
  }

  /**
   * A squashed artifact holds the classes of its runtime modules.
   * When it reaches a module of [CODE_OWNER_MODULES], the squashed jar must not hold that module or its dependencies.
   */
  @Test
  fun `a squashed artifact holds no code owner module`() {
    val modules = builder.squashedModules(context.outputProvider.findRequiredModule("intellij.tools.ide.metrics.benchmark"))
    Assertions.assertTrue(modules.any { it.name == "intellij.tools.ide.metrics.benchmark" }, "The benchmark module is not in its own squashed artifact")
    Assertions.assertEquals(emptyList<String>(), modules.map { it.name }.filter { it.startsWith("intellij.codeowners") })
  }
}
