// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.bazel

import org.assertj.core.api.JUnitSoftAssertions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.copyToRecursively
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.deleteRecursively
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.walk
import kotlin.io.path.writeText

/**
 * run tests via `bazel test //:bazel-generator-integration-tests --test_output=all`
 * from `community/platform/build-scripts/bazel`
 */
@OptIn(ExperimentalPathApi::class)
class BazelGeneratorIntegrationTests {
  companion object {
    private const val TEST_DATA_MARKER_ENV = "BAZEL_GENERATOR_INTEGRATION_TEST_DATA_MARKER"

    // Expected BUILD.bazel files are stored as ~BUILD.bazel in test data
    // to prevent Bazel from treating those directories as packages (same convention as plugins/bazel)
    private const val TILDE_BUILD_PREFIX = "~"

    /** The BUILD file of the Starter test row, as buildifier formats it. */
    private val STARTER_TEST_BUILD_FILE = """
      |load("@community//build:jps_module.bzl", "jps_module")
      |load("@rules_jvm//:jvm.bzl", "jvm_library")
      |load("//build:starter_test.bzl", "starter_test")
      |
      |### auto-generated section `build intellij.ultimate.starter.tests` start
      |jvm_library(
      |    name = "starter-tests_test_lib",
      |    testonly = True,
      |    srcs = glob(
      |        [
      |            "test/**/*.kt",
      |            "test/**/*.java",
      |            "test/**/*.form",
      |        ],
      |        allow_empty = True,
      |    ),
      |    kotlinc_opts = "@community//:k21",
      |    module_name = "intellij.ultimate.starter.tests",
      |    visibility = ["//visibility:public"],
      |    deps = ["@community//lambda-framework:lambda-testFramework_test_lib"],
      |)
      |### auto-generated section `build intellij.ultimate.starter.tests` end
      |
      |### auto-generated section `iml intellij.ultimate.starter.tests` start
      |jps_module(
      |    name = "intellij.ultimate.starter.tests",
      |    resources = False,
      |    target = "starter-tests_test_lib",
      |)
      |### auto-generated section `iml intellij.ultimate.starter.tests` end
      |
      |### auto-generated section `test intellij.ultimate.starter.tests` start
      |starter_test(
      |    name = "starter-tests_test",
      |    context_plugins = [
      |        "intellij.lambda.test.plugin",
      |        "intellij.ultimate.extra.plugin",
      |        "intellij.ultimate.starter.tests.plugin",
      |    ],
      |    frontend = True,
      |    product = "idea",
      |    runtime_deps = [":starter-tests_test_lib"],
      |)
      |### auto-generated section `test intellij.ultimate.starter.tests` end
      |
    """.trimMargin()
  }

  @JvmField
  @Rule
  val softly = JUnitSoftAssertions()

  @Test fun kotlinSnapshotLibrary() = doTest("kotlin-snapshot-library")
  @Test fun kotlinSnapshotModuleLibrary() = doTest("kotlin-snapshot-module-library")
  @Test fun snapshotRepositoryLibrary() = doTest("snapshot-repository-library")
  @Test fun snapshotLibrary() = doTest("snapshot-library")
  @Test fun snapshotLibraryInTree() = doTest("snapshot-library-in-tree")
  @Test fun moduleRepositoryLibrarySnapshot() = doTest("module-repository-library-snapshot")
  @Test fun communitySubdirNaming() = doTest("community-subdir-naming")

  @Test fun resourcesSingleRoot() = doTest("resources-single-root")
  @Test fun resourcesMultipleRoots() = doTest("resources-multiple-roots")
  @Test fun resourcesNonPluginXmlIgnored() = doTest("resources-non-plugin-xml-ignored")
  @Test fun resourcesTestRoot() = doTest("resources-test-root")
  @Test fun resourcesPluginDescriptorInSecondRoot() = doTest("resources-plugin-descriptor-in-second-root")
  @Test fun resourcesIconRobots() = doTest("resources-icon-robots")
  @Test fun resourcesManifest() = doTest("resources-manifest")

  @Test fun compileExcludes() = doTest("compile-excludes")
  @Test fun compilerPluginOptions() = doTest("compiler-plugin-options")

  /** The compiler reads a `-P` option only for a plugin that it loads, so an option of a plugin that the facet does not list is an error. */
  @Test
  fun `an option of a compiler plugin that the facet does not load is rejected`() {
    val projectDir = Files.createTempDirectory("compiler-plugin-options-not-loaded")
    getTestDataPath("compiler-plugin-options").resolve("project").copyToRecursively(projectDir, followLinks = true, overwrite = false)
    val moduleFile = projectDir.resolve("module/intellij.module.iml")
    moduleFile.writeText(moduleFile.readText().replace($$"$KOTLIN_COMPOSE_COMPILER_PLUGIN$", $$"$KOTLIN_BUNDLED$/lib/kotlinx-serialization-compiler-plugin.jar"))
    val exception = assertThrows(IllegalArgumentException::class.java) {
      generateMetadataProject(projectDir)
    }
    softly.assertThat(exception.message)
      .contains("intellij.module.iml")
      .contains("androidx.compose.compiler.plugins.kotlin")
    if (softly.wasSuccess()) projectDir.deleteRecursively()
  }

  /**
   * One library target per module. A test module depends on the `_test_lib` target of a test module and on the plain
   * target of a production module. A module with a test resource root only is a test module without a `jps_test`.
   */
  @Test fun testModuleDependencies() = doTest("test-module-dependencies")

  /**
   * A PROVIDED dependency is `neverlink`: the module compiles against it and nothing runs with it. An exported PROVIDED
   * dependency exports its `neverlink` wrapper, so the dependents of the module do not run with it either. The wrapper of a
   * test module is `testonly`, like the target it wraps.
   */
  @Test fun providedDependencies() = doTest("provided-dependencies")

  @Test fun ijPluginTarget() = doTest("ij-plugin-target")
  @Test fun ijPluginTargetWithNonClasspathData() = doTest("ij-plugin-target-with-non-classpath-data", allowBuildBazelFilesInTestDataProject = true)

  /** The generator keeps a manually written `directory_name` of the `ij_plugin` target, and `bazel-targets.json` does not depend on it. */
  @Test fun ijPluginTargetWithDirectoryName() = doTest("ij-plugin-target-with-directory-name", allowBuildBazelFilesInTestDataProject = true)

  @Test
  fun `modules in the same package do not generate BUILD metadata`() {
    val projectDir = createMetadataProject()
    addMetadataModule(projectDir, "module", "intellij.second")
    generateMetadataProject(projectDir)

    val buildFile = projectDir.resolve("module/BUILD.bazel")
    val firstContent = buildFile.readText()
    softly.assertThat(firstContent)
      .contains("### auto-generated section `iml intellij.module` start")
      .contains("### auto-generated section `iml intellij.second` start")
    val targets = projectDir.resolve("build/bazel-targets.json").readText()

    generateMetadataProject(projectDir)
    assertEquals(firstContent, buildFile.readText())
    assertEquals(targets, projectDir.resolve("build/bazel-targets.json").readText())
    if (softly.wasSuccess()) projectDir.deleteRecursively()
  }

  @Test
  fun `skipped compilation and source exports do not generate BUILD metadata`() {
    val projectDir = createMetadataProject()
    val buildFile = projectDir.resolve("module/BUILD.bazel")
    val handwritten = """
      ### skip generation section `build intellij.module`
      ### skip generation section `iml intellij.module`
      ### skip generation section `test intellij.module`
      exports_files(["BUILD.bazel"], visibility = ["//allowed:__pkg__"])
      filegroup(name = "module", srcs = ["module.jar"])
      jps_module(name = "intellij.module", target = "module")
    """.trimIndent()
    buildFile.writeText(handwritten + "\n")

    generateMetadataProject(projectDir)

    assertEquals(handwritten + "\n", buildFile.readText())
    projectDir.deleteRecursively()
  }

