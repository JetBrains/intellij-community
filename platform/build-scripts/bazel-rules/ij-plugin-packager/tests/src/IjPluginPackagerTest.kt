package com.intellij.tools.build.bazel.ijPluginPackager

import com.intellij.util.io.assertMatches
import com.intellij.util.io.directoryContent
import io.opentelemetry.api.OpenTelemetry
import kotlinx.coroutines.runBlocking
import org.jetbrains.bazel.jvm.WorkRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.zip.ZipFile
import kotlin.io.path.isSymbolicLink
import kotlin.io.path.writeText

internal class IjPluginPackagerTest {
  @Test
  fun packagesPlugin(@TempDir tempDirectory: Path) {
    val pluginXml = """
      <idea-plugin>
        <id>my.plugin</id>
        <description><![CDATA[long < description > of the plugin]]></description>
        <content>
          <module name="embedded.module" loading="embedded"/>
          <module name="optional.module"/>
          <module name="module.with.package"/>
          <module name="module.with.package.and.library"/>
        </content>
      </idea-plugin>
    """.trimIndent()
    val inputDirectory = tempDirectory.resolve("input")
    val optionalModuleXml = """
      <idea-plugin>
        <actions>
          <action id="foo" class="Foo"/>
        </actions>
      </idea-plugin>
    """.trimIndent()
    val moduleWithPackageXml = """<idea-plugin package="my.plugin.content"/>"""
    val moduleWithPackageAndLibraryXml = """<idea-plugin package="my.plugin.library"/>"""
    directoryContent {
      zip("descriptor.jar") {
        file("icon-robots.txt", "")
        dir("META-INF") {
          file("plugin.xml", pluginXml)
        }
      }
      zip("embedded-module.jar") {
        dir("subdir") {
          file("icon-robots.txt", "")
        }
        file("embedded.module.xml", "<idea-plugin></idea-plugin>")
      }
      zip("optional-module.jar") {
        file("optional.module.xml", optionalModuleXml)
      }
      zip("module-with-package.jar") {
        file("module.with.package.xml", moduleWithPackageXml)
        dir("my") {
          dir("plugin") {
            dir("content") {
              file("Foo.class", "module with package")
            }
          }
        }
      }
      zip("module-with-package-and-library.jar") {
        file("module.with.package.and.library.xml", moduleWithPackageAndLibraryXml)
        dir("my") {
          dir("plugin") {
            dir("library") {
              file("Bar.class", "module with package and library")
            }
          }
        }
      }
      zip("library.jar") {
        file("Library.class", "library")
      }
      file("LICENSE.txt", "license")
      dir("additional-data") {
        file("README.md", "documentation")
        dir("bin") {
          file("launcher", "launcher")
        }
      }
    }.generate(inputDirectory)

    // paths are relative to the base directory of the request, like they are when the packager runs as a worker
    val outputDirectory = tempDirectory.resolve("output")
    IjPluginPackager.packPlugin(
      args = listOf(
        "output",
        "--packed_modules",
        "output/packed-modules.yaml",
        "--descriptor_module",
        "descriptor:input/descriptor.jar",
        "--content_module",
        "embedded.module:input/embedded-module.jar",
        "--content_module",
        "optional.module:input/optional-module.jar",
        "--content_module",
        "module.with.package:input/module-with-package.jar",
        "--content_module",
        "module.with.package.and.library:input/module-with-package-and-library.jar,input/library.jar",
        "--non_classpath_data",
        "LICENSE.txt:0644:input/LICENSE.txt",
        "--non_classpath_data",
        "docs:0644:input/additional-data",
      ),
      baseDir = tempDirectory,
    )

    val expectedPluginXml = """
      <idea-plugin>
        <id>my.plugin</id>
        <description><![CDATA[long < description > of the plugin]]></description>
        <content>
          <module name="embedded.module" loading="embedded"><![CDATA[<idea-plugin />]]></module>
          <module name="optional.module"><![CDATA[<idea-plugin>
        <actions>
          <action id="foo" class="Foo" />
        </actions>
      </idea-plugin>]]></module>
          <module name="module.with.package"><![CDATA[<idea-plugin package="my.plugin.content" />]]></module>
          <module name="module.with.package.and.library"><![CDATA[<idea-plugin package="my.plugin.library" separate-jar="true" />]]></module>
        </content>
      </idea-plugin>
    """.trimIndent()
    outputDirectory.assertMatches(directoryContent {
      file("packed-modules.yaml", """
        - name: lib/embedded.module.jar
          contentModules:
          - name: embedded.module
        - name: lib/modules/optional.module.jar
          contentModules:
          - name: optional.module
        - name: lib/modules/module.with.package.and.library.jar
          contentModules:
          - name: module.with.package.and.library
            libraries:
              library.jar:
                - name: module.with.package.and.library.jar
        - name: lib/descriptor.jar
          modules:
          - name: descriptor
          contentModules:
          - name: module.with.package
      """.trimIndent())
      file("LICENSE.txt", "license")
      dir("docs") {
        file("README.md", "documentation")
        dir("bin") {
          file("launcher", "launcher")
        }
      }
      dir("lib") {
        zip("descriptor.jar") {
          file("__index__")
          dir("META-INF") {
            file("plugin.xml", expectedPluginXml)
          }
          file("module.with.package.xml", moduleWithPackageXml)
          dir("my") {
            dir("plugin") {
              dir("content") {
                file("Foo.class", "module with package")
              }
            }
          }
        }
        zip("embedded.module.jar") {
          file("__index__")
          file("embedded.module.xml", "<idea-plugin></idea-plugin>")
        }
        dir("modules") {
          zip("module.with.package.and.library.jar") {
            file("__index__")
            file("module.with.package.and.library.xml", moduleWithPackageAndLibraryXml)
            dir("my") {
              dir("plugin") {
                dir("library") {
                  file("Bar.class", "module with package and library")
                }
              }
            }
            file("Library.class", "library")
          }
          zip("optional.module.jar") {
            file("__index__")
            file("optional.module.xml", optionalModuleXml)
          }
        }
      }
    })
  }

  @Test
  fun packagesAllJarsOfContentModule(@TempDir tempDirectory: Path) {
    val inputDirectory = tempDirectory.resolve("input")
    directoryContent {
      zip("descriptor.jar") {
        dir("META-INF") {
          file("plugin.xml", "<idea-plugin><content><module name=\"content.module\"/></content></idea-plugin>")
        }
      }
      zip("content-module.jar") {
        file("content.module.xml", "<idea-plugin></idea-plugin>")
        file("ContentModule.class", "content module")
      }
      zip("content-module-dependency.jar") {
        dir("META-INF") {
          file("MANIFEST.MF", "dependency manifest")
        }
        file("ContentModuleDependency.class", "content module dependency")
      }
    }.generate(inputDirectory)

    val outputDirectory = tempDirectory.resolve("output")
    IjPluginPackager.packPlugin(
      args = listOf(
        "output",
        "--descriptor_module",
        "descriptor:input/descriptor.jar",
        "--content_module",
        "content.module:input/content-module.jar,input/content-module-dependency.jar",
      ),
      baseDir = tempDirectory,
    )

    outputDirectory.resolve("lib/modules").assertMatches(directoryContent {
      zip("content.module.jar") {
        file("__index__")
        dir("META-INF") {
          file("MANIFEST.MF", "dependency manifest")
        }
        file("content.module.xml", "<idea-plugin></idea-plugin>")
        file("ContentModule.class", "content module")
        file("ContentModuleDependency.class", "content module dependency")
      }
    })
  }

