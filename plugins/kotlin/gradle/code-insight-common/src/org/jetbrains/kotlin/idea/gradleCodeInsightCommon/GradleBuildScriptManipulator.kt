// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

@file:JvmName("GradleBuildScriptManipulatorUtils")

package org.jetbrains.kotlin.idea.gradleCodeInsightCommon

import com.intellij.modcommand.ModCommand
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.ExternalLibraryDescriptor
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.SyntaxTraverser
import org.gradle.util.GradleVersion
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.config.JvmTarget
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.idea.base.facet.isMultiPlatformModule
import org.jetbrains.kotlin.idea.base.util.module
import org.jetbrains.kotlin.idea.compiler.configuration.IdeKotlinVersion
import org.jetbrains.kotlin.idea.configuration.ChangedConfiguratorFiles
import org.jetbrains.kotlin.idea.configuration.getJvmTargetNumber
import org.jetbrains.kotlin.idea.configuration.getRepositoryForVersion
import org.jetbrains.kotlin.idea.facet.KotlinFacet
import org.jetbrains.kotlin.idea.projectConfiguration.RepositoryDescription
import org.jetbrains.kotlin.tools.projectWizard.compatibility.GradleToPluginsCompatibilityStore
import org.jetbrains.plugins.gradle.frameworkSupport.settingsScript.isFoojayPluginSupported

val SCRIPT_PRODUCTION_DEPENDENCY_STATEMENTS: Set<String> =
    setOf("classpath", "compile", "api", "implementation", "compileOnly", "runtimeOnly")
    @ApiStatus.Internal get

val FOOJAY_RESOLVER_NAME: String = "org.gradle.toolchains.foojay-resolver"
    @ApiStatus.Internal get

val FOOJAY_RESOLVER_CONVENTION_NAME: String = "org.gradle.toolchains.foojay-resolver-convention"
    @ApiStatus.Internal get

class DefinedKotlinPluginManagementVersion(
    val parsedVersion: IdeKotlinVersion?
)

const val COMPILER_OPTIONS: String = "compilerOptions"

/**
 * Repository resolution strategy configured by `dependencyResolutionManagement.repositoriesMode`.
 */
enum class SettingsRepositoriesMode {
    /**
     * Repositories should be added to project build scripts.
     */
    PREFER_PROJECT,

    /**
     * Repositories declared in project build scripts are ignored.
     * Repositories should be added to the settings script.
     */
    PREFER_SETTINGS,

    /**
     * Declaring repositories in project build scripts causes the build to fail.
     * Repositories should be added to the settings script.
     */
    FAIL_ON_PROJECT_REPOS,
}

interface GradleBuildScriptManipulator<out Psi : PsiFile> {
    fun isApplicable(file: PsiFile): Boolean

    val scriptFile: Psi
    val preferNewSyntax: Boolean
    val kaptDependenciesManipulator: KaptGradleDependenciesManipulator?

    fun usesOldSyntax(kotlinPluginName: String): Boolean
    fun isConfiguredWithOldSyntax(kotlinPluginName: String): Boolean
    fun isConfigured(kotlinPluginExpression: String): Boolean

    /**
     * Returns true if the Kotlin plugin is applied with the "apply false" argument, for example:
     * ```
     * plugins {
     *    kotlin("jvm") apply false
     * }
     * ```
     */
    fun hasKotlinPluginApplyFalse(): Boolean

    fun hasRepositoryConfiguredInScope(scopeNames: List<String>): Boolean

    fun configureBuildScripts(
        kotlinPluginName: String,
        kotlinPluginExpression: String,
        addVersion: Boolean,
        version: IdeKotlinVersion,
        jvmTarget: String?,
        changedFiles: ChangedConfiguratorFiles
    )

    fun configurePluginInPluginsGroup(
        kotlinPluginExpression: String,
        addVersion: Boolean,
        version: IdeKotlinVersion,
        applyFalse: Boolean,
        changedFiles: ChangedConfiguratorFiles
    )

    fun configurePluginOptions(
        kotlinPluginName: String,
        changedFiles: ChangedConfiguratorFiles,
        vararg options: String
    )

    fun configureProjectBuildScript(kotlinPluginName: String, version: IdeKotlinVersion): Boolean

    fun configureSettingsFile(kotlinPluginName: String, version: IdeKotlinVersion): Boolean

    fun getKotlinVersion(): IdeKotlinVersion?

    fun hasExplicitlyDefinedKotlinVersion(): Boolean

    fun findAndRemoveKotlinVersionFromBuildScript(): Boolean

