// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.entry
import org.jetbrains.intellij.build.impl.BazelTargetsInfo
import org.jetbrains.jps.model.JpsElementFactory
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

/**
 * The `ij_plugin` conformance of a plugin layout, the allowlist of the plugins whose component is their `ij_plugin`
 * target, and the report of a half.
 */
class DistIjPluginComponentsTest {
  @TempDir
  lateinit var dir: Path

  private val index: DistBazelIndex by lazy {
    syntheticIndex(
      dir,
      "intellij.c" to "//plugins/c:c.jar",
      "intellij.c.content" to "@community//plugins/c/content:content.jar",
      "intellij.c.helper" to "//plugins/c/helper:helper.jar",
    )
  }

  private val libraryJars = mapOf(
    "@lib//:c-utils" to listOf("c-utils-1.2.3.jar"),
    "@lib//:c-pair" to listOf("c-first-1.0.jar", "c-second-1.0.jar"),
  )

  private val declaration = IjPluginDeclaration(label = "//plugins/c:c_plugin", directoryName = null)

  @Test
  fun `a plugin with the jars of the convention conforms`() {
    val conformance = check(packaging(jars = mapOf("lib/c.jar" to listOf("intellij.c"), "lib/c-utils.jar" to listOf("@lib//:c-utils"))))

    assertThat(conformance.conforming).isTrue()
    assertThat(conformance.ijPluginLabel).isEqualTo("//plugins/c:c_plugin")
  }

  @Test
  fun `a content module with a package and one jar conforms in the main jar, and another module there does not`() {
    val merged = packaging(jars = mapOf("lib/c.jar" to listOf("intellij.c", "intellij.c.content")))
    val separate = packaging(moduleJarPaths = mapOf("intellij.c.content" to "lib/modules/intellij.c.content.jar"))
    val helper = check(packaging(jars = mapOf("lib/c.jar" to listOf("intellij.c", "intellij.c.helper"))))

    assertThat(check(merged, baseline = withContent(), moduleFacts = facts(packages = setOf("intellij.c.content"))).conforming).isTrue()
    assertThat(check(separate, baseline = withContent(), moduleFacts = facts(packages = setOf("intellij.c.content"))).deviations.map { it.toString() })
      .containsExactly("a content module placement other than the one its descriptors give: " +
                       "intellij.c.content at lib/modules/intellij.c.content.jar, and its descriptors place it at lib/c.jar")
    // A module with packed libraries has more than one jar, so the bridge does not merge it.
    assertThat(check(merged, baseline = withContent(), moduleFacts = facts(packages = setOf("intellij.c.content"), packedDeps = setOf("intellij.c.content")))
                 .deviations.map { it.toString() })
      .containsExactly("a content module placement other than the one its descriptors give: " +
                       "intellij.c.content at lib/c.jar, and its descriptors place it at lib/modules/intellij.c.content.jar")
    assertThat(check(merged, baseline = withContent()).deviations.map { it.deviation }).containsExactly(IjPluginDeviation.CONTENT_MODULE_PLACEMENT)
    assertThat(helper.deviations.map { it.toString() })
      .containsExactly("a module in a jar other than the main jar or its content module jar: lib/c.jar holds intellij.c.helper")
  }

  @Test
  fun `each jar that differs from the convention names its deviation`() {
    val conformance = check(packaging(jars = mapOf(
      "lib/c-plugin.jar" to listOf("intellij.c", "@lib//:c-utils"),
      "lib/ext/c-utils.jar" to listOf("@lib//:c-utils"),
      "lib/helper.jar" to listOf("intellij.c.helper"),
      "lib/both.jar" to listOf("@lib//:c-utils", "@lib//:c-pair"),
      "lib/pair.jar" to listOf("@lib//:c-pair"),
      "lib/unknown.jar" to listOf("@lib//:unknown"),
      "lib/c-utils-1.2.3.jar" to listOf("@lib//:c-utils"),
    )))

    assertThat(conformance.deviations.map { it.deviation }).containsExactly(
      IjPluginDeviation.MAIN_JAR_NAME,
      IjPluginDeviation.LIBRARY_IN_MAIN_JAR,
      IjPluginDeviation.JAR_IN_SUBDIRECTORY,
      IjPluginDeviation.MODULE_IN_OTHER_JAR,
      IjPluginDeviation.LIBRARIES_IN_ONE_JAR,
      IjPluginDeviation.LIBRARY_OF_SEVERAL_JARS,
      IjPluginDeviation.UNKNOWN_LIBRARY,
      IjPluginDeviation.LIBRARY_JAR_NAME,
    )
    assertThat(conformance.deviations.first().toString()).isEqualTo("a main jar name other than the convention: lib/c-plugin.jar, and the convention is lib/c.jar")
    assertThat(conformance.deviations.last().toString())
      .isEqualTo("a library jar name other than the convention: lib/c-utils-1.2.3.jar, and the convention is lib/c-utils.jar")
  }

