// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import com.intellij.util.io.assertMatches
import com.intellij.util.io.directoryContent
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import com.intellij.platform.buildScripts.searchableOptionsInjector.main as injectorMain

private const val APP_INFO_MODULE = "intellij.product.customization"
private const val PLUGIN_MODULE = "intellij.my.plugin"
private const val PLUGIN_ID = "my.plugin"
private const val CONTENT_MODULE = "intellij.my.plugin.optional"
private const val HELP_MODULE = "intellij.platform.builtInHelp"

/**
 * Tests the injector of the Bazel action `dist_searchable_options`: the jars of an export with their searchable options, as a
 * replacement tree.
 */
class BazelDistSearchableOptionsTest {
  @Test
  fun `the options go into the jars of their modules, and the tree holds the base too`(@TempDir tempDir: Path) {
    val home = tempDir.resolve("home")
    directoryContent {
      dir("lib") {
        zip("product.jar") { file("a.txt", "product") }
        zip("util.jar") { file("b.txt", "util") }
      }
      dir("plugins") {
        dir("my") {
          dir("lib") {
            zip("my.jar") {
              dir("META-INF") { file("plugin.xml", "<idea-plugin><name>My</name><id>$PLUGIN_ID</id></idea-plugin>") }
            }
            dir("modules") {
              zip("optional.jar") { file("$CONTENT_MODULE.xml", "<idea-plugin/>") }
            }
          }
        }
        dir("help") {
          dir("lib") {
            zip("help.jar") {
              dir("META-INF") { file("plugin.xml", "<idea-plugin><id>help</id></idea-plugin>") }
            }
          }
        }
      }
    }.generate(home)

    // The base replaces `my.jar` already, as a ZKM tree does, and holds one more jar, which gets no options.
    val base = tempDir.resolve("base")
    directoryContent {
      dir("plugins") {
        dir("my") {
          dir("lib") {
            zip("my.jar") {
              dir("META-INF") { file("plugin.xml", "<idea-plugin><id>$PLUGIN_ID</id></idea-plugin>") }
              file("scrambled.txt", "zkm")
            }
          }
        }
      }
      dir("lib") {
        zip("cs.jar") { file("c.txt", "zkm") }
      }
    }.generate(base)

    val options = tempDir.resolve("options")
    options.createDirectories()
    val files = mapOf(
      "com.intellij" to "p-com.intellij-searchableOptions.json",
      PLUGIN_ID to "p-$PLUGIN_ID-searchableOptions.json",
      CONTENT_MODULE to "m-$CONTENT_MODULE-searchableOptions.json",
      "help" to "p-help-searchableOptions.json",
    )
    for (file in files.values) {
      options.resolve(file).writeText(file)
    }
    options.resolve("content.json").writeText(
      files.entries.joinToString(prefix = "{", postfix = "}") { (key, file) -> """"$key": [{"file": "$file", "size": ${file.length}, "hash": 1}]""" }
    )

    val layout = tempDir.resolve("layout.json")
    layout.writeText(LAYOUT)

    val out = tempDir.resolve("out")
    injectorMain(arrayOf(
      "--options=$options",
      "--layout=$layout",
      "--application-info-module=$APP_INFO_MODULE",
      "--home=$home",
      "--base=$base",
      "--out=$out",
    ))

    out.assertMatches(directoryContent {
      dir("lib") {
        zip("product.jar") {
          file("__index__")
          file("a.txt", "product")
          file("p-com.intellij-searchableOptions.json", "p-com.intellij-searchableOptions.json")
        }
        zip("cs.jar") { file("c.txt", "zkm") }
      }
      dir("plugins") {
        dir("my") {
          dir("lib") {
            zip("my.jar") {
              file("__index__")
              dir("META-INF") { file("plugin.xml", "<idea-plugin><id>$PLUGIN_ID</id></idea-plugin>") }
              file("scrambled.txt", "zkm")
              file("p-$PLUGIN_ID-searchableOptions.json", "p-$PLUGIN_ID-searchableOptions.json")
            }
            dir("modules") {
              zip("optional.jar") {
                file("__index__")
                file("$CONTENT_MODULE.xml", "<idea-plugin/>")
                file("m-$CONTENT_MODULE-searchableOptions.json", "m-$CONTENT_MODULE-searchableOptions.json")
              }
            }
          }
        }
      }
    })
  }
}

/**
 * The core plugin, a bundled plugin with a content module, the built-in help plugin, and a frontend-only plugin without paths.
 */
private val LAYOUT = """
  {"plugins": [
    {"descriptorModule": "$APP_INFO_MODULE", "additionalFrontendOnlyPlugin": false, "entries": [
      {"kind": "module", "name": "$APP_INFO_MODULE", "path": "lib/product.jar", "relativeOutputFile": "product.jar"},
      {"kind": "module", "name": "intellij.platform.util", "path": "lib/util.jar", "relativeOutputFile": "util.jar"}
    ]},
    {"descriptorModule": "$PLUGIN_MODULE", "additionalFrontendOnlyPlugin": false, "entries": [
      {"kind": "module", "name": "$PLUGIN_MODULE", "path": "plugins/my/lib/my.jar", "relativeOutputFile": "my.jar"},
      {"kind": "moduleLibrary", "name": "$PLUGIN_MODULE", "path": "plugins/my/lib/my.jar", "relativeOutputFile": "my.jar"},
      {"kind": "module", "name": "$CONTENT_MODULE", "path": "plugins/my/lib/modules/optional.jar", "relativeOutputFile": "modules/optional.jar"}
    ]},
    {"descriptorModule": "$HELP_MODULE", "additionalFrontendOnlyPlugin": false, "entries": [
      {"kind": "module", "name": "$HELP_MODULE", "path": "plugins/help/lib/help.jar", "relativeOutputFile": "help.jar"}
    ]},
    {"descriptorModule": "intellij.frontend.customization", "additionalFrontendOnlyPlugin": true, "entries": [
      {"kind": "module", "name": "intellij.frontend.customization", "relativeOutputFile": "frontend.jar"}
    ]}
  ]}
""".trimIndent()