  /** The `jps_modules` repository rule names the record of each module, so a skipped `iml` section must declare it by hand. */
  @Test
  fun `a skipped iml section without a hand-written record fails the converter`() {
    val projectDir = createMetadataProject()
    projectDir.resolve("module/BUILD.bazel").writeText("### skip generation section `iml intellij.module`\n")

    val exception = assertThrows(IllegalStateException::class.java) {
      generateMetadataProject(projectDir)
    }
    softly.assertThat(exception.message)
      .contains("skips the section `iml intellij.module`")
      .contains("declares no `jps_module(name = \"intellij.module\", ...)` record")
    if (softly.wasSuccess()) projectDir.deleteRecursively()
  }

  /**
   * Two modules of one package share a resource root. Each file of the root is exported once: the record of the first
   * module exports it, and the second record names its descriptor in `hand_exports`.
   */
  @Test
  fun `two modules of one package that share a resource root export each file once`() {
    val projectDir = createMetadataProject()
    for (name in listOf("intellij.first", "intellij.second")) {
      addTargetsModule(projectDir, "shared", name, roots = listOf("src" to "", "resources" to "java-resource"))
    }
    for (path in listOf("resources/intellij.first.xml", "resources/intellij.second.xml", "resources/META-INF/extra.xml")) {
      projectDir.resolve("shared").resolve(path).createParentDirectories().writeText("<idea-plugin/>")
    }

    generateMetadataProject(projectDir)

    val buildFile = projectDir.resolve("shared/BUILD.bazel").readText()
    for (path in listOf("resources/intellij.first.xml", "resources/intellij.second.xml", "resources/META-INF/extra.xml")) {
      softly.assertThat(Regex(Regex.escape("\"$path\"")).findAll(buildFile.substringBefore("### auto-generated section `iml intellij.second`")).count())
        .describedAs("The exports of $path by the first record")
        .isEqualTo(1)
    }
    softly.assertThat(buildFile)
      .contains("jps_module(\n    name = \"intellij.second\",\n    descriptors = [\"resources/intellij.second.xml\"],\n    hand_exports = [\"resources/intellij.second.xml\"],")
      .doesNotContain("exports_files(")
    if (softly.wasSuccess()) projectDir.deleteRecursively()
  }

  /** A target that has the name of a target of a module record, such as `<module>_jars`, fails the converter. */
  @Test
  fun `a target with the name of a record target fails the converter`() {
    val projectDir = createMetadataProject()
    projectDir.resolve("module/BUILD.bazel").writeText("filegroup(name = \"intellij.module_jars\")\n")

    val exception = assertThrows(IllegalStateException::class.java) {
      generateMetadataProject(projectDir)
    }
    softly.assertThat(exception.message)
      .contains("declares [intellij.module_jars]")
      .contains("the `jps_module` record of the module declares a target of that name")
    if (softly.wasSuccess()) projectDir.deleteRecursively()
  }

  @Test
  fun `community ultimate and nested package labels do not need BUILD metadata`() {
    val projectDir = Files.createTempDirectory("build-metadata-ultimate")
    projectDir.resolve(".ultimate.root.marker").writeText("")
    val communityDir = projectDir.resolve("community")
    getTestDataPath("MRI-4552").resolve("project").copyToRecursively(communityDir, followLinks = true, overwrite = false)
    communityDir.resolve(".idea").copyToRecursively(projectDir.resolve(".idea"), followLinks = true, overwrite = false)
    communityDir.resolve("module").copyToRecursively(projectDir.resolve("module"), followLinks = true, overwrite = false)
    val modulesFile = projectDir.resolve(".idea/modules.xml")
    modulesFile.writeText(modulesFile.readText().replace("\$/module/", "\$/community/module/"))
    projectDir.resolve("module/intellij.module.iml").deleteExisting()
    addMetadataModule(projectDir, "module", "intellij.ultimate.module", communityDir)
    val standaloneModules = listOf(
      "community/platform/build-scripts/bazel" to "intellij.platform.buildScripts.bazel",
      "community/build/jvm-rules/jvm-inc-builder" to "intellij.tools.build.bazel.jvmIncBuilder",
      "community/build/jvm-rules/jvm-inc-builder" to "intellij.tools.build.bazel.jvmIncBuilderTests",
    )
    for ((directory, moduleName) in standaloneModules) {
      addMetadataModule(projectDir, directory, moduleName, communityDir)
      projectDir.resolve("$directory/BUILD.bazel").writeText("filegroup(name = \"handwritten\")\n")
    }

    generateMetadataProject(projectDir, communityOnly = false)

    val index = projectDir.resolve("build/bazel-targets.json").readText()
    softly.assertThat(index)
      .contains("@community//module:intellij.module.iml")
      .contains("//module:intellij.ultimate.module.iml")
      .contains("@jps_to_bazel//:intellij.platform.buildScripts.bazel.iml")
      .contains("@rules_jvm//jvm-inc-builder:intellij.tools.build.bazel.jvmIncBuilder.iml")
    val generatedFileList = communityDir.resolve(BAZEL_GENERATED_FILE_LIST_RELATIVE_PATH).readText()
    for (directory in standaloneModules.map { it.first }.distinct()) {
      assertEquals("filegroup(name = \"handwritten\")\n", projectDir.resolve("$directory/BUILD.bazel").readText())
      softly.assertThat(generatedFileList).doesNotContain(directory.removePrefix("community/"))
    }
    softly.assertThat(communityDir.resolve("module/BUILD.bazel").readText()).contains("### auto-generated section `iml intellij.module` start")
    softly.assertThat(projectDir.resolve("module/BUILD.bazel").readText()).contains("### auto-generated section `iml intellij.ultimate.module` start")
    if (softly.wasSuccess()) projectDir.deleteRecursively()
  }

  @Test
  fun `community plugin includes ultimate content module only inside ultimate`() {
    val projectDir = Files.createTempDirectory("ij-plugin-ultimate-content-module")
    projectDir.resolve(".ultimate.root.marker").writeText("")
    val communityDir = projectDir.resolve("community")
    getTestDataPath("ij-plugin-target").resolve("project").copyToRecursively(communityDir, followLinks = true, overwrite = false)
    communityDir.resolve(".idea").copyToRecursively(projectDir.resolve(".idea"), followLinks = true, overwrite = false)
    val modulesFile = projectDir.resolve(".idea/modules.xml")
    modulesFile.writeText(modulesFile.readText().replace("\$PROJECT_DIR\$/", "\$PROJECT_DIR\$/community/"))
    for (moduleName in listOf("split", "other")) {
      addMetadataModule(projectDir, "ultimate/$moduleName", "intellij.ultimate.$moduleName", communityDir)
      projectDir.resolve("ultimate/$moduleName/resources/intellij.ultimate.$moduleName.xml").createParentDirectories().writeText("<idea-plugin/>")
    }
    val pluginXml = communityDir.resolve("plugin/resources/META-INF/plugin.xml")
    // an ultimate module goes first, the generator moves it to the end of `content_modules`
    pluginXml.writeText(pluginXml.readText().replace(
      "<module name=\"intellij.module\"/>",
      "<module name=\"intellij.ultimate.split\"/>\n    <module name=\"intellij.module\"/>\n    <module name=\"intellij.ultimate.other\"/>",
    ))

    generateMetadataProject(projectDir, communityOnly = false)

    val pluginBuildFile = communityDir.resolve("plugin/BUILD.bazel")
    val pluginBuildFileContent = pluginBuildFile.readText()
    softly.assertThat(pluginBuildFileContent).contains("""
      |### auto-generated section `plugin intellij.plugin` start
      |ij_plugin(
      |    name = "plugin_plugin",
      |    descriptor_module = ":plugin",
      |    content_modules = ["//module"] + select({
      |        "@community//build:is_inside_ultimate": [
      |            # do not sort,
      |            "@@//ultimate/split",
      |            "@@//ultimate/other",
      |        ],
      |        "//conditions:default": [],
      |    }),
      |    visibility = ["//visibility:public"],
      |)
      |### auto-generated section `plugin intellij.plugin` end
    """.trimMargin())

    // the standalone community repository does not know the ultimate modules, so it keeps the section generated in the ultimate repository
    generateMetadataProject(communityDir)
    assertEquals(pluginBuildFileContent, pluginBuildFile.readText())
    if (softly.wasSuccess()) projectDir.deleteRecursively()
  }

