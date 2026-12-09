package com.intellij.grazie.remote

import com.intellij.grazie.GrazieConfig
import com.intellij.grazie.GrazieTestFixture
import com.intellij.grazie.jlanguage.Lang
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.TeamCityLogger
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.download.DownloadableFileService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.nio.file.Files
import java.nio.file.Path

/**
 * Creates a [BundleInfoFixture] for one test.
 * The fixture masks the SAX parser factory, and it resets [GrazieConfig] after the test.
 */
internal fun bundleInfoFixture(): TestFixture<BundleInfoFixture> = testFixture("bundleInfoFixture") {
  val root = tempPathFixture().init()
  val disposable = disposableFixture().init()
  GrazieTestFixture.maskSaxParserFactory(disposable)
  Disposer.register(disposable) { GrazieConfig.update { GrazieConfig.State() } }
  initialized(BundleInfoFixture(root)) {}
}

/**
 * The checks of the checksums of the remote language bundles.
 */
internal class BundleInfoFixture(private val root: Path) {
  /**
   * Creates a new directory. The fixture deletes it after the test.
   */
  fun createDir(): Path = Files.createTempDirectory(root, "dir")

  /**
   * Downloads the bundle of each language from [descriptorProvider], and compares its checksums with the hardcoded checksums.
   * [checksum] computes the content checksum of a downloaded bundle.
   */
  fun assertChecksums(
    message: String,
    checksum: (Path) -> String = GrazieRemote::checksum,
    descriptorProvider: (Lang) -> RemoteLangDescriptor?,
  ) {
    // Do not run this test on build server, since artifact downloading will produce flaky failures
    assumeTrue(!TeamCityLogger.isUnderTC, "Must not be run under TeamCity")
    val langs = Lang.entries
    val expected = linkedMapOf<String, String>()
    val actual = linkedMapOf<String, String>()
    for (lang in langs) {
      val descriptor = descriptorProvider(lang) ?: continue
      println("Checking $lang")
      val key = lang.iso.toString().uppercase()
      if (expected.contains(key)) {
        println("Already checked for $key")
        continue
      }
      val path = downloadLanguages(descriptor)
      val checksum = GrazieRemote.checksum(path)
      val contentChecksum = if (descriptor.contentChecksum == descriptor.checksum) checksum else checksum(path)
      expected[key] = formatChecksums(key, checksum, contentChecksum)
      actual[key] = formatChecksums(key, descriptor.checksum, descriptor.contentChecksum)
    }
    assertEquals(expected.values.joinToString("\n"), actual.values.joinToString("\n"), message)
  }

  private fun formatChecksums(key: String, checksum: String, contentChecksum: String): String {
    if (checksum == contentChecksum) return "private const val ${key}_CHECKSUM = \"$checksum\""
    return "private const val ${key}_JAR_CHECKSUM = \"$checksum\"\n" +
           "private const val ${key}_CONTENT_CHECKSUM = \"$contentChecksum\""
  }

  private fun downloadLanguages(descriptor: RemoteLangDescriptor): Path {
    val outputDir = createDir()
    val downloaderService = DownloadableFileService.getInstance()
    val descriptors = listOf(descriptor)
      .map { downloaderService.createFileDescription(it.url, it.storageDescriptor) }
    downloaderService
      .createDownloader(descriptors, "Downloading ${descriptor.iso}")
      .download(outputDir.toFile())
    return outputDir.resolve(descriptor.storageDescriptor)
  }
}
