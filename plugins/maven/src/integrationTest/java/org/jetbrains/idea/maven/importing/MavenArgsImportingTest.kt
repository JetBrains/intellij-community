// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.maven.importing

import com.intellij.maven.testFramework.fixtures.MavenVersionArguments
import com.intellij.maven.testFramework.fixtures.assumeVersionAtLeast
import com.intellij.maven.testFramework.fixtures.createProjectPom
import com.intellij.maven.testFramework.fixtures.createProjectSubFile
import com.intellij.maven.testFramework.fixtures.importProjectAsync
import com.intellij.maven.testFramework.fixtures.mavenGeneralSettings
import com.intellij.maven.testFramework.fixtures.mavenImportingFixture
import com.intellij.maven.testFramework.fixtures.projectsTree
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.externalSystem.util.environment.Environment
import com.intellij.openapi.externalSystem.util.environment.TestEnvironment
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.replaceService
import kotlinx.coroutines.runBlocking
import org.jetbrains.idea.maven.config.MavenArgs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.ArgumentsSource

@TestApplication
@ParameterizedClass
@ArgumentsSource(MavenVersionArguments::class)
class MavenArgsImportingTest(mavenVersion: String, modelVersion: String) {

  private val maven by mavenImportingFixture(
    mavenVersion = mavenVersion,
    modelVersion = modelVersion
  )

  @BeforeEach
  fun setUp() {
    maven.assumeVersionAtLeast("3.9.0")
  }

  @Test
  fun testImportReadsUserSettingsOfMavenArgs() = runBlocking {
    val settingsFile = maven.createProjectSubFile("args/custom-settings.xml",
                                                  """
                                                    <settings>
                                                        <mirrors>
                                                            <mirror>
                                                                <id>central-mirror</id>
                                                                <url>https://cache-redirector.jetbrains.com/maven-central</url>
                                                                <mirrorOf>central</mirrorOf>
                                                            </mirror>
                                                        </mirrors>
                                                        <profiles>
                                                            <profile>
                                                                <id>custom</id>
                                                                <properties>
                                                                    <projectLabel>fromSettingsOfMavenArgs</projectLabel>
                                                                </properties>
                                                            </profile>
                                                        </profiles>
                                                        <activeProfiles>
                                                            <activeProfile>custom</activeProfile>
                                                        </activeProfiles>
                                                    </settings>
                                                    """.trimIndent())
    maven.createProjectPom("""
                             <groupId>test</groupId>
                             <artifactId>project</artifactId>
                             <version>1</version>
                             <name>${'$'}{projectLabel}</name>
                             """.trimIndent())
    setMavenArgs("--batch-mode -s \"${settingsFile.path}\"")
    maven.mavenGeneralSettings.setUserSettingsFile("")

    maven.importProjectAsync()

    assertEquals("fromSettingsOfMavenArgs", maven.projectsTree.rootProjects.single().name)
  }

  @Test
  fun testImportReadsPropertyOfMavenArgsBeforePropertyOfPom() = runBlocking {
    maven.createProjectPom("""
                             <groupId>test</groupId>
                             <artifactId>project</artifactId>
                             <version>1</version>
                             <name>${'$'}{projectLabel}</name>
                             <properties>
                               <projectLabel>fromPom</projectLabel>
                             </properties>
                             """.trimIndent())
    setMavenArgs("-DprojectLabel=fromMavenArgs")

    maven.importProjectAsync()

    assertEquals("fromMavenArgs", maven.projectsTree.rootProjects.single().name)
  }

  @Test
  fun testImportReadsPropertyOfMavenArgsBeforePropertyOfMavenConfig() = runBlocking {
    maven.createProjectSubFile(".mvn/maven.config", "-DprojectLabel=fromMavenConfig")
    maven.createProjectPom("""
                             <groupId>test</groupId>
                             <artifactId>project</artifactId>
                             <version>1</version>
                             <name>${'$'}{projectLabel}</name>
                             """.trimIndent())
    setMavenArgs("-DprojectLabel=fromMavenArgs")

    maven.importProjectAsync()

    assertEquals("fromMavenArgs", maven.projectsTree.rootProjects.single().name)
  }

  private fun setMavenArgs(value: String) {
    val environment = TestEnvironment()
    environment.variables(MavenArgs.VARIABLE_NAME to value)
    ApplicationManager.getApplication().replaceService(Environment::class.java, environment, maven.disposable)
  }
}
