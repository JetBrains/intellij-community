// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.nonModalWelcomeScreen

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.extensions.ExtensionNotApplicableException
import com.intellij.openapi.options.advanced.AdvancedSettingsChangeListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.impl.CloseProjectWindowHelper
import com.intellij.openapi.wm.impl.ToolWindowManagerImpl
import com.intellij.platform.ide.nonModalWelcomeScreen.rightTab.WelcomeScreenTabFocusState
import com.intellij.util.application
import com.intellij.util.asSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class WelcomeScreenProjectActivity : ProjectActivity {
  init {
    val app = ApplicationManager.getApplication()
    val isNotAvailable = app.isCommandLine || app.isHeadlessEnvironment || app.isUnitTestMode
    if (isNotAvailable) {
      throw ExtensionNotApplicableException.create()
    }
  }

  override suspend fun execute(project: Project) {
    if (project.isWelcomeExperienceProject()) {
      dropModalWelcomeScreenOnClose(project)
      settleStartupFocus(project)
    }
  }

  /**
   * Puts the startup focus on the left project view, then lets the welcome tab content take focus again.
   *
   * A tab content that names its own focus target keeps the focus, see [showProjectViewOnStartup].
   *
   * The tab content becomes focusable only in a later EDT event, after the focus transfer to the project view has
   * been processed, so the passive startup open does not steal the focus first (the IJPL-248588 flicker). Later
   * user-driven activations (Esc from the project view, a click on the tab) then focus the content (IJPL-203369).
   * A startup that keeps a command-line file in front skips the project view, but the content still becomes focusable.
   * A startup that keeps the stored layout skips the project view when that layout hides it.
   */
  private suspend fun settleStartupFocus(project: Project) {
    val focusState = WelcomeScreenTabFocusState.getInstanceAsync(project)
    if (focusState.selectsTabOnStartupOpen) {
      val toolWindowManager = project.serviceAsync<ToolWindowManager>()
      withContext(Dispatchers.EDT) {
        if ((toolWindowManager as? ToolWindowManagerImpl)?.isShownOnStartupAllowed(ToolWindowId.PROJECT_VIEW) != false) {
          toolWindowManager.getToolWindow(ToolWindowId.PROJECT_VIEW)?.let { showProjectViewOnStartup(it, focusState) }
        }
      }
    }
    withContext(Dispatchers.EDT) {
      focusState.enableContentFocus()
    }
  }

  private suspend fun dropModalWelcomeScreenOnClose(project: Project) {
    if (isNonModalWelcomeScreenEnabled) {
      CloseProjectWindowHelper.SHOW_WELCOME_FRAME_FOR_PROJECT.set(project, false)
    }
    subscribeToSettingsChanges(project)
  }

  private suspend fun subscribeToSettingsChanges(project: Project) {
    application
      .messageBus
      .connect(WelcomeScreenProjectScopeHolder.getInstanceAsync(project).coroutineScope)
      .subscribe(AdvancedSettingsChangeListener.TOPIC,
                 object : AdvancedSettingsChangeListener {
                   override fun advancedSettingChanged(id: String, oldValue: Any, newValue: Any) {
                     if (id != NON_MODAL_WELCOME_SCREEN_SETTING_ID) {
                       return
                     }
                     val welcomeScreenEnabled = newValue.asSafely<Boolean>() ?: return
                     CloseProjectWindowHelper.SHOW_WELCOME_FRAME_FOR_PROJECT.set(project, !welcomeScreenEnabled)
                     if (welcomeScreenEnabled) {
                       WelcomeScreenTabUsageCollector.logWelcomeScreenTabEnabled()
                     }
                     else {
                       WelcomeScreenTabUsageCollector.logWelcomeScreenTabDisabled()
                     }
                   }
                 })
  }
}

/**
 * Shows the left project view, and focuses it only when no section of the welcome tab names a focus target.
 *
 * This step runs after the tab shows. The user can type in the prompt of the tab by then, and a focus move would send the
 * rest of the text to the project search.
 */
internal fun showProjectViewOnStartup(projectView: ToolWindow, focusState: WelcomeScreenTabFocusState) {
  if (focusState.contentStatesFocusTarget) {
    projectView.show(null)
  }
  else {
    projectView.activate(null)
  }
}
