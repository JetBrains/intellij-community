// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tools.ide.starter.build.server

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.isSymbolicLink
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** The home of links that a test makes from the metadata of a local launch, see [materializeDevDistHome]. */
class DevDistHomeTest {
  @TempDir
  lateinit var root: Path

  private val runfiles: Path
    get() = root.resolve("runfiles")

  private fun metadata(directory: String, files: String, version: Int = 1): Path {
    val home = root.resolve(directory).createDirectories()
    home.resolve("core-classpath.txt").writeText("classpath")
    home.resolve(LOCAL_LAYOUT_FILE).writeText("""{"version":$version,"files":[$files],"metadata":["core-classpath.txt"]}""")
    return home
  }

  private fun materialize(home: Path): Path = materializeDevDistHome(home, parent = root.resolve("homes")) { runfiles.resolve(it) }

  @Test
  fun `an export is its own home`() {
    val export = root.resolve("idea_dist.dist").createDirectories()

    assertEquals(export, materialize(export))
  }

  @Test
  fun `the home links the runfiles and copies the launchers`() {
    runfiles.createDirectories()
    runfiles.resolve("app.jar").writeText("jar")
    runfiles.resolve("idea.sh").writeText("script")
    val home = materialize(metadata("idea_dist_launch.metadata", """
      {"path":"lib/app.jar","runfile":"app.jar","symlinkTarget":null,"executable":false,"mode":null,"hash":1},
      {"path":"bin/idea.sh","runfile":"idea.sh","symlinkTarget":null,"executable":true,"mode":null,"hash":2},
      {"path":"lib/alias.jar","runfile":null,"symlinkTarget":"app.jar","executable":false,"mode":null},
      {"path":"plugins/empty","runfile":null,"symlinkTarget":null,"executable":false,"mode":493,"kind":"directory"}
    """))

    assertEquals("jar", home.resolve("lib/app.jar").readText())
    assertEquals("jar", home.resolve("lib/alias.jar").readText())
    assertEquals("classpath", home.resolve("core-classpath.txt").readText())
    assertTrue(Files.isDirectory(home.resolve("plugins/empty")))
    assertFalse(home.resolve("bin/idea.sh").isSymbolicLink())
    if (File.separatorChar == '/') {
      assertTrue(home.resolve("lib/app.jar").isSymbolicLink())
      assertTrue(Files.isExecutable(home.resolve("bin/idea.sh")))
    }
  }

  @Test
  fun `the home of macOS keeps its Contents directory`() {
    assertEquals("Contents", materialize(metadata("idea_dist_launch.metadata/Contents", "")).name)
  }

  @Test
  fun `a layout of another version and a path outside the home fail`() {
    val outside = """{"path":"../x","runfile":"app.jar"}"""

    assertThrows(IllegalStateException::class.java) { materialize(metadata("other", "", version = 2)) }
    assertThrows(IllegalStateException::class.java) { materialize(metadata("outside", outside)) }
  }
}