  @Test
  fun `a tree copy conforms only when the non_classpath_data states the same tree at the same destination`() {
    for (file in listOf("plugins/c/dist/adapter/main.js", "plugins/c/dist/adapter/lib/util.js", "plugins/c/dist/adapter/nested/BUILD.bazel")) {
      Files.createDirectories(dir.resolve(file).parent)
      Files.writeString(dir.resolve(file), "")
    }
    val packaging = packaging(files = mapOf("adapter" to "//plugins/c:dist_resources"), filePrefixes = mapOf("adapter" to "plugins/c/dist/adapter"))
    val tree = IjPluginCopy(destination = "adapter", source = dir.resolve("plugins/c/dist/adapter"), directory = true, mode = 420)
    // A tree of the parent directory at the plugin root places the same files.
    val parentTree = IjPluginCopy(destination = "", source = dir.resolve("plugins/c/dist"), directory = true, mode = 420)

    assertThat(check(packaging, moduleFacts = facts(copies = listOf(tree))).conforming).isTrue()
    assertThat(check(packaging(files = mapOf("dist" to "//plugins/c:dist_resources"), filePrefixes = mapOf("dist" to "plugins/c/dist")),
                     moduleFacts = facts(copies = listOf(parentTree.copy(destination = "dist")))).conforming).isTrue()
    assertThat(check(packaging, moduleFacts = facts(copies = listOf(tree.copy(destination = "other")))).deviations.map { it.deviation })
      .containsExactly(IjPluginDeviation.COPIES_DIFFER)
    // The file of the nested package is outside the tree.
    assertThat(check(packaging).deviations.map { it.toString() }).containsExactly(
      "copied files that the non_classpath_data of the plugin modules states differently: only the plan copies [" +
      "file adapter/lib/util.js from ${dir.resolve("plugins/c/dist/adapter/lib/util.js")} mode 644, " +
      "file adapter/main.js from ${dir.resolve("plugins/c/dist/adapter/main.js")} mode 644], only the non_classpath_data copies []",
    )
    // A copy that only the non_classpath_data states would reach the plugin directory under the bridge.
    assertThat(check(packaging(), moduleFacts = facts(copies = listOf(tree))).deviations.map { it.deviation }).containsExactly(IjPluginDeviation.COPIES_DIFFER)
  }

  @Test
  fun `a tree from an external repository is unread regardless of its prefix`() {
    Files.writeString(Files.createDirectories(dir.resolve("promo")).resolve("image.png"), "")
    for (prefix in listOf("", "promo")) {
      val packaging = packaging(files = mapOf("images" to "@external//:files"), filePrefixes = mapOf("images" to prefix))

      assertThat(check(packaging).deviations.map { it.toString() }).describedAs(prefix).containsExactly(
        "a copy or a non_classpath_data entry that the generator cannot compare: the target @external//:files at images",
      )
    }
  }

  @Test
  fun `a tree prefix is relative to the repository of its label`() {
    val source = Files.createDirectories(dir.resolve("community/plugins/c/assets")).resolve("image.png")
    Files.createFile(source)
    val packaging = packaging(files = mapOf("images" to "@community//plugins/c:dist_resources"), filePrefixes = mapOf("images" to "plugins/c/assets"))
    val file = IjPluginCopy(destination = "images/image.png", source = source, directory = false, mode = 420)

    assertThat(check(packaging, moduleFacts = facts(copies = listOf(file))).conforming).isTrue()
    assertThat(check(packaging, moduleFacts = facts(copies = listOf(file.copy(mode = 493)))).deviations.map { it.deviation })
      .containsExactly(IjPluginDeviation.COPIES_DIFFER)
  }

  @Test
  fun `a file of a tree takes the mode of the tree copy, not the mode on the disk`() {
    val source = Files.createDirectories(dir.resolve("plugins/c/server/bin")).resolve("server")
    Files.createFile(source)
    if ("posix" in source.fileSystem.supportedFileAttributeViews()) {
      Files.setPosixFilePermissions(source, PosixFilePermissions.fromString("rwxr-xr-x"))
    }
    val packaging = packaging(files = mapOf("server" to "//plugins/c:dist_resources"), filePrefixes = mapOf("server" to "plugins/c/server"))
    val file = IjPluginCopy(destination = "server/bin/server", source = source, directory = false, mode = 420)

    assertThat(check(packaging, moduleFacts = facts(copies = listOf(file))).conforming).isTrue()
    assertThat(check(packaging, moduleFacts = facts(copies = listOf(file.copy(mode = 493)))).deviations.map { it.deviation })
      .containsExactly(IjPluginDeviation.COPIES_DIFFER)
  }

  @Test
  fun `a file copy conforms only with the same source and mode`() {
    Files.createDirectories(dir.resolve("plugins/c/bin"))
    Files.writeString(dir.resolve("plugins/c/bin/run.sh"), "")
    val packaging = packaging(files = mapOf("bin/run.sh" to "//plugins/c:bin/run.sh"), executables = listOf("bin/run.sh"))
    val file = IjPluginCopy(destination = "bin/run.sh", source = dir.resolve("plugins/c/bin/run.sh"), directory = false, mode = 493)

    assertThat(check(packaging, moduleFacts = facts(copies = listOf(file))).conforming).isTrue()
    assertThat(check(packaging, moduleFacts = facts(copies = listOf(file.copy(mode = 420)))).deviations.map { it.deviation })
      .containsExactly(IjPluginDeviation.COPIES_DIFFER)
  }