  @Test
  fun renamesAndSkipsEntriesOfContentModuleLibraries(@TempDir tempDirectory: Path) {
    createContentModuleWithConflictingLibraries(tempDirectory.resolve("input"))

    val outputDirectory = tempDirectory.resolve("output")
    IjPluginPackager.packPlugin(
      args = listOf(
        "output",
        "--descriptor_module",
        "descriptor:input/descriptor.jar",
        "--content_module",
        "content.module:input/content-module.jar,input/first.jar,input/second.jar,input/third.jar",
        "--renamed_library_entry",
        "content.module:META-INF/LICENSE:META-INF/LICENSE-second:input/second.jar",
        // the group has two JARs, and only one of them contains the entry
        "--skipped_library_entry",
        "content.module:META-INF/NOTICE:input/second.jar,input/third.jar",
      ),
      baseDir = tempDirectory,
    )

    outputDirectory.resolve("lib/modules").assertMatches(directoryContent {
      zip("content.module.jar") {
        file("__index__")
        dir("META-INF") {
          file("LICENSE", "first license")
          file("LICENSE-second", "second license")
          file("NOTICE", "first notice")
        }
        file("content.module.xml", "<idea-plugin></idea-plugin>")
        file("First.class", "first")
        file("Second.class", "second")
        file("Third.class", "third")
      }
    })
  }

  @Test
  fun reportsErrorWithAttributeNameIfLibrariesOfContentModuleHaveTheSameEntry(@TempDir tempDirectory: Path) {
    val inputDirectory = tempDirectory.resolve("input")
    createContentModuleWithConflictingLibraries(inputDirectory)

    val error = assertThrows(IjPluginPackagingException::class.java) {
      IjPluginPackager.packPlugin(
        args = listOf(
          "output",
          "--descriptor_module",
          "descriptor:input/descriptor.jar",
          "--content_module",
          "content.module:input/content-module.jar,input/first.jar,input/second.jar,input/third.jar",
          "--skipped_library_entry",
          "content.module:META-INF/NOTICE:input/second.jar",
        ),
        baseDir = tempDirectory,
      )
    }

    assertEquals(
      "File META-INF/LICENSE was added twice to ${tempDirectory.resolve("output/lib/modules/content.module.jar")}: " +
      "from ${inputDirectory.resolve("first.jar")} and from ${inputDirectory.resolve("second.jar")}. " +
      "If it comes from 'packed_deps', rename or skip one entry with the 'packed_deps_entry_renaming' attribute of 'ij_plugin_module'.",
      error.message,
    )
  }

  @Test
  fun reportsErrorIfRenamedEntryIsNotFound(@TempDir tempDirectory: Path) {
    val inputDirectory = tempDirectory.resolve("input")
    createContentModuleWithConflictingLibraries(inputDirectory)

    val error = assertThrows(IjPluginPackagingException::class.java) {
      IjPluginPackager.packPlugin(
        args = listOf(
          "output",
          "--descriptor_module",
          "descriptor:input/descriptor.jar",
          "--content_module",
          "content.module:input/content-module.jar,input/first.jar,input/second.jar,input/third.jar",
          "--renamed_library_entry",
          "content.module:META-INF/LICENSE:META-INF/LICENSE-second:input/second.jar",
          "--skipped_library_entry",
          "content.module:META-INF/NOTICE:input/second.jar",
          "--skipped_library_entry",
          "content.module:META-INF/MISSING:input/second.jar,input/third.jar",
        ),
        baseDir = tempDirectory,
      )
    }

    assertEquals(
      "'packed_deps_entry_renaming' of 'content.module' specifies entries that are not found in the JARs: " +
      "'META-INF/MISSING' in ${inputDirectory.resolve("second.jar")}, ${inputDirectory.resolve("third.jar")}",
      error.message,
    )
  }

  @Test
  fun reportsErrorIfLibraryEntryRuleSpecifiesUnknownModule(@TempDir tempDirectory: Path) {
    createContentModuleWithConflictingLibraries(tempDirectory.resolve("input"))

    val error = assertThrows(IllegalArgumentException::class.java) {
      IjPluginPackager.packPlugin(
        args = listOf(
          "output",
          "--descriptor_module",
          "descriptor:input/descriptor.jar",
          "--skipped_library_entry",
          "unknown.module:META-INF/NOTICE:input/second.jar",
        ),
        baseDir = tempDirectory,
      )
    }

    assertEquals("--renamed_library_entry or --skipped_library_entry specifies an unknown module 'unknown.module'", error.message)
  }

  @Test
  fun renamesEntryOfDescriptorModuleLibrary(@TempDir tempDirectory: Path) {
    val inputDirectory = tempDirectory.resolve("input")
    createDescriptorJar(inputDirectory)
    directoryContent {
      zip("library.jar") {
        dir("META-INF") {
          file("LICENSE", "library license")
          file("NOTICE", "library notice")
        }
        file("Library.class", "library")
      }
    }.generate(inputDirectory)

    val outputDirectory = tempDirectory.resolve("output")
    IjPluginPackager.packPlugin(
      args = listOf(
        "output",
        "--descriptor_module",
        "descriptor:input/descriptor.jar,input/library.jar",
        "--renamed_library_entry",
        "descriptor:META-INF/LICENSE:META-INF/LICENSE-library:input/library.jar",
        "--skipped_library_entry",
        "descriptor:META-INF/NOTICE:input/library.jar",
      ),
      baseDir = tempDirectory,
    )

    outputDirectory.resolve("lib").assertMatches(directoryContent {
      zip("descriptor.jar") {
        file("__index__")
        dir("META-INF") {
          file("plugin.xml", """
            <idea-plugin>
              <id>my.plugin</id>
            </idea-plugin>
          """.trimIndent())
        }
      }
      zip("library.jar") {
        file("__index__")
        dir("META-INF") {
          file("LICENSE-library", "library license")
        }
        file("Library.class", "library")
      }
    })
  }

  @Test
  fun skipsDirectoryOfContentModuleLibraries(@TempDir tempDirectory: Path) {
    createContentModuleWithConflictingLibraries(tempDirectory.resolve("input"))

    val outputDirectory = tempDirectory.resolve("output")
    IjPluginPackager.packPlugin(
      args = listOf(
        "output",
        "--descriptor_module",
        "descriptor:input/descriptor.jar",
        "--content_module",
        "content.module:input/content-module.jar,input/first.jar,input/second.jar,input/third.jar",
        // the group has two JARs, and only one of them contains the directory
        "--skipped_library_entry",
        "content.module:META-INF/:input/second.jar,input/third.jar",
      ),
      baseDir = tempDirectory,
    )

    outputDirectory.resolve("lib/modules").assertMatches(directoryContent {
      zip("content.module.jar") {
        file("__index__")
        dir("META-INF") {
          file("LICENSE", "first license")
          file("NOTICE", "first notice")
        }
        file("content.module.xml", "<idea-plugin></idea-plugin>")
        file("First.class", "first")
        file("Second.class", "second")
        file("Third.class", "third")
      }
    })
  }

  @Test
  fun skipsDirectoryOfDescriptorModuleLibrary(@TempDir tempDirectory: Path) {
    val inputDirectory = tempDirectory.resolve("input")
    createDescriptorJar(inputDirectory)
    createLibraryWithNativeFiles(inputDirectory)

    val outputDirectory = tempDirectory.resolve("output")
    IjPluginPackager.packPlugin(
      args = listOf(
        "output",
        "--descriptor_module",
        "descriptor:input/descriptor.jar,input/library.jar",
        "--skipped_library_entry",
        "descriptor:resources/native/:input/library.jar",
      ),
      baseDir = tempDirectory,
    )

    outputDirectory.resolve("lib").assertMatches(directoryContent {
      zip("descriptor.jar") {
        file("__index__")
        dir("META-INF") {
          file("plugin.xml", """
            <idea-plugin>
              <id>my.plugin</id>
            </idea-plugin>
          """.trimIndent())
        }
      }
      zip("library.jar") {
        file("__index__")
        dir("resources") {
          file("native-info.txt", "kept")
        }
        file("Library.class", "library")
      }
    })
  }

