// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.ui

import com.intellij.ide.SearchTopHitProvider
import com.intellij.ide.ui.OptionsSearchTopHitProvider.ApplicationLevelProvider
import com.intellij.ide.ui.OptionsSearchTopHitProvider.ProjectLevelProvider
import com.intellij.ide.ui.search.BooleanOptionDescription
import com.intellij.ide.ui.search.NotABooleanOptionDescription
import com.intellij.ide.ui.search.OptionDescription
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.assertions.Assertions.assertThat
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.ExperimentalUI
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Test

@TestApplication
class TopHitProvidersTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  @Test
  fun uiSettings(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val errors = ArrayList<String>()
    checkProviders(errors, SearchTopHitProvider.EP_NAME.extensionList.asSequence().flatMap {
      if (it is ProjectLevelProvider) {
        errors.add("$it must be registered using `projectOptionsTopHitProvider` extension point")
        return@flatMap emptySequence()
      }
      (it as? ApplicationLevelProvider)?.options?.asSequence() ?: emptySequence()
    })
    checkProviders(errors, OptionsTopHitProvider.PROJECT_LEVEL_EP.extensionList.asSequence().flatMap { it.getOptions(projectFixture.get()) })
    assertThat(errors).isEmpty()
  }

  private fun checkProviders(errors: MutableList<String>, options: Sequence<OptionDescription>) {
    for (option in options) {
      if (option !is BooleanOptionDescription) {
        continue
      }

      try {
        val enabled = option.isOptionEnabled

        // we can't reliably restore the original state for non-boolean options
        if (option is NotABooleanOptionDescription ||
            // makes sense only on Windows
            option.option == "UI: Show main menu in a separate toolbar" ||
            (ExperimentalUI.isNewUI() && option.option == "View: Show Main Toolbar")) {
          continue
        }

        option.setOptionState(!enabled)
        if (enabled == option.isOptionEnabled) {
          errors.add("Can't set " + toString(option))
        }

        // restore
        option.setOptionState(enabled)
        if (enabled != option.isOptionEnabled) {
          errors.add("Can't restore " + toString(option))
        }
      }
      catch (e: Throwable) {
        e.printStackTrace()
        errors.add("Error while testing " + toString(option) + ": " + e.message)
      }
    }
  }
}

private fun toString(booleanOption: BooleanOptionDescription): String {
  return String.format("'%s'; id: %s; %s", booleanOption.option, booleanOption.configurableId, booleanOption.javaClass)
}