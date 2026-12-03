// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.idea.svn.api

import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import org.jetbrains.idea.svn.SvnFixture.getPluginHome
import org.jetbrains.idea.svn.SvnUtil.parseDate
import org.jetbrains.idea.svn.checkin.CommitInfo
import org.jetbrains.idea.svn.lock.Lock
import java.io.File
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.assertEquals

/**
 * Creates the [SvnClientTestFixture] of a test that parses the output of an svn client.
 */
@TestOnly
fun svnClientTestFixture(): TestFixture<SvnClientTestFixture> = testFixture("svnClient") { context ->
  initialized(SvnClientTestFixture(context.extensionContext.requiredTestMethod.name)) {}
}

/**
 * The test data and the assertions of a test that parses the output of an svn client. Create it with [svnClientTestFixture].
 */
@TestOnly
class SvnClientTestFixture internal constructor(private val testName: String) {
  /**
   * The base directory of the parsed paths. Its path is the name of the test method.
   */
  val base: File = File(testName)

  fun getTestData(): Path {
    val fileName = PlatformTestUtil.getTestName(testName.removePrefix("parse").trim(), true)
    return Paths.get(getPluginHome(), "testData", "parse", "$fileName.xml")
  }

  fun assertCommitInfo(commitInfo: CommitInfo) {
    assertEquals(9, commitInfo.revisionNumber)
    assertEquals("author1", commitInfo.author)
    assertEquals(COMMIT_DATE, commitInfo.date)
  }

  fun assertLock(actual: Lock?) {
    assertEquals("comment1", actual?.comment)
    assertEquals("author1", actual?.owner)
    assertEquals(LOCK_DATE, actual?.creationDate)
  }

  companion object {
    val COMMIT_DATE = parseDate("2018-01-01T12:00:00.000000Z")
    val LOCK_DATE = parseDate("2018-01-01T15:00:00.000000Z")
  }
}
