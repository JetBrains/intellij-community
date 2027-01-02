// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl.maven

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class IntellijModulesPublicationTest {
  @TempDir
  private lateinit var repository: Path

  private val app = coordinates("app")
  private val core = coordinates("core")
  private val util = coordinates("util")
  private val other = coordinates("other")

  @Test
  fun `a published artifact brings each artifact of the build that its POM files name`() {
    writePom(app, core, MavenCoordinates(groupId = "org.sample", artifactId = "library", version = "271.1"), coordinates("library", version = "1.0"))
    writePom(core, util)
    writePom(util, core)
    writePom(other)

    assertThat(withArtifactDependencies(listOf(app), repository)).containsExactly(app, core, util)
  }

  @Test
  fun `a published artifact without a POM file stays, so the upload reports it`() {
    assertThat(withArtifactDependencies(listOf(app), repository)).containsExactly(app)
  }

  @Test
  fun `a lost artifact of the build fails the publication`() {
    writePom(app, core)
    writePom(core, util)

    assertThatThrownBy { withArtifactDependencies(listOf(app), repository) }.hasMessage("$core depends on $util, and $repository has no POM file of it")
  }

  @Test
  fun `the path of a POM file gives the coordinates`() {
    writePom(core)
    writePom(app)

    assertThat(listMavenArtifacts(repository)).containsExactly(app, core)
  }

  private fun writePom(artifact: MavenCoordinates, vararg dependencies: MavenCoordinates) {
    val file = repository.resolve(artifact.directoryPath).resolve(artifact.getFileName(packaging = "pom"))
    Files.createDirectories(file.parent)
    Files.writeString(file, dependencies.joinToString(separator = "", prefix = "<project><dependencies>", postfix = "</dependencies></project>") {
      "<dependency><groupId>${it.groupId}</groupId><artifactId>${it.artifactId}</artifactId><version>${it.version}</version></dependency>"
    })
  }

  private fun coordinates(name: String, version: String = "271.1"): MavenCoordinates {
    return MavenCoordinates(groupId = "com.jetbrains.intellij.platform", artifactId = name, version = version)
  }
}
