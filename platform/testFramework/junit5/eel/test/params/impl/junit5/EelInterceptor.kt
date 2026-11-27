// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.testFramework.junit5.eel.params.impl.junit5

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.platform.core.nio.fs.MultiRoutingFileSystemProvider
import com.intellij.platform.eel.EelApi
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.platform.testFramework.junit5.eel.params.api.EelSource
import com.intellij.platform.testFramework.junit5.eel.params.api.TestApplicationWithEel
import com.intellij.platform.testFramework.junit5.eel.params.impl.providers.getIjentTestProviders
import com.intellij.platform.testFramework.junit5.eel.params.spi.EelIjentTestProvider
import com.intellij.testFramework.junit5.fixture.EelForFixturesProvider
import com.intellij.testFramework.junit5.impl.TypedStoreKey
import com.intellij.testFramework.junit5.impl.TypedStoreKey.Companion.computeIfAbsent
import com.intellij.testFramework.junit5.impl.TypedStoreKey.Companion.get
import com.intellij.testFramework.junit5.impl.TypedStoreKey.Companion.remove
import com.intellij.testFramework.junit5.impl.TypedStoreKey.Companion.set
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.extension.InvocationInterceptor
import org.junit.jupiter.api.extension.ReflectiveInvocationContext
import org.junit.platform.commons.util.AnnotationUtils.findAnnotation
import org.junit.platform.commons.util.AnnotationUtils.isAnnotated
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.jvm.optionals.getOrNull

@TestOnly
internal class EelInterceptor : EelForFixturesProvider {
  private companion object {
    const val PROVIDER_PROP_NAME = "java.nio.file.spi.DefaultFileSystemProvider"

    /** Manager created for a test template method on the method's own [ExtensionContext]. */
    private val KEY_FOR_MANAGER: TypedStoreKey<EelsManager> = TypedStoreKey.createKey()

    /**
     * Managers created while test class instances were being constructed (`@ParameterizedClass` or `PER_CLASS`).
     *
     * At construction time JUnit gives the class [ExtensionContext], whereas [afterEach] receives the child method
     * context. Keying by the constructed instance lets [getConstructorEel] supply the [EelApi] to fixtures and lets
     * [afterEach] (for `PER_METHOD`) and [afterAll] (for `PER_CLASS`) close the manager before `ThreadLeakTrackerExtension`.
     */
    private val KEY_FOR_CTOR_MANAGERS: TypedStoreKey<CtorManagers> = TypedStoreKey.createKey()
  }

  override fun beforeAll(context: ExtensionContext) {
    val annotation = context.findTestApplicationWithEel() ?: return
    context.computeIfAbsent(KEY_FOR_CTOR_MANAGERS) { CtorManagers() }
    //    -Djava.nio.file.spi.DefaultFileSystemProvider=com.intellij.platform.core.nio.fs.MultiRoutingFileSystemProvider
    val name = MultiRoutingFileSystemProvider::class.qualifiedName!!
    assert(System.getProperty(PROVIDER_PROP_NAME) == name) {
      "Please add `-D$PROVIDER_PROP_NAME=$name` as VMOption as eel needs custom nio provider"
    }
    if (OS.current() !in annotation.osesMayNotHaveRemoteEels) {
      assert(getIjentTestProviders().isNotEmpty()) {
        """
          No remote (ijent-based) eel implementation was found on class-path. 
          You have 2 options:
          1. Add your OS to ${TestApplicationWithEel::osesMayNotHaveRemoteEels} and stick with the local eel only (not recommended).
          2. Make sure at least one ${EelIjentTestProvider::class} exists on the class-path.
        """.trimIndent()
      }
    }
  }

  override fun <T : Any> interceptTestClassConstructor(
    invocation: InvocationInterceptor.Invocation<T>,
    invocationContext: ReflectiveInvocationContext<Constructor<T>>,
    extensionContext: ExtensionContext,
  ): T {
    if (extensionContext.findTestApplicationWithEel() == null) {
      return invocation.proceed()
    }
    val eelManager = EelsManager.create(invocationContext, extensionContext)
    val instance = try {
      invocation.proceed()
    }
    catch (e: Throwable) {
      if (eelManager != null) {
        try {
          eelManager.close()
        }
        catch (closeError: Throwable) {
          rethrowControlFlowException(closeError)
          e.addSuppressed(closeError)
        }
      }
      rethrowControlFlowException(e)
      throw e
    }
    if (eelManager != null) {
      val perClass = when (extensionContext.testInstanceLifecycle.getOrNull()) {
        TestInstance.Lifecycle.PER_CLASS -> true
        TestInstance.Lifecycle.PER_METHOD, null -> false
      }
      val managers = extensionContext[KEY_FOR_CTOR_MANAGERS]
                     ?: extensionContext.computeIfAbsent(KEY_FOR_CTOR_MANAGERS) { CtorManagers() }
      managers.put(instance, eelManager, perClass)
    }
    return instance
  }

