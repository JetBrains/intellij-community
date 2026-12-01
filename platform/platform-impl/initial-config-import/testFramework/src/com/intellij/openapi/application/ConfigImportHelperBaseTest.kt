// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application

import com.intellij.ide.ConfigImportOptions
import com.intellij.testFramework.fixtures.BareTestFixtureTestCase
import com.intellij.testFramework.rules.InMemoryFsRule
import com.intellij.util.system.OS
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.rules.ExternalResource
import java.nio.file.Path
import java.time.LocalDateTime

@Deprecated("Use configImportFixture()")
abstract class ConfigImportHelperBaseTest : BareTestFixtureTestCase() {
  @JvmField @Rule val memoryFs = InMemoryFsRule(OS.CURRENT)
  @JvmField @Rule val configImportMarketplaceStub = ConfigImportMarketplaceStub()

  private val helpers = ConfigImportTestFixture { memoryFs.fs }

  @Before fun assertEnvironment() {
    assumeTrue(IMPORT_FROM_ENV_VAR_MESSAGE, isImportFromEnvVarUnset())
  }

  @Before fun enforceTestMode() {
    enforceConfigImportTestMode()
  }

  protected fun newTempDir(name: String): Path = helpers.newTempDir(name)

  protected fun createConfigDir(version: String, modern: Boolean = version >= "2020.1", product: String = "IntelliJIdea", storageTS: LocalDateTime? = null): Path =
    helpers.createConfigDir(version, modern, product, storageTS)

  protected fun writeStorageFile(configDir: Path, lastModified: LocalDateTime) {
    helpers.writeStorageFile(configDir, lastModified)
  }

  protected fun doImport(oldConfigDir: Path, newConfigDir: Path, importOptions: ConfigImportOptions) {
    helpers.doImport(oldConfigDir, newConfigDir, importOptions)
  }

  protected fun findInheritedDirectory(newConfigPath: Path, inheritedPath: String?): Path? =
    helpers.findInheritedDirectory(newConfigPath, inheritedPath)

  protected fun findConfigDirectories(newConfigPath: Path): ConfigImportHelper.ConfigDirsSearchResult =
    helpers.findConfigDirectories(newConfigPath)

  // disables broken plugins fetcher from the Marketplace by default
  class ConfigImportMarketplaceStub : ExternalResource() {
    override fun before() {
      setConfigImportMarketplaceStub()
    }

    fun unset() {
      unsetConfigImportMarketplaceStub()
    }

    override fun after() {
      unset()
    }
  }
}
