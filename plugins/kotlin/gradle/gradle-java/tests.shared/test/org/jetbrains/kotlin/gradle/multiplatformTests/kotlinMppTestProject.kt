// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.gradle.multiplatformTests

import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.io.toCanonicalPath
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.utils.io.deleteRecursively
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.DevModeTestFeature
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.DevModeTweaksImpl
import org.jetbrains.kotlin.idea.codeInsight.gradle.KotlinGradlePluginVersions
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleImportingTestFixture
import org.jetbrains.kotlin.idea.codeMetaInfo.clearTextFromDiagnosticMarkup
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.konan.target.HostManager
import org.jetbrains.kotlin.tooling.core.isDev
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.walk
import kotlin.io.path.writeText

private val LOG = Logger.getInstance("#org.jetbrains.kotlin.gradle.multiplatformTests.kotlinMppTestProject")

private const val IOS_TARGET_PLACEHOLDER = "{{iosTargetPlaceholder}}"

private val AGP_9_COMPATIBILITY_PROPERTIES = """
    # AGP 9+ compatibility properties
    android.builtInKotlin=false
    android.newDsl=false
    kotlin.native.ignoreDisabledTargets=true
""".trimIndent()

private val HIERARCHY_TEMPLATE_COMPATIBILITY_PROPERTIES = """
    # Kotlin 2.1+ iOS test compatibility properties
    kotlin.mpp.applyDefaultHierarchyTemplate=false
""".trimIndent()

fun createLocalPropertiesFiles(
    testProjectRoot: Path,
    testDataDirectory: Path,
    gradleJdkHome: String,
    testProperties: KotlinMppTestProperties,
    testDisposable: Disposable,
) {
    val content = localPropertiesContent(gradleJdkHome, testProperties, testDisposable)
    for (buildRoot in collectBuildRoots(testProjectRoot, testDataDirectory)) {
        val target = buildRoot.resolve("local.properties")
        target.parent.createDirectories()
        target.writeText(content)
        VirtualFileManager.getInstance().refreshAndFindFileByNioPath(target)
    }
}

private fun collectBuildRoots(testProjectRoot: Path, testDataDirectory: Path): Set<Path> = buildSet {
    add(testProjectRoot)
    testDataDirectory.walk()
        .filter { it.isRegularFile() && (it.name == "settings.gradle" || it.name == "settings.gradle.kts") }
        .forEach { add(testProjectRoot.resolve(testDataDirectory.relativize(it.parent))) }
}

private fun applyCompatibilityProperties(
    testProjectRoot: Path,
    testDataDirectory: Path,
    testProperties: KotlinMppTestProperties,
) {
    val needsHierarchyTemplateCompatibility = testProperties.kotlinVersion.version >= KotlinGradlePluginVersions.V_2_1_0
            && testDataUsesIosTargetPlaceholder(testDataDirectory)
    val isAgp9OrHigher = testProperties.agpVersion.isAgp9OrHigher()
    if (!isAgp9OrHigher && !needsHierarchyTemplateCompatibility) return

    for (buildRoot in collectBuildRoots(testProjectRoot, testDataDirectory)) {
        val gradleProperties = buildRoot.resolve("gradle.properties")
        if (isAgp9OrHigher) {
            appendCompatibilityPropertiesIfMissing(gradleProperties, AGP_9_COMPATIBILITY_PROPERTIES)
        }
        if (needsHierarchyTemplateCompatibility) {
            appendCompatibilityPropertiesIfMissing(gradleProperties, HIERARCHY_TEMPLATE_COMPATIBILITY_PROPERTIES)
        }
        VirtualFileManager.getInstance().refreshAndFindFileByNioPath(gradleProperties)
    }
}

private fun localPropertiesContent(
    gradleJdkHome: String,
    testProperties: KotlinMppTestProperties,
    testDisposable: Disposable,
): String = buildString {
    appendLine("sdk.dir=${KotlinTestUtils.getAndroidSdkSystemIndependentPath()}")
    appendLine("org.gradle.java.home=$gradleJdkHome")
    val agpVersion = testProperties.agpVersion
    if (agpVersion != null) {
        appendLine(agpVersion)
    }
    if (GradleImportingTestFixture.IS_UNDER_TEAMCITY && testProperties.kotlinVersion.version.isDev) {
        when {
            HostManager.hostIsMac -> "KOTLIN_NATIVE_PREBUILT_MACOS_AARCH64"
            HostManager.hostIsLinux -> "KOTLIN_NATIVE_PREBUILT_LINUX_X86_64"
            else -> null
        }?.let { env ->
            val kotlinNativeHome = System.getenv(env)
            if (kotlinNativeHome == null) {
                LOG.warn("$env is not set")
                return@let
            }

            val kotlinNativeHomeDir = Path(kotlinNativeHome)
            check(kotlinNativeHomeDir.isDirectory()) {
                "$env points to a non-existing directory: $kotlinNativeHome"
            }

            VfsRootAccess.allowRootAccess(testDisposable, kotlinNativeHome)
            appendLine("kotlin.native.home=$kotlinNativeHome")
        }
    }
}