    /**
     * Returns a non-null value if the Kotlin version was defined in the pluginManagement block.
     * The returned object contains the parsedVersion, or null if the expression used to define the version could not be parsed.
     */
    fun findKotlinPluginManagementVersion(): DefinedKotlinPluginManagementVersion?

    fun changeLanguageFeatureConfiguration(feature: LanguageFeature, state: LanguageFeature.State, forTests: Boolean): PsiElement?

    fun changeLanguageVersion(version: String, forTests: Boolean): PsiElement?

    fun changeApiVersion(version: String, forTests: Boolean): PsiElement?

    fun addKotlinLibraryToModuleBuildScript(
        targetModule: Module?,
        scope: DependencyScope,
        libraryDescriptor: ExternalLibraryDescriptor
    )

    fun addKotlinLibraryToModuleBuildScriptModCommand(
        targetModule: Module?,
        scope: DependencyScope,
        libraryDescriptor: ExternalLibraryDescriptor
    ): ModCommand = ModCommand.nop()

    /**
     * Finds a "parent" block containing the current element with the [name] – be it a closure block or the whole line containing the [name].
     * For example, for "languageVersion.set..." from "java.toolchain.languageVersion.set(JavaLanguageVersion.of(11))"
     * its parent with the name "toolchain" is this whole line.
     * Returns the lambda closure of the block or the line itself, or null if nothing was found.
     */
    fun PsiElement.findParentBlock(name: String): PsiElement?

    private fun PsiElement.hasJavaToolchain(): Boolean {
        return getAllVariableStatements("languageVersion")
            .any { it.findParentBlock("toolchain") != null }
    }

    /**
     * Returns all the expressions assigned to [variableName] anywhere inside the element,
     * either by being assigned directly, using a setter, or calling the property's set function.
     * The expressions are returned in the order they appear within the element.
     */
    fun PsiElement.getAllVariableStatements(variableName: String): List<PsiElement>

    fun addKotlinToolchain(targetVersionNumber: String)

    fun addKotlinExtendedDslToolchain(targetVersionNumber: String)

    fun changeKotlinTaskParameter(
        parameterName: String,
        parameterValue: String,
        forTests: Boolean,
        kotlinVersion: IdeKotlinVersion
    ): PsiElement?

    fun PsiElement.configureToolchainOrKotlinCompilerOptions(
        jvmTarget: String?,
        kotlinVersion: IdeKotlinVersion,
        gradleVersion: GradleVersionInfo,
        changedFiles: ChangedConfiguratorFiles
    ) {
        if (hasJavaToolchain() || jvmTarget == null) {
            // Java toolchain does the same as the Kotlin toolchain,
            // jvmTarget equals null for old Kotlin versions, see KotlinProjectConfigurationUtils.kt#getDefaultJvmTarget()
            return
        }
        containingFile?.let {
            changedFiles.storeOriginalFileContent(it)
        }

        val rawGradleVersion = (gradleVersion as? GradleVersionProvider.OpaqueGradleVersion)?.raw ?: return
        val useToolchain =
            isFoojayPluginSupported(rawGradleVersion)
                    && kotlinVersion.compare("1.5.30") >= 0 && jvmTargetIsAtLeast(jvmTarget, minimum = 8)

        val targetVersion = getJvmTargetVersion(jvmTarget, kotlinVersion, useToolchain)

        if (useToolchain) {
            getAllVariableStatements("sourceCompatibility").forEach { psiElement -> psiElement.delete() }
            getAllVariableStatements("targetCompatibility").forEach { psiElement -> psiElement.delete() }

            if (kotlinVersion.compare("1.7.20") >= 0) {
                addKotlinToolchain(targetVersion)
            } else {
                addKotlinExtendedDslToolchain(targetVersion)
            }
            val gradleToPluginsCompatibilityStore = GradleToPluginsCompatibilityStore.getInstance()
            val foojayVersion = gradleToPluginsCompatibilityStore.getFoojayVersion(rawGradleVersion) ?: return
            addFoojayPlugin(changedFiles, foojayVersion)
        } else {
            changeKotlinTaskParameter("jvmTarget", targetVersion, forTests = false, kotlinVersion)
            changeKotlinTaskParameter("jvmTarget", targetVersion, forTests = true, kotlinVersion)
        }
    }

    private fun jvmTargetIsAtLeast(jvmTarget: String, minimum: Int): Boolean {
        val targetVersionNumber = getJvmTargetNumber(jvmTarget) ?: return false
        return targetVersionNumber >= minimum
    }

