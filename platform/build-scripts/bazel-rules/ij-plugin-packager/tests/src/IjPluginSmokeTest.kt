package com.intellij.tools.build.bazel.ijPluginPackager

import com.intellij.openapi.util.JDOMUtil
import com.intellij.platform.bazel.runfiles.BazelRunfiles
import com.intellij.util.io.assertMatches
import com.intellij.util.io.directoryContent
import org.jdom.Element
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path

internal class IjPluginSmokeTest {
  @Test
  fun smokePluginContainsKeyFiles() {
    val propertyName = "ij.plugin.packager.test.smoke"
    val runfilePath = requireNotNull(System.getProperty(propertyName)) { "System property $propertyName is not set" }
    val pluginDirectory = BazelRunfiles.resolveRunfilePath(runfilePath)
    pluginDirectory.assertMatches(directoryContent {
      dir("lib") {
        file("ijPluginPackagerSmoke.jar")
        file("intellij.ijPluginPackagerSmoke.embedded.jar")
        dir("modules") {
          file("intellij.ijPluginPackagerSmoke.library.jar")
          file("intellij.ijPluginPackagerSmoke.optional.jar")
        }
      }
      dir("archive-data") {
        dir("archive") {
          file("first.txt", "first")
          file("tool", "third")
        }
      }
      dir("bin") {
        dir("descriptor-data-tree") {
          dir("subdir") {
            file("second.txt", "second")
          }
          file("first.txt", "first")
          file("third.bin", "third")
        }
        file("tool", "third")
      }
      dir("descriptor-data-dir") {
        dir("subdir") {
          file("second.txt", "second")
        }
        file("first.txt", "first")
        file("third.bin", "third")
      }
      dir("descriptor-data-tree") {
        dir("subdir") {
          file("second.txt", "second")
        }
        file("first.txt", "first")
        file("third.bin", "third")
      }
      dir("grouped-data") {
        dir("descriptor-data-txt-files") {
          dir("subdir") {
            file("second.txt", "second")
          }
          file("first.txt", "first")
        }
        dir("files") {
          dir("new-parent") {
            file("first.txt", "first")
          }
          file("third-renamed.txt", "third")
        }
      }
      dir("modules") {
        dir("intellij.ijPluginPackagerSmoke.library") {
          dir("maven") {
            file("pom.properties")
          }
          dir("maven-tree") {
            dir("assertj-core") {
              file("pom.properties")
              file("pom.xml")
            }
          }
          file("library-data.txt", "library data")
        }
      }
      dir("subdir") {
        file("second.txt", "second")
      }
      file("first.txt", "first")
      file("third.bin", "third")
    })

    val libraryJar = pluginDirectory.resolve("lib/modules/intellij.ijPluginPackagerSmoke.library.jar")
    FileSystems.newFileSystem(libraryJar).use { zipFileSystem ->
      assertFilesExist(
        zipFileSystem.getPath("/"),
        listOf(
          "org/objectweb/asm/ClassReader.class",
          "org/objectweb/asm/tree/ClassNode.class",
          "org/objectweb/asm/tree/analysis/Analyzer.class",
          "org/assertj/core/api/Assertions.class",
          "META-INF/maven/org.assertj/assertj-core/renamed-pom.xml",
        ),
      )
      for (relativePath in listOf("META-INF/maven/org.assertj/assertj-core/pom.xml", "META-INF/maven/org.assertj/assertj-core/pom.properties")) {
        assertFalse(Files.exists(zipFileSystem.getPath("/", relativePath)), "$relativePath is not renamed or skipped in $libraryJar")
      }
    }
  }

  @Test
  fun smokePluginStatesModesOfNonClasspathData() {
    val propertyName = "ij.plugin.packager.test.smoke.file.attributes"
    val runfilePath = requireNotNull(System.getProperty(propertyName)) { "System property $propertyName is not set" }
    val fileAttributes = BazelRunfiles.resolveRunfilePath(runfilePath)
    assertEquals(
      """
        archive-data/archive/tool:0755
        bin/descriptor-data-tree/first.txt:0755
        bin/descriptor-data-tree/subdir/second.txt:0755
        bin/descriptor-data-tree/third.bin:0755
        bin/tool:0755

      """.trimIndent(),
      Files.readString(fileAttributes),
    )
  }

  @Test
  fun eachVariantContainsOnlyTheDataOfItsPlatform() {
    val expectedContentByVariant = mapOf(
      "cross_platform" to directoryContent {
        dir("lib") {
          file("ijPluginPackagerSmoke-platformSpecific.jar")
        }
        file("common.txt", "common\n")
      },
      "linux_x64" to directoryContent {
        dir("lib") {
          file("ijPluginPackagerSmoke-platformSpecific.jar")
        }
        dir("native") {
          file("linux.txt", "linux\n")
        }
        file("common.txt", "common\n")
      },
    )
    for ((variant, expectedContent) in expectedContentByVariant) {
      val propertyName = "ij.plugin.packager.test.platform.specific.$variant"
      val runfilePath = requireNotNull(System.getProperty(propertyName)) { "System property $propertyName is not set" }
      BazelRunfiles.resolveRunfilePath(runfilePath).assertMatches(expectedContent)
    }
  }

  @Test
  fun eachVariantHasTheVersionAndDependenciesOfItsPlatform() {
    val expectedByVariant = mapOf(
      "cross_platform" to Pair("", emptyList()),
      "linux_x64" to Pair("-linux-x86_64", listOf("com.intellij.modules.os.linux", "com.intellij.modules.arch.x86_64")),
    )
    for ((variant, expected) in expectedByVariant) {
      val (expectedVersionSuffix, expectedDependencies) = expected
      val rootElement = loadPlatformSpecificPluginDescriptor(variant)
      val version = requireNotNull(rootElement.getChildText("version")) { "$variant has no version" }
      val versionSuffix = version.substringAfter('-', missingDelimiterValue = "").let { if (it.isEmpty()) "" else "-$it" }
      assertEquals(expectedVersionSuffix, versionSuffix, "$variant version suffix in $version")
      val dependencies = rootElement.getChild("dependencies")?.getChildren("plugin")?.map { it.getAttributeValue("id") } ?: emptyList()
      assertEquals(expectedDependencies, dependencies, "$variant dependencies")
    }
  }

  private fun loadPlatformSpecificPluginDescriptor(variant: String): Element {
    val propertyName = "ij.plugin.packager.test.platform.specific.$variant"
    val runfilePath = requireNotNull(System.getProperty(propertyName)) { "System property $propertyName is not set" }
    val descriptorJar = BazelRunfiles.resolveRunfilePath(runfilePath).resolve("lib/ijPluginPackagerSmoke-platformSpecific.jar")
    FileSystems.newFileSystem(descriptorJar).use { zipFileSystem ->
      return JDOMUtil.load(zipFileSystem.getPath("META-INF/plugin.xml"))
    }
  }

  private fun assertFilesExist(directory: Path, relativePaths: List<String>) {
    for (relativePath in relativePaths) {
      val file = directory.resolve(relativePath)
      assertTrue(Files.isRegularFile(file), "$relativePath is missing from $directory")
    }
  }
}
