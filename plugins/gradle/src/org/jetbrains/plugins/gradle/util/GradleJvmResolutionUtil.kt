// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
@file:JvmName("GradleJvmResolutionUtil")
@file:ApiStatus.Internal
package org.jetbrains.plugins.gradle.util

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil
import com.intellij.openapi.externalSystem.service.execution.getLocalJavaHomeIfMatchesEel
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.ui.configuration.SdkLookupProvider
import com.intellij.openapi.roots.ui.configuration.SdkLookupProvider.Id
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.util.lang.JavaVersion
import org.gradle.util.GradleVersion
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.gradle.jvmcompat.GradleJvmSupportMatrix
import org.jetbrains.plugins.gradle.properties.GradlePropertiesFile
import org.jetbrains.plugins.gradle.service.execution.GradleDaemonJvmHelper
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.jetbrains.plugins.gradle.util.JavaHomeValidationStatus.Invalid
import org.jetbrains.plugins.gradle.util.JavaHomeValidationStatus.Success
import org.jetbrains.plugins.gradle.util.JavaHomeValidationStatus.Undefined
import org.jetbrains.plugins.gradle.util.JavaHomeValidationStatus.Unsupported
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.pathString

private val LOG = Logger.getInstance("org.jetbrains.plugins.gradle.util.GradleJvmResolutionUtil")

private data class GradleJvmProviderId(val projectSettings: GradleProjectSettings) : Id

fun getGradleJvmLookupProvider(project: Project, projectSettings: GradleProjectSettings) =
  SdkLookupProvider.getInstance(project, GradleJvmProviderId(projectSettings))

fun setupGradleJvm(project: Project, projectSettings: GradleProjectSettings, gradleVersion: GradleVersion) {
  val projectPath = Paths.get(projectSettings.externalProjectPath)
  // Projects using Daemon JVM criteria with a compatible Gradle version will skip the
  // Gradle JVM setup since this will be delegated to Gradle
  if (GradleDaemonJvmHelper.isProjectUsingDaemonJvmCriteria(projectPath, gradleVersion)) return

  val resolutionContext = GradleJvmResolutionContext(project, projectPath, gradleVersion)
  projectSettings.gradleJvm = resolutionContext.findGradleJvm()
  if (projectSettings.gradleJvm != null) {
    LOG.debug("Gradle JVM for '$projectPath': reusing existing linked project setting '${projectSettings.gradleJvm}'")
    return
  }

  when {
    resolutionContext.canUseProjectSdk() -> {
      projectSettings.gradleJvm = ExternalSystemJdkUtil.USE_PROJECT_JDK
      LOG.debug("Gradle JVM for '$projectPath': using project SDK (USE_PROJECT_JDK)")
    }
    resolutionContext.canUseGradleJavaHomeJdk() -> {
      projectSettings.gradleJvm = USE_GRADLE_JAVA_HOME
      LOG.debug("Gradle JVM for '$projectPath': using gradle.properties java.home (USE_GRADLE_JAVA_HOME)")
    }
    resolutionContext.canUseJavaHomeJdk() -> {
      projectSettings.gradleJvm = ExternalSystemJdkUtil.USE_JAVA_HOME
      LOG.debug("Gradle JVM for '$projectPath': using JAVA_HOME environment variable (USE_JAVA_HOME)")
    }
    else -> getGradleJvmLookupProvider(project, projectSettings)
      .also { LOG.debug("Gradle JVM for '$projectPath': no direct SDK match, starting async SDK version lookup for Gradle ${gradleVersion.version}") }
      .newLookupBuilder()
      .withProject(project)
      .withLookupReason(GradleBundle.message("gradle.jvm.resolution.lookup.reason", gradleVersion.version))
      .withVersionFilter {
        val javaVersion = JavaVersion.tryParse(it)
        javaVersion != null &&
        GradleJvmSupportMatrix.isJavaSupportedByIdea(javaVersion) &&
        GradleJvmSupportMatrix.isSupported(gradleVersion, javaVersion)
      }
      .withSdkType(ExternalSystemJdkUtil.getJavaSdkType())
      .withSdkHomeFilter { ExternalSystemJdkUtil.isValidJdk(it) }
      .onSdkNameResolved { sdk ->
        /* We have two types of sdk resolving:
         *  1. Download sdk manually
         *    a. by download action from SdkComboBox
         *    b. by sdk downloader
         *    c. by action that detects incorrect project sdk
         *  2. Lookup sdk (search in fs, download and etc)
         *    a. search in fs, search in sdk table and etc
         *    b. download
         *
         * All download actions generates fake (invalid) sdk and puts it to jdk table.
         * This code allows to avoid some irregular conflicts
         * For example: strange duplications in SdkComboBox or unexpected modifications of gradleJvm
         */
        val fakeSdk = sdk?.let { findRegisteredSdk(project, it) }
        if (fakeSdk != null && projectSettings.gradleJvm == null) {
          LOG.debug("Gradle JVM for '$projectPath': SDK name resolved to fake SDK '${fakeSdk.name}' (looked up from '${sdk.name}')")
          projectSettings.gradleJvm = fakeSdk.name
        }
      }
      .onSdkResolved { sdk ->
        if (projectSettings.gradleJvm == null) {
          LOG.debug("Gradle JVM for '$projectPath': SDK resolved via async lookup: '${sdk?.name}'")
          projectSettings.gradleJvm = sdk?.name
        }
      }
      .executeLookup()
  }
}

