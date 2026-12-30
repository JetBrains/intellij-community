// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.pycharm.community.ide.impl.newProjectWizard.welcome

import com.intellij.openapi.project.Project
import com.intellij.platform.ide.nonModalWelcomeScreen.backend.WelcomeScreenFeatureBackend
import com.intellij.platform.ide.nonModalWelcomeScreen.backend.WelcomeScreenNewFileFeatureBackend
import com.intellij.python.community.common.welcomeScreen.WelcomeScreenFeatureIds

/** The ID of [com.intellij.ide.actions.OpenFileAction] in `intellij.platform.ide.impl.actions.xml`. */
private const val OPEN_FILE_ACTION_ID: String = "OpenFile"

internal class PyNewScriptWelcomeScreenFeature : WelcomeScreenNewFileFeatureBackend() {
  override val featureKey: String = WelcomeScreenFeatureIds.NEW_SCRIPT

  override val languageId: String = "Python"
}

internal class PyImportFileWelcomeScreenFeature : WelcomeScreenFeatureBackend() {
  override val featureKey: String = WelcomeScreenFeatureIds.IMPORT_FILE

  override fun onClick(project: Project) {
    invokeWelcomeScreenAction(project, OPEN_FILE_ACTION_ID)
  }
}