// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.warmup

import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.actionSystem.EditorActionHandlerBean
import com.intellij.openapi.editor.actions.DeleteSelectionHandler
import com.intellij.openapi.editor.impl.EditorFactoryImpl
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.extensions.impl.ExtensionPointImpl
import com.intellij.openapi.wm.impl.ClassInitializationGraph
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

@TestApplication
internal class EditorWarmUpTest {
  @TestDisposable
  lateinit var testDisposable: Disposable

  private val classLoader = EditorFactoryImpl::class.java.classLoader

  @Test
  fun `every class of the editor list exists and is listed once`() {
    assertThat(EDITOR_CLASSES.initialize).isNotEmpty()
    assertThat(EDITOR_CLASSES.loadOnly).isNotEmpty()
    val all = EDITOR_CLASSES.initialize + EDITOR_CLASSES.loadOnly
    assertThat(all).doesNotHaveDuplicates()
    assertThat(all.filter { classLoader.getResource(internalName(it) + ".class") == null }).isEmpty()
  }

  /**
   * The warm-up and the EDT can initialize the same classes at the same time, for example for an editor text field.
   * Two threads that enter a cycle of the initialization graph at different classes wait for each other forever.
   */
  @Test
  fun `the classes that the warm-up initializes reach no initialization cycle and no load-only class`() {
    val graph = ClassInitializationGraph(classLoader)
    val roots = EDITOR_CLASSES.initialize.map(::internalName)
    val loadOnly = EDITOR_CLASSES.loadOnly.mapTo(HashSet(), ::internalName)

    assertThat(graph.findCycles(roots)).isEmpty()
    assertThat(graph.reachableFrom(roots).filter { it in loadOnly }).isEmpty()
  }

  /**
   * The first bean names a class that does not exist. The warm-up must still load the class of the second bean.
   */
  @Test
  fun `the warm-up loads the class of each editor action handler through the class loader of its plugin`(): Unit = timeoutRunBlocking {
    val pluginLoader = RecordingClassLoader(classLoader)
    val descriptor = DefaultPluginDescriptor(PluginId.getId("test.editor.action.handler"), pluginLoader)
    val handlerPoint = ExtensionPointName<EditorActionHandlerBean>("com.intellij.editorActionHandler").point
    val handlerClassName = DeleteSelectionHandler::class.java.name
    handlerPoint.registerExtension(handlerBean(MISSING_CLASS_NAME), descriptor, testDisposable)
    handlerPoint.registerExtension(handlerBean(handlerClassName), descriptor, testDisposable)

    warmUpEditorClasses(ExtensionPointName("com.intellij.editorFactoryListener"))

    assertThat(pluginLoader.requestedClassNames).contains(MISSING_CLASS_NAME, handlerClassName)
  }

  /**
   * A lookup customizer can read its settings when it is created. Without the warm-up, the first lookup creates it on the EDT.
   */
  @Test
  fun `the warm-up creates the lookup customizers`(): Unit = timeoutRunBlocking {
    val customizerPoint = ExtensionPointName<Any>("com.intellij.lookup.customizer").point as ExtensionPointImpl<Any>
    customizerPoint.dropInstances()

    warmUpEditorClasses(ExtensionPointName("com.intellij.editorFactoryListener"))

    assertThat(customizerPoint.sortedAdapters).isNotEmpty().allMatch { it.isInstanceCreated }
  }
}

private const val MISSING_CLASS_NAME = "com.intellij.openapi.editor.impl.warmup.MissingEditorActionHandler"

/** The bean names an action that does not exist, so that no editor action adds the handler to its chain. */
private fun handlerBean(handlerClassName: String): EditorActionHandlerBean {
  return EditorActionHandlerBean().apply {
    action = "EditorWarmUpTest.MissingAction"
    implementationClass = handlerClassName
  }
}

private class RecordingClassLoader(parent: ClassLoader) : ClassLoader(parent) {
  val requestedClassNames: MutableList<String> = CopyOnWriteArrayList()

  override fun loadClass(name: String, resolve: Boolean): Class<*> {
    requestedClassNames.add(name)
    return super.loadClass(name, resolve)
  }
}

private fun internalName(className: String): String = className.replace('.', '/')
