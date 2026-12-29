package org.jetbrains.plugins.textmate

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.textmate.api.TextMateBundleProvider
import org.jetbrains.plugins.textmate.bundles.TextMateFileNameMatcher
import org.jetbrains.plugins.textmate.language.syntax.lexer.TextMateScope
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The built-in bundles register from `lib/bundles/index.txt`. A bundle loads on the first request of one of its grammars.
 */
@TestApplication
class TextMateLazyBundleLoadingTest {
  @TestDisposable
  lateinit var testRootDisposable: Disposable

  private val service: TextMateServiceImpl
    get() = TextMateService.getInstance() as TextMateServiceImpl

  @BeforeEach
  fun setUp() {
    reloadEnabledBundles()
  }

  @Test
  fun testMappingComesFromTheIndexWithoutALoad() {
    assertEquals("source.kotlin", service.fileNameMatcherToScopeNameMapping[TextMateFileNameMatcher.Extension("kt")].toString())
    assertTrue(service.hasLanguageForFileName("Main.kt"))
    assertTrue(service.hasLanguageForFileName("Dockerfile"))
    assertFalse(service.hasLanguageForFileName("Main.unknown-extension"))
    assertThat(service.loadedBundleNames()).isEmpty()
  }

  @Test
  fun testVimConfigurationFilesHaveTheVimLanguage() {
    val fileNames = listOf("plugin.vim", ".vimrc", "_vimrc", "vimrc", ".gvimrc", ".nvimrc", ".ideavimrc")
    assertThat(fileNames).allMatch { service.hasLanguageForFileName(it) }
    assertThat(fileNames.map { service.getLanguageDescriptorByFileName(it)?.rootScopeName.toString() }).containsOnly("source.viml")
  }

  @Test
  fun testBundleLoadsOnTheFirstDescriptorRequest() {
    val descriptor = service.getLanguageDescriptorByFileName("Main.kt")
    assertNotNull(descriptor)
    assertEquals("source.kotlin", descriptor!!.rootScopeName.toString())
    assertEquals(setOf("kotlin"), service.loadedBundleNames())

    assertNotNull(service.getLanguageDescriptorByExtension("bat"))
    assertEquals(setOf("kotlin", "bat"), service.loadedBundleNames())
  }

  @Test
  fun testIncludedBundlesLoadWithTheRequestedOne() {
    val descriptor = service.getLanguageDescriptorByFileName("page.html")
    assertNotNull(descriptor)
    assertEquals("text.html.derivative", descriptor!!.rootScopeName.toString())
    // the HTML grammar includes source.css and source.js
    assertEquals(setOf("html", "css", "javascript"), service.loadedBundleNames())
  }

  @Test
  fun testPreferencesOfALoadedBundleAreAvailable() {
    assertNotNull(service.getLanguageDescriptorByFileName("Main.kt"))
    assertThat(service.preferenceRegistry.getPreferences(TextMateScope("source.kotlin", null))).isNotEmpty()
  }

  @Test
  fun testProviderWithDeclaredExtensionsLoadsOnTheFirstRequest() {
    val provider = object : TextMateBundleProvider {
      override fun getBundles(): List<TextMateBundleProvider.PluginBundle> {
        return listOf(TextMateBundleProvider.PluginBundle("turtle", Path.of(TestUtilMultiplatform.getBundleDirectoryPath(TestUtil.TURTLE))))
      }

      override fun getExtensions(): Set<String> = setOf("TTL")
    }
    Disposer.register(testRootDisposable) {
      reloadEnabledBundles()
    }
    ExtensionTestUtil.maskExtensions(TextMateBundleProvider.EP_NAME, listOf(provider), testRootDisposable)
    reloadEnabledBundles()

    assertTrue(service.hasLanguageForFileName("graph.ttl"))
    assertTrue(service.hasLanguageForFileName("GRAPH.TTL"))
    assertNull(service.fileNameMatcherToScopeNameMapping[TextMateFileNameMatcher.Extension("ttl")])
    assertThat(service.loadedBundleNames()).isEmpty()

    val descriptor = service.getLanguageDescriptorByFileName("graph.ttl")
    assertNotNull(descriptor)
    assertEquals("source.turtle", descriptor!!.rootScopeName.toString())
    assertEquals(setOf("turtle"), service.loadedBundleNames())
    assertEquals("source.turtle", service.fileNameMatcherToScopeNameMapping[TextMateFileNameMatcher.Extension("ttl")].toString())
    assertNotNull(service.getLanguageDescriptorByExtension("TTL"))
  }

  private fun reloadEnabledBundles() {
    service.reloadEnabledBundles()
    timeoutRunBlocking {
      withContext(Dispatchers.EDT) {
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      }
    }
  }
}
