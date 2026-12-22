// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.extensions

import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.project.Project
import com.intellij.util.messages.Topic
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.annotations.ApiStatus

/**
 * Decides if the extensions of a module apply to a project, by the technologies that the project has enabled.
 *
 * The code that asks for the extensions of a project uses [TechnologyAwareExtensionPointName], not this service.
 */
@ApiStatus.Experimental
interface TechnologyFilter {
  /**
   * Whether the product supports technologies.
   * It is `true` also while no module declares a technology.
   */
  fun supportsTechnologies(): Boolean

  /**
   * `true` when the extensions of every module apply to [project], see [isApplicable].
   * The callers then take their unfiltered path, for example the cached extension list of a point.
   * `false` does not tell that the extensions of a module do not apply.
   */
  fun isEveryModuleApplicable(project: Project): Boolean

  /**
   * Whether the extensions of [module] apply to [project]. [module] is a plugin or a content module.
   * The result is `false` for a module that needs a technology until the stored settings of [project] are loaded,
   * because [project] has no enabled technology before the load.
   */
  fun isApplicable(module: PluginDescriptor, project: Project): Boolean

  /**
   * Grows after each change of a result of [isEveryModuleApplicable] or [isApplicable] for [project].
   */
  fun getModificationCount(project: Project): Long

  /**
   * Returns a flow that tells whether [project] has an enabled technology.
   * The flow holds `false` until the stored settings of [project] are loaded. The flow holds `true` when the product
   * declares no technology, or when [project] can have no enabled technology.
   * The flow keeps no state: [StateFlow.value] asks the filter and takes no lock, and each collector follows the changes
   * on its own.
   */
  fun hasEnabledTechnologyFlow(project: Project): StateFlow<Boolean>

  /**
   * Returns a flow that tells whether [project] needs the backend.
   * A project needs it when it has an enabled technology that needs the backend.
   * The flow holds `false` until the stored settings of [project] are loaded. The flow holds `true` when the product
   * declares no technology, or when [project] can have no enabled technology.
   */
  fun needsBackendFlow(project: Project): StateFlow<Boolean>

  /**
   * Returns a flow that tells whether the extensions of [module] apply to [project].
   * The flow holds the result of [isApplicable].
   * The flow keeps no state: [StateFlow.value] asks the filter, and each collector follows the changes on its own.
   * A close of [project] sends no change, so a collector runs in a coroutine scope of [project].
   *
   * Use it for work that must follow an enable and a disable, for example a state that [project] stores.
   */
  fun isApplicableFlow(module: PluginDescriptor, project: Project): StateFlow<Boolean>

  companion object {
    /**
     * Tells that the result of [isApplicable] changed for a project.
     * The listeners run on the thread that publishes the change, which can be a background thread.
     */
    @Topic.AppLevel
    @JvmField
    val TOPIC: Topic<TechnologyFilterListener> = Topic(TechnologyFilterListener::class.java, Topic.BroadcastDirection.NONE, true)

    @JvmStatic
    fun getInstance(): TechnologyFilter = serviceOrNull<TechnologyFilter>() ?: NoTechnologyFilter()
  }
}

/** A listener of [TechnologyFilter.TOPIC]. */
@ApiStatus.Internal
fun interface TechnologyFilterListener {
  /** The extensions that apply to [project] can be different now. */
  fun applicabilityChanged(project: Project)
}
