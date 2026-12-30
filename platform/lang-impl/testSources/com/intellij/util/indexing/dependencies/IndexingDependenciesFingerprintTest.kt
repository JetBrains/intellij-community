// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing.dependencies

import com.intellij.openapi.components.service
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.application
import com.intellij.util.indexing.DataIndexer
import com.intellij.util.indexing.FileBasedIndex
import com.intellij.util.indexing.FileBasedIndexExtension
import com.intellij.util.indexing.FileContent
import com.intellij.util.indexing.ID
import com.intellij.util.indexing.ScalarIndexExtension
import com.intellij.util.indexing.dependencies.IndexingDependenciesFingerprint.Companion.FINGERPRINT_SIZE_IN_BYTES
import com.intellij.util.indexing.dependencies.IndexingDependenciesFingerprint.Companion.NULL_FINGERPRINT
import com.intellij.util.io.EnumeratorStringDescriptor
import com.intellij.util.io.KeyDescriptor
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories

@TestApplication
class IndexingDependenciesFingerprintTest {

  @TempDir
  lateinit var temp: Path

  private val testDisposable = Disposer.newDisposable()
  private lateinit var factory: TestFactories

  @BeforeEach
  fun setup() {
    val tmpDir = temp.toRealPath().resolve("fileIndexingStamp").createDirectories().toFile()
    factory = TestFactories(tmpDir, testDisposable, useApplication = true)
  }

  @AfterEach
  fun tearDown() {
    Disposer.dispose(testDisposable)
  }

  @Test
  fun `remind to change storage version when fingerprint size changes`() {
    assertEquals(32, FINGERPRINT_SIZE_IN_BYTES,
                 "If you change fingerprint size, you should also change storage version")
  }

  @Test
  fun `test NULL fingerprint size`() {
    assertEquals(FINGERPRINT_SIZE_IN_BYTES, NULL_FINGERPRINT.toByteBuffer().remaining())
  }

  @Test
  fun `test not-NULL fingerprint size`() {
    val fingerprintService = application.service<IndexingDependenciesFingerprint>()
    assertEquals(FINGERPRINT_SIZE_IN_BYTES, fingerprintService.getFingerprint().toByteBuffer().remaining())
  }

  @Test
  fun `test fingerprint depends on index versions`() {
    assertEquals(fingerprintWithIndexVersions(1), fingerprintWithIndexVersions(1))
    assertNotEquals(fingerprintWithIndexVersions(1), fingerprintWithIndexVersions(2))
  }

  @Test
  fun `test fingerprint changes when the versions of two indexes change together`() {
    assertNotEquals(fingerprintWithIndexVersions(1, 2), fingerprintWithIndexVersions(2, 1))
    // a polynomial hash with the factor 31 gives one value for both
    assertNotEquals(fingerprintWithIndexVersions(1, 32), fingerprintWithIndexVersions(2, 1))
  }

  private fun fingerprintWithIndexVersions(vararg versions: Int): IndexingDependenciesFingerprint.FingerprintImpl {
    val disposable = Disposer.newDisposable(testDisposable)
    try {
      ExtensionTestUtil.maskExtensions(pointName = FileBasedIndexExtension.EXTENSION_POINT_NAME,
                                       newExtensions = versions.map(::VersionedIndex),
                                       parentDisposable = disposable,
                                       fireEvents = false)
      return IndexingDependenciesFingerprint().getFingerprint()
    }
    finally {
      Disposer.dispose(disposable)
    }
  }

  private class VersionedIndex(private val version: Int) : ScalarIndexExtension<String>() {
    override fun getName(): ID<String, Void> = ID.create("indexing.dependencies.fingerprint.test")
    override fun getVersion(): Int = version
    override fun getKeyDescriptor(): KeyDescriptor<String> = EnumeratorStringDescriptor.INSTANCE
    override fun getInputFilter(): FileBasedIndex.InputFilter = FileBasedIndex.InputFilter { false }
    override fun dependsOnFileContent(): Boolean = false
    override fun getIndexer(): DataIndexer<String, Void, FileContent> = DataIndexer { emptyMap() }
  }

  @Test
  fun `test project indexing request token changes after fingerprint change`() {
    val projectDependencies = factory.newProjectIndexingDependenciesService()
    val fingerprintService = application.service<IndexingDependenciesFingerprint>()

    val tokenBefore = projectDependencies.getLatestIndexingRequestToken()
    fingerprintService.changeFingerprintInTest()
    val tokenAfter = projectDependencies.getLatestIndexingRequestToken()
    assertNotEquals(tokenBefore, tokenAfter)
  }

  @Test
  fun `test fingerprint stored after restart`() {
    val appStorage = factory.nonExistingFile("app")
    val projectStorage = factory.nonExistingFile("project")
    val appDependencies1 = factory.newAppIndexingDependenciesService(appStorage)
    val projectDependencies1 = factory.newProjectIndexingDependenciesService(projectStorage, appDependencies1)

    val fingerprintService = application.service<IndexingDependenciesFingerprint>()
    fingerprintService.changeFingerprintInTest()

    val tokenBefore = projectDependencies1.getLatestIndexingRequestToken()

    Disposer.dispose(projectDependencies1)
    Disposer.dispose(appDependencies1)

    val appDependencies2 = factory.newAppIndexingDependenciesService(appStorage)
    val projectDependencies2 = factory.newProjectIndexingDependenciesService(projectStorage, appDependencies2)
    val tokenAfter = projectDependencies2.getLatestIndexingRequestToken()

    assertEquals(tokenBefore, tokenAfter)
  }
}