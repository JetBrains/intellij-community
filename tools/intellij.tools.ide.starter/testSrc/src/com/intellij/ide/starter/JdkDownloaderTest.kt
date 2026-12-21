package com.intellij.ide.starter

import com.intellij.ide.starter.sdk.JdkDownloaderFacade
import io.kotest.matchers.collections.shouldHaveAtLeastSize
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import org.junit.jupiter.api.Test
import java.nio.file.Files

class JdkDownloaderTest {
  @Test
  fun testJDKCanBeDownloaded(){
    JdkDownloaderFacade.allJdks.shouldHaveAtLeastSize(10)
    val sdk = JdkDownloaderFacade.jdk11.toSdk()
    Files.exists(sdk.sdkPath).shouldBe(true)
    Files.walk(sdk.sdkPath).use { it.count() }.shouldBeGreaterThan(JdkDownloaderFacade.MINIMUM_JDK_FILES_COUNT.toLong())
  }

  @Test
  fun testJdkFeedAnswerIsReused() {
    val first = JdkDownloaderFacade.allJdks
    val second = JdkDownloaderFacade.allJdks
    first.shouldHaveAtLeastSize(10)
    second.size.shouldBe(first.size)
    first.zip(second).forEach { (a, b) -> b.jdk.shouldBeSameInstanceAs(a.jdk) }
  }
}