// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.run

import com.intellij.execution.ExecutionException
import com.intellij.execution.target.TargetConfigurationWithLocalFsAccess
import com.intellij.execution.target.TargetEnvironmentConfiguration
import com.intellij.execution.target.TargetEnvironmentType
import com.intellij.openapi.components.service
import com.intellij.openapi.extensions.ExtensionNotApplicableException
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.PluginAware
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.jetbrains.python.run.target.HelpersAwareEelTargetEnvironmentRequest
import com.jetbrains.python.run.target.HelpersAwareLocalTargetEnvironmentRequest
import com.jetbrains.python.run.target.HelpersAwareTargetEnvironmentRequest
import com.jetbrains.python.target.PyTargetAwareAdditionalData
import com.jetbrains.python.target.targetWithVfs.TargetWithMappedLocalVfs
import com.jetbrains.python.target.ui.TargetPanelExtension
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path

@ApiStatus.Internal
interface PythonInterpreterTargetEnvironmentFactory : PluginAware {
  /**
   * Docker target may also access WSL, hence returns WSL here.
   * Note, that you shouldn't return [getTargetType] here, since WSL can't run another WSL (you need to check distro),
   * but Docker can run any WSL (depending on its config)
   */
  val canProbablyRunCodeForeignTypes: List<Class<out TargetEnvironmentType<*>>> get() = emptyList()


  fun getPythonTargetInterpreter(sdkAdditionalData: PyTargetAwareAdditionalData, project: Project): HelpersAwareTargetEnvironmentRequest?

  fun getTargetType(): TargetEnvironmentType<*>

  /**
   * Mutable targets are SSH, WSL. Immutable targets are Docker images and Docker Compose services.
   */
  fun isMutable(configuration: TargetEnvironmentConfiguration): Boolean?

  /**
   * Comply with the credentials-based Python SDKs.
   *
   * @param project is might be required for specific targets to retrieve the project-specific data
   */
  fun getDefaultSdkName(project: Project?, data: PyTargetAwareAdditionalData, version: String?): String?

  /**
   * Enables additional UI options and target-specific mechanics.
   */
  fun getPanelExtension(project: Project, configuration: TargetEnvironmentConfiguration): TargetPanelExtension?

  /**
   * Target provides access to its filesystem using VFS (like WSL)
   */
  fun asTargetWithMappedLocalVfs(envConfig: TargetEnvironmentConfiguration): TargetWithMappedLocalVfs? = null

  /**
   * Whether Eel reaches the machine of this kind of target. This is asked on each update of an action, so the answer comes
   * from the settings in memory: the implementation must not connect, block, read files or the password store, and it does
   * not throw.
   *
   * When this is `false`, [getEelAccess] answers `null`. When this is `true`, [getEelAccess] answers the access or throws.
   */
  fun hasEelAccess(configuration: TargetEnvironmentConfiguration, project: Project): Boolean = false

  /**
   * How Eel reaches the machine of [configuration], or `null` when Eel does not reach this kind of target, that is, when
   * [hasEelAccess] is `false`. This is asked when a process is about to start. The answer comes from the configuration alone:
   * the implementation may read the stored credentials of the target, such as the password store, so it is called off the EDT,
   * and it must not connect. It may also hand the Eel what a session that starts from the descriptor needs, as the SSH
   * implementation registers the key files of the target. Such a step is idempotent, because this is asked at each launch.
   *
   * @throws ExecutionException when Eel reaches this kind of target, but the configuration lacks what the Eel needs, such as
   * the SSH connection of an SSH target. The caller shows the message to the user.
   */
  @RequiresBackgroundThread
  @Throws(ExecutionException::class)
  fun getEelAccess(configuration: TargetEnvironmentConfiguration, project: Project): TargetEelAccess? = null

  /**
   * See [isPackageManagementSupported]
   */
  fun packageManagementSupported(evConfiguration: TargetEnvironmentConfiguration): Boolean? = null

  fun isFor(configuration: TargetEnvironmentConfiguration): Boolean

  /**
   * Check sdk need to be associated with module.
   * For example to not allow sdk with DockerComposeTargetEnvironmentConfiguration to be in list of existing sdks for a new project
   */
  fun needAssociateWithModule(): Boolean = false

  /**
   * For some modules target is obvious (like ``\\wsl$\``)
   */
  fun getTargetModuleResidesOnImpl(module: Module): TargetConfigurationWithLocalFsAccess? = null

  override fun setPluginDescriptor(pluginDescriptor: PluginDescriptor) {
    if (!service<Available>().isAvailable(this)) {
      throw ExtensionNotApplicableException.create()
    }
  }

  /**
   * Overriding this service allows to disable some Run-Target based Python interpreters in different IDEs without touching code of
   * every [PythonInterpreterTargetEnvironmentFactory].
   */
  interface Available {
    fun isAvailable(factory: PythonInterpreterTargetEnvironmentFactory): Boolean

    /** It is supposed that PyCharm Pro supports all available Run Target interpreters. */
    class Default : Available {
      override fun isAvailable(factory: PythonInterpreterTargetEnvironmentFactory): Boolean = true
    }
  }

