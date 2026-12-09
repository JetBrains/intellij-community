package com.intellij.searchEverywhereMl.ranking.core.features

import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereFileGroupFeatureProvider.Fields.FILE_GROUP
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereFileGroupFeatureProvider.FileGroup.BUILD
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereFileGroupFeatureProvider.FileGroup.Companion.findGroup
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereFileGroupFeatureProvider.FileGroup.MAIN
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereFileGroupFeatureProvider.FileGroup.README
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.charset.Charset


@TestApplication
internal class SearchEverywhereFileGroupFeatureProviderTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val testFiles by projectFixture.testFilesFixture()
  private val featuresProvider by projectFixture.featuresProviderFixture(SearchEverywhereFileGroupFeatureProvider::class.java)

  @Test
  fun `file group gets reported when present`() {
    val file = with(testFiles) { createTempVirtualFile("index.html", null, "", Charset.defaultCharset()).toPsi() }

    featuresProvider.checkThatFeature(FILE_GROUP)
      .ofElement(file)
      .exists(true)
  }

  @Test
  fun `file group does not get reported when absent`() {
    val file = with(testFiles) { createTempVirtualFile("foo.txt", null, "", Charset.defaultCharset()).toPsi() }

    featuresProvider.checkThatFeature(FILE_GROUP)
      .ofElement(file)
      .exists(false)
  }

  @Test
  fun `app_test_js is identified as main type`() {
    val actual = findGroup("app.test.js")
    val expected = MAIN

    assertEquals(expected, actual)
  }

  @Test
  fun `readme with any extension is identified as readme type`() {
    val actual = findGroup("README.md")
    val expected = README

    assertEquals(expected, actual)
  }

  @Test
  fun `dockerfile is identified as build type`() {
    val actual = findGroup("dockerfile")
    val expected = BUILD

    assertEquals(expected, actual)
  }

  @Test
  fun `build is identified as build type`() {
    val actual = findGroup("build")
    val expected = BUILD

    assertEquals(expected, actual)
  }

  @Test
  fun `no group exists for foo_txt`() {
    val actual = findGroup("foo.txt")
    val expected = null

    assertEquals(expected, actual)
  }

  @Test
  fun `no group exists for _gitignore`() {
    val actual = findGroup(".gitignore")
    val expected = null

    assertEquals(expected, actual)
  }
}