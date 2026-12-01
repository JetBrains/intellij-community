// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application

import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.io.write
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText

private const val CONFIG_PREFIX = "IntelliJIdea2020.3"

@TestApplication
class ConfigBackupTest {
  private val configImport by configImportFixture()

  private lateinit var dirToBackup: Path
  private lateinit var configDir: Path
  private lateinit var backupDir: Path

  @BeforeEach fun setup() {
    dirToBackup = configImport.newTempDir("temp-settings").apply { resolve("options/config.xml").write("config data") }
    configDir = dirToBackup.resolveSibling(CONFIG_PREFIX)
    backupDir = dirToBackup.resolveSibling("${CONFIG_PREFIX}-backup")
  }

  @Test fun `next backup path`() {
    val now = LocalDateTime.now()
    val date = getDateFormattedForBackupDir(now)
    val dir = configImport.fs.getPath("${PathManager.getConfigDir()}-backup").resolve(date)

    val path = ConfigBackup.getNextBackupPath(configImport.fs.getPath(PathManager.getConfigDir().toString()), now)
    assertEquals(dir, path, "Next backup path is incorrect")
  }

  @Test fun `make simple backup`() {
    moveDirToBackup()

    assertTrue(backupDir.exists(), "Backup dir doesn't exist")
    val child = backupDir.getSingleChild()
    val backedUpDir = child.getSingleChild()
    assertEquals("options", backedUpDir.name, "Wrong backed up dir")
    val backedUpFile = backedUpDir.getSingleChild()
    assertFile(backedUpFile, "config.xml", "config data")
  }

  @Test fun `migrate previous backup format`() {
    val optionsDir = backupDir.resolve("options").createDirectories()
    optionsDir.resolve("other.xml").createFile().writeText("old content")
    val inspectionsDir = backupDir.resolve("inspections").createDirectories()
    inspectionsDir.resolve("Default.xml").createFile().writeText("old content")

    moveDirToBackup()

    val children = backupDir.listDirectoryEntries().sortedBy { it.name }
    assertEquals(2, children.size, "Unexpected number of entries inside $backupDir: $children")
    assertEquals("1970-01-01-00-00", children[0].name, "Wrong folder name")

    val migratedChildren = children[0].listDirectoryEntries().sortedBy { it.name }
    val migratedInspections = migratedChildren[0]
    assertEquals("inspections", migratedInspections.name, "Wrong migrated folder name")
    val migratedInspectionsFile = migratedInspections.getSingleChild()
    assertFile(migratedInspectionsFile, "Default.xml", "old content")

    val migratedOptions = migratedChildren[1]
    assertEquals("options", migratedOptions.name, "Wrong migrated folder name")
    val migratedOptionsFile = migratedOptions.getSingleChild()
    assertFile(migratedOptionsFile, "other.xml", "old content")

    val backedUpDir = children[1].getSingleChild()
    assertEquals("options", backedUpDir.name, "Wrong backed up dir")
    val backedUpFile = backedUpDir.getSingleChild()
    assertFile(backedUpFile, "config.xml", "config data")
  }

  @Test fun `cleanup backups if there are too many of them`() {
    val now = LocalDateTime.now()
    for (i in 1..ConfigBackup.MAX_BACKUPS_NUMBER) {
      val date = getDateFormattedForBackupDir(now.minusDays(i.toLong()))
      createBackupDirForDate(date)
    }

    moveDirToBackup()

    val children = backupDir.listDirectoryEntries().sortedBy { it.name }
    assertEquals(ConfigBackup.MAX_BACKUPS_NUMBER, children.size, "Unexpected number of entries inside $backupDir: $children")
    val oldestDate = getDateFormattedForBackupDir(now.minusDays(ConfigBackup.MAX_BACKUPS_NUMBER.toLong()))
    assertFalse(children.any { it.name == oldestDate }, "The oldest dir should have been deleted")
  }

  @Test fun `create backup with index if there is already folder with current date`() {
    // during the test this date can become not now, i.e. non-conflicting with the next backup, effectively making the test useless,
    // however, it is ok if the test will be useful
    val now = LocalDateTime.now()
    val date1 = getDateFormattedForBackupDir(now)
    val date2 = getDateFormattedForBackupDir(now.plusMinutes(1))
    val date3 = getDateFormattedForBackupDir(now.plusMinutes(2))
    val dates = listOf(date1, date2, date3)
    dates.forEach {
      createBackupDirForDate(it)
    }

    moveDirToBackup()

    val children = backupDir.listDirectoryEntries().sortedBy { it.name }
    assertEquals(4, children.size, "Unexpected number of entries inside $backupDir: $children")
    val createdDir = children.find { it.name !in dates }!!
    val backedUpDir = createdDir.getSingleChild()
    assertEquals("options", backedUpDir.name, "Wrong backed up dir")
    val backedUpFile = backedUpDir.getSingleChild()
    assertFile(backedUpFile, "config.xml", "config data")
  }

  private fun moveDirToBackup() {
    ConfigBackup(configDir).moveToBackup(dirToBackup)
  }

  private fun createBackupDirForDate(date1: String): Path = backupDir.resolve(date1).createDirectories()

  private fun getDateFormattedForBackupDir(dateTime: LocalDateTime): String =
    dateTime.format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm"))

  private fun Path.getSingleChild(): Path {
    val children = this.listDirectoryEntries()
    assertEquals(1, children.size, "Unexpected number of entries inside $this: $children")
    return children[0]
  }

  private fun assertFile(actualFile: Path, expectedFileName: String, expectedContent: String) {
    assertEquals(expectedFileName, actualFile.name, "Wrong config file")
    assertEquals(expectedContent, actualFile.readText(), "Wrong config file content")
  }
}
