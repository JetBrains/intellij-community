// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.dev.leakDetection

import com.intellij.ide.IdeEventQueue
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.ComponentManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.ex.ProjectEx
import com.intellij.openapi.project.impl.ProjectImpl
import com.intellij.openapi.util.CheckedDisposable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.util.PairProcessor
import com.intellij.util.ReflectionUtil
import com.intellij.util.ref.DebugReflectionUtil
import com.jetbrains.JBR
import kotlinx.coroutines.delay
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import java.awt.KeyboardFocusManager
import java.util.IdentityHashMap
import java.util.concurrent.TimeUnit
import java.util.function.Predicate
import kotlin.time.Duration.Companion.milliseconds

private val LOG = logger<ProjectLeakDetector>()

// Mirrors the traversal bounds used by the test-framework LeakHunter.
private const val MAX_DEPTH = 1_000
private const val MAX_QUEUE_SIZE = 1_000_000

// The walk checks for cancellation once per this number of examined values.
private const val CANCELLATION_CHECK_INTERVAL = 4_096

// When the first pass finds something, wait this long and GC again before re-collecting, to drop transiently-retained objects.
private const val SETTLE_DELAY_MS = 1_000L

private const val EDITOR_STALE_THRESHOLD_KEY = "dev.leak.detection.editor.staleThresholdMs"
private const val DEFAULT_EDITOR_STALE_THRESHOLD_MS = 10_000

@ApiStatus.Internal
enum class LeakKind { PROJECT, EDITOR }

@ApiStatus.Internal
data class LeakInfo(
  val kind: LeakKind,
  val className: String,
  val identityHashCode: Int,
  val description: String,
  /** Creation trace if the platform recorded one (usually only populated in unit-test mode). */
  val creationTrace: String?,
  /** For editors: how long the editor has been retained after disposal. */
  val staleForMs: Long?,
  /** A strong-reference path from the leaked instance to a GC root. */
  val referencePath: List<ReferenceStep>,
  /** The Disposer parent chain of the first Disposable on [referencePath] that is in the Disposer tree, up to the root. */
  val disposerParentChain: List<ObjectRendering>? = null,
)

/** The class name and the object text. Idle detection leaves the text empty. */
@ApiStatus.Internal
data class ObjectRendering(
  val className: String,
  val text: String,
  /** True when the object is a [Disposable] that is disposed. The masked report shows it, because it hides [text]. */
  val isDisposedDisposable: Boolean = false,
)

/** A step of [LeakInfo.referencePath]: the field or the array index that refers to [target]. */
@ApiStatus.Internal
data class ReferenceStep(
  /** The field as `Class.field`, the array index as `[i]`, or ` (root)` for the GC root. */
  val field: String,
  val target: ObjectRendering,
  /** For the GC root: the description of the root. */
  val rootDescription: String? = null,
)

/**
 * Runtime detector for leaked (disposed-but-still-referenced) [com.intellij.openapi.project.Project] and
 * [com.intellij.openapi.editor.Editor] instances. A custom, production-callable variant of the test-only
 * `com.intellij.testFramework.LeakHunter`, built on the public [DebugReflectionUtil.walkObjects].
 *
 * ### Coverage limitations
 * Detection walks the strong-reference graph from a best-effort set of GC roots (see [buildRoots]), so it cannot
 * find leaks anchored only by references the JVM does not expose to reflection:
 * - **Thread stack-frame locals** — a project pinned solely by a local variable in a running background task or
 *   coroutine frame is invisible. Only thread objects and their thread-locals are reachable, not stack slots.
 * - **Native / JNI global references** — anything pinned from native code (AWT peers, native handles, etc.).
 *
 * [detect] is heavy (it walks the object graph and, by default, forces a full GC) and must be called off the EDT.
 */
