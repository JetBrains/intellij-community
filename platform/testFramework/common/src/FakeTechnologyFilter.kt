// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.project.Project
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.util.concurrent.atomic.AtomicLong

/**
 * A [TechnologyFilter] of a product with technologies, where the test gives the answers.
 * A test installs it as the service with [installTechnologyFilter].
 *
 * The extensions of every module apply at first. An answer names a plugin, and it holds for each module of that plugin.
 * [isApplicable] takes the first of these: the answer for the project, the answer for every project, and the restriction
 * of the project. Each change grows the modification count. It publishes nothing, see [publishTechnologyChange].
 *
 * All filters of the tests share one modification count, and each new filter grows it.
 * A cache keeps a result of a filter with the count only, so a new filter never gets a result of an old filter.
 *
 * The filter supports technologies and loads every project at once. Each project needs the backend.
 * [isApplicableFlow] follows [TechnologyFilter.TOPIC], so a test publishes each change there.
 */
@TestOnly
@ApiStatus.Internal
open class FakeTechnologyFilter : TechnologyFilter {
  @Volatile
  private var state = State(emptyMap(), emptyMap())

  init {
    modificationCount.incrementAndGet()
  }

  /**
   * Tells whether the modules of [plugin] apply to [project].
   * Without a [project], the answer is for every project that has no answer of its own.
   */
  fun setApplicable(plugin: PluginId, applicable: Boolean, project: Project? = null) {
    update { State(it.answers + (Answer(plugin, project) to applicable), it.restrictions) }
  }

  /** The same as [setApplicable] for the plugin of [module]. */
  fun setApplicable(module: PluginDescriptor, applicable: Boolean, project: Project? = null) {
    setApplicable(module.pluginId, applicable, project)
  }

  /** Restricts [project] to the modules of [plugins]: no other module applies to it. `null` ends the restriction. */
  fun restrict(project: Project, plugins: Collection<PluginId>?) {
    update { State(it.answers, if (plugins == null) it.restrictions - project else it.restrictions + (project to plugins.toSet())) }
  }

  final override fun getModificationCount(project: Project): Long = modificationCount.get()

  override fun supportsTechnologies(): Boolean = true

  override suspend fun awaitLoaded(project: Project) {
  }

  override fun isLoaded(project: Project): Boolean = true

  override fun needsBackendFlow(project: Project): StateFlow<Boolean> = ALWAYS_TRUE

  override fun isApplicableFlow(module: PluginDescriptor, project: Project): StateFlow<Boolean> {
    return TopicApplicabilityFlow(module, project)
  }

  override fun isEveryModuleApplicable(project: Project): Boolean {
    val state = state
    return project !in state.restrictions &&
           state.answers.none { (answer, applicable) -> !applicable && (answer.project == null || answer.project === project) }
  }

  override fun isApplicable(module: PluginDescriptor, project: Project): Boolean {
    val state = state
    val plugin = module.pluginId
    state.answers[Answer(plugin, project)]?.let { return it }
    state.answers[Answer(plugin, null)]?.let { return it }
    return state.restrictions[project]?.contains(plugin) ?: true
  }

  @Synchronized
  private fun update(change: (State) -> State) {
    state = change(state)
    modificationCount.incrementAndGet()
  }
}

private val modificationCount = AtomicLong()

private val ALWAYS_TRUE: StateFlow<Boolean> = MutableStateFlow(true).asStateFlow()

private data class Answer(val plugin: PluginId, val project: Project?)

private class State(val answers: Map<Answer, Boolean>, val restrictions: Map<Project, Set<PluginId>>)

/** Makes [filter] the [TechnologyFilter] service until [disposable] ends. */
@TestOnly
@ApiStatus.Internal
fun <F : TechnologyFilter> installTechnologyFilter(filter: F, disposable: Disposable): F {
  ApplicationManager.getApplication().registerOrReplaceServiceInstance(TechnologyFilter::class.java, filter, disposable)
  return filter
}

/** Publishes a technology change of [project] as the product does: in a write action on the EDT. */
@TestOnly
@ApiStatus.Internal
suspend fun publishTechnologyChange(project: Project) {
  val publisher = ApplicationManager.getApplication().messageBus.syncPublisher(TechnologyFilter.TOPIC)
  edtWriteAction {
    publisher.applicabilityChanged(project)
  }
}

/** Publishes a technology change of [project] on the calling thread, for a test that is no coroutine. */
@TestOnly
@ApiStatus.Internal
fun publishTechnologyChangeNow(project: Project) {
  ApplicationManager.getApplication().messageBus.syncPublisher(TechnologyFilter.TOPIC).applicabilityChanged(project)
}
