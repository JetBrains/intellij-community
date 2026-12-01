// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application

import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

@TestApplication
class CustomConfigMigrationOptionTest {
  private val configImport by configImportFixture()

  @Test
  fun `empty marker file indicates clean config`() {
    val configDir = createMarkerFile("")

    val option = readOption(configDir)
    assertThat(option).isInstanceOf(CustomConfigMigrationOption.StartWithCleanConfig::class.java)
  }

  @Test
  fun `marker file with import path`() {
    val path = PathManager.getDefaultConfigPathFor("IntelliJIdea2019.3")
    Files.createDirectories(configImport.fs.getPath(path))
    val configDir = createMarkerFile("import $path")

    val option = readOption(configDir)
    assertThat(option).isInstanceOf(CustomConfigMigrationOption.MigrateFromCustomPlace::class.java)
    assertEquals(path, (option as CustomConfigMigrationOption.MigrateFromCustomPlace).location.toString(), "Import path parsed incorrectly")
  }
  
  @Test
  fun `marker file with migrate plugins path`() {
    val path = PathManager.getDefaultConfigPathFor("IntelliJIdea2019.3")
    Files.createDirectories(configImport.fs.getPath(path))
    val configDir = createMarkerFile("migrate-plugins $path")

    val option = readOption(configDir)
    assertThat(option).isInstanceOf(CustomConfigMigrationOption.MigratePluginsFromCustomPlace::class.java)
    assertEquals(path, (option as CustomConfigMigrationOption.MigratePluginsFromCustomPlace).configLocation.toString())
  }

  @Test
  fun `marker file with legacy properties to set`() {
    val properties = listOf("intellij.first.ide.session", "intellij.config.imported.in.current.session")
    val configDir = createMarkerFile("properties ${properties.joinToString(" ")}")
    val expectedProperties = properties.map { it to "true" }

    val option = readOption(configDir)
    assertThat(option).isInstanceOf(CustomConfigMigrationOption.SetProperties::class.java)
    assertEquals(expectedProperties, (option as CustomConfigMigrationOption.SetProperties).properties, "Properties parsed incorrectly")
  }

  @Test
  fun `marker file with properties to set`() {
    val properties = listOf(
      "intellij.first.ide.session" to "true",
      "intellij.config.imported.in.current.session" to "true",
      "intellij.config.imported.from" to "/Users/John.Doe/Library/Application Support/JetBrains/IntelliJIdea2026.1",
      "intellij.config.another.property" to "C:\\Documents and Settings\\User\\Application Data\\Tmp",
    )
    val content = "set-properties ${properties.joinToString(";") { it.toList().joinToString(" ") }}"
    val configDir = createMarkerFile(content)

    val option = readOption(configDir)
    assertThat(option).isInstanceOf(CustomConfigMigrationOption.SetProperties::class.java)
    assertEquals(properties, (option as CustomConfigMigrationOption.SetProperties).properties, "Properties parsed incorrectly")
  }

  @Test
  fun `marker file with config merging command`() {
    val configDir = createMarkerFile("merge-configs")

    val option = readOption(configDir)
    assertThat(option).isInstanceOf(CustomConfigMigrationOption.MergeConfigs::class.java)
  }

  @Test
  fun `the read keeps the marker file and the read with the removal removes it`() {
    val configDir = createMarkerFile("merge-configs")

    assertThat(CustomConfigMigrationOption.readCustomConfigMigrationOption(configDir)).isSameAs(CustomConfigMigrationOption.MergeConfigs)
    assertThat(CustomConfigMigrationOption.doesCustomConfigMarkerExist(configDir)).isTrue()

    assertThat(readOption(configDir)).isSameAs(CustomConfigMigrationOption.MergeConfigs)
    assertThat(CustomConfigMigrationOption.doesCustomConfigMarkerExist(configDir)).isFalse()
  }

  private fun readOption(configDir: Path) = CustomConfigMigrationOption.readCustomConfigMigrationOptionAndRemoveMarkerFile(configDir)

  private fun createMarkerFile(content: String): Path {
    val configPath = PathManager.getDefaultConfigPathFor("IntelliJIdea2020.1")
    val configDir = Files.createDirectories(configImport.fs.getPath(configPath).normalize())
    Files.writeString(CustomConfigMigrationOption.getCustomConfigMarkerFilePath(configDir), content)
    return configDir
  }
}
