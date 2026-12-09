// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.ex

import com.intellij.ide.lightEdit.LightEditCompatible
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.annotations.ApiStatus.Experimental
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.VisibleForTesting
import java.util.EnumSet
import java.util.concurrent.CancellationException

@Internal
@Experimental
enum class ProjectFrameCapability {
  /**
   * Marks a project as a welcome-experience frame.
   */
  WELCOME_EXPERIENCE,

  /**
   * Marks a frame that becomes interactive as soon as its restored editor is shown.
   *
   * The tool windows, the status bar widgets, the north components and the first fill of the main menu follow the editor.
   */
  INTERACTIVE_ON_EDITOR_SHOWN,

  /**
   * Marks a project the IDE loaded without a frame of its own.
   *
   * The user sees no window for it. It runs one action for another frame, usually the welcome screen, and closes again.
   */
  NO_FRAME_OF_ITS_OWN,

  /**
   * Suppresses VCS-oriented UI in the frame.
   */
  SUPPRESS_VCS_UI,

  /**
   * Suppresses Project View UI in the frame.
   */
  SUPPRESS_PROJECT_VIEW,

  /**
   * Disables file colors for the frame.
   */
  FORCE_DISABLE_FILE_COLORS,

  /**
   * Suppresses non-essential background activities for the frame.
   */
  SUPPRESS_BACKGROUND_ACTIVITIES,

  /**
   * Suppresses scanning and indexing activities for the frame.
   */
  SUPPRESS_INDEXING_ACTIVITIES,

  /**
   * Excludes the frame from global window traversal order.
   */
  EXCLUDE_FROM_WINDOW_SWITCH_ORDER,

  /**
   * Excludes the frame from project-window traversal order and project-window list entries.
   */
  EXCLUDE_FROM_PROJECT_WINDOW_SWITCH_ORDER,

  /**
   * Marks a frame owner that has no tool window content of its own.
   *
   * A tool window with a project selector lists only the frame guests, and no tool window factory builds content for the frame owner.
   * A tool window that presents every project itself is not affected, see `MultiProjectToolWindowFactory`.
   */
  SUPPRESS_OWN_TOOL_WINDOW_CONTENT,

  /**
   * Marks a frame owner that has no run configurations of its own.
   *
   * The Run widget and the Run/Debug Configurations dialog of the frame then show only the run configurations of the frame guests.
   */
  SUPPRESS_OWN_RUN_CONFIGURATIONS,

  /**
   * Marks a frame owner whose startup editors come from its frame guests.
   *
   * The guests open after the project open of the owner. The machinery that opens the guests reports the first editor
   * of the frame to the hot-startup measurement, and reports a frame without editors too, see
   * `FUSProjectHotStartUpMeasurer.firstOpenedEditorOfGuest`. The project open of the owner reports neither.
   */
  GUEST_STARTUP_EDITORS,

  /**
   * Marks a frame owner that has no project-level settings of its own.
   *
   * The project selector of the Settings window lists only the frame guests. A frame without a frame guest shows the settings
   * of the frame owner.
   */
  SUPPRESS_OWN_PROJECT_SETTINGS,

  /**
   * Marks a frame guest that only shows editors in the frame of its owner.
   *
   * The frame UI lists it as no project: the project selector of the Settings window, the Run widget and the selector of a
   * tool window skip it, and the frame title never names it. It still has an editor card, and it closes with its frame owner.
   * While it is the active project of the frame, "Current File" of the Run widget is the file of its selected editor.
   * See `IdeFrameGuests.isHiddenGuest`.
   */
  HIDDEN_FRAME_GUEST,

  /**
   * Marks a project whose directory is internal to the product.
   *
   * The user did not choose this directory, so the UI shows no path of it: the frame title, the project widget and the
   * list of the project windows show only the name of the project. The directory is no location for the user either:
   * a file chooser does not start in it, and a macro of the project directory has no value.
   *
   * See [isOwnLocationSuppressed] and [guessProjectDirForUser].
   */
  SUPPRESS_OWN_LOCATION,
}

/**
 * Optional startup focus/visibility policy for a project frame.
 *
 * This policy is consumed during frame/toolwindow initialization to adjust initial focus and
 * visibility (for example, select a specific Project View pane or activate/hide toolwindows).
 *
 * It is resolved from a [Project], so it cannot be consulted before one exists. Static per-frame-type
 * policy — including the toolwindow layout profile — is declared by [ProjectFrameTypeBean] instead.
 */
