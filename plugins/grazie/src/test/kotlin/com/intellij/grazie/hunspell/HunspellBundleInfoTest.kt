package com.intellij.grazie.hunspell

import ai.grazie.nlp.langs.LanguageISO
import com.intellij.grazie.GraziePlugin
import com.intellij.grazie.remote.HunspellDescriptor
import com.intellij.openapi.diagnostic.Logger
import com.intellij.testFramework.TeamCityLogger
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.io.HttpRequests
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.net.HttpURLConnection
import java.util.regex.Pattern

@TestApplication
class HunspellBundleInfoTest {

  val logger: Logger = Logger.getInstance(HunspellBundleInfoTest::class.java)

  @Test
  fun `check that grazie dictionary exists`() {
    assumeTrue(!TeamCityLogger.isUnderTC, "Must not be run under TeamCity")
    HunspellDescriptor.entries.forEach {
      assertTrue(isUrlValid(it.url), "Failed to verify that hunspell dictionary ${it.url} exists")
    }
  }

  @ParameterizedTest
  @EnumSource(LanguageISO::class, names = ["EN", "DE", "UK", "RU"])
  fun `test hunspell version matches grazie plugin dictionary version`(iso: LanguageISO) {
    assertEquals(GraziePlugin.Hunspell.version, getDictionaryVersion(iso))
  }

  private fun isUrlValid(url: String, connectTimeoutMs: Int = 10000, readTimeoutMs: Int = 10000): Boolean {
    return HttpRequests.head(url)
      .connectTimeout(connectTimeoutMs)
      .readTimeout(readTimeoutMs)
      .throwStatusCodeException(false)
      .tryConnect() == HttpURLConnection.HTTP_OK
  }

  private fun getDictionaryVersion(iso: LanguageISO): String {
    val path = HunspellBundleInfoTest::class.java.getClassLoader().getResource("dictionary/$iso.aff")!!.toString()
    val matcher = Pattern.compile(".*/hunspell-$iso-((\\d|.)+)\\.jar!/.*").matcher(path)
    if (!matcher.matches()) throw AssertionError("Unexpected Hunspell jar path $path")
    return matcher.group(1)
  }
}