private fun testDataUsesIosTargetPlaceholder(testDataDirectory: Path): Boolean {
    return testDataDirectory.walk()
        .filter { it.isRegularFile() && (it.name == "build.gradle" || it.name == "build.gradle.kts") }
        .any { IOS_TARGET_PLACEHOLDER in it.readText() }
}

fun configureByFiles(
    testProjectRoot: Path,
    testDataDirectory: Path,
    testConfiguration: TestConfiguration,
    testProperties: KotlinTestProperties,
    testFeatures: List<TestFeature<*>>
) {
    assert(testDataDirectory.exists()) { "Directory ${testDataDirectory} doesn't exist" }
    val devModeConfig = testConfiguration.getConfiguration(DevModeTestFeature)
    val writeTestProjectTo = devModeConfig.writeTestProjectTo?.toPath()
    val rootForProjectCopy = computeRootForProjectCopy(writeTestProjectTo, devModeConfig, testDataDirectory.name)
    rootForProjectCopy?.createDirectories()

    WriteAction.runAndWait<Throwable> {
        testDataDirectory.walk()
            .filter { it.isRegularFile() }
            .filterNot { it.name.endsWith(KotlinGradleImportingTestFixture.AFTER_SUFFIX) }
            .forEach { source ->
                val relativePath = testDataDirectory.relativize(source).toCanonicalPath()

                val text = source.readText()
                    .let(StringUtil::convertLineSeparators)
                    .let(::clearTextFromDiagnosticMarkup)
                    .let { testProperties.substituteKotlinTestPropertiesInText(it, source.toFile()) }
                    .let { initial ->
                        testFeatures.fold(initial) { text, feature ->
                            feature.preprocessFile(source.toFile(), text) ?: text
                        }
                    }

                val target = testProjectRoot.resolve(relativePath)
                val textToWrite = text + target.takeIf { it.exists() }?.let { "\n" + it.readText() }.orEmpty()

                target.parent.createDirectories()
                target.writeText(textToWrite)

                rootForProjectCopy?.resolve(relativePath)?.also { copy ->
                    copy.parent.createDirectories()
                    copy.writeText(textToWrite)
                }

                VirtualFileManager.getInstance()
                    .refreshAndFindFileByNioPath(target)!!
                    .putUserData(VfsTestUtil.TEST_DATA_FILE_PATH, source.toCanonicalPath())
            }

        val gradleProperties = testProjectRoot.resolve("gradle.properties")
        if (gradleProperties.exists() && rootForProjectCopy != null) {
            val copy = rootForProjectCopy.resolve("gradle.properties")
            if (!copy.exists()) {
                copy.writeText(gradleProperties.readText())
            }
        }

        (testProperties as? KotlinMppTestProperties)?.let {
            applyCompatibilityProperties(testProjectRoot, testDataDirectory, it)
            rootForProjectCopy?.let { projectCopyRoot ->
                applyCompatibilityProperties(projectCopyRoot, testDataDirectory, it)
            }
        }
    }
}

private fun appendCompatibilityPropertiesIfMissing(gradleProperties: Path, contentToAppend: String) {
    val existing = gradleProperties.takeIf { it.exists() }?.readText().orEmpty()
    val existingLines = existing.lineSequence().toSet()
    val candidateLines = contentToAppend.lineSequence().filter { it.isNotBlank() }.toList()
    val missingProperties = candidateLines.filter { !it.startsWith("#") && it !in existingLines }
    if (missingProperties.isEmpty()) return

    val missingComments = candidateLines.filter { it.startsWith("#") && it !in existingLines }
    val separator = when {
        existing.isBlank() -> ""
        existing.endsWith('\n') -> "\n"
        else -> "\n\n"
    }
    gradleProperties.writeText(existing + separator + (missingComments + missingProperties).joinToString("\n") + "\n")
}

private fun computeRootForProjectCopy(
    writeTestProjectTo: Path?,
    devModeConfig: DevModeTweaksImpl,
    testDirectoryName: String
): Path? {
    if (writeTestProjectTo == null) return null

    val rootForProjectCopy = writeTestProjectTo.resolve(testDirectoryName)

    when {
        !writeTestProjectTo.isDirectory() ->
            error("Trying to write test project to ${writeTestProjectTo}, but it's not a directory")

        rootForProjectCopy.exists() && devModeConfig.overwriteExistingProjectCopy ->
            rootForProjectCopy.deleteRecursively()

        rootForProjectCopy.exists() && rootForProjectCopy.listDirectoryEntries().isNotEmpty()
                && !devModeConfig.overwriteExistingProjectCopy ->
            error("Asked to write test project to ${rootForProjectCopy}, but it's not empty and 'overwriteExisting = true' isn't specified")
    }

    return rootForProjectCopy
}
