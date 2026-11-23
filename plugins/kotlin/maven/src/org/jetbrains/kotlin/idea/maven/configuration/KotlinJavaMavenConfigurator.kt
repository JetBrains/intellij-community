// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.maven.configuration

import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.module.Module
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.psi.PsiFile
import com.intellij.psi.search.FileTypeIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.lang.JavaVersion
import org.jetbrains.idea.maven.dom.MavenDomProjectProcessorUtils
import org.jetbrains.idea.maven.dom.MavenPropertyResolver
import org.jetbrains.idea.maven.dom.model.MavenDomPlugin
import org.jetbrains.idea.maven.project.MavenProject
import org.jetbrains.idea.maven.project.MavenProjectsManager
import org.jetbrains.kotlin.config.JvmTarget
import org.jetbrains.kotlin.idea.compiler.configuration.IdeKotlinVersion
import org.jetbrains.kotlin.idea.configuration.NotificationMessageCollector
import org.jetbrains.kotlin.idea.configuration.addStdlibToJavaModuleInfo
import org.jetbrains.kotlin.idea.configuration.hasKotlinJvmRuntimeInScope
import org.jetbrains.kotlin.idea.maven.KotlinMavenBundle
import org.jetbrains.kotlin.idea.maven.PomFile
import org.jetbrains.kotlin.idea.projectConfiguration.getDefaultJvmTarget
import org.jetbrains.kotlin.platform.TargetPlatform
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.utils.PathUtil.KOTLIN_JAVA_STDLIB_NAME

class KotlinJavaMavenConfigurator : KotlinMavenConfigurator(TEST_LIB_ID, false, NAME, PRESENTABLE_TEXT) {

    override fun isKotlinModule(module: Module): Boolean =
        hasKotlinJvmRuntimeInScope(module)

    override fun isRelevantGoal(goalName: String): Boolean =
        goalName == PomFile.KotlinGoals.Compile

    override fun getStdlibArtifactId(module: Module, version: IdeKotlinVersion): String {
        return KOTLIN_JAVA_STDLIB_NAME
    }

    private fun hasJavaFiles(module: Module): Boolean {
        return FileTypeIndex.containsFileOfType(JavaFileType.INSTANCE, GlobalSearchScope.moduleScope(module))
    }

    override fun createExecutions(pomFile: PomFile, kotlinPlugin: MavenDomPlugin, module: Module, kotlinVersion: String?) {
        createExecution(pomFile, kotlinPlugin, PomFile.DefaultPhases.Compile, PomFile.KotlinGoals.Compile, module, false, kotlinVersion)
        createExecution(
            pomFile,
            kotlinPlugin,
            PomFile.DefaultPhases.TestCompile,
            PomFile.KotlinGoals.TestCompile,
            module,
            true,
            kotlinVersion
        )

        if (hasJavaFiles(module) || pomFile.hasJavacPlugin()) {
            pomFile.addJavacExecutions(module, kotlinPlugin)
        }
    }