  /**
   * Both converters write the community BUILD files, so they write the same record of a community module. A community
   * module that only the ultimate model has gets its record from the ultimate run.
   */
  @Test
  fun `the ultimate run and the community run write the same community records`() {
    val projectDir = Files.createTempDirectory("jps-module-records-identity")
    projectDir.resolve(".ultimate.root.marker").writeText("")
    val communityDir = projectDir.resolve("community")
    getTestDataPath("ij-plugin-target").resolve("project").copyToRecursively(communityDir, followLinks = true, overwrite = false)
    communityDir.resolve(".idea").copyToRecursively(projectDir.resolve(".idea"), followLinks = true, overwrite = false)
    val modulesFile = projectDir.resolve(".idea/modules.xml")
    modulesFile.writeText(modulesFile.readText().replace("\$PROJECT_DIR\$/", "\$PROJECT_DIR\$/community/"))
    // a community module that only the ultimate model registers
    addMetadataModule(projectDir, "community/extra", "intellij.community.extra", communityDir)
    addMetadataModule(projectDir, "ultimate/split", "intellij.ultimate.split", communityDir)

    generateMetadataProject(projectDir, communityOnly = false)
    val communityBuildFiles = listOf("module/BUILD.bazel", "plugin/BUILD.bazel").map(communityDir::resolve)
    val fromUltimateRun = communityBuildFiles.map { it.readText() }
    val extraFromUltimateRun = communityDir.resolve("extra/BUILD.bazel").readText()

    generateMetadataProject(communityDir)
    assertEquals(fromUltimateRun, communityBuildFiles.map { it.readText() })

    softly.assertThat(fromUltimateRun[0]).contains(
      "jps_module(\n    name = \"intellij.module\",\n    descriptors = [\"resources/intellij.module.xml\"],\n    target = \"module\",\n)"
    )
    softly.assertThat(fromUltimateRun[1]).contains("jps_module(\n    name = \"intellij.plugin\",").contains("    plugin = True,\n")
    softly.assertThat(extraFromUltimateRun).contains("jps_module(\n    name = \"intellij.community.extra\",")
    softly.assertThat(projectDir.resolve("ultimate/split/BUILD.bazel").readText()).contains("jps_module(\n    name = \"intellij.ultimate.split\",")
    if (softly.wasSuccess()) projectDir.deleteRecursively()
  }

  /**
   * The `jps_modules` repository rule finds the record of each module of `modules.xml` in the BUILD file of the
   * directory of its `.iml` file. The skipped module has no record, and the `imls` attribute of the rule names it.
   */
  @Test
  fun `each module of modules xml has its record in the directory of its iml file`() {
    val projectDir = createUltimateTargetsProject()

    generateMetadataProject(projectDir, communityOnly = false)

    for (modulesXml in listOf(projectDir.resolve(".idea/modules.xml"), projectDir.resolve("community/.idea/modules.xml"))) {
      val root = modulesXml.parent.parent
      val imlPaths = Regex("filepath=\"\\\$PROJECT_DIR\\\$/([^\"]+)\"").findAll(modulesXml.readText()).map { it.groupValues[1] }.toList()
      softly.assertThat(imlPaths).isNotEmpty()
      for (imlPath in imlPaths) {
        val name = imlPath.substringAfterLast('/').removeSuffix(".iml")
        if (name == "intellij.platform.buildScripts.bazel") {
          continue
        }
        val buildFile = root.resolve(imlPath).parent.resolve("BUILD.bazel")
        softly.assertThat(buildFile.readText())
          .describedAs("The record of $name in $buildFile")
          .contains("### auto-generated section `iml $name` start\njps_module(\n    name = \"$name\",")
      }
    }
    if (softly.wasSuccess()) projectDir.deleteRecursively()
  }

  /** The `imls` attribute of `jps_modules` in `MODULE.bazel` must name the skipped module, else the converter fails. */
  @Test
  fun `a jps_modules call that does not name the skipped module fails the converter`() {
    val projectDir = createUltimateTargetsProject()
    projectDir.resolve("MODULE.bazel").writeText("""
      |jps_modules(
      |    name = "jps_modules_ultimate",
      |    modules_xml = "//:.idea/modules.xml",
      |    repository = "@//",
      |)
      |""".trimMargin())

    val exception = assertThrows(IllegalStateException::class.java) {
      generateMetadataProject(projectDir, communityOnly = false)
    }
    softly.assertThat(exception.message)
      .contains("The `imls` attribute of `jps_modules`")
      .contains("intellij.platform.buildScripts.bazel=@jps_to_bazel//:intellij.platform.buildScripts.bazel.iml")
    if (softly.wasSuccess()) projectDir.deleteRecursively()
  }

  /**
   * An ultimate project over the community project of `ij-plugin-target`, with a skipped module. `intellij.ultimate.build` depends on
   * `intellij.ultimate.lib`, on the skipped `intellij.platform.buildScripts.bazel`, on the project library `local-lib`,
   * and in the runtime scope on `intellij.ultimate.runtimeOnly`. `intellij.ultimate.lib` has a resource root with its
   * descriptor and depends on the community `intellij.module`. `intellij.ultimate.tests` has a test resource root.
   */
  private fun createUltimateTargetsProject(): Path {
    val projectDir = Files.createTempDirectory("jps-targets-ultimate")
    projectDir.resolve(".ultimate.root.marker").writeText("")
    val communityDir = projectDir.resolve("community")
    getTestDataPath("ij-plugin-target").resolve("project").copyToRecursively(communityDir, followLinks = true, overwrite = false)
    communityDir.resolve(".idea").copyToRecursively(projectDir.resolve(".idea"), followLinks = true, overwrite = false)
    val modulesFile = projectDir.resolve(".idea/modules.xml")
    modulesFile.writeText(modulesFile.readText().replace("\$PROJECT_DIR\$/", "\$PROJECT_DIR\$/community/"))

    projectDir.resolve(".idea/libraries/local_lib.xml").createParentDirectories().writeText("""
      <component name="libraryTable">
        <library name="local-lib">
          <CLASSES>
            <root url="jar://${'$'}PROJECT_DIR${'$'}/lib/local-lib.jar!/" />
          </CLASSES>
          <JAVADOC />
          <SOURCES />
        </library>
      </component>
    """.trimIndent())
    projectDir.resolve("lib/local-lib.jar").createParentDirectories().writeText("")

    val bazelDirectory = "community/platform/build-scripts/bazel"
    addTargetsModule(projectDir, bazelDirectory, "intellij.platform.buildScripts.bazel")
    projectDir.resolve("$bazelDirectory/BUILD.bazel").writeText("filegroup(name = \"handwritten\")\n")
    addTargetsModule(projectDir, "ultimate/runtimeOnly", "intellij.ultimate.runtimeOnly")
    addTargetsModule(projectDir, "ultimate/lib", "intellij.ultimate.lib", roots = listOf("src" to "", "resources" to "java-resource"), dependencies = listOf(
      """<orderEntry type="module" module-name="intellij.module" />""",
    ))
    projectDir.resolve("ultimate/lib/resources/intellij.ultimate.lib.xml").createParentDirectories().writeText("<idea-plugin/>")
    addTargetsModule(projectDir, "ultimate/tests", "intellij.ultimate.tests", roots = listOf("testResources" to "java-test-resource"))
    projectDir.resolve("ultimate/tests/testResources/intellij.ultimate.tests.xml").createParentDirectories().writeText("<idea-plugin/>")
    addTargetsModule(projectDir, "ultimate/build", "intellij.ultimate.build", roots = listOf("src" to ""), dependencies = listOf(
      """<orderEntry type="module" module-name="intellij.ultimate.lib" />""",
      """<orderEntry type="module" module-name="intellij.platform.buildScripts.bazel" />""",
      """<orderEntry type="module" module-name="intellij.ultimate.runtimeOnly" scope="RUNTIME" />""",
      """<orderEntry type="library" name="local-lib" level="project" />""",
    ))
    return projectDir
  }