  @Test
  fun reportsErrorIfSkippedDirectoryIsNotFound(@TempDir tempDirectory: Path) {
    val inputDirectory = tempDirectory.resolve("input")
    createDescriptorJar(inputDirectory)
    createLibraryWithNativeFiles(inputDirectory)

    val error = assertThrows(IjPluginPackagingException::class.java) {
      IjPluginPackager.packPlugin(
        args = listOf(
          "output",
          "--descriptor_module",
          "descriptor:input/descriptor.jar,input/library.jar",
          "--skipped_library_entry",
          "descriptor:resources/missing/:input/library.jar",
        ),
        baseDir = tempDirectory,
      )
    }

    assertEquals(
      "'packed_deps_entry_renaming' of 'descriptor' specifies entries that are not found in the JARs: " +
      "'resources/missing/' in ${inputDirectory.resolve("library.jar")}",
      error.message,
    )
  }

  @Test
  fun reportsErrorIfEntryRuleIsUnderSkippedDirectory(@TempDir tempDirectory: Path) {
    val inputDirectory = tempDirectory.resolve("input")
    createDescriptorJar(inputDirectory)
    createLibraryWithNativeFiles(inputDirectory)

    val error = assertThrows(IjPluginPackagingException::class.java) {
      IjPluginPackager.packPlugin(
        args = listOf(
          "output",
          "--descriptor_module",
          "descriptor:input/descriptor.jar,input/library.jar",
          "--renamed_library_entry",
          "descriptor:resources/native/linux/libfoo.so:libfoo.so:input/library.jar",
          "--skipped_library_entry",
          "descriptor:resources/native/:input/library.jar",
        ),
        baseDir = tempDirectory,
      )
    }

    assertEquals(
      "Two rules in 'packed_deps_entry_renaming' of 'descriptor' rename or skip " +
      "'resources/native/linux/libfoo.so' and 'resources/native/' in ${inputDirectory.resolve("library.jar")}",
      error.message,
    )
  }

  private fun createLibraryWithNativeFiles(inputDirectory: Path) {
    directoryContent {
      zip("library.jar") {
        dir("resources") {
          dir("native") {
            dir("linux") {
              file("libfoo.so", "linux library")
            }
            file("foo.dll", "windows library")
          }
          file("native-info.txt", "kept")
        }
        file("Library.class", "library")
      }
    }.generate(inputDirectory)
  }

  private fun createContentModuleWithConflictingLibraries(inputDirectory: Path) {
    directoryContent {
      zip("descriptor.jar") {
        dir("META-INF") {
          file("plugin.xml", "<idea-plugin><content><module name=\"content.module\"/></content></idea-plugin>")
        }
      }
      zip("content-module.jar") {
        file("content.module.xml", "<idea-plugin></idea-plugin>")
      }
      zip("first.jar") {
        dir("META-INF") {
          file("LICENSE", "first license")
          file("NOTICE", "first notice")
        }
        file("First.class", "first")
      }
      zip("second.jar") {
        dir("META-INF") {
          file("LICENSE", "second license")
          file("NOTICE", "second notice")
        }
        file("Second.class", "second")
      }
      zip("third.jar") {
        file("Third.class", "third")
      }
    }.generate(inputDirectory)
  }

  @Test
  fun skipsUnresolvedOptionalModulesIfOptionIsSpecified(@TempDir tempDirectory: Path) {
    createDescriptorJarWithContentModules(tempDirectory.resolve("input"), requiredModuleLoadingRule = "required")

    val outputDirectory = tempDirectory.resolve("output")
    IjPluginPackager.packPlugin(
      args = listOf(
        "output",
        "--descriptor_module",
        "descriptor:input/descriptor.jar",
        "--skip_unresolved_optional_modules",
        "--content_module",
        "required.module:input/required-module.jar",
      ),
      baseDir = tempDirectory,
    )

    val expectedPluginXml = """
      <idea-plugin>
        <content>
          <module name="required.module" loading="required"><![CDATA[<idea-plugin />]]></module>
        </content>
      </idea-plugin>
    """.trimIndent()
    assertEquals(expectedPluginXml, readZipEntry(outputDirectory.resolve("lib/descriptor.jar"), "META-INF/plugin.xml"))
    outputDirectory.resolve("lib/modules").assertMatches(directoryContent {
      zip("required.module.jar") {
        file("__index__")
        file("required.module.xml", "<idea-plugin></idea-plugin>")
      }
    })
  }

  @Test
  fun reportsErrorIfOptionalModuleIsUnresolved(@TempDir tempDirectory: Path) {
    createDescriptorJarWithContentModules(tempDirectory.resolve("input"), requiredModuleLoadingRule = "required")

    val error = assertThrows(IjPluginPackagingException::class.java) {
      IjPluginPackager.packPlugin(
        args = listOf(
          "output",
          "--descriptor_module",
          "descriptor:input/descriptor.jar",
          "--content_module",
          "required.module:input/required-module.jar",
        ),
        baseDir = tempDirectory,
      )
    }

    assertEquals("No 'content_module' argument is specified in 'ij_plugin' rule for 'optional.module' registered in plugin.xml", error.message)
  }

  @Test
  fun reportsErrorIfRequiredModuleIsUnresolvedEvenIfSkipOptionIsSpecified(@TempDir tempDirectory: Path) {
    createDescriptorJarWithContentModules(tempDirectory.resolve("input"), requiredModuleLoadingRule = "embedded")

    val error = assertThrows(IjPluginPackagingException::class.java) {
      IjPluginPackager.packPlugin(
        args = listOf(
          "output",
          "--descriptor_module",
          "descriptor:input/descriptor.jar",
          "--skip_unresolved_optional_modules",
        ),
        baseDir = tempDirectory,
      )
    }

    assertEquals("No 'content_module' argument is specified in 'ij_plugin' rule for 'required.module' registered in plugin.xml", error.message)
  }

  /**
   * Creates a descriptor JAR with an optional, an on-demand and a required module, and a JAR of the required module.
   * [requiredModuleLoadingRule] is the loading rule of the required module.
   */
  private fun createDescriptorJarWithContentModules(inputDirectory: Path, requiredModuleLoadingRule: String) {
    val pluginXml = """
      <idea-plugin>
        <content>
          <module name="optional.module"/>
          <module name="required.module" loading="$requiredModuleLoadingRule"/>
          <module name="on.demand.module" loading="on-demand"/>
        </content>
      </idea-plugin>
    """.trimIndent()
    directoryContent {
      zip("descriptor.jar") {
        dir("META-INF") {
          file("plugin.xml", pluginXml)
        }
      }
      zip("required-module.jar") {
        file("required.module.xml", "<idea-plugin></idea-plugin>")
      }
    }.generate(inputDirectory)
  }

