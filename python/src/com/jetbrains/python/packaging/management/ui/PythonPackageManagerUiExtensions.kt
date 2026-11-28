// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging.management.ui

import com.intellij.openapi.ui.popup.Balloon
import com.intellij.ui.awt.RelativePoint
import com.jetbrains.python.PyBundle
import com.jetbrains.python.packaging.PyRequirement
import com.jetbrains.python.packaging.common.PythonOutdatedPackage
import com.jetbrains.python.packaging.common.PythonPackage
import com.jetbrains.python.packaging.management.PythonPackageInstallRequest
import com.jetbrains.python.packaging.management.findPackageSpecification
import com.intellij.python.requirements.pyRequirement
import com.intellij.python.requirements.pyRequirementVersionSpec
import com.jetbrains.python.packaging.requirement.PyRequirementRelation
import com.jetbrains.python.packaging.requirement.PyRequirementVersionSpec
import com.jetbrains.python.packaging.utils.PyPackageCoroutine
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.statistics.PyPackagesUsageCollector
import org.jetbrains.annotations.ApiStatus

/**
 * @return List of all installed packages or null if the operation was failed.
 */
internal suspend fun PythonPackageManagerUI.updatePackagesBackground(
  packages: List<PythonOutdatedPackage>,
): List<PythonPackage>? {
  val specifications = packages.mapNotNull {
    val versionSpec = pyRequirementVersionSpec(PyRequirementRelation.EQ, it.latestVersion)
    manager.findPackageSpecification(it.name, versionSpec)
  }
  return updatePackagesBackground(specifications)
}

@ApiStatus.Internal
fun PythonPackageManagerUI.launchInstallPackageWithBalloonBackground(packageName: String, point: RelativePoint, versionSpec: PyRequirementVersionSpec? = null) {
  PyPackageCoroutine.launch(project) {
    var installingBalloon: Balloon? = null
    try {
      val packages = listOf(pyRequirement(packageName, versionSpec))

      val confirmed = PyPackageManagerUiConfirmationHelpers.getConfirmedPackages(packages, project)
      if (confirmed.isEmpty()) {
        PyPackagesUsageCollector.cancelInstallPackageFromConsole.log(project)
        return@launch
      }

      installingBalloon = PythonPackageManagerUIHelpers.showBalloon(point, PyBundle.message("python.packaging.installing.package", packageName),
                                                                    PythonPackageManagerUIHelpers.BalloonStyle.INFO)

      PyPackagesUsageCollector.installAllEvent.log(confirmed.size)
      val isInstalled = installPyRequirementsBackground(confirmed) != null

      installingBalloon.hide()

      if (isInstalled) {
        PyPackagesUsageCollector.installPackageFromConsole.log(project)
        PythonPackageManagerUIHelpers.showBalloon(point, PyBundle.message("python.packaging.notification.description.installed.packages", packageName), PythonPackageManagerUIHelpers.BalloonStyle.SUCCESS)
      }
      else {
        PyPackagesUsageCollector.failInstallPackageFromConsole.log(project)
        PythonPackageManagerUIHelpers.showBalloon(point, PyBundle.message("python.new.project.install.failed.title", packageName), PythonPackageManagerUIHelpers.BalloonStyle.ERROR)
      }

    }
    catch (t: Throwable) {
      installingBalloon?.hide()
      PyPackagesUsageCollector.failInstallPackageFromConsole.log(project)
      PythonPackageManagerUIHelpers.showBalloon(point, PyBundle.message("python.new.project.install.failed.title", packageName), PythonPackageManagerUIHelpers.BalloonStyle.ERROR)
      throw t
    }
  }
}

/**
 * @return List of all installed packages or null if the operation was failed.
 */
@ApiStatus.Internal
suspend fun PythonPackageManagerUI.installPyRequirementsBackground(
  packages: List<PyRequirement>,
  options: List<String> = emptyList(),
  pyProject: PyProject? = null,
): List<PythonPackage>? {
  //Wait here to load spec
  manager.waitForInit()
  val specifications = packages.mapNotNull {
    manager.repositoryManager.findPackageSpecification(it)
  }
  return installPackagesRequestBackground(PythonPackageInstallRequest.ByRepositoryPythonPackageSpecifications(specifications),
                                          options = options,
                                          pyProject)
}


/**
 * Installs packages by name, resolving specifications from the repository first.
 *
 * Must not be called from modal dialogs (e.g., Settings) because this method uses
 * a background write action internally. Use [PythonPackageManagerUI.installPackagesWithModalProgressBlocking]
 * for modal contexts instead.
 *
 * @return list of all installed packages after installation, or null if the operation failed
 */
@ApiStatus.Experimental
suspend fun PythonPackageManagerUI.installPackagesBackground(
  packages: List<String>,
  options: List<String> = emptyList(),
): List<PythonPackage>? {
  //Wait here to load spec
  manager.waitForInit()
  val specifications = packages.mapNotNull {
    manager.findPackageSpecification(it)
  }
  return installPackagesRequestBackground(PythonPackageInstallRequest.ByRepositoryPythonPackageSpecifications(specifications),
                                          options = options)
}

/**
 * @return List of all installed packages or null if the operation was failed.
 */
@ApiStatus.Internal
suspend fun PythonPackageManagerUI.installPackageBackground(
  pyPackage: String,
  versionSpec: PyRequirementVersionSpec? = null,
  options: List<String> = emptyList(),
): List<PythonPackage>? = installPyRequirementsBackground(listOf(pyRequirement(pyPackage, versionSpec)),
                                                          options = options)
