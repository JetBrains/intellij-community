package com.intellij.grazie.remote

import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.io.ZipUtil
import org.junit.jupiter.api.Test
import java.nio.file.Path

@TestApplication
internal class HunspellBundleInfoTest {
  private val bundleInfo by bundleInfoFixture()

  private fun checksum(path: Path): String {
    val outputDir = bundleInfo.createDir()
    ZipUtil.extract(path, outputDir, HunspellDescriptor.filenameFilter())
    return GrazieRemote.checksum(outputDir)
  }

  @Test
  fun `verify hardcoded checksums are valid`() {
    bundleInfo.assertChecksums("In case Grazie rule engine was updated, please update checksums in HunspellDescriptor.kt", ::checksum) {
      it.hunspellRemote
    }
  }
}