  @Test
  fun dropsManifestsThatAJarToolWroteIntoModuleOutputJars(@TempDir tempDirectory: Path) {
    // the rules_kotlin backend writes such a manifest into every module output jar; the JPS backend writes none
    val toolManifest = "Manifest-Version: 1.0\r\nCreated-By: singlejar\r\nTarget-Label: //some:module\r\nInjecting-Rule-Kind: kt_jvm_library\r\n\r\n"
    val inputDirectory = tempDirectory.resolve("input")
    directoryContent {
      zip("descriptor.jar") {
        dir("META-INF") {
          file("MANIFEST.MF", toolManifest)
          file("plugin.xml", """
            <idea-plugin>
              <id>my.plugin</id>
              <content>
                <module name="module.with.package"/>
                <module name="module.with.library"/>
              </content>
            </idea-plugin>
          """.trimIndent())
        }
      }
      // a content module with a package and without libraries is merged into the main jar
      zip("module-with-package.jar") {
        dir("META-INF") {
          file("MANIFEST.MF", toolManifest)
        }
        file("module.with.package.xml", """<idea-plugin package="my.plugin.content"/>""")
      }
      zip("module-with-library.jar") {
        dir("META-INF") {
          file("MANIFEST.MF", toolManifest)
        }
        file("module.with.library.xml", "<idea-plugin></idea-plugin>")
      }
      zip("library.jar") {
        dir("META-INF") {
          file("MANIFEST.MF", "library manifest")
        }
        file("Library.class", "library")
      }
    }.generate(inputDirectory)

    val outputDirectory = tempDirectory.resolve("output")
    IjPluginPackager.packPlugin(
      args = listOf(
        "output",
        "--descriptor_module",
        "descriptor:input/descriptor.jar",
        "--content_module",
        "module.with.package:input/module-with-package.jar",
        "--content_module",
        "module.with.library:input/module-with-library.jar,input/library.jar",
      ),
      baseDir = tempDirectory,
    )

    val descriptorEntries = zipEntryNames(outputDirectory.resolve("lib/descriptor.jar"))
    assertFalse(MANIFEST_ENTRY_NAME in descriptorEntries, descriptorEntries.toString())
    assertTrue("module.with.package.xml" in descriptorEntries, descriptorEntries.toString())
    outputDirectory.resolve("lib/modules").assertMatches(directoryContent {
      zip("module.with.library.jar") {
        file("__index__")
        dir("META-INF") {
          file("MANIFEST.MF", "library manifest")
        }
        file("module.with.library.xml", "<idea-plugin></idea-plugin>")
        file("Library.class", "library")
      }
    })
  }

  @Test
  fun keepsTheManifestAttributesOfTheModuleItself(@TempDir tempDirectory: Path) {
    val inputDirectory = tempDirectory.resolve("input")
    directoryContent {
      zip("descriptor.jar") {
        dir("META-INF") {
          // the manifest a module ships as a resource, with the attributes the rules_kotlin backend adds to it
          file("MANIFEST.MF", "Manifest-Version: 1.0\r\nCreated-By: singlejar\r\nTarget-Label: //some:module\r\nMain-Class: org.example.Main\r\n\r\n")
          file("plugin.xml", "<idea-plugin><id>my.plugin</id><content><module name=\"agent.module\"/></content></idea-plugin>")
        }
      }
      zip("agent-module.jar") {
        dir("META-INF") {
          // the manifest a module ships as a resource, as the JPS backend packs it
          file("MANIFEST.MF", "Premain-Class: agent.Main\n")
        }
        file("agent.module.xml", "<idea-plugin></idea-plugin>")
      }
      zip("library.jar") {
        dir("META-INF") {
          file("MANIFEST.MF", "library manifest")
        }
        file("Library.class", "library")
      }
    }.generate(inputDirectory)

    val outputDirectory = tempDirectory.resolve("output")
    IjPluginPackager.packPlugin(
      args = listOf(
        "output",
        "--descriptor_module",
        "descriptor:input/descriptor.jar",
        "--content_module",
        "agent.module:input/agent-module.jar,input/library.jar",
      ),
      baseDir = tempDirectory,
    )

    assertEquals("Manifest-Version: 1.0\r\nMain-Class: org.example.Main\r\n\r\n", readZipEntry(outputDirectory.resolve("lib/descriptor.jar"), MANIFEST_ENTRY_NAME))
    // the module keeps its own manifest byte for byte, and the library manifest yields to it
    assertEquals("Premain-Class: agent.Main\n", readZipEntry(outputDirectory.resolve("lib/modules/agent.module.jar"), MANIFEST_ENTRY_NAME))
  }

  private fun zipEntryNames(jar: Path): Set<String> {
    return ZipFile(jar.toFile()).use { zip -> zip.entries().asSequence().map { it.name }.toSet() }
  }

  private fun readZipEntry(jar: Path, name: String): String? {
    return ZipFile(jar.toFile()).use { zip -> zip.getEntry(name)?.let { entry -> zip.getInputStream(entry).use { it.readAllBytes().decodeToString() } } }
  }

  @Test
  fun packagesAllJarsOfDescriptorModule(@TempDir tempDirectory: Path) {
    val inputDirectory = tempDirectory.resolve("input")
    createDescriptorJar(inputDirectory)
    directoryContent {
      zip("library-1.2.3.jar") {
        dir("META-INF") {
          file("MANIFEST.MF", "library manifest")
          file("INDEX.LIST", "library index")
        }
        file("module-info.class", "library module descriptor")
        file("Library.class", "library")
      }
      zip("other-library.jar") {
        file("OtherLibrary.class", "other library")
      }
    }.generate(inputDirectory)

    val outputDirectory = tempDirectory.resolve("output")
    IjPluginPackager.packPlugin(
      args = listOf(
        "output",
        "--descriptor_module",
        "descriptor:input/descriptor.jar,input/library-1.2.3.jar,input/other-library.jar",
        "--packed_modules",
        "output/packed-modules.yaml",
      ),
      baseDir = tempDirectory,
    )

    outputDirectory.assertMatches(directoryContent {
      dir("lib") {
        zip("descriptor.jar") {
          file("__index__")
          dir("META-INF") {
            file("plugin.xml", """
              <idea-plugin>
                <id>my.plugin</id>
              </idea-plugin>
            """.trimIndent())
          }
        }
        zip("library.jar") {
          file("__index__")
          dir("META-INF") {
            file("MANIFEST.MF", "library manifest")
          }
          file("module-info.class", "library module descriptor")
          file("Library.class", "library")
        }
        zip("other-library.jar") {
          file("__index__")
          file("OtherLibrary.class", "other library")
        }
      }
      file("packed-modules.yaml", """
        - name: lib/descriptor.jar
          modules:
          - name: descriptor
        - name: lib/library.jar
          library: library-1.2.3.jar
          module: descriptor
        - name: lib/other-library.jar
          library: other-library.jar
          module: descriptor
      """.trimIndent())
    })
  }

  @Test
  fun reportsErrorIfDescriptorModuleLibrariesHaveDuplicateJarNames(@TempDir tempDirectory: Path) {
    val inputDirectory = tempDirectory.resolve("input")
    createDescriptorJar(inputDirectory)
    directoryContent {
      zip("library-1.2.jar") {
        file("Library.class", "first library")
      }
      zip("library-2.0.jar") {
        file("Library.class", "second library")
      }
    }.generate(inputDirectory)

    val error = assertThrows(IjPluginPackagingException::class.java) {
      IjPluginPackager.packPlugin(
        args = listOf(
          "output",
          "--descriptor_module",
          "descriptor:input/descriptor.jar,input/library-1.2.jar,input/library-2.0.jar",
        ),
        baseDir = tempDirectory,
      )
    }

    assertEquals(
      "Duplicate JAR name: both ${inputDirectory.resolve("library-1.2.jar")} and ${inputDirectory.resolve("library-2.0.jar")} " +
      "are put to ${tempDirectory.resolve("output/lib/library.jar")}",
      error.message,
    )
  }

  @Test
  fun addsSuffixToLibraryJarWithNameOfPluginDescriptorJar(@TempDir tempDirectory: Path) {
    val inputDirectory = tempDirectory.resolve("input")
    createDescriptorJar(inputDirectory)
    directoryContent {
      dir("library") {
        zip("descriptor-1.0.jar") {
          file("Library.class", "library")
        }
      }
    }.generate(inputDirectory)

    val outputDirectory = tempDirectory.resolve("output")
    IjPluginPackager.packPlugin(
      args = listOf(
        "output",
        "--descriptor_module",
        "descriptor:input/descriptor.jar,input/library/descriptor-1.0.jar",
      ),
      baseDir = tempDirectory,
    )

    outputDirectory.assertMatches(directoryContent {
      dir("lib") {
        zip("descriptor.jar") {
          file("__index__")
          dir("META-INF") {
            file("plugin.xml", """
              <idea-plugin>
                <id>my.plugin</id>
              </idea-plugin>
            """.trimIndent())
          }
        }
        zip("descriptor-lib.jar") {
          file("__index__")
          file("Library.class", "library")
        }
      }
    })
  }