  companion object {
    @JvmStatic
    val EP_NAME: ExtensionPointName<PythonInterpreterTargetEnvironmentFactory> =
      ExtensionPointName("Pythonid.interpreterTargetEnvironmentFactory")

    /**
     * Returns a request for [sdk].
     * For a remote SDK, the plugin for its target must be loaded. If it is not loaded, this function throws an exception.
     * If the plugin can be unavailable, use the overload with [PyTargetAwareAdditionalData]. It returns `null` in that case.
     */
    @JvmStatic
    fun findPythonTargetInterpreter(sdk: Sdk, project: Project): HelpersAwareTargetEnvironmentRequest =
      when (val data = sdk.sdkAdditionalData) {
        is PyTargetAwareAdditionalData -> findPythonTargetInterpreter(data, project)
                                          ?: error("No plugin loaded for $data")
        // In the eel native mode, an SDK without a target can sit on a remote eel
        else -> when (val eel = sdk.remoteEelOrNull()) {
          null -> HelpersAwareLocalTargetEnvironmentRequest()
          else -> HelpersAwareEelTargetEnvironmentRequest(eel)
        }
      }

    @JvmStatic
    fun findPythonTargetInterpreter(
      sdkAdditionalData: PyTargetAwareAdditionalData,
      project: Project,
    ): HelpersAwareTargetEnvironmentRequest? =
      EP_NAME.extensionList.firstNotNullOfOrNull { it.getPythonTargetInterpreter(sdkAdditionalData, project) }


    @JvmStatic
    fun findDefaultSdkName(project: Project?, data: PyTargetAwareAdditionalData, version: String?): String =
      EP_NAME.extensionList.firstNotNullOfOrNull { it.getDefaultSdkName(project, data, version) } ?: getFallbackSdkName(data, version)


    @JvmStatic
    fun findPanelExtension(project: Project, configuration: TargetEnvironmentConfiguration): TargetPanelExtension? =
      EP_NAME.extensionList.firstNotNullOfOrNull { it.getPanelExtension(project, configuration) }

    fun by(configuration: TargetEnvironmentConfiguration): PythonInterpreterTargetEnvironmentFactory? =
      EP_NAME.extensionList.find { it.isFor(configuration) }

    private fun getFallbackSdkName(data: PyTargetAwareAdditionalData, @Suppress("UNUSED_PARAMETER") version: String?): String =
      "Remote (${data.interpreterPath})"

    /**
     * Note: let the target be immutable by default though this case seems to be invalid.
     */
    @JvmStatic
    fun isMutable(configuration: TargetEnvironmentConfiguration): Boolean =
      EP_NAME.extensionList.firstNotNullOfOrNull { it.isMutable(configuration) } ?: false

    /**
     * Target provides access to its filesystem using VFS (like WSL)
     */
    @JvmStatic
    fun getTargetWithMappedLocalVfs(targetEnvironmentConfiguration: TargetEnvironmentConfiguration): TargetWithMappedLocalVfs? =
      EP_NAME.extensionList.firstNotNullOfOrNull {
        it.asTargetWithMappedLocalVfs(targetEnvironmentConfiguration)
      }

    /**
     * Whether Eel reaches the machine of [configuration]. See [PythonInterpreterTargetEnvironmentFactory.hasEelAccess].
     */
    @JvmStatic
    fun isReachedByEel(configuration: TargetEnvironmentConfiguration, project: Project): Boolean =
      EP_NAME.extensionList.any { it.hasEelAccess(configuration, project) }

    /**
     * How Eel reaches the machine of [configuration], or `null` when no factory knows an Eel for it.
     * See [PythonInterpreterTargetEnvironmentFactory.getEelAccess].
     *
     * @throws ExecutionException when Eel reaches this kind of target, but the configuration lacks what the Eel needs, such as
     * the SSH connection of an SSH target. The caller shows the message to the user.
     */
    @JvmStatic
    @RequiresBackgroundThread
    @Throws(ExecutionException::class)
    fun findEelAccess(configuration: TargetEnvironmentConfiguration, project: Project): TargetEelAccess? =
      EP_NAME.extensionList.firstNotNullOfOrNull { it.getEelAccess(configuration, project) }

    /** Whether the user can install a package on [configuration], or `null` when no factory knows the target. */
    @JvmStatic
    fun isPackageManagementSupported(configuration: TargetEnvironmentConfiguration): Boolean? =
      EP_NAME.extensionList.firstNotNullOfOrNull { it.packageManagementSupported(configuration) }

    /**
     * Module may be not local but resided on target (like wsl)
     */
    @JvmStatic
    fun getTargetModuleResidesOn(module: Module): TargetConfigurationWithLocalFsAccess? =
      EP_NAME.extensionList.firstNotNullOfOrNull { it.getTargetModuleResidesOnImpl(module) }
  }
}

/**
 * The Eel of a target that is not an Eel target itself.
 *
 * @property descriptor the Eel that runs the processes of the target
 * @property syncFolders the local directories that the target keeps in sync with a directory on its machine
 */
@ApiStatus.Internal
class TargetEelAccess(val descriptor: EelDescriptor, val syncFolders: Map<Path, EelPath>)

/**
 * The eel of an SDK without a target, if it is not the local eel. It is the eel of the home path of the SDK.
 * Some callers of the factory run on the EDT, for example the skeleton generator in a test setup.
 * So this reads only the home path, and does not detect the interpreter.
 */
private fun Sdk.remoteEelOrNull(): EelDescriptor? =
  Path.of(homePath!!).getEelDescriptor().takeIf { it != LocalEelDescriptor }