  @Test
  fun `the copies of a content module go below modules and its name, as ij_plugin places them`() {
    val source = dir.resolve("community/plugins/c/content/config.json")
    Files.createDirectories(source.parent)
    Files.writeString(source, "")
    val copy = IjPluginCopy(destination = "config.json", source = source, directory = false, mode = 420)
    val contentFacts = object : IjPluginModuleFacts {
      override fun hasPackageAttribute(module: String): Boolean = false
      override fun declaration(module: String): IjPluginModuleDeclaration {
        return IjPluginModuleDeclaration(packedDeps = false, copies = if (module == "intellij.c.content") listOf(copy) else emptyList())
      }
    }
    fun planned(destination: String) = packaging(files = mapOf(destination to "@community//plugins/c/content:config.json"))

    assertThat(check(planned("modules/intellij.c.content/config.json"), baseline = withContent(), moduleFacts = contentFacts).conforming).isTrue()
    assertThat(check(planned("config.json"), baseline = withContent(), moduleFacts = contentFacts).deviations.map { it.deviation })
      .containsExactly(IjPluginDeviation.COPIES_DIFFER)
  }

  @Test
  fun `a non_classpath_data that is no plain list of labels is an unread copy`() {
    fun buildFile(value: String) = """
      |pkg_files(
      |    name = "a",
      |    srcs = ["a.txt"],
      |)
      |
      |### auto-generated section `build intellij.c` start
      |ij_plugin_module(
      |    name = "c",
      |    # do not sort, a comment with a "quote"
      |    non_classpath_data = $value,
      |    packed_deps = ["@lib//:c-utils"],
      |)
      |### auto-generated section `build intellij.c` end
    """.trimMargin()

    val concatenation = checkNotNull(readIjPluginModuleDeclaration("intellij.c", buildFile("[\":a\"] + [\":b\"]"), dir))
    val selected = checkNotNull(readIjPluginModuleDeclaration("intellij.c", buildFile("select({\"//conditions:default\": [\":a\"]})"), dir))
    val variable = checkNotNull(readIjPluginModuleDeclaration("intellij.c", buildFile("EXTRA_DATA"), dir))
    val plain = checkNotNull(readIjPluginModuleDeclaration("intellij.c", buildFile("[\n        \":a\",\n    ]"), dir))

    assertThat(concatenation.unreadCopies).containsExactly("the expression [\":a\"] + [\":b\"]")
    assertThat(concatenation.copies).isEmpty()
    assertThat(selected.unreadCopies).containsExactly("the expression select({\"//conditions:default\": [\":a\"]})")
    assertThat(variable.unreadCopies).containsExactly("the expression EXTRA_DATA")
    assertThat(plain.unreadCopies).isEmpty()
    assertThat(plain.copies).containsExactly(IjPluginCopy(destination = "a.txt", source = dir.resolve("a.txt"), directory = false, mode = 420))
    assertThat(plain.packedDeps).isTrue()
  }

  @Test
  fun `a copy that the generator cannot compare does not conform`() {
    val tree = packaging(files = mapOf("natives" to "//plugins/c:natives"), treeFiles = listOf("natives"))
    val pattern = packaging(executables = listOf("bin/*.sh"))
    val target = packaging(files = mapOf("bin/tool" to "//plugins/c:generated_tool"))
    val unreadData = facts(unread = listOf("the entry :rename"))

    assertThat(check(tree).deviations.map { it.toString() }).contains("a copy or a non_classpath_data entry that the generator cannot compare: the directory artifact //plugins/c:natives at natives")
    assertThat(check(pattern).deviations.map { it.toString() }).containsExactly("a copy or a non_classpath_data entry that the generator cannot compare: the executable pattern bin/*.sh")
    assertThat(check(target).deviations.map { it.toString() }).contains("a copy or a non_classpath_data entry that the generator cannot compare: the target //plugins/c:generated_tool at bin/tool")
    assertThat(check(packaging(), moduleFacts = unreadData).deviations.map { it.toString() })
      .containsExactly("a copy or a non_classpath_data entry that the generator cannot compare: the entry :rename of the non_classpath_data of intellij.c")
  }