  @Test
  fun doesNotGeneratePackedModulesIfOptionIsNotSpecified(@TempDir tempDirectory: Path) {
    val inputDirectory = tempDirectory.resolve("input")
    directoryContent {
      zip("descriptor.jar") {
        dir("META-INF") {
          file("plugin.xml", "<idea-plugin><id>my.plugin</id></idea-plugin>")
        }
      }
    }.generate(inputDirectory)

    val outputDirectory = tempDirectory.resolve("output")
    IjPluginPackager.packPlugin(
      args = listOf(
        "output",
        "--descriptor_module",
        "descriptor:input/descriptor.jar",
      ),
      baseDir = tempDirectory,
    )

    assertTrue(Files.exists(outputDirectory.resolve("lib/descriptor.jar")))
    assertFalse(Files.exists(outputDirectory.resolve("packed-modules.yaml")))
  }

  @Test
  fun preservesSymlinkToFileUnderDataSource(@TempDir tempDirectory: Path) {
    assumeTrue(OS.current() != OS.WINDOWS)
    val inputDirectory = tempDirectory.resolve("input")
    createDescriptorJar(inputDirectory)
    val dataDirectory = Files.createDirectories(inputDirectory.resolve("data"))
    val target = Files.writeString(dataDirectory.resolve("target.txt"), "target")
    Files.createSymbolicLink(dataDirectory.resolve("link.txt"), target)

    IjPluginPackager.packPlugin(
      args = listOf(
        "output",
        "--descriptor_module",
        "descriptor:input/descriptor.jar",
        "--non_classpath_data",
        "data:0644:input/data",
      ),
      baseDir = tempDirectory,
    )

    val outputLink = tempDirectory.resolve("output/data/link.txt")
    assertTrue(outputLink.isSymbolicLink())
    assertEquals(Path.of("target.txt"), Files.readSymbolicLink(outputLink))
    assertEquals("target", Files.readString(outputLink))
  }

  @Test
  fun reportsErrorIfSymlinkPointsOutsideDataSource(@TempDir tempDirectory: Path) {
    assumeTrue(OS.current() != OS.WINDOWS)
    val inputDirectory = tempDirectory.resolve("input")
    createDescriptorJar(inputDirectory)
    val dataDirectory = Files.createDirectories(inputDirectory.resolve("data"))
    val externalTarget = Files.writeString(inputDirectory.resolve("external.txt"), "external")
    val link = Files.createSymbolicLink(dataDirectory.resolve("link.txt"), externalTarget)

    val error = assertThrows(IjPluginPackagingException::class.java) {
      IjPluginPackager.packPlugin(
        args = listOf(
          "output",
          "--descriptor_module",
          "descriptor:input/descriptor.jar",
          "--non_classpath_data",
          "data:0644:input/data",
        ),
        baseDir = tempDirectory,
      )
    }

    assertEquals(
      "Cannot copy symlink $link because its target ${externalTarget.toRealPath()} is outside the source directory ${dataDirectory.toRealPath()}",
      error.message,
    )
    assertFalse(Files.exists(tempDirectory.resolve("output/data/link.txt"), LinkOption.NOFOLLOW_LINKS))
  }

  @Test
  fun reportsErrorIfNonClasspathDataOverwritesOutputFile(@TempDir tempDirectory: Path) {
    val inputDirectory = tempDirectory.resolve("input")
    createDescriptorJar(inputDirectory)
    Files.writeString(inputDirectory.resolve("data1.txt"), "data")
    Files.writeString(inputDirectory.resolve("data2.txt"), "data")

    val error = assertThrows(IjPluginPackagingException::class.java) {
      IjPluginPackager.packPlugin(
        args = listOf(
          "output",
          "--descriptor_module",
          "descriptor:input/descriptor.jar",
          "--non_classpath_data",
          "data.txt:0644:input/data1.txt",
          "--non_classpath_data",
          "data.txt:0644:input/data2.txt",
        ),
        baseDir = tempDirectory,
      )
    }

    assertTrue(error.message?.contains("because the output file already exists") == true, error.message)
  }

  @Test
  fun writesFileAttributesForNonDefaultModes(@TempDir tempDirectory: Path) {
    val inputDirectory = tempDirectory.resolve("input")
    createDescriptorJar(inputDirectory)
    directoryContent {
      file("launcher.sh", "launcher")
      file("README.md", "readme")
      dir("tools") {
        file("tool", "tool")
        dir("nested") {
          file("helper", "helper")
        }
      }
      file("secret.txt", "secret")
    }.generate(inputDirectory)

    IjPluginPackager.packPlugin(
      args = listOf(
        "output/plugin",
        "--file_attributes",
        "output/file-attributes.txt",
        "--descriptor_module",
        "descriptor:input/descriptor.jar",
        "--non_classpath_data",
        "bin/launcher.sh:0755:input/launcher.sh",
        "--non_classpath_data",
        "README.md:0644:input/README.md",
        "--non_classpath_data",
        "bin/tools:0755:input/tools",
        "--non_classpath_data",
        "secret.txt:0600:input/secret.txt",
      ),
      baseDir = tempDirectory,
    )

    assertEquals(
      """
        bin/launcher.sh:0755
        bin/tools/nested/helper:0755
        bin/tools/tool:0755
        secret.txt:0600

      """.trimIndent(),
      Files.readString(tempDirectory.resolve("output/file-attributes.txt")),
    )
  }

  @Test
  fun writesEmptyFileAttributesIfAllFilesHaveDefaultMode(@TempDir tempDirectory: Path) {
    val inputDirectory = tempDirectory.resolve("input")
    createDescriptorJar(inputDirectory)
    Files.writeString(inputDirectory.resolve("data.txt"), "data")

    IjPluginPackager.packPlugin(
      args = listOf(
        "output/plugin",
        "--file_attributes",
        "output/file-attributes.txt",
        "--descriptor_module",
        "descriptor:input/descriptor.jar",
        "--non_classpath_data",
        "data.txt:0644:input/data.txt",
      ),
      baseDir = tempDirectory,
    )

    assertEquals("", Files.readString(tempDirectory.resolve("output/file-attributes.txt")))
  }

  @Test
  fun reportsErrorIfNonClasspathDataModeIsInvalid(@TempDir tempDirectory: Path) {
    val inputDirectory = tempDirectory.resolve("input")
    createDescriptorJar(inputDirectory)
    Files.writeString(inputDirectory.resolve("data.txt"), "data")

    for (mode in listOf("4755", "0999", "rwx")) {
      val error = assertThrows(IjPluginPackagingException::class.java) {
        IjPluginPackager.packPlugin(
          args = listOf(
            "output",
            "--descriptor_module",
            "descriptor:input/descriptor.jar",
            "--non_classpath_data",
            "data.txt:$mode:input/data.txt",
          ),
          baseDir = tempDirectory,
        )
      }
      assertEquals("Non-classpath data mode must be an octal value from 0000 to 0777: $mode", error.message)
    }
  }