  override fun getConstructorEel(context: ExtensionContext): EelApi? {
    if (context.findTestApplicationWithEel() == null) return null
    val instances = context.testInstances.getOrNull()?.allInstances.orEmpty()
    return context[KEY_FOR_CTOR_MANAGERS]?.findEel(instances)
  }

  override fun isEelParameterizedMethod(context: ExtensionContext): Boolean {
    if (context.findTestApplicationWithEel() == null) return false
    val testMethod = context.testMethod.getOrNull() ?: return false
    return isAnnotated(testMethod, EelSource::class.java) ||
           testMethod.parameters.any {
             isAnnotated(it, EelSource::class.java) || EelHolder::class.java.isAssignableFrom(it.type)
           }
  }

  override fun interceptTestTemplateMethod(
    invocation: InvocationInterceptor.Invocation<Void?>,
    invocationContext: ReflectiveInvocationContext<Method>,
    extensionContext: ExtensionContext,
  ) {
    if (extensionContext.findTestApplicationWithEel() == null) {
      invocation.proceed()
      return
    }
    createMethodEelManager(invocationContext, extensionContext)
    invocation.proceed()
  }

  override fun getMethodEel(context: ExtensionContext): EelApi? {
    if (context.findTestApplicationWithEel() == null) return null
    return context[KEY_FOR_MANAGER]?.primaryEel
  }

  override fun afterEach(context: ExtensionContext) {
    if (context.findTestApplicationWithEel() == null) return
    context.remove(KEY_FOR_MANAGER)?.close()
    val instances = context.testInstances.getOrNull()?.allInstances.orEmpty()
    context[KEY_FOR_CTOR_MANAGERS]?.closePerMethod(instances)
  }

  override fun afterAll(context: ExtensionContext) {
    if (context.findTestApplicationWithEel() == null) return
    context.testInstance.getOrNull()?.let { instance ->
      context[KEY_FOR_CTOR_MANAGERS]?.closeInstance(instance)
    }
    context.remove(KEY_FOR_CTOR_MANAGERS)?.close()
  }

  private fun createMethodEelManager(
    invocationContext: ReflectiveInvocationContext<*>,
    extensionContext: ExtensionContext,
  ) {
    extensionContext.remove(KEY_FOR_MANAGER)?.close()
    val eelManager = EelsManager.create(invocationContext, extensionContext) ?: return
    extensionContext[KEY_FOR_MANAGER] = eelManager
  }
}

internal fun ExtensionContext.findTestApplicationWithEel(): TestApplicationWithEel? {
  val currentClass = testClass.getOrNull() ?: return null
  findAnnotation(currentClass, TestApplicationWithEel::class.java).getOrNull()?.let { return it }
  for (enclosing in enclosingTestClasses) {
    findAnnotation(enclosing, TestApplicationWithEel::class.java).getOrNull()?.let { return it }
  }
  return null
}

private class CtorManagers : AutoCloseable {
  private class Entry(val manager: EelsManager, val perClass: Boolean)

  private val byInstance: MutableMap<Any, Entry> = Collections.synchronizedMap(IdentityHashMap())

  fun put(instance: Any, manager: EelsManager, perClass: Boolean) {
    byInstance.put(instance, Entry(manager, perClass))?.manager?.close()
  }

  fun findEel(instances: List<Any>): EelApi? =
    synchronized(byInstance) {
      instances.asReversed().firstNotNullOfOrNull { instance -> byInstance[instance]?.manager?.primaryEel }
    }

  fun closePerMethod(instances: List<Any>) {
    val toClose = synchronized(byInstance) {
      instances.mapNotNull { instance ->
        val entry = byInstance[instance]
        if (entry != null && !entry.perClass) byInstance.remove(instance)?.manager else null
      }
    }
    for (manager in toClose) {
      manager.close()
    }
  }

  fun closeInstance(instance: Any) {
    byInstance.remove(instance)?.manager?.close()
  }

  override fun close() {
    val remaining = synchronized(byInstance) {
      byInstance.values.map { it.manager }.also { byInstance.clear() }
    }
    for (manager in remaining) {
      manager.close()
    }
  }
}
