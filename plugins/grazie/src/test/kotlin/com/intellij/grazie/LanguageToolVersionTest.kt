package com.intellij.grazie

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.languagetool.JLanguageTool

internal class LanguageToolVersionTest {
  @Test
  fun `test versions match`() {
    val versionForDownloads = GraziePlugin.LanguageTool.version
    val compileVersion = JLanguageTool.VERSION
    val message = """
    Hardcoded version for downloading language bundles should match the version plugin was compiled with.
    Verify that LanguageTool dependency in [intellij.grazie.core] and [intellij.grazie.tests] use the same correct version.
    [com.intellij.grazie.GraziePlugin.LanguageTool.version] should be set to the correct version as well.
    """.trimIndent()
    assertEquals(versionForDownloads, compileVersion, message)
  }
}