  @Test
  fun readsArgumentsFromParamsFile(@TempDir tempDirectory: Path) {
    val inputDirectory = tempDirectory.resolve("input")
    directoryContent {
      zip("descriptor.jar") {
        dir("META-INF") {
          file("plugin.xml", "<idea-plugin><id>my.plugin</id></idea-plugin>")
        }
      }
    }.generate(inputDirectory)

    tempDirectory.resolve("packager.params").writeText("""
      output
      --descriptor_module
      descriptor:input/descriptor.jar
    """.trimIndent())

    val writer = StringWriter()
    val exitCode = runBlocking {
      IjPluginPackagerExecutor.execute(
        request = WorkRequest(
          arguments = arrayOf("--flagfile=packager.params"),
          inputs = emptyArray(),
          requestId = 0,
          cancel = false,
          verbosity = 0,
          sandboxDir = null,
        ),
        writer = writer,
        baseDir = tempDirectory,
        tracer = OpenTelemetry.noop().getTracer("test"),
      )
    }

    assertEquals(0, exitCode, writer.toString())
    assertTrue(Files.exists(tempDirectory.resolve("output/lib/descriptor.jar")))
  }

  @Test
  fun reportsErrorIfArgumentsAreNotPassedInParamsFile(@TempDir tempDirectory: Path) {
    val writer = StringWriter()
    val exitCode = runBlocking {
      IjPluginPackagerExecutor.execute(
        request = WorkRequest(
          arguments = arrayOf("output", "--descriptor_module", "descriptor:input/descriptor.jar"),
          inputs = emptyArray(),
          requestId = 0,
          cancel = false,
          verbosity = 0,
          sandboxDir = null,
        ),
        writer = writer,
        baseDir = tempDirectory,
        tracer = OpenTelemetry.noop().getTracer("test"),
      )
    }

    assertEquals(3, exitCode)
    assertTrue(writer.toString().contains("--flagfile="), writer.toString())
  }

  @Test
  fun inlinesXIncludesFromTheSameJar(@TempDir tempDirectory: Path) {
    val pluginXml = """
      <idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude">
        <id>my.plugin</id>
        <content>
          <module name="my.module"/>
          <module name="my.merged.module"/>
        </content>
        <xi:include href="/META-INF/actions.xml" xpointer="xpointer(/idea-plugin/*)"/>
        <xi:include href="optional.xml"><xi:fallback/></xi:include>
      </idea-plugin>
    """.trimIndent()
    val actionsXml = """
      <idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude">
        <actions>
          <action id="first" class="First"/>
          <xi:include href="nested/more-actions.xml"/>
        </actions>
      </idea-plugin>
    """.trimIndent()
    val moreActionsXml = """<idea-plugin><action id="second" class="Second"/></idea-plugin>"""
    val moduleXml = """<idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude"><xi:include href="my.module.part.xml"/></idea-plugin>"""
    val modulePartXml = """<idea-plugin><extensionPoints><extensionPoint name="ep" interface="Ep"/></extensionPoints></idea-plugin>"""
    val mergedModuleXml = """<idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude" package="my.merged"><xi:include href="part.xml"/></idea-plugin>"""
    directoryContent {
      zip("descriptor.jar") {
        dir("META-INF") {
          file("plugin.xml", pluginXml)
          file("actions.xml", actionsXml)
          dir("nested") {
            file("more-actions.xml", moreActionsXml)
          }
        }
      }
      zip("my-module.jar") {
        file("my.module.xml", moduleXml)
        file("my.module.part.xml", modulePartXml)
      }
      zip("my-merged-module.jar") {
        file("my.merged.module.xml", mergedModuleXml)
        file("part.xml", """<idea-plugin><resource-bundle>messages.MyBundle</resource-bundle></idea-plugin>""")
      }
    }.generate(tempDirectory.resolve("input"))

    IjPluginPackager.packPlugin(
      args = listOf(
        "output",
        "--descriptor_module",
        "descriptor:input/descriptor.jar",
        "--content_module",
        "my.module:input/my-module.jar",
        "--content_module",
        "my.merged.module:input/my-merged-module.jar",
      ),
      baseDir = tempDirectory,
    )

    val expectedPluginXml = """
      <idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude">
        <id>my.plugin</id>
        <content>
          <module name="my.module"><![CDATA[<idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude">
        <extensionPoints>
          <extensionPoint name="ep" interface="Ep" />
        </extensionPoints>
      </idea-plugin>]]></module>
          <module name="my.merged.module"><![CDATA[<idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude" package="my.merged">
        <resource-bundle>messages.MyBundle</resource-bundle>
      </idea-plugin>]]></module>
        </content>
        <actions>
          <action id="first" class="First" />
          <action id="second" class="Second" />
        </actions>
        <xi:include href="optional.xml">
          <xi:fallback />
        </xi:include>
      </idea-plugin>
    """.trimIndent()
    val descriptorJar = tempDirectory.resolve("output/lib/descriptor.jar")
    assertEquals(expectedPluginXml, readZipEntry(descriptorJar, "META-INF/plugin.xml"))
    // the descriptor files of the content modules keep their xi:include elements
    assertEquals(moduleXml, readZipEntry(tempDirectory.resolve("output/lib/modules/my.module.jar"), "my.module.xml"))
    assertEquals(mergedModuleXml, readZipEntry(descriptorJar, "my.merged.module.xml"))
  }

  @Test
  fun resolvesXIncludeInJarsMergedIntoMainJar(@TempDir tempDirectory: Path) {
    val pluginXml = """
      <idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude">
        <id>my.plugin</id>
        <content>
          <module name="my.merged.module"/>
        </content>
        <xi:include href="/META-INF/merged-part.xml"/>
      </idea-plugin>
    """.trimIndent()
    directoryContent {
      zip("descriptor.jar") {
        dir("META-INF") {
          file("plugin.xml", pluginXml)
          file("descriptor-part.xml", """<idea-plugin><resource-bundle>messages.MyBundle</resource-bundle></idea-plugin>""")
        }
      }
      zip("my-merged-module.jar") {
        file(
          "my.merged.module.xml",
          """<idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude" package="my.merged"><xi:include href="/META-INF/descriptor-part.xml"/></idea-plugin>""",
        )
        dir("META-INF") {
          file("merged-part.xml", """<idea-plugin><actions><action id="first" class="First"/></actions></idea-plugin>""")
        }
      }
    }.generate(tempDirectory.resolve("input"))

    IjPluginPackager.packPlugin(
      args = listOf(
        "output",
        "--descriptor_module",
        "descriptor:input/descriptor.jar",
        "--content_module",
        "my.merged.module:input/my-merged-module.jar",
      ),
      baseDir = tempDirectory,
    )

    val expectedPluginXml = """
      <idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude">
        <id>my.plugin</id>
        <content>
          <module name="my.merged.module"><![CDATA[<idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude" package="my.merged">
        <resource-bundle>messages.MyBundle</resource-bundle>
      </idea-plugin>]]></module>
        </content>
        <actions>
          <action id="first" class="First" />
        </actions>
      </idea-plugin>
    """.trimIndent()
    assertEquals(expectedPluginXml, readZipEntry(tempDirectory.resolve("output/lib/descriptor.jar"), "META-INF/plugin.xml"))
  }

  @Test
  fun resolvesXIncludeInLibraryJarMergedIntoContentModuleJar(@TempDir tempDirectory: Path) {
    val moduleXml = """<idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude"><xi:include href="/META-INF/library-part.xml"/></idea-plugin>"""
    directoryContent {
      zip("descriptor.jar") {
        dir("META-INF") {
          file("plugin.xml", """<idea-plugin><id>my.plugin</id><content><module name="my.module"/></content></idea-plugin>""")
        }
      }
      zip("my-module.jar") {
        file("my.module.xml", moduleXml)
      }
      zip("library.jar") {
        dir("META-INF") {
          file("library-part.xml", """<idea-plugin><resource-bundle>messages.LibraryBundle</resource-bundle></idea-plugin>""")
        }
      }
    }.generate(tempDirectory.resolve("input"))

    IjPluginPackager.packPlugin(
      args = listOf(
        "output",
        "--descriptor_module",
        "descriptor:input/descriptor.jar",
        "--content_module",
        "my.module:input/my-module.jar,input/library.jar",
      ),
      baseDir = tempDirectory,
    )

    val expectedPluginXml = """
      <idea-plugin>
        <id>my.plugin</id>
        <content>
          <module name="my.module"><![CDATA[<idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude">
        <resource-bundle>messages.LibraryBundle</resource-bundle>
      </idea-plugin>]]></module>
        </content>
      </idea-plugin>
    """.trimIndent()
    assertEquals(expectedPluginXml, readZipEntry(tempDirectory.resolve("output/lib/descriptor.jar"), "META-INF/plugin.xml"))
    assertEquals(moduleXml, readZipEntry(tempDirectory.resolve("output/lib/modules/my.module.jar"), "my.module.xml"))
  }