    private fun getJvmTargetVersion(
        jvmTarget: String,
        version: IdeKotlinVersion,
        useToolchain: Boolean
    ): String {
        var targetVersion = jvmTarget

        val targetVersionNumber = getJvmTargetNumber(jvmTarget) ?: return targetVersion

        // Kotlin 1.7.0+ and toolchains only support JVM target = 1.8+
        if (version.compare("1.7.0") >= 0 || useToolchain) {
            if (targetVersionNumber < 8) {
                targetVersion = JvmTarget.JVM_1_8.description
            }
        }

        if (useToolchain) {
            targetVersion = targetVersion.removePrefix("1.")
        }
        return targetVersion
    }

    // For settings.gradle/settings.gradle.kts

    /**
     * Returns the repository mode configured in `dependencyResolutionManagement.repositoriesMode`,
     * or [SettingsRepositoriesMode.PREFER_PROJECT] if it is not configured.
     */
    fun getSettingsRepositoriesMode(): SettingsRepositoriesMode

    /**
     * Adds all dependency repositories required for the given Kotlin version.
     *
     * This always adds Maven Central and, for EAP or dev Kotlin versions,
     * also adds the corresponding Kotlin repository.
     */
    fun addDependencyRepositories(version: IdeKotlinVersion) {
        getRepositoryForVersion(version)?.let(::addDependencyRepository)
        addMavenCentralDependencyRepository()
    }

    /**
     * Adds Maven Central to `dependencyResolutionManagement.repositories`
     * if it is not already present.
     */
    fun addMavenCentralDependencyRepository()

    /**
     * Adds the specified repository to `dependencyResolutionManagement.repositories`
     * if it is not already present.
     *
     * Requires `dependencyResolutionManagement` to exist.
     */
    fun addDependencyRepository(repository: RepositoryDescription)

    /**
     * Adds Maven Central to `pluginManagement.repositories`
     * if it is not already present.
     */
    fun addMavenCentralPluginRepository()

    /**
     * Adds the specified repository to `pluginManagement.repositories`
     * if it is not already present.
     */
    fun addPluginRepository(repository: RepositoryDescription)

    fun addResolutionStrategy(pluginId: String)

    fun addFoojayPlugin(changedFiles: ChangedConfiguratorFiles, foojayVersion: String)

    fun addFoojayPlugin(settingsFile: PsiFile, foojayVersion: String)
}

/**
 * Whether the Gradle project of this build script applies the Kotlin Multiplatform plugin.
 *
 * The Kotlin facets of the imported modules give the answer.
 * Before the import, the script code outside the comments must name the plugin.
 */
fun GradleBuildScriptManipulator<*>.usesNewMultiplatform(): Boolean = runReadAction {
    scriptFile.module?.usesKotlinMultiplatformByFacets() ?: scriptFile.codeTextWithoutComments().contains("multiplatform")
}

/**
 * Returns `null` when no module of this Gradle project has a Kotlin facet.
 */
private fun Module.usesKotlinMultiplatformByFacets(): Boolean? {
    val externalProjectPath = ExternalSystemApiUtil.getExternalProjectPath(this) ?: return null
    val kotlinModules = ModuleManager.getInstance(project).modules.filter { module ->
        KotlinFacet.get(module) != null &&
                FileUtil.pathsEqual(ExternalSystemApiUtil.getExternalProjectPath(module), externalProjectPath)
    }
    if (kotlinModules.isEmpty()) return null
    return kotlinModules.any { it.isMultiPlatformModule }
}

private fun PsiFile.codeTextWithoutComments(): String {
    val text = StringBuilder()
    SyntaxTraverser.psiTraverser(this)
        .expand { it !is PsiComment }
        .filter { it.firstChild == null && it !is PsiComment }
        .forEach { text.append(it.text) }
    return text.toString()
}

val MIN_GRADLE_VERSION_FOR_NEW_PLUGIN_SYNTAX: GradleVersion = GradleVersion.version("4.4")
    @ApiStatus.Internal get

fun GradleBuildScriptManipulator<*>.useNewSyntax(kotlinPluginName: String, gradleVersion: GradleVersionInfo): Boolean {
    if (!preferNewSyntax) return false

    if (gradleVersion < GradleVersionProvider.getVersion(MIN_GRADLE_VERSION_FOR_NEW_PLUGIN_SYNTAX.version)) return false

    if (usesOldSyntax(kotlinPluginName)) return false

    val fileText = runReadAction { scriptFile.text }
    val hasOldApply = fileText.contains("apply plugin:")

    return !hasOldApply
}

fun LanguageFeature.State.assertApplicableInMultiplatform() {
    if (this == LanguageFeature.State.DISABLED)
        throw UnsupportedOperationException("Disabling the language feature is unsupported for multiplatform")
}