    override fun configurePlugin(pom: PomFile, plugin: MavenDomPlugin, module: Module, version: IdeKotlinVersion?) {
        if (version == null) return
        val sdk = ModuleRootManager.getInstance(module).sdk
        val configuredJvmTarget = findConfiguredKotlinJvmTarget(pom, plugin, module)
        val sdkFeature = if (sdk?.sdkType is JavaSdk) {
            JavaVersion.tryParse(sdk.versionString)?.feature?.takeIf { it >= 8 }
        } else null
        val hasConfiguredJavaCompilerLevel = pom.hasConfiguredJavaCompilerLevel(module)
        val javaCompilerLevel =
            pom.getMissingJavaCompilerLevel(plugin, sdkFeature, version, configuredJvmTarget, hasConfiguredJavaCompilerLevel)
        val jvmTargetVersion = when {
            configuredJvmTarget != null -> null
            // Kotlin Maven Plugin 2.4.0+ aligns jvmTarget from project properties and global maven-compiler-plugin config.
            // It ignores <executions>. See https://kotlinlang.org/docs/whatsnew24.html.
            plugin.extensions.value == true &&
            version.kotlinVersion >= MIN_KOTLIN_VERSION_WITH_AUTOMATIC_JVM_TARGET_ALIGNMENT &&
            pom.hasConfiguredJavaCompilerLevel(module, forKotlinAlignment = true) -> null
            else -> {
                val mavenCompilerProperty = findMavenCompilerProperty(pom, module)
                if (mavenCompilerProperty != null &&
                    mavenCompilerProperty.second in JvmTarget.entries.map { it.description }
                ) {
                    "\${${mavenCompilerProperty.first}}"
                } else {
                    javaCompilerLevel?.description ?: getDefaultJvmTarget(sdk, version)?.description
                }
            }
        }
        val javaProperties = when {
            javaCompilerLevel == null -> emptyMap()
            sdkFeature == 8 -> mapOf(
                "maven.compiler.source" to javaCompilerLevel.description,
                "maven.compiler.target" to javaCompilerLevel.description
            )
            else -> mapOf("maven.compiler.release" to javaCompilerLevel.description.removePrefix("1."))
        }

        javaProperties.forEach { (name, value) -> pom.addProperty(name, value) }
        if (jvmTargetVersion != null) pom.addPluginConfiguration(plugin, "jvmTarget", jvmTargetVersion)
    }

    /**
     * Returns the Kotlin JVM target that the user set, or `null` if the user set none.
     *
     * The order is the `<jvmTarget>` tag, the `<jdkRelease>` tag, the `kotlin.compiler.jvmTarget` property,
     * and the `kotlin.compiler.jdkRelease` property, because the plugin configuration overrides a property.
     * A property counts when a POM file sets it: the POM, an active profile, or a parent POM.
     * A property in the effective model alone does not count,
     * because Kotlin Maven Plugin 2.4.0+ with extensions writes `kotlin.compiler.jvmTarget` there itself.
     */
    private fun findConfiguredKotlinJvmTarget(pom: PomFile, plugin: MavenDomPlugin, module: Module): String? {
        val configuration = plugin.configuration.xmlTag
        val configuredTag = listOf("jvmTarget", "jdkRelease").firstNotNullOfOrNull { tagName ->
            configuration?.findFirstSubTag(tagName)?.value?.text?.trim()?.takeIf { it.isNotEmpty() }
        }
        if (configuredTag != null) return configuredTag
        val propertyValue = listOf("kotlin.compiler.jvmTarget", "kotlin.compiler.jdkRelease").firstNotNullOfOrNull { propertyName ->
            MavenDomProjectProcessorUtils.searchProperty(propertyName, pom.domModel, module.project)?.value?.text
        } ?: return null
        return resolveMavenValue(pom, MavenProjectsManager.getInstance(module.project).findProject(module), propertyValue)
    }

    private fun findMavenCompilerProperty(pom: PomFile, module: Module): Pair<String, String>? {
        val mavenProject = MavenProjectsManager.getInstance(module.project).findProject(module)
        return listOf("maven.compiler.release", "maven.compiler.target")
            .firstNotNullOfOrNull { propertyName ->
                val value = pom.findProperty(propertyName)?.value?.text
                    ?: mavenProject?.properties?.getProperty(propertyName)
                value?.let { propertyName to resolveMavenValue(pom, mavenProject, it) }
            }
    }

    private fun resolveMavenValue(pom: PomFile, mavenProject: MavenProject?, value: String): String {
        // MavenPropertyResolver treats java.version as the module JDK, so prefer the POM property value.
        val javaVersion = pom.findProperty("java.version")?.value?.text
            ?: mavenProject?.properties?.getProperty("java.version")
        val valueToResolve = if (javaVersion == null) value else value.replace("\${java.version}", javaVersion)
        return MavenPropertyResolver.resolve(valueToResolve, pom.domModel).trim()
    }