  @Test
  fun reportsErrorIfXIncludeTargetIsNotFound(@TempDir tempDirectory: Path) {
    directoryContent {
      zip("descriptor.jar") {
        dir("META-INF") {
          file("plugin.xml", """<idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude"><xi:include href="missing.xml"/></idea-plugin>""")
        }
      }
    }.generate(tempDirectory.resolve("input"))

    val error = assertThrows(IjPluginPackagingException::class.java) {
      IjPluginPackager.packPlugin(args = listOf("output", "--descriptor_module", "descriptor:input/descriptor.jar"), baseDir = tempDirectory)
    }

    val descriptorJar = tempDirectory.resolve("input/descriptor.jar")
    assertEquals(
      "Cannot resolve xi:include of 'missing.xml' in META-INF/plugin.xml in $descriptorJar: 'META-INF/missing.xml' is not found in the JARs merged into the same output JAR",
      error.message,
    )
  }

  @Test
  fun reportsErrorIfXIncludeTargetIsInAnotherJar(@TempDir tempDirectory: Path) {
    val pluginXml = """<idea-plugin><content><module name="my.module"/></content></idea-plugin>"""
    directoryContent {
      zip("descriptor.jar") {
        dir("META-INF") {
          file("plugin.xml", pluginXml)
          file("shared.xml", "<idea-plugin/>")
        }
      }
      zip("my-module.jar") {
        file("my.module.xml", """<idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude"><xi:include href="/META-INF/shared.xml"/></idea-plugin>""")
      }
    }.generate(tempDirectory.resolve("input"))

    val error = assertThrows(IjPluginPackagingException::class.java) {
      IjPluginPackager.packPlugin(
        args = listOf("output", "--descriptor_module", "descriptor:input/descriptor.jar", "--content_module", "my.module:input/my-module.jar"),
        baseDir = tempDirectory,
      )
    }

    val moduleJar = tempDirectory.resolve("input/my-module.jar")
    assertEquals(
      "Cannot resolve xi:include of '/META-INF/shared.xml' in my.module.xml in $moduleJar: 'META-INF/shared.xml' is not found in the JARs merged into the same output JAR",
      error.message,
    )
  }

  @Test
  fun reportsErrorIfXPointerIsNotSupported(@TempDir tempDirectory: Path) {
    val pluginXml = """
      <idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude">
        <xi:include href="actions.xml" xpointer="xpointer(/idea-plugin/actions/*)"/>
      </idea-plugin>
    """.trimIndent()
    directoryContent {
      zip("descriptor.jar") {
        dir("META-INF") {
          file("plugin.xml", pluginXml)
          file("actions.xml", "<idea-plugin><actions/></idea-plugin>")
        }
      }
    }.generate(tempDirectory.resolve("input"))

    val error = assertThrows(IjPluginPackagingException::class.java) {
      IjPluginPackager.packPlugin(args = listOf("output", "--descriptor_module", "descriptor:input/descriptor.jar"), baseDir = tempDirectory)
    }

    val descriptorJar = tempDirectory.resolve("input/descriptor.jar")
    assertEquals(
      "Unsupported 'xpointer' attribute value 'xpointer(/idea-plugin/actions/*)' for xi:include element in META-INF/plugin.xml in $descriptorJar; " +
      "only 'xpointer(/idea-plugin/*)' is supported",
      error.message,
    )
  }

  @Test
  fun reportsErrorIfXIncludesAreCircular(@TempDir tempDirectory: Path) {
    directoryContent {
      zip("descriptor.jar") {
        dir("META-INF") {
          file("plugin.xml", """<idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude"><xi:include href="other.xml"/></idea-plugin>""")
          file("other.xml", """<idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude"><xi:include href="/META-INF/plugin.xml"/></idea-plugin>""")
        }
      }
    }.generate(tempDirectory.resolve("input"))

    val error = assertThrows(IjPluginPackagingException::class.java) {
      IjPluginPackager.packPlugin(args = listOf("output", "--descriptor_module", "descriptor:input/descriptor.jar"), baseDir = tempDirectory)
    }

    val descriptorJar = tempDirectory.resolve("input/descriptor.jar")
    assertEquals(
      "Circular xi:include of '/META-INF/plugin.xml' in META-INF/other.xml in $descriptorJar: " +
      "META-INF/plugin.xml -> META-INF/other.xml -> META-INF/plugin.xml",
      error.message,
    )
  }

  @Test
  fun replacesOsArchPlaceholderAndAddsVersionSuffixForTargetPlatform(@TempDir tempDirectory: Path) {
    val pluginXml = """
      <idea-plugin>
        <id>my.plugin</id>
        <dependencies>
          <!-- OS/ARCH-DEPENDENCY-PLACEHOLDER -->
          <plugin id="com.intellij.modules.platform"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()

    val patchedPluginXml = packPluginForTargetPlatform(tempDirectory, pluginXml, targetPlatform = "darwin_aarch64")

    assertEquals(
      """
        <idea-plugin>
          <id>my.plugin</id>
          <version>1.2.3-mac-arm64</version>
          <dependencies>
            <plugin id="com.intellij.modules.os.mac" />
            <plugin id="com.intellij.modules.arch.arm64" />
            <plugin id="com.intellij.modules.platform" />
          </dependencies>
        </idea-plugin>
      """.trimIndent(),
      patchedPluginXml,
    )
  }

  @Test
  fun addsOsArchDependenciesToTheEndOfDependenciesWithoutPlaceholder(@TempDir tempDirectory: Path) {
    val pluginXml = """
      <idea-plugin>
        <id>my.plugin</id>
        <dependencies>
          <plugin id="com.intellij.modules.platform"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()

    val patchedPluginXml = packPluginForTargetPlatform(tempDirectory, pluginXml, targetPlatform = "linux_x64")

    assertEquals(
      """
        <idea-plugin>
          <id>my.plugin</id>
          <version>1.2.3-linux-x86_64</version>
          <dependencies>
            <plugin id="com.intellij.modules.platform" />
            <plugin id="com.intellij.modules.os.linux" />
            <plugin id="com.intellij.modules.arch.x86_64" />
          </dependencies>
        </idea-plugin>
      """.trimIndent(),
      patchedPluginXml,
    )
  }

  @Test
  fun createsDependenciesTagForTargetPlatform(@TempDir tempDirectory: Path) {
    val patchedPluginXml = packPluginForTargetPlatform(tempDirectory, "<idea-plugin><id>my.plugin</id></idea-plugin>", targetPlatform = "windows_x64")

    assertEquals(
      """
        <idea-plugin>
          <id>my.plugin</id>
          <version>1.2.3-windows-x86_64</version>
          <dependencies>
            <plugin id="com.intellij.modules.os.windows" />
            <plugin id="com.intellij.modules.arch.x86_64" />
          </dependencies>
        </idea-plugin>
      """.trimIndent(),
      patchedPluginXml,
    )
  }

  @Test
  fun reportsErrorIfTargetPlatformIsUnknown(@TempDir tempDirectory: Path) {
    val error = assertThrows(IjPluginPackagingException::class.java) {
      packPluginForTargetPlatform(tempDirectory, "<idea-plugin><id>my.plugin</id></idea-plugin>", targetPlatform = "linux_riscv64")
    }

    assertEquals(
      "Unknown target platform 'linux_riscv64'; expected <os>_<arch> with os in [darwin, linux, windows] and arch in [x64, aarch64]",
      error.message,
    )
  }

