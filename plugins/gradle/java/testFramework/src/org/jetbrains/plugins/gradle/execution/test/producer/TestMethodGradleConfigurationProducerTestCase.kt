// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.test.producer

import com.intellij.execution.Location
import com.intellij.execution.PsiLocation
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.junit2.PsiMemberParameterizedLocation
import com.intellij.gradle.testFramework.importing.GradleImportingTestCase
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.LangDataKeys
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.util.Computable
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.impl.PsiClassImplUtil
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.MapDataContext
import org.jetbrains.plugins.gradle.service.execution.GradleRunConfiguration
import org.junit.runners.Parameterized

@Deprecated("Use gradleTestRunConfigurationProducerFixture in a JUnit 6 test")
abstract class TestMethodGradleConfigurationProducerTestCase : GradleImportingTestCase() {

  protected fun assertTestFilter(className: String, methodName: String?, testFilter: String) {
    val locationProvider = { c: PsiClass?, m: PsiMethod? -> PsiLocation.fromPsiElement((m ?: c) as PsiElement?) }
    val configurations = getConfigurations(className, methodName, locationProvider)
    assertSize(1, configurations)
    val executionSettings = configurations.first().settings
    assertEquals(testFilter, executionSettings.toString())
  }

  protected fun assertParameterizedLocationTestFilter(className: String, methodName: String?, paramSetName: String, testFilter: String) {
    val locationProvider = { c: PsiClass?, m: PsiMethod? -> PsiMemberParameterizedLocation(myProject, m!!, c, paramSetName) }
    val configurations = getConfigurations(className, methodName, locationProvider)
    assertSize(1, configurations)
    val executionSettings = configurations.first().settings
    assertEquals(testFilter, executionSettings.toString())
  }

  private fun getConfigurations(className: String,
                                methodName: String?,
                                locationProvider: (PsiClass?, PsiMethod?) -> Location<*>
  ): List<GradleRunConfiguration> {
    return ApplicationManager.getApplication().runReadAction(Computable {
      val clazz = JavaPsiFacade.getInstance(myProject).findClass(className, GlobalSearchScope.allScope(myProject))
      val method = if (methodName != null) PsiClassImplUtil.findMethodsByName(clazz!!, methodName, false).first() else null
      val dataContext = MapDataContext().apply {
        put(LangDataKeys.PROJECT, myProject)
        put(PlatformCoreDataKeys.MODULE, ModuleUtilCore.findModuleForPsiElement(clazz!!))
        put(Location.DATA_KEY, locationProvider(clazz, method))
      }

      ConfigurationContext.getFromContext(dataContext, ActionPlaces.UNKNOWN).configurationsFromContext
        ?.filter { it.configuration is GradleRunConfiguration }
        ?.map { configurationFromContext -> configurationFromContext.configuration as GradleRunConfiguration }
      ?: emptyList()
    })
  }

  override fun assumeGradleVersion() {}

  companion object {
    /**
     * It's sufficient to run the test against one gradle version
     */
    @Parameterized.Parameters(name = "with Gradle-{0}")
    @JvmStatic
    fun tests(): Collection<Array<out String>> = arrayListOf(arrayOf(BASE_GRADLE_VERSION))
  }
}