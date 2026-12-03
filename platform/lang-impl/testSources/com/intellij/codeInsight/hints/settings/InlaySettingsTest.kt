// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.codeInsight.hints.settings

import com.intellij.codeInsight.hints.InlayHintsProviderExtension
import com.intellij.codeInsight.hints.InlayHintsProviderExtensionBean
import com.intellij.codeInsight.hints.InlayHintsSettings
import com.intellij.codeInsight.hints.SettingsKey
import com.intellij.lang.Language
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.text.StringUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.containers.MultiMap
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class InlaySettingsTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project get() = projectFixture.get()

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  @Test
  fun testSettingsPersisted() {
    val settings = InlayHintsSettings()
    val language = object: Language("foobar1") {}
    data class ToPersist(var x: String, var y: Int) {
      @Suppress("unused")
      constructor() : this("", 0)
    }
    val key = SettingsKey<ToPersist>("foo")
    val saved = ToPersist("test", 42)
    settings.storeSettings(key, language, saved)
    settings.changeHintTypeStatus(key, language, false)
    settings.saveLastViewedProviderId("foo")
    val state = settings.state

    val newSettings = InlayHintsSettings()
    newSettings.loadState(state)
    val loaded = newSettings.findSettings(key, language) { ToPersist("asdasd", 23) }
    assertEquals(saved, loaded)
    assertFalse(newSettings.hintsEnabled(key, language))
    assertEquals("foo", newSettings.getLastViewedProviderId())
  }

  @Test
  fun testLastProviderKey() {
    val settings = InlayHintsSettings()
    assertEquals(null, settings.getLastViewedProviderId())
    settings.saveLastViewedProviderId("k1")
    assertEquals("k1", settings.getLastViewedProviderId())
    settings.saveLastViewedProviderId("k2")
    assertEquals("k2", settings.getLastViewedProviderId())
  }

  @Test
  fun testGlobalSwitch() {
    val settings = InlayHintsSettings()
    val language = Language.ANY
    assertTrue(settings.hintsEnabled(language)) // hints enabled by default
    settings.setEnabledGlobally(false)
    assertTrue(settings.hintsEnabled(language))
    assertFalse(settings.hintsShouldBeShown(language))
  }

  @Test
  fun testLanguageSwitch() {
    val settings = InlayHintsSettings()
    val language = Language.ANY
    val key = SettingsKey<Any>("foo")
    assertTrue(settings.hintsEnabled(key, language))
    assertTrue(settings.hintsShouldBeShown(key, language))
    settings.setHintsEnabledForLanguage(language, false)
    assertTrue(settings.hintsEnabled(key, language))
    assertFalse(settings.hintsShouldBeShown(key, language))
  }

  @Test
  fun testAllProviders() {
    val all = Language.getRegisteredLanguages().flatMap { lang: Language ->
      InlaySettingsProvider.EP.getExtensions().flatMap {
        it.createModels(project, lang).map { model -> Pair(model, lang) }
      }
    }

    val names = all.map { it.first.name }.toSortedSet().sortedByDescending { all.count { pair -> pair.first.name == it } }
    for (name in names) {
      val models = all.filter { pair -> pair.first.name == name }
      val s = "$name ${models.size} languages" + " (" + StringUtil.join(models.map { it.second.displayName }, ", ") + ")"
      println(s)
      val options = MultiMap<String, Language>()
      for (model in models.filter { it.first.cases.isNotEmpty() }) {
        options.putValue(StringUtil.join(model.first.cases.map { it.name }, ", "), model.second)
      }
      for (opt in options.keySet()) {
        val languages = StringUtil.join(options[opt].map { language -> language.displayName }, ", ")
        println("     Options for ${options[opt].size} languages ($languages): $opt")
      }
    }
  }

  @Test
  fun testFindSettingsGetsValueFromCache() {
    val hintsSettings = InlayHintsSettings()
    val key = SettingsKey<Int>("foo")
    val settings = hintsSettings.findSettings(key, Language.ANY, createSettings = { 10 })
    assertEquals(10, settings)

    val settingsRepeated = hintsSettings.findSettings(key, Language.ANY, createSettings = { 5 }) // uses not the lambda, but cached
    assertEquals(10, settingsRepeated)
  }

  @Test
  fun testForgetCachedSettings() {
    val settings = InlayHintsSettings()
    val language = object : Language("foobar2") {}
    data class ToPersist(var x: String, var y: Int) {
      @Suppress("unused")
      constructor() : this("", 0)
    }
    val key = SettingsKey<ToPersist>("foo")
    val saved = ToPersist("test", 42)
    settings.storeSettings(key, language, saved)
    assertSame(saved, settings.findSettings(key, language) { ToPersist("asdasd", 23) })

    settings.forgetCachedSettings()

    val restored = settings.findSettings(key, language) { ToPersist("asdasd", 23) }
    assertNotSame(saved, restored)
    assertEquals(saved, restored)
  }

  @Test
  fun testDisabledByDefault() {
    val hintsSettings = InlayHintsSettings()
    val key = SettingsKey<Int>("foo")
    val inlayProviderName = InlayHintsProviderExtension.inlayProviderName
    val bean = InlayHintsProviderExtensionBean()
    bean.isEnabledByDefault = false
    bean.settingsKeyId = "foo"
    bean.language = Language.ANY.id
    inlayProviderName.point.registerExtension(bean, testRootDisposable)


    assertFalse(hintsSettings.hintsEnabled(key, Language.ANY), "Disabled by default hints must be disabled")

    hintsSettings.changeHintTypeStatus(key, Language.ANY, true)

    assertTrue(hintsSettings.hintsEnabled(key, Language.ANY), "After enabling even disabled hints must be enabled")
  }
}