    private fun PomFile.getMissingJavaCompilerLevel(
        plugin: MavenDomPlugin,
        sdkFeature: Int?,
        version: IdeKotlinVersion,
        configuredJvmTarget: String?,
        hasConfiguredJavaCompilerLevel: Boolean
    ): JvmTarget? {
        if (plugin.extensions.value != true || sdkFeature == null || hasConfiguredJavaCompilerLevel) return null
        if (configuredJvmTarget != null) {
            val resolvedTarget = MavenPropertyResolver.resolve(configuredJvmTarget, domModel).trim()
            return JvmTarget.fromString(resolvedTarget)?.takeIf { it.description.removePrefix("1.").toInt() <= sdkFeature }
        }
        val maxJvmTarget = DEFAULT_KOTLIN_MAX_JVM_TARGET_DATA.getMaxJvmTarget(version) ?: 8
        return getJvmTarget(minOf(sdkFeature, maxJvmTarget))
    }

    private fun getJvmTarget(feature: Int): JvmTarget? =
        JvmTarget.supportedValues().filter { it.description.removePrefix("1.").toInt() <= feature }.maxOrNull()

    private fun PomFile.hasConfiguredJavaCompilerLevel(module: Module, forKotlinAlignment: Boolean = false): Boolean {
        val propertyNames = if (forKotlinAlignment) {
            listOf("maven.compiler.release", "maven.compiler.target")
        } else {
            listOf("maven.compiler.release", "maven.compiler.source", "maven.compiler.target")
        }
        if (propertyNames.any { findProperty(it) != null }) {
            return true
        }

        val configurationNames = if (forKotlinAlignment) listOf("release", "target") else listOf("release", "source", "target")
        val localPlugin = findPlugin(javacMavenId)
        val localConfigurations = buildList {
            addAll(listOfNotNull(localPlugin?.configuration?.xmlTag))
            if (!forKotlinAlignment) addAll(localPlugin?.executions?.executions.orEmpty().mapNotNull { it.configuration.xmlTag })
        }
        if (localConfigurations.any { configuration -> configurationNames.any { configuration.findFirstSubTag(it) != null } }) {
            return true
        }

        val mavenProject = MavenProjectsManager.getInstance(module.project).findProject(module) ?: return false
        if (propertyNames.any { mavenProject.properties.getProperty(it) != null }) {
            return true
        }

        val effectivePlugin = mavenProject.findPlugin(javacMavenId.groupId, javacMavenId.artifactId) ?: return false
        val effectiveConfigurations = buildList {
            addAll(listOfNotNull(effectivePlugin.configurationElement))
            if (!forKotlinAlignment) addAll(effectivePlugin.executions.mapNotNull { it.configurationElement })
        }
        return effectiveConfigurations.any { configuration -> configurationNames.any { configuration.getChild(it) != null } }
    }

    override fun configureModule(module: Module, file: PsiFile, version: IdeKotlinVersion, collector: NotificationMessageCollector): Boolean {
        if (!super.configureModule(module, file, version, collector)) {
            return false
        }

        addStdlibToJavaModuleInfo(module, collector)
        return true
    }

    override val targetPlatform: TargetPlatform
        get() = JvmPlatforms.unspecifiedJvmPlatform

    companion object {
        private const val NAME = "maven"
        private val MIN_KOTLIN_VERSION_WITH_AUTOMATIC_JVM_TARGET_ALIGNMENT = IdeKotlinVersion.get("2.4.0").kotlinVersion
        const val TEST_LIB_ID: String = "kotlin-test"
        const val JUNIT_TEST_LIB_ID: String = "kotlin-test-junit"
        private val PRESENTABLE_TEXT get() = KotlinMavenBundle.message("configure.java.with.maven")
    }
}