  @Test
  fun reportsErrorIfTargetPlatformIsSpecifiedWithoutPluginVersion(@TempDir tempDirectory: Path) {
    createDescriptorJar(tempDirectory.resolve("input"))

    val error = assertThrows(IllegalArgumentException::class.java) {
      IjPluginPackager.packPlugin(
        args = listOf("output", "--descriptor_module", "descriptor:input/descriptor.jar", "--target_platform", "linux_x64"),
        baseDir = tempDirectory,
      )
    }

    assertEquals("--target_platform requires --plugin_version or --build_number_file", error.message)
  }

  @Test
  fun computesVersionAttributesFromBuildNumberFile(@TempDir tempDirectory: Path) {
    createDescriptorJar(tempDirectory.resolve("input"))
    tempDirectory.resolve("build.txt").writeText("263.12345")

    IjPluginPackager.packPlugin(
      args = listOf(
        "output",
        "--descriptor_module",
        "descriptor:input/descriptor.jar",
        "--build_number_file",
        "build.txt",
        "--since_build",
        AUTO,
        "--until_build",
        AUTO,
        "--ide_stability_level",
        "nightly",
      ),
      baseDir = tempDirectory,
    )

    assertEquals(
      """
        <idea-plugin>
          <id>my.plugin</id>
          <version>263.12345.0</version>
          <idea-version since-build="263.12345" until-build="263.*" />
        </idea-plugin>
      """.trimIndent(),
      readZipEntry(tempDirectory.resolve("output/lib/descriptor.jar"), "META-INF/plugin.xml"),
    )
  }

  @Test
  fun setsEapAttributeOfProductDescriptor(@TempDir tempDirectory: Path) {
    val pluginXml = """<idea-plugin><id>my.plugin</id><product-descriptor code="PMY" release-date="20260101" release-version="20261" eap="true"/></idea-plugin>"""
    assertEquals(
      """
        <idea-plugin>
          <id>my.plugin</id>
          <product-descriptor code="PMY" release-date="20260101" release-version="20261" eap="true" />
        </idea-plugin>
      """.trimIndent(),
      packPluginWithStabilityLevel(tempDirectory.resolve("eap"), pluginXml.replace(" eap=\"true\"", ""), "EAP"),
    )
    assertEquals(
      """
        <idea-plugin>
          <id>my.plugin</id>
          <product-descriptor code="PMY" release-date="20260101" release-version="20261" />
        </idea-plugin>
      """.trimIndent(),
      packPluginWithStabilityLevel(tempDirectory.resolve("release"), pluginXml, "release"),
    )
  }

  @Test
  fun computesVersionAttributes() {
    assertEquals(VersionAttributes("263.12345.0", "263.12345", "263.*"), versionAttributes("263.12345"))
    assertEquals(VersionAttributes("263.1234.56", "263.1234", "263.1234.*"), versionAttributes("263.1234.56", stabilityLevel = "EAP"))
    assertEquals(VersionAttributes("263.12345.67", "263.12345", "263.*"), versionAttributes("263.12345.67", stabilityLevel = "release"))
    assertEquals(VersionAttributes("263.99999999.0", "263.SNAPSHOT", "263.SNAPSHOT"), versionAttributes("263.SNAPSHOT"))
    assertEquals(VersionAttributes("263.1234.99999999", "263.1234.SNAPSHOT", "263.1234.SNAPSHOT"), versionAttributes("263.1234.SNAPSHOT"))
    assertEquals(VersionAttributes("1.2.3", "263.12345", "263.*"), versionAttributes("263.12345.67", pluginVersion = "1.2.3", stabilityLevel = "release"))
    assertEquals(VersionAttributes("263.12345.67", "263.12345.67", "263.12345.67"), versionAttributes("263.12345.67", exact = true))
    assertEquals(VersionAttributes("263.12345.67", "263.12345.67", "263.12345.67"), versionAttributes("263.12345.67", untilBuild = SINCE_BUILD))
    assertEquals(VersionAttributes("263.12345.67", "241", "241.*"), versionAttributes("263.12345.67", sinceBuild = "241", untilBuild = "241.*"))
    assertEquals(VersionAttributes("263.12345.67", "241", "241"), versionAttributes("263.12345.67", sinceBuild = "241", untilBuild = SINCE_BUILD))
  }

  @Test
  fun doesNotReadBuildNumberForExplicitValues() {
    val buildNumber = lazy<String> { error("The build number must not be read") }
    assertEquals(
      VersionAttributes("1.2.3", "241", "241.*"),
      computeVersionAttributes(buildNumber, explicitPluginVersion = "1.2.3", sinceBuild = "241", untilBuild = "241.*", ideStabilityLevel = "release", exactBuildCompatibility = false),
    )
    assertFalse(buildNumber.isInitialized())
  }

  @Test
  fun reportsErrorIfBuildNumberIsRequiredButNotSpecified() {
    val error = assertThrows(IllegalArgumentException::class.java) {
      computeVersionAttributes(null, explicitPluginVersion = "1.2.3", sinceBuild = AUTO, untilBuild = AUTO, ideStabilityLevel = null, exactBuildCompatibility = false)
    }
    assertEquals("--build_number_file must be specified to compute the plugin version, since-build or until-build", error.message)
  }

  private fun versionAttributes(
    buildNumber: String,
    pluginVersion: String? = null,
    sinceBuild: String = AUTO,
    untilBuild: String = AUTO,
    stabilityLevel: String = "nightly",
    exact: Boolean = false,
  ): VersionAttributes {
    return computeVersionAttributes(
      buildNumber = lazyOf(buildNumber),
      explicitPluginVersion = pluginVersion,
      sinceBuild = sinceBuild,
      untilBuild = untilBuild,
      ideStabilityLevel = stabilityLevel,
      exactBuildCompatibility = exact,
    )
  }

  private fun packPluginForTargetPlatform(tempDirectory: Path, pluginXml: String, targetPlatform: String): String? {
    directoryContent {
      zip("descriptor.jar") {
        dir("META-INF") {
          file("plugin.xml", pluginXml)
        }
      }
    }.generate(tempDirectory.resolve("input"))
    IjPluginPackager.packPlugin(
      args = listOf(
        "output",
        "--descriptor_module",
        "descriptor:input/descriptor.jar",
        "--plugin_version",
        "1.2.3",
        "--target_platform",
        targetPlatform,
      ),
      baseDir = tempDirectory,
    )
    return readZipEntry(tempDirectory.resolve("output/lib/descriptor.jar"), "META-INF/plugin.xml")
  }

  private fun packPluginWithStabilityLevel(tempDirectory: Path, pluginXml: String, stabilityLevel: String): String? {
    directoryContent {
      zip("descriptor.jar") {
        dir("META-INF") {
          file("plugin.xml", pluginXml)
        }
      }
    }.generate(tempDirectory.resolve("input"))
    IjPluginPackager.packPlugin(
      args = listOf("output", "--descriptor_module", "descriptor:input/descriptor.jar", "--ide_stability_level", stabilityLevel),
      baseDir = tempDirectory,
    )
    return readZipEntry(tempDirectory.resolve("output/lib/descriptor.jar"), "META-INF/plugin.xml")
  }

  private fun createDescriptorJar(inputDirectory: Path) {
    directoryContent {
      zip("descriptor.jar") {
        dir("META-INF") {
          file("plugin.xml", "<idea-plugin><id>my.plugin</id></idea-plugin>")
        }
      }
    }.generate(inputDirectory)
  }
}

private const val AUTO = $$"$auto"

private const val SINCE_BUILD = $$"$since_build"