  private fun addTargetsModule(
    projectDir: Path,
    directory: String,
    moduleName: String,
    roots: List<Pair<String, String>> = emptyList(),
    dependencies: List<String> = emptyList(),
  ) {
    val relativePath = "$directory/$moduleName.iml"
    // An empty type is a production source root.
    val sourceFolders = roots.joinToString(separator = "") { (path, type) ->
      val typeAttribute = if (type.isEmpty()) "isTestSource=\"false\"" else "type=\"$type\""
      "      <sourceFolder url=\"file://\$MODULE_DIR\$/$path\" $typeAttribute />\n"
    }
    val orderEntries = dependencies.joinToString(separator = "") { "    $it\n" }
    projectDir.resolve(relativePath).createParentDirectories().writeText(
      "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
      "<module type=\"JAVA_MODULE\" version=\"4\">\n" +
      "  <component name=\"NewModuleRootManager\" inherit-compiler-output=\"true\">\n" +
      "    <exclude-output />\n" +
      "    <content url=\"file://\$MODULE_DIR\$\">\n" +
      sourceFolders +
      "    </content>\n" +
      "    <orderEntry type=\"jdk\" jdkName=\"jbr-17\" jdkType=\"JavaSDK\" />\n" +
      "    <orderEntry type=\"sourceFolder\" forTests=\"false\" />\n" +
      orderEntries +
      "  </component>\n" +
      "</module>\n"
    )
    registerModule(projectDir, relativePath)
  }

  /**
   * A row of `build/starter-bazel-tests.json` turns the `jps_test` of its module into `starter_test`. The test compares
   * the whole BUILD file: the load of the macro, the attributes after `name` in the order of buildifier, and
   * `runtime_deps`. So `//:format.check` keeps the generated text.
   */
  @Test
  fun `a Starter test row writes starter_test in the attribute order of buildifier`() {
    val projectDir = Files.createTempDirectory("starter-test-build-file")
    projectDir.resolve(".ultimate.root.marker").writeText("")
    val communityDir = projectDir.resolve("community")
    getTestDataPath("MRI-4552").resolve("project").copyToRecursively(communityDir, followLinks = true, overwrite = false)
    communityDir.resolve(".idea").copyToRecursively(projectDir.resolve(".idea"), followLinks = true, overwrite = false)
    val modulesFile = projectDir.resolve(".idea/modules.xml")
    modulesFile.writeText(modulesFile.readText().replace("\$PROJECT_DIR\$/module/", "\$PROJECT_DIR\$/community/module/"))

    val buildServer = "intellij.tools.ide.starter.build.server"
    val product = "intellij.tools.ide.starter.product.idea"
    val lambdaFramework = "intellij.lambda.testFramework"
    addModuleWithTestDependencies(projectDir, "community/starter-build-server", buildServer, emptyList(), communityDir)
    addModuleWithTestDependencies(projectDir, "community/starter-product", product, emptyList(), communityDir)
    addModuleWithTestDependencies(projectDir, "community/lambda-framework", lambdaFramework, listOf(buildServer, product), communityDir)
    addModuleWithTestDependencies(projectDir, "community/lambda-plugin", "intellij.lambda.test.plugin", emptyList(), communityDir)
    addModuleWithTestDependencies(projectDir, "ultimate/starter-tests", "intellij.ultimate.starter.tests", listOf(lambdaFramework), communityDir)
    projectDir.resolve("ultimate/starter-tests/test/StarterTest.kt").createParentDirectories().writeText("class StarterTest\n")
    addModuleWithTestDependencies(projectDir, "ultimate/starter-tests-plugin", "intellij.ultimate.starter.tests.plugin", emptyList(), communityDir)
    addModuleWithTestDependencies(projectDir, "ultimate/extra-plugin", "intellij.ultimate.extra.plugin", emptyList(), communityDir)
    projectDir.resolve(STARTER_BAZEL_TESTS_RELATIVE_PATH).createParentDirectories().writeText("""
      {
        "products": {"$product": "idea"},
        "tests": {"intellij.ultimate.starter.tests": ["intellij.ultimate.extra.plugin"]}
      }
    """.trimIndent())

    generateMetadataProject(projectDir, communityOnly = false)

    assertEquals(STARTER_TEST_BUILD_FILE, projectDir.resolve("ultimate/starter-tests/BUILD.bazel").readText())
    assertEquals("""
      |{
      |    "generatedBy": "./build/jpsModelToBazel.cmd",
      |    "contextPlugins": {
      |        "idea": [
      |            "intellij.lambda.test.plugin",
      |            "intellij.ultimate.extra.plugin",
      |            "intellij.ultimate.starter.tests.plugin"
      |        ]
      |    }
      |}
      |
    """.trimMargin(), projectDir.resolve(STARTER_BAZEL_TESTS_GENERATED_RELATIVE_PATH).readText())
    if (softly.wasSuccess()) projectDir.deleteRecursively()
  }

  private fun addModuleWithTestDependencies(projectDir: Path, directory: String, moduleName: String, dependencies: List<String>, templateDir: Path) {
    val relativePath = "$directory/$moduleName.iml"
    val entries = dependencies.joinToString(separator = "") { "    <orderEntry type=\"module\" module-name=\"$it\" scope=\"TEST\" />\n" }
    val iml = templateDir.resolve("module/intellij.module.iml").readText().replaceFirst("  </component>", "$entries  </component>")
    projectDir.resolve(relativePath).createParentDirectories().writeText(iml)
    registerModule(projectDir, relativePath)
  }

  @Test
  fun `standalone community repository rejects unknown content module without plugin section`() {
    val projectDir = Files.createTempDirectory("ij-plugin-unknown-content-module")
    getTestDataPath("ij-plugin-target").resolve("project").copyToRecursively(projectDir, followLinks = true, overwrite = false)
    val pluginXml = projectDir.resolve("plugin/resources/META-INF/plugin.xml")
    pluginXml.writeText(pluginXml.readText().replace(
      "<module name=\"intellij.module\"/>",
      "<module name=\"intellij.module\"/>\n    <module name=\"intellij.ultimate.split\"/>",
    ))

    val exception = assertThrows(IllegalStateException::class.java) {
      generateMetadataProject(projectDir)
    }
    softly.assertThat(exception.message)
      .contains("[intellij.ultimate.split]")
      .contains("Run ./build/jpsModelToBazel.cmd in the ultimate repository")
    assertTrue("The generator must not save module files when a plugin section cannot be generated", !Files.exists(projectDir.resolve("plugin/BUILD.bazel")))
    if (softly.wasSuccess()) projectDir.deleteRecursively()
  }