  @Test
  fun `the module declaration reads the copies of the pkg_files targets of non_classpath_data`() {
    val buildFile = """
      |pkg_files(
      |    name = "tree",
      |    srcs = glob(["dist/adapter/**"]),
      |    prefix = "adapter",
      |    strip_prefix = strip_prefix.from_pkg("dist/adapter"),
      |)
      |
      |pkg_files(
      |    name = "js",
      |    srcs = glob(["gen/js/**"]),
      |    strip_prefix = strip_prefix.from_pkg("gen"),
      |)
      |
      |pkg_files(
      |    name = "tools",
      |    srcs = ["bin/run.sh", "bin/stop.sh"],
      |    prefix = "bin",
      |    attributes = pkg_attributes(mode = "0755"),
      |)
      |
      |pkg_files(
      |    name = "renamed",
      |    srcs = ["bin/run.sh"],
      |    renames = {"bin/run.sh": "go.sh"},
      |)
      |
      |### auto-generated section `build intellij.c` start
      |ij_plugin_module(
      |    name = "c",
      |    non_classpath_data = [":tree", ":js", ":tools", ":renamed", "//other:data", "//shared:icons", "@external//:data"],
      |)
      |### auto-generated section `build intellij.c` end
    """.trimMargin()

    val shared = dir.resolve("shared")
    val sharedBuildFile = "pkg_files(\n    name = \"icons\",\n    srcs = [\"icons/a.svg\"],\n    prefix = \"icons\",\n)\n"
    val declaration = checkNotNull(readIjPluginModuleDeclaration("intellij.c", buildFile, dir) { if (it == "//shared") sharedBuildFile to shared else null })

    assertThat(declaration.copies).containsExactly(
      IjPluginCopy(destination = "adapter", source = dir.resolve("dist/adapter"), directory = true, mode = 420),
      IjPluginCopy(destination = "js", source = dir.resolve("gen/js"), directory = true, mode = 420),
      IjPluginCopy(destination = "bin/run.sh", source = dir.resolve("bin/run.sh"), directory = false, mode = 493),
      IjPluginCopy(destination = "bin/stop.sh", source = dir.resolve("bin/stop.sh"), directory = false, mode = 493),
      IjPluginCopy(destination = "icons/a.svg", source = shared.resolve("icons/a.svg"), directory = false, mode = 420),
    )
    assertThat(declaration.unreadCopies).containsExactly("the entry :renamed", "the entry //other:data", "the entry @external//:data")
    assertThat(declaration.packedDeps).isFalse()
  }

  @Test
  fun `a pkg_files source label makes the whole entry unread`() {
    for (label in listOf("@lib//ant/lib:ant", "@lib//ant/lib", "//tools", ":generated")) {
      val buildFile = """
        |pkg_files(name = "tools", srcs = ["bin/run.sh", "$label"])
        |### auto-generated section `build intellij.c` start
        |ij_plugin_module(name = "c", non_classpath_data = [":tools"])
        |### auto-generated section `build intellij.c` end
      """.trimMargin()

      val declaration = checkNotNull(readIjPluginModuleDeclaration("intellij.c", buildFile, dir))

      assertThat(declaration.unreadCopies).describedAs(label).containsExactly("the entry :tools")
      assertThat(declaration.copies).describedAs(label).isEmpty()
    }
  }

  @Test
  fun `the plugin directory must be the one of the ij_plugin target`() {
    val renamed = packaging(pluginDirectory = "custom")

    assertThat(check(renamed).deviations.map { it.toString() })
      .containsExactly("a plugin directory other than the one of the ij_plugin target: custom, and the ij_plugin target states c")
    val stated = IjPluginDeclaration(label = declaration.label, directoryName = "custom")
    assertThat(check(renamed, declaration = stated).conforming).isTrue()
  }

  @Test
  fun `a product fact of the descriptor entry does not conform`() {
    val entry = descriptorEntry(
      variant = "darwin_aarch64",
      markers = listOf("m"),
      versionSuffix = ".1",
      refusedContentModules = listOf("intellij.c.content"),
      exactVersion = true,
      compatibleBuildRange = "EXACT",
      embedsContentModules = false,
      retainProductDescriptor = true,
      libraryDescriptors = listOf("utils"),
    )

    assertThat(check(packaging(), baseline = entry).deviations.map { it.deviation }).containsExactly(
      IjPluginDeviation.VARIANTS,
      IjPluginDeviation.MARKERS,
      IjPluginDeviation.VERSION_SUFFIX,
      IjPluginDeviation.REFUSED_CONTENT_MODULES,
      IjPluginDeviation.RETAIN_PRODUCT_DESCRIPTOR,
      IjPluginDeviation.EXACT_VERSION,
      IjPluginDeviation.COMPATIBLE_BUILD_RANGE,
      IjPluginDeviation.SCRAMBLE,
      IjPluginDeviation.LIBRARY_DESCRIPTORS,
    )
  }

  @Test
  fun `a refused content module that the half does not place does not conform, because the bridge binds every content module`() {
    val conformance = check(packaging(), baseline = descriptorEntry(refusedContentModules = listOf("intellij.c.other.half")))

    assertThat(conformance.deviations.map { it.deviation }).containsExactly(IjPluginDeviation.OTHER_HALF_CONTENT_MODULE)
  }

  @Test
  fun `the mode refusals and the separate jars conform, because the bridge computes them`() {
    val entry = descriptorEntry(modeRefusedContentModules = mapOf("frontend" to listOf("intellij.c.content")), separateJar = listOf("intellij.c.content"))

    assertThat(check(packaging(), baseline = entry, contentModules = listOf("intellij.c.content")).conforming).isTrue()
  }

