// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.testFramework.junit5.eel.params.impl.junit5

import com.intellij.execution.target.EelTargetEnvironmentRequest
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.platform.eel.EelApi
import com.intellij.platform.ijent.ParentOfIjentScopes
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolderImpl
import com.intellij.platform.testFramework.junit5.eel.params.api.LocalEelHolder
import com.intellij.platform.testFramework.junit5.eel.params.api.TestApplicationWithEel
import com.intellij.platform.testFramework.junit5.eel.params.spi.EelIjentTestProvider.StartResult.Skipped
import com.intellij.platform.testFramework.junit5.eel.params.spi.EelIjentTestProvider.StartResult.Started
import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.junit5.eel.EelFixtureFilter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.extension.ReflectiveInvocationContext
import org.opentest4j.TestAbortedException
import java.io.Closeable

/**
 * Call [create] to get manager that looks for [EelHolder] in invocation context and "activate" it.
 * [close] is used to destroy it.
 */
internal class EelsManager private constructor(private val eelHolders: List<EelHolder>, extensionContext: ExtensionContext) :
  java.lang.AutoCloseable {
  // Autocloseable things might be closed by JUnit, hence need not be closed two times
  private var closed = false
  private val closeAfterTest: MutableList<Closeable> = mutableListOf()
  private val scope: ParentOfIjentScopes = ParentOfIjentScopes(
    ApplicationManager.getApplication().service<EelTestService>().scope.childScope("Eel test child scope")
  )

  val primaryEel: EelApi
    get() = eelHolders.first().eel

  companion object {
    fun create(invocationContext: ReflectiveInvocationContext<*>, extensionContext: ExtensionContext): EelsManager? {
      val eelHolders = invocationContext.eelHolderArgs
      if (eelHolders.isEmpty()) return null
      return EelsManager(eelHolders, extensionContext)
    }
  }

  private val useLegacyTargets = extensionContext.annotation.useLegacyTargets

  init {
    val testContext = extensionContext.parent.get()
    testContext.getStore(ExtensionContext.Namespace.GLOBAL).put("remoteEelCallback", object : AutoCloseable {
      override fun close() {
        if (testContext.store.get(REMOTE_EEL_EXECUTED) == null && extensionContext.atLeastOneRemoteEelRequired) {

          val advice = buildString {
            @Suppress("OPT_IN_USAGE")
            if (com.intellij.util.system.OS.CURRENT == com.intellij.util.system.OS.Windows) {
              append("Install WSL2. ")
            }
            append("Install docker. ")
          }

          // If the filter is not default, it's deliberately requested to run tests only with specific Eels,
          // and it may turn out that no tests can run with the requested Eels.
          if (EelFixtureFilter.instance.isDefault) {
            error("""
              Although some remote (ijent) eel implementations were found on a class-path, all of them were skipped.
              That means, you've tested the local eel implementation only! 
              If that was your plan, configure ${TestApplicationWithEel::osesMayNotHaveRemoteEels} and stick with the local eel only (not recommended).
              But much better to do the following: $advice
              Testing something against local eel only is not recommended. 
            """.trimIndent())
          }
        }
      }
    })



    try {
      runBlocking {
        for (eelHolder in eelHolders) {
          when (eelHolder) {
            is EelHolderImpl<*> -> {
              val (eel, legacyTarget, closable) = eelHolder.startIjentProvider(scope)
              closable?.let {
                closeAfterTest.add(it)
              }
              eelHolder.eel = eel
              eelHolder.target = if (useLegacyTargets) legacyTarget() else EelTargetEnvironmentRequest.Configuration(eel)
              testContext.store.put(REMOTE_EEL_EXECUTED, true)
            }
            LocalEelHolder -> LocalEelHolder.checkEnabledByFixtureFilter()
          }
        }
      }
    }
    catch (t: Throwable) {
      scope.s.cancel()
      throw t
    }
  }

  override fun close() {
    if (closed) return
    closed = true
    runBlocking {
      for (arg in eelHolders) {
        when (arg) {
          is EelHolderImpl<*> -> {
            arg.eel.apply {
              close()
              waitUntilExit()
            }
          }
          LocalEelHolder -> Unit
        }
        for (closeable in closeAfterTest) {
          closeable.close()
        }
        scope.s.coroutineContext.job.cancelAndJoin()
        scope.s.cancel()
      }
    }
  }
}


@TestOnly
internal fun LocalEelHolder.checkEnabledByFixtureFilter() {
  val filter = EelFixtureFilter.instance
  if (!isEnabled(filter)) {
    throw TestAbortedException("$this is disabled by -Deel.test.fixtures: $filter")
  }
}

/**
 * Starts the environment of this holder. [EelFixtureFilter] has a higher priority than a mandatory annotation:
 * a disabled environment aborts the test and does not start.
 */
@TestOnly
internal suspend fun <T : Annotation> EelHolderImpl<T>.startIjentProvider(
  scope: ParentOfIjentScopes,
): Started {
  val filter = EelFixtureFilter.instance
  if (!isEnabled(filter)) {
    throw TestAbortedException("$this is disabled by -Deel.test.fixtures: $filter")
  }
  val provider = this.eelTestProvider
  when (val r = provider.start(scope, annotation)) {
    is Started -> {
      return r
    }
    is Skipped -> {
      val skippedReason = r.skippedReason
      if (annotation != null && provider.isMandatory(annotation)) {
        throw IllegalStateException(
          "Test is marked with mandatory annotation $annotation but $this is not available: $skippedReason")
      }
      else {
        throw TestAbortedException(skippedReason)
      }
    }
  }
}

internal val ReflectiveInvocationContext<*>.eelHolderArgs: List<EelHolder>
  get() =
    arguments.filterIsInstance<EelHolder>()

@Service
private class EelTestService(val scope: CoroutineScope)

internal val ExtensionContext.store: ExtensionContext.Store get() = getStore(ExtensionContext.Namespace.GLOBAL)
private const val REMOTE_EEL_EXECUTED = "REMOTE_EEL_EXECUTED"

private val ExtensionContext.atLeastOneRemoteEelRequired: Boolean get() = OS.current() !in annotation.osesMayNotHaveRemoteEels

private val ExtensionContext.annotation: TestApplicationWithEel
  get() = checkNotNull(findTestApplicationWithEel()) {
    "No @TestApplicationWithEel annotation found for $displayName"
  }