  @Test
  fun `missing skipped module owner is rejected before saving`() {
    val projectDir = createMetadataProject()
    addMetadataModule(projectDir, "platform/build-scripts/bazel", "intellij.platform.buildScripts.bazel")
    val exception = assertThrows(IllegalStateException::class.java) {
      generateMetadataProject(projectDir)
    }
    softly.assertThat(exception.message)
      .contains("Missing original BUILD.bazel owner for skipped module intellij.platform.buildScripts.bazel")
      .contains(projectDir.resolve("platform/build-scripts/bazel/BUILD.bazel").toString())
    assertTrue("The generator must not save module files when a skipped owner is missing", !Files.exists(projectDir.resolve("module/BUILD.bazel")))
    if (softly.wasSuccess()) projectDir.deleteRecursively()
  }

  @Test
  fun `module with both production and test roots is rejected`() {
    val projectDir = createMetadataProject()
    // the template module has a test source root only, add a production resource root to it
    val imlFile = projectDir.resolve("module/intellij.module.iml")
    imlFile.writeText(
      """
      <?xml version="1.0" encoding="UTF-8"?>
      <module type="JAVA_MODULE" version="4">
        <component name="NewModuleRootManager" inherit-compiler-output="true">
          <exclude-output />
          <content url="file://${'$'}MODULE_DIR${'$'}">
            <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/resources" type="java-resource" />
            <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/test" isTestSource="true" />
          </content>
          <orderEntry type="jdk" jdkName="jbr-17" jdkType="JavaSDK" />
          <orderEntry type="sourceFolder" forTests="false" />
        </component>
      </module>
      """.trimIndent() + "\n"
    )
    val exception = assertThrows(IllegalArgumentException::class.java) {
      generateMetadataProject(projectDir)
    }
    softly.assertThat(exception.message)
      .contains("module must not have both production and test source roots")
      .contains("intellij.module.iml")
    assertTrue("The generator must not save module files when a module has both production and test source roots", !Files.exists(projectDir.resolve("module/BUILD.bazel")))
    if (softly.wasSuccess()) projectDir.deleteRecursively()
  }

  @Test
  fun `annotation processing profile maps a processor library to a java_plugin in plugins`() {
    val projectDir = createMetadataProject()
    enableAnnotationProcessingProfile(projectDir)
    addProcessorLibrary(projectDir)
    generateMetadataProject(projectDir)
    val generatedContent = projectDir.resolve("module/BUILD.bazel").readText()
    softly.assertThat(generatedContent)
      .describedAs("the test library target gets the java_plugin of the processor library")
      .contains("plugins = [\"@lib//:jmh-benchmark-processor\"]")
    softly.assertThat(generatedContent)
      .describedAs("the enabled profile keeps annotation processing on in the javac options")
      .contains("no_proc = False")
    if (softly.wasSuccess()) projectDir.deleteRecursively()
  }

  @Test
  fun `annotation processing profile without a processor library is rejected`() {
    val projectDir = createMetadataProject()
    enableAnnotationProcessingProfile(projectDir)
    val exception = assertThrows(IllegalArgumentException::class.java) {
      generateMetadataProject(projectDir)
    }
    softly.assertThat(exception.message)
      .contains("intellij.module")
      .contains("processor libraries")
    if (softly.wasSuccess()) projectDir.deleteRecursively()
  }

  /**
   * Enables the `jmh` annotation processing profile for `intellij.module`. The generated javac options require the
   * project language level 25, so the helper sets it too.
   */
  private fun enableAnnotationProcessingProfile(projectDir: Path) {
    projectDir.resolve(".idea/misc.xml").writeText(
      """
      <?xml version="1.0" encoding="UTF-8"?>
      <project version="4">
        <component name="ProjectRootManager" version="2" languageLevel="JDK_25" />
      </project>
      """.trimIndent() + "\n"
    )
    projectDir.resolve(".idea/compiler.xml").writeText(
      """
      <?xml version="1.0" encoding="UTF-8"?>
      <project version="4">
        <component name="CompilerConfiguration">
          <annotationProcessing>
            <profile name="jmh" enabled="true">
              <module name="intellij.module" />
            </profile>
          </annotationProcessing>
        </component>
      </project>
      """.trimIndent() + "\n"
    )
  }

  /** Adds the project library `jmh-generator-annprocess` with an in-tree jar, and a TEST dependency on it to the module. */
  private fun addProcessorLibrary(projectDir: Path) {
    projectDir.resolve("mylibs/jmh-generator-annprocess-1.37.jar").createParentDirectories().writeText("jar")
    projectDir.resolve(".idea/libraries/jmh_generator_annprocess.xml").createParentDirectories().writeText(
      """
      <component name="libraryTable">
        <library name="jmh-generator-annprocess">
          <CLASSES>
            <root url="jar://${'$'}PROJECT_DIR${'$'}/mylibs/jmh-generator-annprocess-1.37.jar!/" />
          </CLASSES>
          <JAVADOC />
          <SOURCES />
        </library>
      </component>
      """.trimIndent() + "\n"
    )
    val imlFile = projectDir.resolve("module/intellij.module.iml")
    val sourceFolderEntry = """<orderEntry type="sourceFolder" forTests="false" />"""
    val libraryEntry = """<orderEntry type="library" scope="TEST" name="jmh-generator-annprocess" level="project" />"""
    imlFile.writeText(imlFile.readText().replace(sourceFolderEntry, "$sourceFolderEntry\n    $libraryEntry"))
  }

  @Test
  fun `BUILD cleanup retains a skipped owner from a stale manifest`() {
    val projectDir = createMetadataProject()
    val directory = "platform/build-scripts/bazel"
    addMetadataModule(projectDir, directory, "intellij.platform.buildScripts.bazel")
    val owner = projectDir.resolve("$directory/BUILD.bazel")
    owner.writeText("filegroup(name = \"handwritten\")\n")
    repeat(3) {
      generateMetadataProject(projectDir)
      assertEquals("filegroup(name = \"handwritten\")\n", owner.readText())
    }

    val obsoleteOwner = projectDir.resolve("obsolete/BUILD.bazel")
    obsoleteOwner.createParentDirectories().writeText("filegroup(name = \"obsolete\")\n")
    val manifest = projectDir.resolve(BAZEL_GENERATED_FILE_LIST_RELATIVE_PATH)
    manifest.writeText("module\n$directory\nobsolete\n")
    repeat(2) {
      generateMetadataProject(projectDir)
      assertEquals("filegroup(name = \"handwritten\")\n", owner.readText())
      assertEquals("module intellij.module", manifest.readText())
      assertTrue("The generator must still delete an obsolete owner", !Files.exists(obsoleteOwner))
    }
    projectDir.deleteRecursively()
  }

