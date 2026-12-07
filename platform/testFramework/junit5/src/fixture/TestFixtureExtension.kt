// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.junit5.fixture

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.platform.eel.EelApi
import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.TestLoggerFactory
import com.intellij.testFramework.common.captureThreadDumps
import com.intellij.util.DebugAttachDetectorArgs
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.AfterAllCallback
import org.junit.jupiter.api.extension.AfterEachCallback
import org.junit.jupiter.api.extension.BeforeAllCallback
import org.junit.jupiter.api.extension.BeforeEachCallback
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.extension.InvocationInterceptor
import org.junit.jupiter.api.extension.ReflectiveInvocationContext
import org.junit.platform.commons.support.HierarchyTraversalMode
import org.junit.platform.commons.support.ReflectionSupport
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.ServiceLoader
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Predicate
import kotlin.jvm.optionals.getOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@TestOnly
internal class TestFixtureExtension : BeforeAllCallback,
                                      BeforeEachCallback,
                                      AfterEachCallback,
                                      AfterAllCallback,
                                      InvocationInterceptor {
  private companion object {
    /**
     * The system property with the limit of one fixture teardown, in seconds. A teardown that hangs fails the test
     * after this limit, so the run continues with the next test.
     */
    const val FIXTURE_TEARDOWN_TIMEOUT_PROPERTY: String = "intellij.test.fixture.teardown.timeout.seconds"
    val DEFAULT_FIXTURE_TEARDOWN_TIMEOUT: Duration = 3.minutes

    val eelProviders: List<EelForFixturesProvider> by lazy {
      ServiceLoader.load(EelForFixturesProvider::class.java).toList()
    }
  }

  override fun beforeAll(context: ExtensionContext) {
    for (provider in eelProviders) {
      provider.beforeAll(context)
    }
    before(context, static = true)
    if (context.isPerClassLifecycle) {
      // The instance already exists here: ClassBasedTestDescriptor.before() creates it before invoking
      // BeforeAllCallbacks, so an Eel supplied through the constructor is available.
      before(context, static = false, eelApi = context.findConstructorEel())
    }
  }

  override fun beforeEach(context: ExtensionContext) {
    if (context.isPerClassLifecycle) {
      return
    }
    val ctorEel = context.findConstructorEel()
    if (ctorEel != null) {
      // Parametrized class: the Eel is already known, so initialize here rather than during interception.
      before(context, static = false, eelApi = ctorEel)
      return
    }
    // Parametrized test method: postpone fixture initialization till interception, we need the invocation context.
    if (!context.isEelParameterizedMethod()) {
      before(context, static = false)
    }
  }

  override fun <T : Any> interceptTestClassConstructor(
    invocation: InvocationInterceptor.Invocation<T>,
    invocationContext: ReflectiveInvocationContext<Constructor<T>>,
    extensionContext: ExtensionContext,
  ): T {
    val chained = eelProviders.asReversed().fold(invocation) { next, provider ->
      InvocationInterceptor.Invocation {
        provider.interceptTestClassConstructor(next, invocationContext, extensionContext)
      }
    }
    return chained.proceed()
  }

  override fun interceptTestTemplateMethod(
    invocation: InvocationInterceptor.Invocation<Void?>,
    invocationContext: ReflectiveInvocationContext<Method>,
    extensionContext: ExtensionContext,
  ) {
    val fixtureInvocation = InvocationInterceptor.Invocation<Void?> {
      // Do not initialize again when beforeEach already did it for a parametrized class: the fixtures would be handed
      // back without attaching to this scope, so it would stay empty and merely shadow the real one in the store chain.
      if (extensionContext.isEelParameterizedMethod() && extensionContext.findConstructorEel() == null) {
        before(extensionContext, static = false, eelApi = extensionContext.findMethodEel())
      }
      invocation.proceed()
    }
    val chained = eelProviders.asReversed().fold(fixtureInvocation) { next, provider ->
      InvocationInterceptor.Invocation {
        provider.interceptTestTemplateMethod(next, invocationContext, extensionContext)
        null
      }
    }
    chained.proceed()
  }

  private fun collectTestInstances(context: ExtensionContext): Map<Class<*>, Any> =
    context.allInstances.associateBy { it.javaClass }

  private fun ExtensionContext.findConstructorEel(): EelApi? =
    eelProviders.firstNotNullOfOrNull { it.getConstructorEel(this) }

  private fun ExtensionContext.isEelParameterizedMethod(): Boolean =
    eelProviders.any { it.isEelParameterizedMethod(this) }

  private fun ExtensionContext.findMethodEel(): EelApi? =
    eelProviders.firstNotNullOfOrNull { it.getMethodEel(this) }

  private val ExtensionContext.isPerClassLifecycle: Boolean
    get() = when (testInstanceLifecycle.getOrNull()) {
      TestInstance.Lifecycle.PER_CLASS -> true
      TestInstance.Lifecycle.PER_METHOD, null -> false
    }

  private val ExtensionContext.allInstances get() = testInstances.getOrNull()?.allInstances.orEmpty()

  private fun before(context: ExtensionContext, static: Boolean, eelApi: EelApi? = null) {
    val testClass: Class<*> = context.testClass.getOrNull() ?: return
    if (static && !context.enclosingTestClasses.isEmpty()) {
      // There can't be static fixtures in nested classes
      return
    }

    TestLoggerFactory.fixtureInitialization<Exception>(static, context.displayName) {
      // The failure belongs to the test or the class that owns the fixture, so `after` of the same context reports it.
      // A rethrow here would also hand it to the uncaught exception handler of the run, which the next test drains:
      // the failed teardown of a class fixture then also failed the first test of the next class.
      val failure = FixtureFailure()
      val exceptionHandler = CoroutineExceptionHandler { _, exception -> failure.record(exception) }

      @OptIn(DelicateCoroutinesApi::class)
      val testScope = GlobalScope.childScope(context.displayName + "[" + context.uniqueId + "]", exceptionHandler)
      val store = context.getStore(ExtensionContext.Namespace.GLOBAL)
      store.put("TestFixtureExtension_$static", testScope)
      store.put("TestFixtureExtension_failure_$static", failure)
      val pendingFixtures = ArrayList<Deferred<*>>()

      val classToTestInstance = collectTestInstances(context)
      // start with the outermost one, in case the inner ones depend on them
      val classes = context.enclosingTestClasses + listOf(testClass)
      for (clazz in classes) {
        val testInstance = classToTestInstance[clazz]
        val fieldsForDeclaringClass = ReflectionSupport.findFields(clazz, Predicate { field ->
          TestFixture::class.java.isAssignableFrom(field.type) && Modifier.isStatic(field.modifiers) == static
        }, HierarchyTraversalMode.TOP_DOWN)

        for (field in fieldsForDeclaringClass) {
          field.isAccessible = true
          val fixture = field.get(testInstance) as TestFixtureImpl<*>
          pendingFixtures.add(fixture.init(testScope, TestContextImpl(context, eelApi)))
        }
      }

      awaitFixtureInitialization(testScope, pendingFixtures)
    }
  }

  override fun afterEach(context: ExtensionContext) {
    var failure: Throwable? = null
    try {
      if (!context.isPerClassLifecycle) {
        failure = after(context, static = false)
      }
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      failure = e
    }
    finally {
      failure = closeEelProviders(failure) { it.afterEach(context) }
    }
    failure?.let { throw it }
  }

  override fun afterAll(context: ExtensionContext) {
    var failure: Throwable? = null
    try {
      if (context.isPerClassLifecycle) {
        failure = after(context, static = false)
      }
      val staticFailure = after(context, static = true)
      if (failure == null) {
        failure = staticFailure
      }
      else if (staticFailure != null) {
        failure.addSuppressed(staticFailure)
      }
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      if (failure == null) {
        failure = e
      }
      else {
        failure.addSuppressed(e)
      }
    }
    finally {
      failure = closeEelProviders(failure) { it.afterAll(context) }
    }
    failure?.let { throw it }
  }

  private fun closeEelProviders(
    initialFailure: Throwable?,
    closeAction: (EelForFixturesProvider) -> Unit,
  ): Throwable? {
    var failure = initialFailure
    for (provider in eelProviders.asReversed()) {
      try {
        closeAction(provider)
      }
      catch (closeError: Throwable) {
        rethrowControlFlowException(closeError)
        if (failure == null) {
          failure = closeError
        }
        else {
          failure.addSuppressed(closeError)
        }
      }
    }
    return failure
  }

  /** Tears down the fixtures of [context] and answers the failure of a fixture, which fails the test or the class. */
  private fun after(context: ExtensionContext, static: Boolean): Throwable? {
    if (static && !context.enclosingTestClasses.isEmpty()) {
      // There can't be static fixtures in nested classes
      return null
    }

    TestLoggerFactory.onFixturesDisposeStart(static)

    // `remove` is local to this context's store, whereas `get` walks up the parent stores. Using it enforces that
    // `before` and `after` always run on the very same context: a scope stored on a container context can no longer
    // be cancelled from a test context, nor the other way round.
    val store = context.getStore(ExtensionContext.Namespace.GLOBAL)
    val testScope = store.remove("TestFixtureExtension_$static") ?: return null
    val failure = (store.remove("TestFixtureExtension_failure_$static") as FixtureFailure?)
    val job = (testScope as CoroutineScope).coroutineContext.job
    val teardownTimeout = teardownTimeout()
    val joined = runBlocking {
      job.cancel()
      withTimeoutOrNull(teardownTimeout) { job.join() } != null
    }
    if (!joined) {
      val timeoutError = AssertionError("The fixtures did not finish their teardown in $teardownTimeout")
      captureThreadDumps("fixtureTeardown", timeoutError)
      failure?.first?.let(timeoutError::addSuppressed)
      return timeoutError
    }
    return failure?.first
  }

  /** The limit of one fixture teardown. A debugger session has no limit, because a breakpoint can stop the teardown. */
  private fun teardownTimeout(): Duration = when {
    DebugAttachDetectorArgs.isAttached() -> Duration.INFINITE
    else -> Integer.getInteger(FIXTURE_TEARDOWN_TIMEOUT_PROPERTY)?.seconds ?: DEFAULT_FIXTURE_TEARDOWN_TIMEOUT
  }
}

private fun awaitFixtureInitialization(cleanupScope: CoroutineScope, pendingFixtures: List<Deferred<*>>) {
  runBlocking {
    try {
      pendingFixtures.awaitAll()
    }
    catch (e: Throwable) {
      try {
        cleanupScope.coroutineContext.job.cancelAndJoin()
      }
      catch (exceptionDuringCleanup: Throwable) {
        e.addSuppressed(Throwable("Exception during cleanup of test fixture", exceptionDuringCleanup))
      }
      throw e
    }
  }
}

/**
 * The first failure of the fixtures of one context. A later failure is a suppressed exception of the first one, so the
 * report of the test or the class keeps all of them.
 */
private class FixtureFailure {
  private val recorded = AtomicReference<Throwable?>()

  val first: Throwable?
    get() = recorded.get()

  fun record(exception: Throwable) {
    if (!recorded.compareAndSet(null, exception)) {
      val first = recorded.get()
      if (first !== exception) {
        first?.addSuppressed(exception)
      }
    }
  }
}
