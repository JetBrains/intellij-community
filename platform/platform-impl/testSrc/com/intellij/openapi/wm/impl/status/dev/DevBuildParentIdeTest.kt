// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.status.dev

import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

@TestApplication
internal class DevBuildParentIdeTest {
  @Test
  fun `the native launcher of an IDE gives the IDE`(@TempDir home: Path) {
    writeProductInfo(home)

    assertThat(findIdeOfCommand(home.resolve("bin/idea"))).isEqualTo(ParentIde(home.resolve("bin/idea"), "IDEA"))
  }

  @Test
  fun `the bundled java of a start script gives the native launcher of the IDE`(@TempDir home: Path) {
    writeProductInfo(home)

    assertThat(findIdeOfCommand(home.resolve("jbr/bin/java"))).isEqualTo(ParentIde(home.resolve("bin/idea"), "IDEA"))
  }

  @Test
  fun `another binary of the IDE gives no IDE`(@TempDir home: Path) {
    writeProductInfo(home)

    assertThat(findIdeOfCommand(home.resolve("bin/remote-dev-server"))).isNull()
  }

  @Test
  fun `a command outside an IDE gives no IDE`(@TempDir root: Path) {
    assertThat(findIdeOfCommand(root.resolve("usr/bin/zsh"))).isNull()
  }

  private fun writeProductInfo(home: Path) {
    home.createDirectories().resolve("product-info.json").writeText("""
      {
        "name": "IntelliJ IDEA",
        "version": "2026.3",
        "buildNumber": "263.1",
        "productCode": "IU",
        "envVarBaseName": "IDEA",
        "launch": [
          {
            "os": "Linux",
            "launcherPath": "bin/idea",
            "javaExecutablePath": "jbr/bin/java",
            "vmOptionsFilePath": "bin/idea64.vmoptions"
          }
        ]
      }
    """.trimIndent())
  }
}