@ApiStatus.Internal
class ProjectLeakDetector(
  /** Editors retained at least this long after disposal are reported. Defaults to the registry-configured value. */
  private val editorStaleThresholdMs: Long =
    Registry.intValue(EDITOR_STALE_THRESHOLD_KEY, DEFAULT_EDITOR_STALE_THRESHOLD_MS).toLong(),
  /** Set to false to skip object text and creation traces during idle detection. */
  private val includeValues: Boolean = true,
) {
  /**
   * Finds the leaked instances.
   *
   * When [forceGc] is false, no GC occurs. Then the pre-check of [LeakCandidateRegistry] can see disposed instances
   * that the GC did not collect yet, and the object-graph walk runs more often.
   * The walk is cancellable.
   */
  suspend fun detect(forceGc: Boolean = true): List<LeakInfo> {
    if (forceGc) {
      hardGc()
      // Give finalizers / soft references a chance to clear before the first scan.
      delay(200.milliseconds)
      hardGc()
    }

    if (!LeakCandidateRegistry.getInstance().hasRetainedDisposedInstances()) {
      LOG.debug("No disposed Project/Editor retained; skipping the leak object-graph walk")
      return emptyList()
    }

    var leaks = collect()
    if (leaks.isNotEmpty()) {
      // Re-scan after a delay: anything still reachable now is very unlikely to be a transient reference.
      delay(SETTLE_DELAY_MS.milliseconds)
      if (forceGc) {
        hardGc()
      }
      leaks = collect()
    }
    return leaks
  }

  private suspend fun collect(): List<LeakInfo> {
    return readAction {
      val result = ArrayList<LeakInfo>()
      val roots = buildRoots()

      DebugReflectionUtil.walkObjects(MAX_DEPTH, MAX_QUEUE_SIZE, roots, ProjectImpl::class.java, cancellableExamination(),
                                      PairProcessor { project, backLink ->
                                        if (project.isDisposed && !project.isDefault && !project.isLight) {
                                          result.add(projectLeak(project, roots, backLink))
                                        }
                                        true
                                      })

      DebugReflectionUtil.walkObjects(MAX_DEPTH, MAX_QUEUE_SIZE, roots, EditorImpl::class.java, cancellableExamination(),
                                      PairProcessor { editor, backLink ->
                                        val disposedAtNanos = editor.disposalTimestampNanos
                                        if (disposedAtNanos != 0L) {
                                          val staleMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - disposedAtNanos)
                                          if (staleMs >= editorStaleThresholdMs) {
                                            result.add(editorLeak(editor, staleMs, roots, backLink))
                                          }
                                        }
                                        true
                                      })
      result
    }
  }

  /** Lets the read action and the coroutine cancel a long walk. */
  private fun cancellableExamination(): Predicate<Any> {
    var examined = 0
    return Predicate {
      if (++examined % CANCELLATION_CHECK_INTERVAL == 0) {
        ProgressManager.checkCanceled()
      }
      true
    }
  }

  // Disposer.getTree() is @TestOnly, but it is the canonical retention root and this is an internal dev-only diagnostic.
  @Suppress("TestOnlyProblems")
  @VisibleForTesting
  fun buildRoots(): Map<Any, String> {
    val roots = IdentityHashMap<Any, String>()
    ApplicationManager.getApplication()?.let { roots[it] = "ApplicationManager.getApplication()" }
    roots[Disposer.getTree()] = "Disposer.getTree()"
    roots[IdeEventQueue.getInstance()] = "IdeEventQueue.getInstance()"
    roots[Thread.getAllStackTraces().keys] = "all live threads"
    addAwtRoots(roots)
    addLoadedClassesStaticsRoots(roots)
    return roots
  }

  /**
   * AWT focus state lives in the [KeyboardFocusManager] and window statics in `sun.awt.AppContext`, neither
   * reachable through [IdeEventQueue].
   *
   * `Window.getWindows()` / `Frame.getFrames()` are intentionally not used: they materialize a strong `Window[]`
   * out of AWT's `Vector<WeakReference<Window>>` lists, which would strongify weak refs and report misleading/false
   * leaks (IJPL-249998). Strongly-held windows are reached via the statics/app roots instead.
   */
  private fun addAwtRoots(roots: MutableMap<Any, String>) {
    try {
      KeyboardFocusManager.getCurrentKeyboardFocusManager()?.let {
        roots[it] = "KeyboardFocusManager.getCurrentKeyboardFocusManager()"
      }
    }
    catch (t: Throwable) {
      LOG.warn("Cannot access the AWT KeyboardFocusManager root; leak detection will skip it", t)
    }

    // sun.awt.AppContext holds additional AWT statics; reach it best-effort (may be blocked by JPMS access rules).
    try {
      val appContext = Class.forName("sun.awt.AppContext").getMethod("getAppContext").invoke(null)
      if (appContext != null) {
        roots[appContext] = "sun.awt.AppContext.getAppContext()"
      }
    }
    catch (t: Throwable) {
      LOG.debug("sun.awt.AppContext root unavailable; skipping", t)
    }
  }

  /**
   * The classloaders whose static fields we try to cover: this plugin, the platform core, the system loader, every
   * loaded plugin, and every thread's context loader.
   */
  @VisibleForTesting
  fun staticsRootClassLoaders(): Set<ClassLoader> {
    val classLoaders = LinkedHashSet<ClassLoader>()

    ProjectLeakDetector::class.java.classLoader?.let { classLoaders.add(it) }
    ApplicationManager::class.java.classLoader?.let { classLoaders.add(it) }

    try {
      ClassLoader.getSystemClassLoader()?.let { classLoaders.add(it) }
    }
    catch (t: Throwable) {
      LOG.debug("Cannot access the system classloader", t)
    }

    try {
      for (plugin in PluginManagerCore.loadedPlugins) {
        plugin.pluginClassLoader?.let { classLoaders.add(it) }
      }
    }
    catch (t: Throwable) {
      LOG.debug("Cannot enumerate plugin classloaders", t)
    }

    for (thread in Thread.getAllStackTraces().keys) {
      try {
        thread.contextClassLoader?.let { classLoaders.add(it) }
      }
      catch (_: SecurityException) {
      }
    }

    return classLoaders
  }

  /**
   * Best-effort statics roots: the `classes` collection of each [staticsRootClassLoaders] entry, which pins every
   * class that loader defined and thus reaches their static fields.
   */
  private fun addLoadedClassesStaticsRoots(roots: MutableMap<Any, String>) {
    for (classLoader in staticsRootClassLoaders()) {
      try {
        val classes = ReflectionUtil.getField<Any>(classLoader.javaClass, classLoader, null, "classes") ?: continue
        roots[classes] = if (includeValues) "statics of classes loaded by $classLoader" else ""
      }
      catch (t: Throwable) {
        LOG.debug("Cannot access loaded-classes statics for ${classLoader.javaClass.name}", t)
      }
    }
  }

  // ProjectEx.getCreationTrace() is @TestOnly; it is best-effort here (usually empty outside unit tests) and only enriches the report.
  @Suppress("TestOnlyProblems")
  private fun projectLeak(project: ProjectImpl, roots: Map<Any, String>, backLink: DebugReflectionUtil.BackLink<*>): LeakInfo =
    LeakInfo(
      kind = LeakKind.PROJECT,
      className = project.javaClass.name,
      identityHashCode = System.identityHashCode(project),
      description = safeToString(project),
      creationTrace = if (includeValues) (project as ProjectEx).creationTrace else null,
      staleForMs = null,
      referencePath = referencePath(backLink, roots),
      disposerParentChain = disposerParentChain(backLink),
    )

  private fun editorLeak(editor: EditorImpl,
                         staleForMs: Long,
                         roots: Map<Any, String>,
                         backLink: DebugReflectionUtil.BackLink<*>): LeakInfo =
    LeakInfo(
      kind = LeakKind.EDITOR,
      className = editor.javaClass.name,
      identityHashCode = System.identityHashCode(editor),
      description = safeToString(editor),
      creationTrace = null,
      staleForMs = staleForMs,
      referencePath = referencePath(backLink, roots),
      disposerParentChain = disposerParentChain(backLink),
    )

  /** Returns the parent chain of the first Disposable in the tree, from the leaked instance to the root, as `LeakHunter` does. */
  @Suppress("TestOnlyProblems")
  private fun disposerParentChain(start: DebugReflectionUtil.BackLink<*>): List<ObjectRendering>? {
    val tree = Disposer.getTree()
    var link: DebugReflectionUtil.BackLink<*>? = start
    while (link != null) {
      val value = link.value
      if (value is Disposable) {
        tree.getParentChainToRoot(value)?.let { chain -> return chain.map { objectRendering(it, safeToString(it)) } }
      }
      link = link.prev()
    }
    return null
  }

  private fun safeToString(o: Any): String {
    if (!includeValues) return ""
    return try {
      o.toString()
    }
    catch (t: Throwable) {
      "(${t.javaClass.simpleName} while computing toString())"
    }
  }

  /** Converts a [DebugReflectionUtil.BackLink] chain into [ReferenceStep]s. Takes the root description from [roots]. */
  @VisibleForTesting
  internal fun referencePath(backLink: DebugReflectionUtil.BackLink<*>, roots: Map<Any, String>): List<ReferenceStep> =
    generateSequence(backLink) { it.prev() }
      .map { link ->
        ReferenceStep(field = link.fieldName,
                      target = objectRendering(link.value, if (includeValues) link.valueText else ""),
                      rootDescription = if (includeValues && link.prev() == null) roots[link.value] else null)
      }
      .toList()

  private fun hardGc() {
    if (JBR.isSystemUtilsSupported()) JBR.getSystemUtils().fullGC() else System.gc()
  }
}

private fun objectRendering(value: Any, text: String): ObjectRendering =
  ObjectRendering(value.javaClass.name, text, isDisposedDisposable(value))

/**
 * Tells if [value] is a [Disposable] that is disposed.
 *
 * The predicate of the object itself is the reliable answer, so it comes first. [Disposer] holds the state of the other
 * disposables, but it drops that state on a plugin unload and on a major GC. A false answer is therefore best-effort.
 */
@Suppress("DEPRECATION")
@VisibleForTesting
internal fun isDisposedDisposable(value: Any): Boolean {
  if (value !is Disposable) return false
  return when (value) {
    is ComponentManager -> value.isDisposed
    is CheckedDisposable -> value.isDisposed
    else -> Disposer.isDisposed(value)
  }
}