  @Test
  fun `an xi include of a plugin module package conforms, and one of another package does not`() {
    for (directory in listOf("plugins/c", "community/plugins/c/content", "plugins/other")) {
      Files.createDirectories(dir.resolve(directory))
      Files.writeString(dir.resolve(directory).resolve(BUILD_FILE_NAME), "")
    }
    val own = descriptorEntry(includeDescriptors = listOf("plugins/c/resources/META-INF/c-extra.xml", "community/plugins/c/content/resources/extra.xml"))
    val foreign = descriptorEntry(includeDescriptors = listOf("plugins/other/resources/META-INF/other.xml"))

    assertThat(check(packaging(), baseline = own, contentModules = listOf("intellij.c.content")).conforming).isTrue()
    assertThat(check(packaging(), baseline = foreign).deviations.map { it.toString() })
      .containsExactly("an xi:include of a file outside the packages of the plugin modules: plugins/other/resources/META-INF/other.xml")
  }

  @Test
  fun `a plugin without an ij_plugin target, a complex chain and a product package do not conform`() {
    val complex = checkIjPluginConformance(
      mainModule = "intellij.c",
      declaration = null,
      packaging = null,
      section = section(),
      baseline = descriptorEntry(),
      foreign = false,
      productPackages = emptyList(),
      index = index,
      libraryJars = { null },
      moduleFacts = facts(),
    )
    val crossHalf = check(packaging(crossHalf = true), productPackages = listOf("WebStorm", "Idea"))
    val noEntry = check(packaging(), baseline = null)

    assertThat(complex.deviations.map { it.deviation }).containsExactly(IjPluginDeviation.NO_IJ_PLUGIN_TARGET, IjPluginDeviation.COMPLEX_CHAIN)
    assertThat(complex.ijPluginLabel).isNull()
    assertThat(crossHalf.deviations.map { it.toString() }).containsExactly(
      "a cross-half dev_plugin in the product package",
      "a product reads another descriptor leaf or packs the plugin differently: Idea, WebStorm",
    )
    assertThat(noEntry.deviations.map { it.deviation }).containsExactly(IjPluginDeviation.NO_DESCRIPTOR_ENTRY)
  }

  @Test
  fun `a cross-half packaging of a content module of the other half does not conform, because a community query cannot resolve the select`() {
    val otherHalf = packaging(crossHalfCauses = setOf(DistCrossHalfCause.NO_OWN_DESCRIPTOR, DistCrossHalfCause.OTHER_HALF_REUSE))

    assertThat(check(otherHalf, leafLeftOut = DevSectionLeafLeftOut.OTHER_HALF_CONTENT_MODULE).deviations.map { it.toString() })
      .containsExactly("a content module of the other half, which a query of the community checkout cannot resolve")
    assertThat(check(otherHalf, leafLeftOut = DevSectionLeafLeftOut.OTHER_HALF_DESCRIPTOR_ROW).deviations.map { it.toString() })
      .containsExactly("a cross-half dev_plugin in the product package: no own descriptor leaf, OTHER_HALF_DESCRIPTOR_ROW")
  }

  @Test
  fun `each other cause of a cross-half packaging names its deviation`() {
    val packaging = packaging(crossHalfCauses = setOf(
      DistCrossHalfCause.TEST_MODULES,
      DistCrossHalfCause.REUSE_DIFFERS,
      DistCrossHalfCause.RELOCATED_REUSE,
      DistCrossHalfCause.OTHER_HALF_MODULE,
    ))

    assertThat(check(packaging).deviations.map { it.toString() }).containsExactly(
      "a test-only module in a jar",
      "a cross-half dev_plugin in the product package: REUSE_DIFFERS",
      "a relocated content_module_jar: reused by a community plugin",
      "a cross-half dev_plugin in the product package: OTHER_HALF_MODULE",
    )
    assertThat(check(packaging(crossHalfCauses = setOf(DistCrossHalfCause.NO_OWN_DESCRIPTOR)), foreign = true).deviations.map { it.toString() })
      .containsExactly("the half states another leaf or packaging than the community section")
  }

  @Test
  fun `a content module jar conforms at lib for an embedded module and at lib modules for any other`() {
    fun packed(destination: String) = packaging(jars = mapOf("lib/c.jar" to listOf("intellij.c"), destination to listOf("intellij.c.content", "@lib//:c-pair")))
    fun reused(destination: String) = packaging(moduleJarPaths = mapOf("intellij.c.content" to destination))
    val embedded = withContent(loading = "embedded")

    assertThat(check(packed("lib/modules/intellij.c.content.jar"), baseline = withContent()).conforming).isTrue()
    assertThat(check(reused("lib/modules/intellij.c.content.jar"), baseline = withContent()).conforming).isTrue()
    assertThat(check(reused("lib/intellij.c.content.jar"), baseline = embedded).conforming).isTrue()
    // An optional module that the plan places in `lib/` moves to `lib/modules/` under the bridge.
    assertThat(check(reused("lib/intellij.c.content.jar"), baseline = withContent()).deviations.map { it.toString() })
      .containsExactly("a content module placement other than the one its descriptors give: " +
                       "intellij.c.content at lib/intellij.c.content.jar, and its descriptors place it at lib/modules/intellij.c.content.jar")
    assertThat(check(packed("lib/content.jar"), baseline = embedded).deviations.map { it.toString() })
      .containsExactly("a content module placement other than the one its descriptors give: " +
                       "intellij.c.content at lib/content.jar, and its descriptors place it at lib/intellij.c.content.jar")
    // A content module that the plan does not pack is no deviation: the bridge refuses it or does not bind it.
    assertThat(check(packaging(), baseline = withContent()).conforming).isTrue()
  }

