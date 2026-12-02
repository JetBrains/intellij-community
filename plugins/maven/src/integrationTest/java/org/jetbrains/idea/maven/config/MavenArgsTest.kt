// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.maven.config

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.externalSystem.util.environment.Environment
import com.intellij.openapi.externalSystem.util.environment.TestEnvironment
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.replaceService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@TestApplication
internal class MavenArgsTest {
  @TestDisposable
  lateinit var disposable: Disposable

  @TempDir
  lateinit var dir: Path

  @Test
  fun `Maven 3_9_0 and later read the variable`() {
    assertFalse(MavenArgs.isSupportedBy(null))
    assertFalse(MavenArgs.isSupportedBy("3.8.8"))
    assertTrue(MavenArgs.isSupportedBy("3.9.0"))
    assertTrue(MavenArgs.isSupportedBy("3.10.0"))
    assertTrue(MavenArgs.isSupportedBy("4.0.0-rc-5"))
  }

  @Test
  fun `a quote keeps the spaces of an argument`() {
    assertEquals(listOf("-s", "dir with space/settings.xml", "-o"), MavenArgs.split("-s \"dir with space/settings.xml\"  -o"))
    assertEquals(emptyList<String>(), MavenArgs.split("  "))
    assertEquals(emptyList<String>(), MavenArgs.split(null))
  }

  @Test
  fun `the config holds the options and the properties of the variable`() {
    setMavenArgs("-B -s user-settings.xml -Dkey=value clean")

    val config = MavenArgs.readConfig(dir.toString()) { "3.9.0" }

    assertNotNull(config)
    assertEquals("user-settings.xml", config!!.getOptionValue(MavenConfigSettings.ALTERNATE_USER_SETTINGS))
    assertEquals("value", config.javaProperties["key"])
  }

  @Test
  fun `no config for a Maven version that does not read the variable`() {
    setMavenArgs("-s user-settings.xml")

    assertNull(MavenArgs.readConfig(dir.toString()) { "3.8.8" })
  }

  @Test
  fun `no config when the environment does not set the variable`() {
    setMavenArgs(null)

    assertNull(MavenArgs.readConfig(dir.toString()) { "3.9.0" })
  }

  @Test
  fun `no config for arguments that the IDE does not read`() {
    setMavenArgs("-B -ntp clean")

    assertNull(MavenArgs.readConfig(dir.toString()) { "3.9.0" })
  }

  @Test
  fun `no config for an option without a value`() {
    setMavenArgs("-B -s")

    assertNull(MavenArgs.readConfig(dir.toString()) { "3.9.0" })
  }

  private fun setMavenArgs(value: String?) {
    val environment = TestEnvironment()
    environment.variables(MavenArgs.VARIABLE_NAME to value)
    ApplicationManager.getApplication().replaceService(Environment::class.java, environment, disposable)
  }
}