  @Test
  fun `BUILD cleanup retains an owner that changes from generated to skipped`() {
    val projectDir = createMetadataProject()
    generateMetadataProject(projectDir)
    val owner = projectDir.resolve("module/BUILD.bazel")
    val original = owner.readText()
    val manifest = projectDir.resolve(BAZEL_GENERATED_FILE_LIST_RELATIVE_PATH)
    assertEquals("module intellij.module", manifest.readText())

    val newName = "intellij.platform.buildScripts.bazel.iml"
    projectDir.resolve("module/intellij.module.iml").moveTo(projectDir.resolve("module/$newName"))
    val modules = projectDir.resolve(".idea/modules.xml")
    modules.writeText(modules.readText().replace("intellij.module.iml", newName))
    repeat(2) {
      generateMetadataProject(projectDir)
      assertEquals(original, owner.readText())
      assertEquals("", manifest.readText())
    }
    projectDir.deleteRecursively()
  }

  private fun createMetadataProject(): Path {
    val projectDir = Files.createTempDirectory("build-metadata")
    getTestDataPath("MRI-4552").resolve("project").copyToRecursively(projectDir, followLinks = true, overwrite = false)
    return projectDir
  }

  private fun addMetadataModule(projectDir: Path, directory: String, moduleName: String, templateDir: Path = projectDir) {
    val relativePath = "$directory/$moduleName.iml"
    projectDir.resolve(relativePath).createParentDirectories().writeText(templateDir.resolve("module/intellij.module.iml").readText())
    registerModule(projectDir, relativePath)
  }

  private fun registerModule(projectDir: Path, relativePath: String) {
    val modulesFile = projectDir.resolve(".idea/modules.xml")
    val entry = "<module fileurl=\"file://\$PROJECT_DIR\$/$relativePath\" filepath=\"\$PROJECT_DIR\$/$relativePath\" />"
    modulesFile.writeText(modulesFile.readText().replace("</modules>", "$entry\n    </modules>"))
  }

  private fun generateMetadataProject(projectDir: Path, communityOnly: Boolean = true) {
    JpsModuleToBazel.main(
      arrayOf(
        "--workspace_directory=$projectDir",
        "--run_without_ultimate_root=$communityOnly",
        "--default-custom-modules=false",
        "--m2-repo=${projectDir.resolve("m2-repo")}",
      )
    )
    for (buildFile in projectDir.walk().filter { it.name == "BUILD.bazel" }) {
      softly.assertThat(buildFile.readText())
        .describedAs("No BUILD metadata helper or section in $buildFile")
        .doesNotContain("jps_model_build_file", "### auto-generated section `jps model build file`")
    }
  }

  /**
   * The content modules of an `ij_plugin` plugin, with and without module libraries to pack.
   *
   * `intellij.libraries.example` declares three module libraries, which become the `packed_deps` of its
   * `ij_plugin_module` in `orderEntry` order. `intellij.libraries.refused` declares none, so it has nothing to pack and
   * stays a plain `jvm_library`.
   */
  @Test fun ijPluginModulePackedDeps() = doTest("ij-plugin-module-packed-deps")

  /**
   * IJPL-259523: in the standalone community repository, no `ij_plugin` target includes `intellij.libraries.example`.
   * The existing BUILD file declares its target with `ij_plugin_module`, so the generator keeps this rule and adds `packed_deps`.
   */
  @Test fun ijPluginModuleCommunityOnly() = doTest("ij-plugin-module-community-only", allowBuildBazelFilesInTestDataProject = true)

  private fun doTest(
    testName: String,
    runWithoutUltimateRoot: Boolean = true,
    defaultCustomModules: Boolean = false,
    allowBuildBazelFilesInTestDataProject: Boolean = false,
  ) {
    val testDataPath = getTestDataPath(testName)

    val projectDataPath = testDataPath.resolve("project")
    assertTrue("$projectDataPath is not a directory", projectDataPath.isDirectory())
    if (!allowBuildBazelFilesInTestDataProject) {
      for (path in projectDataPath.walk()) {
        check(!path.name.startsWith(TILDE_BUILD_PREFIX)) {
          "Initial project dir is not expected to contain $TILDE_BUILD_PREFIX files, but $path is"
        }
      }
    }

    val expectedDataPath = testDataPath.resolve("expected")
    assertTrue("$expectedDataPath is not a directory", expectedDataPath.isDirectory())

    // can be missing
    val m2RepoPath = testDataPath.resolve("m2-repo")

    val tempDir = Files.createTempDirectory("test-$testName")
    projectDataPath.copyToRecursively(tempDir, followLinks = true, overwrite = false)

    val bazelTargetsBeforeRunningGenerator = Files.createTempFile("bazel-targets-before-running-generator", ".json")
    JpsModuleToBazelTargetsOnly.main(
      arrayOf(
        "--manifest=${createManifest(tempDir)}",
        "--default-custom-modules=$defaultCustomModules",
        "--output=$bazelTargetsBeforeRunningGenerator",
      )
    )

    compareDirectoriesWithoutMutation(projectDataPath, tempDir, "targets-only must not modify the project tree")

    if (allowBuildBazelFilesInTestDataProject) {
      for (path in tempDir.walk()) {
        if (path.name.startsWith(TILDE_BUILD_PREFIX)) {
          path.moveTo(path.resolveSibling(path.name.removePrefix(TILDE_BUILD_PREFIX)))
        }
      }
    }

    JpsModuleToBazel.main(
      arrayOf(
        "--workspace_directory=$tempDir",
        "--run_without_ultimate_root=$runWithoutUltimateRoot",
        "--default-custom-modules=$defaultCustomModules",
        "--m2-repo=$m2RepoPath",
      )
    )

    for (path in tempDir.walk()) {
      // mangle names in output dir so file names will be the same as in expectedDataPath (with ~)
      if (path.name == "BUILD.bazel") {
        path.moveTo(path.resolveSibling(TILDE_BUILD_PREFIX + path.name))
      }
    }

    val bazelTargetsAfterRunningGenerator = Files.createTempFile("bazel-targets-after-running-generator", ".json")
    JpsModuleToBazelTargetsOnly.main(
      arrayOf(
        "--manifest=${createManifest(tempDir)}",
        "--default-custom-modules=$defaultCustomModules",
        "--output=$bazelTargetsAfterRunningGenerator",
      )
    )

    assertAndRemoveSameFiles(projectDataPath, tempDir, allowBuildBazelFilesInTestDataProject)
    compareDirectories(expectedDataPath, tempDir)

    val bazelTargetsFromGenerator = tempDir.resolve("build").resolve("bazel-targets.json")
    softly.assertThat(bazelTargetsAfterRunningGenerator.readText())
      .withFailMessage {
        "Actual $bazelTargetsAfterRunningGenerator targets file is different from generated file at $bazelTargetsFromGenerator"
      }
      .isEqualTo(bazelTargetsFromGenerator.readText())
    softly.assertThat(bazelTargetsBeforeRunningGenerator.readText())
      .withFailMessage {
        "Actual $bazelTargetsBeforeRunningGenerator targets file is different from generated file at $bazelTargetsFromGenerator"
      }
      .isEqualTo(bazelTargetsFromGenerator.readText())

    // do not delete tempDir on tests failure, it is used in IDE to update expected file
    if (softly.wasSuccess()) {
      tempDir.deleteRecursively()
    }
  }

