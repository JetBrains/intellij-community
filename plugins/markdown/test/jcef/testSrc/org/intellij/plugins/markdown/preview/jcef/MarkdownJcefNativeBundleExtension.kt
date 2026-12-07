// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.preview.jcef

import com.intellij.platform.bazel.runfiles.BazelRunfiles
import com.intellij.testFramework.common.BazelTestUtil
import com.intellij.util.io.Decompressor
import org.junit.jupiter.api.extension.BeforeAllCallback
import org.junit.jupiter.api.extension.ExtensionContext
import java.nio.file.Files
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries

private const val ARCHIVE_PROPERTY = "markdown.tests.jcef.archive"
private const val BUNDLE_PROPERTY = "jcef.native.bundle.path"

/**
 * Gives the Markdown JCEF tests the native JCEF bundle of the Bazel target.
 *
 * The target gives the runfiles path of the JCEF archive of the platform in [ARCHIVE_PROPERTY]. Before the first test
 * class, the extension extracts the archive into the temporary directory of the test and sets [BUNDLE_PROPERTY].
 * `JBCefDefaultNativeBundleProvider` reads [BUNDLE_PROPERTY] only once, so the extension must run before JCEF starts.
 * JUnit finds the extension through `META-INF/services`, because the Bazel target turns on the autodetection of
 * extensions. A run with [BUNDLE_PROPERTY] or without [ARCHIVE_PROPERTY] stays as it is.
 */
internal class MarkdownJcefNativeBundleExtension : BeforeAllCallback {
  override fun beforeAll(context: ExtensionContext) {
    bundle
  }

  private companion object {
    val bundle: Unit by lazy {
      if (System.getProperty(BUNDLE_PROPERTY) != null) return@lazy
      val archive = System.getProperty(ARCHIVE_PROPERTY) ?: return@lazy
      val target = Files.createTempDirectory(BazelTestUtil.bazelTestTmpDirPath, "jcef")
      Decompressor.Tar(BazelRunfiles.resolveRunfilePath(archive)).extract(target)
      // the archive has one root directory, and the bundle is its `jcef` directory
      val jcef = target.listDirectoryEntries().single().resolve("jcef")
      check(jcef.isDirectory()) { "The JCEF archive $archive has no bundle at $jcef" }
      System.setProperty(BUNDLE_PROPERTY, jcef.toString())
    }
  }
}
