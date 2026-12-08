// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.maven.toolchains

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.impl.SdkConfigurationUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.runBlocking
import org.jetbrains.idea.maven.buildtool.MavenSyncSession
import org.jetbrains.idea.maven.buildtool.MavenSyncSpec
import com.intellij.maven.testFramework.fixtures.mavenFixture
import org.jetbrains.idea.maven.project.MavenProjectsTree
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.io.path.createTempFile

@TestApplication
internal class ToolchainsResolverTest {
  private val maven by mavenFixture()

  @Test
  fun testShouldReturnSameResolutionSession() {
    val mavenSession = MavenSyncSession(maven.project, MavenSyncSpec.incremental("test"), MavenProjectsTree(maven.project))

    val first = ToolchainResolverSession.forSession(mavenSession)
    val second = ToolchainResolverSession.forSession(mavenSession)
    assertSame(first, second)
  }


  @Test
  fun testShouldInstallSdkInIdea() = runBlocking {
    val mavenSession = MavenSyncSession(maven.project, MavenSyncSpec.incremental("test"), MavenProjectsTree(maven.project))
    val toolchainsFile = createTempFile("test", "toolchains.xml")
    val sdkFile = createTempDirectory("testSdk")
    var jdk: Sdk? = null
    mavenSession.syncContext.putUserData(MavenSyncSession.TOOLCHAINS_FILE, toolchainsFile)
    write(toolchainsFile, """<?xml version="1.0" encoding="UTF-8"?>
      <toolchains>
        <toolchain>
          <type>jdk</type>
          <provides>
              <version>17</version>
          </provides>
          <configuration>
              <jdkHome>$sdkFile</jdkHome>
          </configuration>
        </toolchain>
      </toolchains>""")

    val requirement = ToolchainRequirement.Builder(ToolchainRequirement.JDK_TYPE)
      .set("version", "17")
      .build()

    try {
      jdk = ToolchainResolverSession.forSession(mavenSession).findOrInstallJdk(requirement)
      assertNotNull(jdk)
    }
    finally {
      if (jdk != null) {
        edtWriteAction {
          SdkConfigurationUtil.removeSdk(jdk)
        }
      }
    }
  }

  @Test
  fun testShouldNotInstallSdkForUntrustedProject() {
    val project = maven.project
    val mavenSession = MavenSyncSession(project, MavenSyncSpec.incremental("test"), MavenProjectsTree(project))
    val toolchainsFile = createTempFile("test", "toolchains.xml")
    val sdkFile = createTempDirectory("testSdk")
    mavenSession.syncContext.putUserData(MavenSyncSession.TOOLCHAINS_FILE, toolchainsFile)
    write(toolchainsFile, """<?xml version="1.0" encoding="UTF-8"?>
      <toolchains>
        <toolchain>
          <type>jdk</type>
          <provides>
              <version>17</version>
          </provides>
          <configuration>
              <jdkHome>$sdkFile</jdkHome>
          </configuration>
        </toolchain>
      </toolchains>""")

    val requirement = ToolchainRequirement.Builder(ToolchainRequirement.JDK_TYPE)
      .set("version", "17")
      .build()

    val registeredBefore = ProjectJdkTable.getInstance(project).allJdks.toSet()
    PlatformTestUtil.withSystemProperty<Throwable>("idea.trust.headless.disabled", "false") {
      TrustedProjects.setProjectTrusted(project, false)
      var jdk: Sdk? = null
      try {
        jdk = runBlocking { ToolchainResolverSession.forSession(mavenSession).findOrInstallJdk(requirement) }
        assertNull(jdk, "The toolchains file of an untrusted project must not register a JDK")
        assertEquals(registeredBefore, ProjectJdkTable.getInstance(project).allJdks.toSet())
      }
      finally {
        TrustedProjects.setProjectTrusted(project, true)
        jdk?.let { sdk -> runBlocking { edtWriteAction { SdkConfigurationUtil.removeSdk(sdk) } } }
      }
    }
  }

  private fun write(file: Path, data: String) {
    Files.write(file, data.toByteArray())
  }
}