  @Test
  fun `MRI-4103 generator produces a diff if checkout directory is named main`() {
    val testName = "MRI-4103"

    val testDataPath = getTestDataPath(testName)

    val projectDataPath = testDataPath.resolve("project")
    assertTrue("$projectDataPath is not a directory", projectDataPath.isDirectory())

    val normalizedProjectDir = Files.createTempDirectory("project-$testName")
    projectDataPath.copyToRecursively(normalizedProjectDir, followLinks = true, overwrite = false)
    restoreBuildFileNames(normalizedProjectDir)

    val tempWorkspaceBaseDir = Files.createTempDirectory("test-$testName")
    val tempWorkspaceDir = tempWorkspaceBaseDir.resolve("main")
    Files.createDirectories(tempWorkspaceDir)
    val tempCommunityDir = tempWorkspaceDir.resolve("community")
    normalizedProjectDir.copyToRecursively(tempCommunityDir, followLinks = true, overwrite = false)

    JpsModuleToBazel.main(
      arrayOf(
        "--workspace_directory=$tempWorkspaceDir",
        "--run_without_ultimate_root=true",
        "--default-custom-modules=false",
        "--m2-repo=${testDataPath.resolve("m2-repo")}",
      )
    )

    assertFilesEqual(
      tempCommunityDir.resolve("BUILD.bazel"),
      normalizedProjectDir.resolve("BUILD.bazel"),
      "Generator should not modify existing project model files"
    )

    // do not delete tempDir on tests failure, it is used in IDE to update expected file
    if (softly.wasSuccess()) {
      tempWorkspaceBaseDir.deleteRecursively()
      normalizedProjectDir.deleteRecursively()
    }
  }

  @Test
  fun `MRI-4552 generator emits jps_test load for a module with test sources`() {
    val testName = "MRI-4552"
    val testDataPath = getTestDataPath(testName)

    val projectDataPath = testDataPath.resolve("project")
    assertTrue("$projectDataPath is not a directory", projectDataPath.isDirectory())

    val tempDir = Files.createTempDirectory("test-$testName")
    projectDataPath.copyToRecursively(tempDir, followLinks = true, overwrite = false)

    JpsModuleToBazel.main(
      arrayOf(
        "--workspace_directory=$tempDir",
        "--run_without_ultimate_root=true",
        "--default-custom-modules=false",
        "--m2-repo=${tempDir.resolve("m2-repo")}",
      )
    )

    val generatedBuildFile = tempDir.resolve("module").resolve("BUILD.bazel")
    assertTrue("Generated $generatedBuildFile is missing", Files.exists(generatedBuildFile))
    val generatedContent = generatedBuildFile.readText()

    // The module declares a test source root, so a jps_test target must be generated.
    softly.assertThat(generatedContent)
      .describedAs("jps_test target must be generated for a module with test sources")
      .contains("jps_test(")
    // The matching load statement must be present as well, otherwise Bazel fails with
    // "name 'jps_test' is not defined" when the BUILD.bazel is freshly generated (MRI-4552).
    softly.assertThat(generatedContent)
      .describedAs("jps_test load statement must be present so the generated BUILD.bazel compiles")
      .contains("""load("@community//build:tests-options.bzl", "jps_test")""")

    // do not delete tempDir on tests failure, it is used in IDE to inspect the generated output
    if (softly.wasSuccess()) {
      tempDir.deleteRecursively()
    }
  }

  @Test
  fun `MRI-4647 generator translates -Werror facet option to warn = error`() {
    val testName = "MRI-4647"
    val testDataPath = getTestDataPath(testName)

    val projectDataPath = testDataPath.resolve("project")
    assertTrue("$projectDataPath is not a directory", projectDataPath.isDirectory())

    val tempDir = Files.createTempDirectory("test-$testName")
    projectDataPath.copyToRecursively(tempDir, followLinks = true, overwrite = false)

    JpsModuleToBazel.main(
      arrayOf(
        "--workspace_directory=$tempDir",
        "--run_without_ultimate_root=true",
        "--default-custom-modules=false",
        "--m2-repo=${tempDir.resolve("m2-repo")}",
      )
    )

    val generatedBuildFile = tempDir.resolve("module").resolve("BUILD.bazel")
    assertTrue("Generated $generatedBuildFile is missing", Files.exists(generatedBuildFile))
    val generatedContent = generatedBuildFile.readText()

    // The module's Kotlin facet sets -Werror (allWarningsAsErrors), so a custom kotlinc options
    // target must be generated for it.
    softly.assertThat(generatedContent)
      .describedAs("create_kotlinc_options target must be generated for a module with a -Werror facet option")
      .contains("create_kotlinc_options(")
    // -Werror must be translated to warn = "error", which the JPS incremental worker turns back into -Werror.
    softly.assertThat(generatedContent)
      .describedAs("-Werror facet option must be translated to warn = \"error\"")
      .contains("warn = \"error\"")

    // do not delete tempDir on tests failure, it is used in IDE to inspect the generated output
    if (softly.wasSuccess()) {
      tempDir.deleteRecursively()
    }
  }

  @Test
  fun `MRI-4701 generator translates -Xwarning-level facet option to x_warning_level`() {
    val testName = "MRI-4701"
    val testDataPath = getTestDataPath(testName)

    val projectDataPath = testDataPath.resolve("project")
    assertTrue("$projectDataPath is not a directory", projectDataPath.isDirectory())

    val tempDir = Files.createTempDirectory("test-$testName")
    projectDataPath.copyToRecursively(tempDir, followLinks = true, overwrite = false)

    JpsModuleToBazel.main(
      arrayOf(
        "--workspace_directory=$tempDir",
        "--run_without_ultimate_root=true",
        "--default-custom-modules=false",
        "--m2-repo=${tempDir.resolve("m2-repo")}",
      )
    )

    val generatedBuildFile = tempDir.resolve("module").resolve("BUILD.bazel")
    assertTrue("Generated $generatedBuildFile is missing", Files.exists(generatedBuildFile))
    val generatedContent = generatedBuildFile.readText()

    // The module's Kotlin facet sets -Xwarning-level=DEPRECATION:warning, so a custom kotlinc options
    // target must be generated for it.
    softly.assertThat(generatedContent)
      .describedAs("create_kotlinc_options target must be generated for a module with a -Xwarning-level facet option")
      .contains("create_kotlinc_options(")
    // -Xwarning-level must be translated to x_warning_level, which the JPS incremental worker turns back into -Xwarning-level.
    softly.assertThat(generatedContent)
      .describedAs("-Xwarning-level facet option must be translated to x_warning_level entries")
      .contains("x_warning_level = [")
    softly.assertThat(generatedContent)
      .describedAs("the DEPRECATION:warning level must be preserved")
      .contains("\"DEPRECATION:warning\"")
    // the facet also sets -Werror, which must keep working alongside the per-diagnostic override.
    softly.assertThat(generatedContent)
      .describedAs("-Werror facet option must still be translated to warn = \"error\"")
      .contains("warn = \"error\"")

    // do not delete tempDir on tests failure, it is used in IDE to inspect the generated output
    if (softly.wasSuccess()) {
      tempDir.deleteRecursively()
    }
  }

  @Test
  fun `generator preserves JSR-305 nullability modes from a facet`() {
    val projectDir = Files.createTempDirectory("jsr305-options")
    getTestDataPath("MRI-4701").resolve("project").copyToRecursively(projectDir, followLinks = true, overwrite = false)
    val moduleFile = projectDir.resolve("module/intellij.module.iml")
    moduleFile.writeText(moduleFile.readText().replace(
      "-Xjvm-default=all",
      "-Xjvm-default=all -Xjsr305=strict,under-migration:warn,@org.example.Nullable:ignore",
    ))

    generateMetadataProject(projectDir)

    softly.assertThat(projectDir.resolve("module/BUILD.bazel").readText())
      .contains("x_jsr305 = [")
      .contains("\"strict\"")
      .contains("\"under-migration:warn\"")
      .contains("\"@org.example.Nullable:ignore\"")
    if (softly.wasSuccess()) projectDir.deleteRecursively()
  }

