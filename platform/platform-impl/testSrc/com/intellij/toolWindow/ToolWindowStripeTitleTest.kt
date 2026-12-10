// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.toolWindow

import com.intellij.DynamicBundle
import com.intellij.openapi.Disposable
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowEP
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.DefaultBundleService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.ResourceBundle
import java.util.concurrent.atomic.AtomicInteger

private const val TOOL_WINDOW_ID = "StripeTitleTestToolWindow"
private const val BUNDLE_NAME = "messages.StripeTitleTestBundle"
private const val BUNDLE_RESOURCE = "messages/StripeTitleTestBundle.properties"
private const val TITLE = "Stripe Title"

/**
 * The stripe title supplier of a tool window extension, see [getStripeTitleSupplier].
 * A test plugin serves its bundle from memory and counts the reads of the bundle file.
 */
@TestApplication
internal class ToolWindowStripeTitleTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project: Project get() = projectFixture.get()

  @TestDisposable
  private lateinit var disposable: Disposable

  private val loader = BundleReadCountingClassLoader()

  @Test
  fun `the supplier keeps the title after the caches drop the bundle`() {
    val supplier = getStripeTitleSupplier(TOOL_WINDOW_ID, project, testPluginDescriptor(loader))!!
    assertThat(supplier.get()).isEqualTo(TITLE)

    dropCachedBundles()

    assertThat(supplier.get()).isEqualTo(TITLE)
    assertThat(loader.bundleReads.get()).isEqualTo(1)
  }

  @Test
  fun `the supplier reads the bundle in the mode of the default bundle`() {
    val supplier = getStripeTitleSupplier(TOOL_WINDOW_ID, project, testPluginDescriptor(loader))!!
    supplier.get()
    dropCachedBundles()

    val defaultTitle = DefaultBundleService.getInstance().compute { supplier.get() }

    assertThat(defaultTitle).isEqualTo(TITLE)
    assertThat(loader.bundleReads.get()).isEqualTo(2)
  }

  @Test
  fun `the computation of the registration tasks reads the stripe title`(): Unit = timeoutRunBlocking {
    val pluginDescriptor = testPluginDescriptor(loader)
    val bean = ToolWindowEP().apply {
      this.pluginDescriptor = pluginDescriptor
      id = TOOL_WINDOW_ID
      anchor = ToolWindowAnchor.LEFT.toString()
      factoryClass = StripeTitleTestToolWindowFactory::class.java.name
    }
    ToolWindowEP.EP_NAME.point.registerExtension(bean, pluginDescriptor, disposable)

    val task = computeToolWindowBeans(project) { it == TOOL_WINDOW_ID }.single()
    assertThat(loader.bundleReads.get()).isEqualTo(1)
    dropCachedBundles()

    assertThat(task.stripeTitle!!.get()).isEqualTo(TITLE)
    assertThat(loader.bundleReads.get()).isEqualTo(1)
  }

  /**
   * Gives the state after a GC clears the soft references of both bundle caches.
   */
  private fun dropCachedBundles() {
    DynamicBundle.clearCache()
    ResourceBundle.clearCache(loader)
  }
}

private fun testPluginDescriptor(loader: ClassLoader): PluginDescriptor {
  return object : PluginDescriptor by DefaultPluginDescriptor(PluginId.getId("stripe.title.test"), loader) {
    override fun getResourceBundleBaseName(): String = BUNDLE_NAME
  }
}

/**
 * Serves the test bundle and counts its reads. The parent loader gives every other resource and each class.
 */
private class BundleReadCountingClassLoader : ClassLoader(ToolWindowStripeTitleTest::class.java.classLoader) {
  val bundleReads = AtomicInteger()

  override fun getResourceAsStream(name: String): InputStream? {
    if (name != BUNDLE_RESOURCE) {
      return super.getResourceAsStream(name)
    }
    bundleReads.incrementAndGet()
    return ByteArrayInputStream("toolwindow.stripe.$TOOL_WINDOW_ID=$TITLE".toByteArray())
  }
}

internal class StripeTitleTestToolWindowFactory : ToolWindowFactory {
  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
  }
}
