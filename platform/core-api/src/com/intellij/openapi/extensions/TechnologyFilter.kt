// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.extensions

import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.project.Project
import com.intellij.util.messages.Topic
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
   */
  fun hasTechnologies(): Boolean = true

  /**
   * `false` when every extension applies to [project].
   * The callers then take their unfiltered path, for example the cached extension list of a point.
   */
  fun isRestricted(project: Project): Boolean

  /** Whether the extensions of [module] apply to [project]. [module] is a plugin or a content module. */
  fun isApplicable(module: PluginDescriptor, project: Project): Boolean

  /**
   * Grows after each change of a result of [isRestricted] or [isApplicable] for [project].
   */
  fun getModificationCount(project: Project): Long

  /**
   * Returns when the stored settings of [project] are loaded and [project] has an enabled technology.
   * Returns at once when the product declares no technology, or when [project] can have no enabled technology.
   */
  suspend fun awaitLoaded(project: Project) {}

  /** `true` when [awaitLoaded] returns at once for [project]. The read takes no lock. */
  fun isLoaded(project: Project): Boolean = true

  /**
   * Waits until the stored settings of [project] are loaded. Then returns a flow that tells whether [project] has an enabled
   * technology that needs the backend. The flow always holds `true` when the product declares no technology, or when
   * [project] can have no enabled technology.
   */
  suspend fun hasBackendTechnology(project: Project): StateFlow<Boolean> = ALWAYS_TRUE

  companion object {
    /**
     * Tells that the result of [isApplicable] changed for a project.
     * The listeners run on the thread that publishes the change, which can be a background thread.
     */
    @Topic.AppLevel
    @JvmField
    val TOPIC: Topic<TechnologyFilterListener> = Topic(TechnologyFilterListener::class.java, Topic.BroadcastDirection.NONE, true)

    @JvmStatic
    fun getInstance(): TechnologyFilter = serviceOrNull<TechnologyFilter>() ?: NoRestriction()
  }
}

/** The value of [TechnologyFilter.hasBackendTechnology] for a project that the technologies do not restrict. */
private val ALWAYS_TRUE: StateFlow<Boolean> = MutableStateFlow(true).asStateFlow()

/** The filter of a product without technologies. Every extension applies to every project. */
internal class NoRestriction : TechnologyFilter {
  override fun hasTechnologies(): Boolean = false

  override fun isRestricted(project: Project): Boolean = false

  override fun isApplicable(module: PluginDescriptor, project: Project): Boolean = true

  override fun getModificationCount(project: Project): Long = 0
}

/** A listener of [TechnologyFilter.TOPIC]. */
@ApiStatus.Internal
fun interface TechnologyFilterListener {
  /** The extensions that apply to [project] can be different now. */
  fun applicabilityChanged(project: Project)
}