  @Test
  fun `a content module whose descriptor or build section the generator cannot read does not conform`() {
    val reused = packaging(moduleJarPaths = mapOf("intellij.c.content" to "lib/modules/intellij.c.content.jar"))
    val unknown = object : IjPluginModuleFacts {
      override fun hasPackageAttribute(module: String): Boolean? = null
      override fun declaration(module: String): IjPluginModuleDeclaration? = IjPluginModuleDeclaration(packedDeps = false)
    }

    assertThat(check(reused, baseline = withContent(), moduleFacts = unknown).deviations.map { it.toString() })
      .containsExactly("a content module whose descriptor or build section the generator cannot read: intellij.c.content")
  }

  @Test
  fun `the module declaration reads packed_deps of the build section`() {
    val buildFile = """
      |### auto-generated section `build intellij.c` start
      |ij_plugin_module(
      |    name = "c",
      |    packed_deps = ["@lib//:c-utils"],
      |)
      |### auto-generated section `build intellij.c` end
      |
      |### auto-generated section `build intellij.c.content` start
      |jvm_library(
      |    name = "content",
      |)
      |### auto-generated section `build intellij.c.content` end
    """.trimMargin()

    assertThat(readIjPluginModuleDeclaration("intellij.c", buildFile, dir)?.packedDeps).isTrue()
    assertThat(readIjPluginModuleDeclaration("intellij.c.content", buildFile, dir)?.packedDeps).isFalse()
    assertThat(readIjPluginModuleDeclaration("intellij.d", buildFile, dir)).isNull()
  }

  @Test
  fun `the declaration reads the directory name of the plugin section`() {
    val buildFile = """
      |### auto-generated section `build intellij.c` start
      |ij_plugin_module(
      |    name = "c",
      |    non_classpath_data = [":c_data"],
      |)
      |### auto-generated section `build intellij.c` end
      |
      |### auto-generated section `plugin intellij.c` start
      |ij_plugin(
      |    name = "c_plugin",
      |    descriptor_module = ":c_plugin_module",
      |    directory_name = "custom",
      |)
      |### auto-generated section `plugin intellij.c` end
      |
      |### auto-generated section `build intellij.other` start
      |ij_plugin_module(
      |    name = "other",
      |    non_classpath_data = [":other_data"],
      |)
      |### auto-generated section `build intellij.other` end
    """.trimMargin()

    val stated = readIjPluginDeclaration(label = "//plugins/c:c_plugin", mainModule = "intellij.c", buildFile = buildFile)
    val plain = readIjPluginDeclaration(label = "//plugins/d:d_plugin", mainModule = "intellij.d", buildFile = buildFile)

    assertThat(stated.directoryName).isEqualTo("custom")
    assertThat(plain.directoryName).isNull()
  }

  @Test
  fun `the library jars are keyed by both spellings of a community label, and a jar label names its own file`() {
    fun library(target: String, vararg jars: String) = BazelTargetsInfo.LibraryDescription(
      target = target,
      jars = jars.toList(),
      jarTargets = emptyList(),
      sourceJars = emptyList(),
    )
    val targets = BazelTargetsInfo.TargetsFile(
      modules = mapOf("intellij.c" to BazelTargetsInfo.TargetsFileModuleDescription(
        productionTargets = listOf("@community//plugins/c:c.jar"),
        productionJars = emptyList(),
        testTargets = emptyList(),
        testJars = emptyList(),
        moduleLibraries = mapOf("utils" to library("@community//plugins/c:utils", "external/lib/file/utils-2.0.jar")),
      )),
      projectLibraries = mapOf("kotlin" to library("@lib//:kotlin", "external/lib/file/kotlin-stdlib-2.3.jar")),
      pluginDistributionTargets = emptyMap(),
    )

    val jars = libraryJarFileNames(targets)

    assertThat(jars).containsOnly(
      entry("@community//plugins/c:utils", listOf("utils-2.0.jar")),
      entry("//plugins/c:utils", listOf("utils-2.0.jar")),
      entry("@lib//:kotlin", listOf("kotlin-stdlib-2.3.jar")),
    )
    assertThat(libraryTokenJarNames("@lib//:kotlin", jars)).containsExactly("kotlin-stdlib-2.3.jar")
    assertThat(libraryTokenJarNames("@lib//:org/x/x-1.0.jar", jars)).containsExactly("x-1.0.jar")
    assertThat(libraryTokenJarNames("@lib//:unknown", jars)).isNull()
  }

  @Test
  fun `every conforming plugin outside the hold-outs takes its ij_plugin target`() {
    val conforming = IjPluginConformance(mainModule = "intellij.c", ijPluginLabel = "//plugins/c:c_plugin", deviations = emptyList())
    val heldOut = IjPluginConformance(mainModule = "intellij.d", ijPluginLabel = "//plugins/d:d_plugin", deviations = emptyList())
    val complex = IjPluginConformance(
      mainModule = "intellij.e",
      ijPluginLabel = "//plugins/e:e_plugin",
      deviations = listOf(IjPluginDeviationRow(IjPluginDeviation.COMPLEX_CHAIN, "")),
    )
    val noTarget = IjPluginConformance(mainModule = "intellij.f", ijPluginLabel = null, deviations = emptyList())

    val components = selectIjPluginComponents(listOf(conforming, heldOut, complex, noTarget), holdOuts = setOf("intellij.d"))

    assertThat(components).containsExactly(entry("intellij.c", "//plugins/c:c_plugin"))
  }