fun updateGradleJvm(project: Project, externalProjectPath: String) {
  val settings = GradleSettings.getInstance(project)
  val projectSettings = settings.getLinkedProjectSettings(externalProjectPath) ?: return
  val gradleJvm = projectSettings.gradleJvm ?: return
  val projectRootManager = ProjectRootManager.getInstance(project)
  val projectSdk = projectRootManager.projectSdk ?: return
  if (projectSdk.name != gradleJvm) return
  if (GradleDaemonJvmHelper.isProjectUsingDaemonJvmCriteria(projectSettings)) return
  projectSettings.gradleJvm = ExternalSystemJdkUtil.USE_PROJECT_JDK
}

private class GradleJvmResolutionContext(
  val project: Project,
  val externalProjectPath: Path,
  val gradleVersion: GradleVersion
)

private fun GradleJvmResolutionContext.canUseGradleJavaHomeJdk(): Boolean {
  // The validation runs `bin/java` of the path. The path of an untrusted project can point to any program.
  if (!TrustedProjects.isProjectTrusted(project)) return false
  val properties = GradlePropertiesFile.getProperties(project, externalProjectPath)
  val javaHome = properties.javaHomeProperty?.value
  val validationStatus = validateGradleJavaHome(project, gradleVersion, javaHome)
  return validationStatus is Success
}

private fun GradleJvmResolutionContext.canUseJavaHomeJdk(): Boolean {
  /**
   * This is a temporary solution:
   * at the moment it's impossible to use a real environment from EEL due to this code being executed in a WriteAction on EDT.
   * See IDEA-375312 for more details.
   */
  val localJavaHome = getLocalJavaHomeIfMatchesEel(project.getEelDescriptor())
  val validationStatus = validateGradleJavaHome(project, gradleVersion, localJavaHome?.pathString)
  return when (validationStatus) {
    Invalid, Undefined, is Unsupported -> false
    is Success -> true
  }
}

private fun GradleJvmResolutionContext.findGradleJvm(): String? {
  val settings = GradleSettings.getInstance(project)
  return settings.linkedProjectsSettings.asSequence()
    .mapNotNull { it.gradleJvm }
    .firstOrNull()
}

private fun GradleJvmResolutionContext.canUseProjectSdk(): Boolean {
  return project.resolveProjectJdk() != null
}

internal fun Project.resolveProjectJdk(): Sdk? {
  val projectRootManager = ProjectRootManager.getInstance(this)
  val projectSdk = projectRootManager.projectSdk ?: return null
  val resolvedSdk = ExternalSystemJdkUtil.resolveDependentJdk(projectSdk)
  if (ExternalSystemJdkUtil.isValidJdk(resolvedSdk)) {
    return resolvedSdk
  }
  return null
}

private fun findRegisteredSdk(project: Project, sdk: Sdk): Sdk? = runReadAction {
  val projectJdkTable = ProjectJdkTable.getInstance(project)
  projectJdkTable.findJdk(sdk.name, sdk.sdkType.name)
}