  private fun createManifest(projectDir: Path): Path {
    val manifest = Files.createTempFile("manifest", ".txt")
    val lines = mutableListOf<String>()
    for (path in projectDir.walk()) {
      if (path.isDirectory()) continue
      val relativePath = projectDir.relativize(path).toString()
      lines.add("copy\t${path.toAbsolutePath()}\t$relativePath")
    }
    manifest.writeText(lines.joinToString("\n"))
    return manifest
  }

  private fun getTestDataPath(testName: String): Path {
    return Path.of(requireEnv("TEST_SRCDIR"), requireEnv(TEST_DATA_MARKER_ENV)).parent.resolve(testName).normalize()
  }

  private fun requireEnv(name: String): String {
    val value = System.getenv(name)
    assertTrue("Missing $name env variable in bazel test environment", !value.isNullOrBlank())
    return value.orEmpty()
  }

  private fun restoreBuildFileNames(dir: Path) {
    val buildFilesToRestore = dir.walk()
      .filter { it.name == "${TILDE_BUILD_PREFIX}BUILD.bazel" }
      .toList()
    for (path in buildFilesToRestore) {
      path.moveTo(path.resolveSibling(path.name.removePrefix(TILDE_BUILD_PREFIX)))
    }
  }

  private fun assertFilesEqual(actualPath: Path, expectedPath: Path, messagePrefix: String) {
    val actualText = actualPath.readText()
    val expectedText = expectedPath.readText()
    if (actualText == expectedText) {
      return
    }

    softly.assertThat(false)
      .withFailMessage(buildFileMismatchMessage(messagePrefix, actualPath, expectedPath, actualText, expectedText))
      .isTrue()
  }

  private fun buildFileMismatchMessage(
    messagePrefix: String,
    actualPath: Path,
    expectedPath: Path,
    actualText: String,
    expectedText: String,
  ): String {
    val firstDifference = findFirstDifference(expectedText, actualText)
    return buildString {
      appendLine(messagePrefix)
      appendLine("Expected file: $expectedPath")
      appendLine("Actual file: $actualPath")
      appendLine(firstDifference)
      appendLine("Expected length=${expectedText.length}, trailing newline=${expectedText.endsWith('\n')}")
      appendLine("Actual length=${actualText.length}, trailing newline=${actualText.endsWith('\n')}")
      appendLine("--- Expected content ---")
      appendLine(renderTextWithLineNumbers(expectedText))
      appendLine("--- Actual content ---")
      append(renderTextWithLineNumbers(actualText))
    }
  }

  private fun findFirstDifference(expectedText: String, actualText: String): String {
    val firstDifferentIndex = expectedText.indices.firstOrNull { index -> expectedText[index] != actualText.getOrNull(index) }
                              ?: if (expectedText.length != actualText.length) minOf(expectedText.length, actualText.length) else null
    if (firstDifferentIndex == null) {
      return "First difference: none found"
    }

    val line = expectedText.take(firstDifferentIndex).count { it == '\n' } + 1
    val column = firstDifferentIndex - (expectedText.lastIndexOf('\n', firstDifferentIndex - 1).takeIf { it >= 0 } ?: -1)
    val expectedChar = expectedText.getOrNull(firstDifferentIndex).debugDisplay()
    val actualChar = actualText.getOrNull(firstDifferentIndex).debugDisplay()
    return "First difference at line $line, column $column: expected $expectedChar, actual $actualChar"
  }

  private fun renderTextWithLineNumbers(text: String): String {
    return text.lineSequence().mapIndexed { index, line -> "${index + 1}: $line" }.joinToString("\n").ifEmpty { "<empty>" }
  }

  private fun Char?.debugDisplay(): String = when (this) {
    null -> "<EOF>"
    '\n' -> "\\n"
    '\r' -> "\\r"
    '\t' -> "\\t"
    else -> "'$this'"
  }

  private fun assertAndRemoveSameFiles(initialProjectDir: Path, testOutputDir: Path, allowBuildBazelFilesInTestDataProject: Boolean) {
    for (initialProjectChildPath in initialProjectDir.listDirectoryEntries()) {
      val outputChildPath = testOutputDir.resolve(initialProjectChildPath.name)
      if (initialProjectChildPath.isDirectory()) {
        check(outputChildPath.isDirectory()) {
           "$outputChildPath is not a directory, but $initialProjectChildPath is"
        }

        assertAndRemoveSameFiles(initialProjectChildPath, outputChildPath, allowBuildBazelFilesInTestDataProject)
      }
      else if (outputChildPath.readText() == initialProjectChildPath.readText()) {
        outputChildPath.deleteExisting()
      }
      else if (!(allowBuildBazelFilesInTestDataProject && initialProjectChildPath.name.startsWith(TILDE_BUILD_PREFIX))) {
        assertFilesEqual(outputChildPath, initialProjectChildPath,
                         "Generator should not modify existing project model files")
      }
    }
  }

  private fun compareDirectories(expected: Path, actual: Path) {
    val expectedChildren = if (expected.isDirectory()) expected.listDirectoryEntries().map { it.name }.toSet() else emptySet()
    val actualChildren = if (actual.isDirectory()) actual.listDirectoryEntries().map { it.name }.toSet() else emptySet()

    for (child in (expectedChildren - actualChildren)) {
      val actualChildPath = actual.resolve(child)
      val expectedChildPath = expected.resolve(child)
      if (expectedChildPath.isDirectory()) {
        // "Expected directory $expectedChild is missing in $actual"
        // proceed to report all files in there
        compareDirectories(expectedChildPath, actualChildPath)
      }
      else {
        actualChildPath.createParentDirectories().writeText("")
        softly.fail("Expected file $expectedChildPath is missing at $actualChildPath")
      }
    }

    for (child in (actualChildren - expectedChildren)) {
      val actualChildPath = actual.resolve(child)
      val expectedChildPath = expected.resolve(child)
      if (actualChildPath.isDirectory()) {
        // Actual directory $actualChild is unexpected at $expected
        // proceed to report all files in there
        compareDirectories(expectedChildPath, actualChildPath)
      }
      else {
        softly.fail("Actual file $actualChildPath is unexpected at $expectedChildPath")
      }
    }

    for (child in actualChildren.intersect(expectedChildren)) {
      val actualChildPath = actual.resolve(child)
      val expectedChildPath = expected.resolve(child)
      if (actualChildPath.isDirectory()) {
        // compare deeply
        compareDirectories(expectedChildPath, actualChildPath)
      }
      else {
        assertFilesEqual(actualChildPath, expectedChildPath,
                         "Generated output differs from expected snapshot")
      }
    }
  }

  private fun compareDirectoriesWithoutMutation(expected: Path, actual: Path, messagePrefix: String) {
    val expectedChildren = if (expected.isDirectory()) expected.listDirectoryEntries().map { it.name }.toSet() else emptySet()
    val actualChildren = if (actual.isDirectory()) actual.listDirectoryEntries().map { it.name }.toSet() else emptySet()

    softly.assertThat(expectedChildren - actualChildren)
      .describedAs("$messagePrefix: missing entries in $actual compared with $expected")
      .isEmpty()
    softly.assertThat(actualChildren - expectedChildren)
      .describedAs("$messagePrefix: unexpected entries in $actual compared with $expected")
      .isEmpty()

    for (child in actualChildren.intersect(expectedChildren)) {
      val actualChildPath = actual.resolve(child)
      val expectedChildPath = expected.resolve(child)
      if (actualChildPath.isDirectory()) {
        compareDirectoriesWithoutMutation(expectedChildPath, actualChildPath, messagePrefix)
      }
      else {
        assertFilesEqual(actualChildPath, expectedChildPath, messagePrefix)
      }
    }
  }
}