  @Test
  fun `the component map states an ij_plugin component in its own table`() {
    val components = mapOf(
      "Idea" to mapOf(
        DistPluginTier.BUNDLED to listOf(
          GeneratedPluginComponent("intellij.c", label = "//plugins/c:c_plugin", ijPlugin = true),
          GeneratedPluginComponent("intellij.d", label = "//plugins/d:intellij.d_dev_plugin"),
        ),
        DistPluginTier.ADDITIONAL to emptyList(),
      ),
    )

    val text = renderPluginComponents(components, planLabel = { it }, communityProducts = emptySet()) { emptyList() }

    assertThat(text).contains("_LABELS = {\n    \"intellij.d\": \"//plugins/d:intellij.d_dev_plugin\",\n}\n")
    assertThat(text).contains("_IJ_PLUGIN_LABELS = {\n    \"intellij.c\": \"//plugins/c:c_plugin\",\n}\n")
    assertThat(text).contains("            \"intellij.c\",\n            \"intellij.d\",\n")
    assertThat(text).endsWith("    products = _PRODUCTS,\n    ij_plugin_labels = _IJ_PLUGIN_LABELS,\n)\n")
  }

  @Test
  fun `a component map without an ij_plugin component states no ij_plugin table`() {
    val components = mapOf(
      "Idea" to mapOf(
        DistPluginTier.BUNDLED to listOf(GeneratedPluginComponent("intellij.d", label = "//plugins/d:intellij.d_dev_plugin")),
        DistPluginTier.ADDITIONAL to emptyList(),
      ),
    )

    val text = renderPluginComponents(components, planLabel = { it }, communityProducts = emptySet()) { emptyList() }

    assertThat(text).doesNotContain("\n_IJ_PLUGIN_LABELS = ").doesNotContain("ij_plugin_labels = ")
  }

  @Test
  fun `the report states one line per plugin and the deviations by count`() {
    val report = renderIjPluginConformanceReport(
      halfName = "ultimate",
      conformances = listOf(
        IjPluginConformance(
          mainModule = "intellij.d",
          ijPluginLabel = null,
          deviations = listOf(
            IjPluginDeviationRow(IjPluginDeviation.NO_IJ_PLUGIN_TARGET, ""),
            IjPluginDeviationRow(IjPluginDeviation.COMPLEX_CHAIN, ""),
          ),
        ),
        IjPluginConformance(mainModule = "intellij.c", ijPluginLabel = "//plugins/c:c_plugin", deviations = emptyList()),
        IjPluginConformance(mainModule = "intellij.f", ijPluginLabel = "//plugins/f:f_plugin", deviations = emptyList()),
        IjPluginConformance(
          mainModule = "intellij.e",
          ijPluginLabel = "//plugins/e:e_plugin",
          deviations = listOf(IjPluginDeviationRow(IjPluginDeviation.COMPLEX_CHAIN, "")),
        ),
      ),
      holdOuts = setOf("intellij.f"),
    )

    val lines = listOf(
      listOf("ij-plugin", "ultimate", "intellij.c", "yes", "component", "//plugins/c:c_plugin", ""),
      listOf("ij-plugin", "ultimate", "intellij.d", "no", "section", "-",
             "no ij_plugin target, because the plugin.xml has no BUILD_USING_BAZEL_MARKER; a complex chain, because the plugin keeps its plan file"),
      listOf("ij-plugin", "ultimate", "intellij.e", "no", "section", "//plugins/e:e_plugin", "a complex chain, because the plugin keeps its plan file"),
      listOf("ij-plugin", "ultimate", "intellij.f", "yes", "section", "//plugins/f:f_plugin", ""),
      listOf("ij-plugin-summary", "ultimate", "2", "conforming plugins of 4"),
      listOf("ij-plugin-summary", "ultimate", "2", "a complex chain, because the plugin keeps its plan file (1 alone)"),
      listOf("ij-plugin-summary", "ultimate", "1", "no ij_plugin target, because the plugin.xml has no BUILD_USING_BAZEL_MARKER (0 alone)"),
    )
    assertThat(report).isEqualTo(lines.joinToString(separator = "") { it.joinToString(separator = "\t") + "\n" })
  }

  private fun check(
    packaging: DistSimplePackaging,
    declaration: IjPluginDeclaration = this.declaration,
    baseline: PluginDescriptorEntry? = descriptorEntry(),
    contentModules: List<String> = emptyList(),
    productPackages: List<String> = emptyList(),
    leafLeftOut: DevSectionLeafLeftOut? = null,
    foreign: Boolean = false,
    moduleFacts: IjPluginModuleFacts = facts(),
  ): IjPluginConformance {
    return checkIjPluginConformance(
      mainModule = "intellij.c",
      declaration = declaration,
      packaging = packaging,
      section = section(contentModules = contentModules, leafLeftOut = leafLeftOut),
      baseline = baseline,
      foreign = foreign,
      productPackages = productPackages,
      index = index,
      libraryJars = { libraryTokenJarNames(it, libraryJars) },
      moduleFacts = moduleFacts,
    )
  }