@Internal
@Experimental
data class ProjectFrameUiPolicy(
  /** Project View pane id to select on startup. */
  val projectPaneToActivateId: String? = null,

  /** True if the project open activates the Project view after the tool window initialization. */
  val activatesProjectViewOnStartup: Boolean = false,

  /** Tool window ids to keep on startup. The project open hides every other tool window. */
  val toolWindowIdsToExclusiveShowing: Set<String> = emptySet(),
) {
  fun isEmpty(): Boolean {
    return projectPaneToActivateId == null &&
           !activatesProjectViewOnStartup &&
           toolWindowIdsToExclusiveShowing.isEmpty()
  }
}

private val LOG = logger<ProjectFrameCapabilitiesService>()

@Internal
@Experimental
interface ProjectFrameCapabilitiesProvider {
  /**
   * Returns frame capabilities contributed by this provider for [project].
   */
  fun getCapabilities(project: Project): Set<ProjectFrameCapability>

  /**
   * Returns optional startup UI policy for [project].
   *
   * [capabilities] contains the aggregated capabilities produced by all providers and can be used
   * as an input signal, so providers avoid duplicating project classification predicates.
   */
  fun getUiPolicy(project: Project, capabilities: Set<ProjectFrameCapability>): ProjectFrameUiPolicy?
}

/**
 * Aggregates project frame capabilities and optional startup UI policy from
 * [ProjectFrameCapabilitiesProvider] extensions.
 */
@Service(Service.Level.APP)
@Internal
@Experimental
class ProjectFrameCapabilitiesService {
  companion object {
    @VisibleForTesting
    val EP_NAME: ExtensionPointName<ProjectFrameCapabilitiesProvider> = ExtensionPointName("com.intellij.projectFrameCapabilitiesProvider")

    suspend fun getInstance(): ProjectFrameCapabilitiesService = serviceAsync()

    @Deprecated("Use getInstance instead", ReplaceWith("getInstance()"))
    fun getInstanceSync(): ProjectFrameCapabilitiesService = service()

    val TOOL_WINDOW_INIT: Key<Boolean> = Key("PROJECT_TOOL_WINDOW_INIT")
  }

  /**
   * Caches the aggregate per project, together with the provider list it was computed from.
   *
   * [ExtensionPointName.extensionsIfPointIsRegistered] returns the same list instance until the extension point changes,
   * so a dynamically loaded or unloaded provider invalidates the cache on the next read.
   */
  private val capabilitiesByProject = Key.create<CachedCapabilities>("project.frame.capabilities")

  fun has(project: Project, capability: ProjectFrameCapability): Boolean {
    return getAll(project).contains(capability)
  }

  fun getAll(project: Project): Set<ProjectFrameCapability> {
    return getOrComputeCapabilities(project)
  }

  /**
   * Returns startup UI policy for [project], if any.
   *
   * At most one provider policy is accepted; if multiple policies are contributed,
   * the first one is kept and an error is logged.
   */
  fun getUiPolicy(project: Project): ProjectFrameUiPolicy? {
    if (project.isDisposed) {
      return null
    }

    val providers = EP_NAME.extensionsIfPointIsRegistered
    if (providers.isEmpty()) {
      return null
    }

    val capabilities = getOrComputeCapabilities(project, providers)
    var uiPolicy: ProjectFrameUiPolicy? = null
    var uiPolicyProvider: ProjectFrameCapabilitiesProvider? = null

    forEachProjectFrameCapabilitiesProviderSafe(providers) { provider ->
      val providerUiPolicy = provider.getUiPolicy(project, capabilities)?.takeUnless(ProjectFrameUiPolicy::isEmpty)
      if (providerUiPolicy != null) {
        if (uiPolicy == null) {
          uiPolicy = providerUiPolicy
          uiPolicyProvider = provider
        }
        else {
          LOG.error(
            "Multiple project frame UI policies are provided for project '${project.name}'. " +
            "Only one provider is allowed. Keeping ${uiPolicyProvider?.javaClass?.name}, ignoring ${provider.javaClass.name}."
          )
        }
      }
    }

    return uiPolicy
  }

  fun getUiPolicyForToolWindows(project: Project): ProjectFrameUiPolicy? {
    return try {
      project.putUserData(TOOL_WINDOW_INIT, true)
      getUiPolicy(project)
    }
    finally {
      project.putUserData(TOOL_WINDOW_INIT, null)
    }
  }