  /**
   * The facts of modules with a `package` attribute among [packages] and with `packed_deps` among [packedDeps]. The main
   * module states [copies] and [unread] as its `non_classpath_data`.
   */
  private fun facts(
    packages: Set<String> = emptySet(),
    packedDeps: Set<String> = emptySet(),
    copies: List<IjPluginCopy> = emptyList(),
    unread: List<String> = emptyList(),
  ): IjPluginModuleFacts = object : IjPluginModuleFacts {
    override fun hasPackageAttribute(module: String): Boolean = module in packages
    override fun declaration(module: String): IjPluginModuleDeclaration {
      val main = module == "intellij.c"
      return IjPluginModuleDeclaration(
        packedDeps = module in packedDeps,
        copies = if (main) copies else emptyList(),
        unreadCopies = if (main) unread else emptyList(),
      )
    }
  }

  /** The entry of a plugin with the content module `intellij.c.content` of [loading]. */
  private fun withContent(loading: String? = null): PluginDescriptorEntry {
    return descriptorEntry(contentModules = listOf(DeclaredContentModule("intellij.c.content", isOptional = loading != "embedded", loading = loading)))
  }

  private fun section(contentModules: List<String> = emptyList(), leafLeftOut: DevSectionLeafLeftOut? = null): PendingDevSection {
    val context = DevSectionContext(
      mainModule = "intellij.c",
      isCommunity = false,
      index = index,
      outputProvider = SourceRootModuleOutputProvider(JpsElementFactory.getInstance().createModel().project),
      warn = {},
    )
    return PendingDevSection(
      context = context,
      content = PluginContentModules(contentModules),
      descriptors = emptyList(),
      record = DevSectionRecord(descriptorTargets = emptyMap()),
      loadStatements = emptyList(),
      leafLeftOut = leafLeftOut,
    )
  }

  private fun packaging(
    jars: Map<String, List<String>> = mapOf("lib/c.jar" to listOf("intellij.c")),
    pluginDirectory: String = "c",
    moduleJarPaths: Map<String, String> = emptyMap(),
    crossHalf: Boolean = false,
    crossHalfCauses: Set<DistCrossHalfCause> = emptySet(),
    files: Map<String, String> = emptyMap(),
    filePrefixes: Map<String, String> = emptyMap(),
    treeFiles: List<String> = emptyList(),
    executables: List<String> = emptyList(),
  ): DistSimplePackaging {
    return DistSimplePackaging(
      mainModule = "intellij.c",
      pluginDirectory = pluginDirectory,
      jars = jars,
      moduleJarPaths = moduleJarPaths,
      reusedModules = moduleJarPaths.keys.toList(),
      crossHalf = crossHalf || crossHalfCauses.isNotEmpty(),
      contentModuleJarLabels = emptyMap(),
      classpathJars = emptyList(),
      files = files,
      filePrefixes = filePrefixes,
      executables = executables,
      treeFiles = treeFiles,
      testModules = emptyList(),
      crossHalfCauses = crossHalfCauses,
    )
  }

  private fun descriptorEntry(
    variant: String = "",
    includeDescriptors: List<String> = emptyList(),
    libraryDescriptors: List<String> = emptyList(),
    refusedContentModules: List<String> = emptyList(),
    modeRefusedContentModules: Map<String, List<String>> = emptyMap(),
    separateJar: List<String> = emptyList(),
    markers: List<String> = emptyList(),
    versionSuffix: String = "",
    compatibleBuildRange: String? = null,
    embedsContentModules: Boolean = true,
    exactVersion: Boolean = false,
    retainProductDescriptor: Boolean = false,
    contentModules: List<DeclaredContentModule> = emptyList(),
  ): PluginDescriptorEntry {
    return PluginDescriptorEntry(
      mainModule = "intellij.c",
      variant = variant,
      moduleTarget = "//plugins/c:c",
      descriptor = "resources/META-INF/plugin.xml",
      refusedContentModules = refusedContentModules,
      separateJar = separateJar,
      descriptors = emptyList(),
      includeDescriptors = includeDescriptors.map { DescriptorPathRow(loadPath = it.substringAfterLast('/'), relativePath = it) },
      libraryDescriptorRows = libraryDescriptors.map { LibraryDescriptorRow(loadPath = "META-INF/$it.xml", moduleName = "intellij.c", libraryName = it) },
      libraryDescriptors = libraryDescriptors.map { DeclaredLibraryDescriptor(loadPath = "META-INF/$it.xml", containerLabel = "@lib//:$it") },
      markers = markers,
      versionSuffix = versionSuffix,
      compatibleBuildRange = compatibleBuildRange,
      derivesOsArchStamps = false,
      embedsContentModules = embedsContentModules,
      exactVersion = exactVersion,
      retainProductDescriptor = retainProductDescriptor,
      directoryName = null,
      modeRefusedContentModules = modeRefusedContentModules,
      contentModules = contentModules,
    )
  }
}