  private fun getOrComputeCapabilities(
    project: Project,
    providers: List<ProjectFrameCapabilitiesProvider> = EP_NAME.extensionsIfPointIsRegistered,
  ): Set<ProjectFrameCapability> {
    if (project.isDisposed) {
      return emptySet()
    }

    val cached = project.getUserData(capabilitiesByProject)
    if (cached != null && cached.providers === providers) {
      return cached.capabilities
    }

    val capabilities = computeProjectFrameCapabilities(project, providers)
    project.putUserData(capabilitiesByProject, CachedCapabilities(providers, capabilities))
    return capabilities
  }
}

@Internal
@Experimental
fun isBackgroundActivitiesSuppressedSync(project: Project?): Boolean {
  if (project == null) {
    return false
  }
  if (project is LightEditCompatible) {
    return true
  }
  return service<ProjectFrameCapabilitiesService>().has(project, ProjectFrameCapability.SUPPRESS_BACKGROUND_ACTIVITIES)
}

@Internal
@Experimental
suspend fun isBackgroundActivitiesSuppressed(project: Project?): Boolean {
  if (project == null) {
    return false
  }
  if (project is LightEditCompatible) {
    return true
  }
  return serviceAsync<ProjectFrameCapabilitiesService>().has(project, ProjectFrameCapability.SUPPRESS_BACKGROUND_ACTIVITIES)
}

@Internal
@Experimental
fun isIndexingActivitiesSuppressedSync(project: Project?): Boolean {
  if (project == null) {
    return false
  }
  if (project is LightEditCompatible) {
    return true
  }
  val capabilitiesService = service<ProjectFrameCapabilitiesService>()
  return capabilitiesService.has(project, ProjectFrameCapability.SUPPRESS_BACKGROUND_ACTIVITIES) ||
         capabilitiesService.has(project, ProjectFrameCapability.SUPPRESS_INDEXING_ACTIVITIES)
}

@Internal
@Experimental
suspend fun isIndexingActivitiesSuppressed(project: Project?): Boolean {
  if (project == null) {
    return false
  }
  if (project is LightEditCompatible) {
    return true
  }
  val capabilitiesService = serviceAsync<ProjectFrameCapabilitiesService>()
  return capabilitiesService.has(project, ProjectFrameCapability.SUPPRESS_BACKGROUND_ACTIVITIES) ||
         capabilitiesService.has(project, ProjectFrameCapability.SUPPRESS_INDEXING_ACTIVITIES)
}

/**
 * Tells whether the UI must not show or offer the directory of [project], see [ProjectFrameCapability.SUPPRESS_OWN_LOCATION].
 * `false` for no project, for the default project and for a disposed project.
 */
@Internal
@Experimental
fun isOwnLocationSuppressed(project: Project?): Boolean {
  if (project == null || project.isDefault || project.isDisposed) {
    return false
  }
  return service<ProjectFrameCapabilitiesService>().has(project, ProjectFrameCapability.SUPPRESS_OWN_LOCATION)
}

/**
 * The directory of [project] that the UI can show or offer to the user: [guessProjectDir], but never the own directory of
 * a project with [ProjectFrameCapability.SUPPRESS_OWN_LOCATION]. A base directory of such a project that is another
 * directory stays a location for the user.
 */
@Internal
@Experimental
fun guessProjectDirForUser(project: Project): VirtualFile? {
  if (project.isDefault || project.isDisposed) {
    return null
  }
  val directory = project.guessProjectDir() ?: return null
  return if (isOwnLocationSuppressed(project) && directory.path == project.basePath) null else directory
}

private class CachedCapabilities(
  @JvmField val providers: List<ProjectFrameCapabilitiesProvider>,
  @JvmField val capabilities: Set<ProjectFrameCapability>,
)

private fun computeProjectFrameCapabilities(
  project: Project,
  providers: List<ProjectFrameCapabilitiesProvider>,
): Set<ProjectFrameCapability> {
  if (providers.isEmpty()) {
    return emptySet()
  }

  val capabilities = EnumSet.noneOf(ProjectFrameCapability::class.java)

  forEachProjectFrameCapabilitiesProviderSafe(providers) { provider ->
    capabilities.addAll(provider.getCapabilities(project))
  }

  return capabilities.takeIf { it.isNotEmpty() }?.toSet() ?: emptySet()
}

private inline fun forEachProjectFrameCapabilitiesProviderSafe(
  providers: List<ProjectFrameCapabilitiesProvider>,
  consumer: (ProjectFrameCapabilitiesProvider) -> Unit,
) {
  for (provider in providers) {
    try {
      consumer(provider)
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Throwable) {
      LOG.error("Project frame capabilities provider '${provider.javaClass.name}' failed", e)
    }
  }
}
