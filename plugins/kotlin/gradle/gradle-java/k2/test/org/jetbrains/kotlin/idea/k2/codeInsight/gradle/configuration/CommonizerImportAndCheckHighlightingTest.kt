// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeInsight.gradle.configuration

import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.externalSystem.model.project.LibraryLevel
import com.intellij.openapi.project.rootManager
import com.intellij.openapi.roots.DependencyScope.COMPILE
import com.intellij.openapi.roots.DependencyScope.PROVIDED
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.codeInsight.gradle.KotlinGradlePluginVersions
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleImportingTestFixture
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinPluginVersionParam
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.MultiplePluginVersionsSource
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleImportingFixture
import org.jetbrains.kotlin.tooling.core.KotlinToolingVersion
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.util.Locale
import java.util.function.Consumer

@TestApplication
@ParameterizedClass(name = KotlinGradleImportingTestFixture.KOTLIN_AND_GRADLE_PARAMETERS_NAME, quoteTextArguments = false)
@MultiplePluginVersionsSource
class CommonizerImportAndCheckHighlightingTest(gradleVersion: String, kotlinPluginVersionParam: KotlinPluginVersionParam) {

    private val kotlinGradle by kotlinGradleImportingFixture(gradleVersion, kotlinPluginVersionParam) {
        it.testDataDirName = "multiplatform/commonizerImportAndCheckHighlighting"
        it.importing = Consumer { importingOptions ->
            importingOptions.beforeSetUp = Runnable {
                val testedVersions = setOf(KotlinGradlePluginVersions.latestStable, KotlinGradlePluginVersions.latestPinned)
                Assumptions.assumeTrue(
                    kotlinPluginVersionParam.version in testedVersions,
                    "CommonizerImportAndCheckHighlightingTest only runs against $testedVersions but got: ${kotlinPluginVersionParam.version}",
                )
            }
        }
    }
    private val kotlinPluginVersion get() = kotlinGradle.kotlinPluginVersion

    @Test
    @Disabled("KTIJ-38760")
    fun testWithPosix() {
        kotlinGradle.configureByFiles()
        kotlinGradle.importProject(false)
        val highlightingCheck = kotlinGradle.createHighlightingCheck()

        kotlinGradle.checkProjectStructure(false, false, false) {
            val scope = if (kotlinGradle.isKgpDependencyResolutionEnabled()) COMPILE else PROVIDED

            module("project.p1.nativeMain") {
                highlightingCheck(module)
                libraryDependencyByUrl(Regex(""".*cinterop-withPosix.*"""), scope)
                libraryDependencyByUrl(Regex(""".*posix.*"""), scope)
            }

            module("project.p1.appleAndLinuxMain") {
                if (SystemInfo.isMac || SystemInfo.isLinux) {
                    highlightingCheck(module)
                    libraryDependencyByUrl(Regex(""".*cinterop-withPosix.*"""), scope)
                    libraryDependencyByUrl(Regex(""".*posix.*"""), scope)
                }
            }

            module("project.p1.linuxMain") {
                if (SystemInfo.isMac || SystemInfo.isLinux) {
                    highlightingCheck(module)
                    libraryDependencyByUrl(Regex(""".*cinterop-withPosix.*"""), scope)
                    libraryDependencyByUrl(Regex(""".*posix.*"""), scope)
                }
            }

            module("project.p1.appleMain") {
                if (SystemInfo.isMac) {
                    highlightingCheck(module)
                    libraryDependencyByUrl(Regex(""".*cinterop-withPosix.*"""), scope)
                    libraryDependencyByUrl(Regex(""".*posix.*"""), scope)
                }
            }

            module("project.p1.iosArm64Main") {
                if (SystemInfo.isMac) {
                    highlightingCheck(module)
                    libraryDependencyByUrl(Regex(""".*[Cc]interop-withPosix.*"""), scope)
                    libraryDependencyByUrl(Regex(""".*posix.*"""), scope)
                }
            }

            module("project.p1.iosX64Main") {
                if (SystemInfo.isMac) {
                    highlightingCheck(module)
                    libraryDependencyByUrl(Regex(""".*[Cc]interop-withPosix.*"""), scope)
                    libraryDependencyByUrl(Regex(""".*posix.*"""), scope)
                }
            }

            module("project.p1.iosSimulatorArm64Main") {
                if (SystemInfo.isMac) {
                    highlightingCheck(module)
                    libraryDependencyByUrl(Regex(""".*[Cc]interop-withPosix.*"""), scope)
                    libraryDependencyByUrl(Regex(""".*posix.*"""), scope)
                }
            }

            module("project.p1.linuxArm64Main") {
                if (SystemInfo.isMac || SystemInfo.isLinux) {
                    highlightingCheck(module)
                    libraryDependencyByUrl(Regex(""".*[cC]interop-withPosix.*"""), scope)
                    if (kotlinPluginVersion.version < KotlinToolingVersion("1.5.30-dev")) {
                        libraryDependencyByUrl(Regex(""".*/\(linux_arm64, linux_x64\)/.*posix.*"""), scope)
                    }
                    libraryDependencyByUrl(Regex(""".*/linux_arm64/.*posix.*"""), scope)
                }
            }

            module("project.p1.linuxX64Main") {
                if (SystemInfo.isMac || SystemInfo.isLinux) {
                    highlightingCheck(module)
                    libraryDependencyByUrl(Regex(""".*[cC]interop-withPosix.*"""), scope)
                    if (kotlinPluginVersion.version < KotlinToolingVersion("1.5.30-dev")) {
                        libraryDependencyByUrl(Regex(""".*/\(linux_arm64, linux_x64\)/.*posix.*"""), scope)
                    }
                    libraryDependencyByUrl(Regex(""".*/linux_x64/.*posix.*"""), scope)
                }
            }

            module("project.p1.macosMain") {
                if (SystemInfo.isMac) {
                    highlightingCheck(module)
                    libraryDependencyByUrl(Regex(""".*[cC]interop-withPosix.*"""), scope)
                    if (kotlinPluginVersion.version < KotlinToolingVersion("1.5.30-dev")) {
                        libraryDependencyByUrl(Regex(""".*/\(.*macos_x64.*\)/.*posix.*"""), scope)
                    }
                    libraryDependencyByUrl(Regex(""".*/macos_x64/.*posix.*"""), scope)
                }
            }

            module("project.p1.windowsMain") {
                if (SystemInfo.isWindows) {
                    highlightingCheck(module)
                    libraryDependencyByUrl(Regex(""".*[cC]interop-withPosix.*"""), scope)
                    libraryDependencyByUrl(Regex(""".*posix.*"""), scope)
                }
            }
        }
    }

    @Test
    fun testSingleNativeTarget() {
        kotlinGradle.configureByFiles()
        kotlinGradle.importing.importProject()
        val highlightingCheck = kotlinGradle.createHighlightingCheck()

        kotlinGradle.checkProjectStructure(false, false, false) {
            val scope = if (kotlinGradle.isKgpDependencyResolutionEnabled()) COMPILE else PROVIDED

            module("project.p1.nativeMain") {
                highlightingCheck(module)
                libraryDependency(Regex("""Kotlin/Native.*posix.*"""), scope)
            }

            module("project.p1.commonMain") {
                highlightingCheck(module)
                libraryDependency(Regex("""Kotlin/Native.*posix.*"""), scope)
            }
        }
    }


    @Test
    fun testSingleSupportedNativeTargetDependencyPropagation() {
        kotlinGradle.configureByFiles()
        kotlinGradle.importing.importProject()
        val highlightingCheck = kotlinGradle.createHighlightingCheck(severityLevel = HighlightSeverity.ERROR)

        kotlinGradle.checkProjectStructure(false, false, false) {
            module("project.p1.commonMain") {
                highlightingCheck(module)
            }

            val scope = if (kotlinGradle.isKgpDependencyResolutionEnabled()) COMPILE else PROVIDED

            module("project.p1.nativeMainParent") {
                highlightingCheck(module)
                libraryDependencyByUrl(Regex(""".*posix.*"""), scope)
            }

            module("project.p1.nativeMain") {
                highlightingCheck(module)
                libraryDependencyByUrl(Regex(""".*posix.*"""), scope)
            }

            module("project.p1.nativePlatformMain") {
                highlightingCheck(module)

                val posixDependencies = module.rootManager.orderEntries.filterIsInstance<LibraryOrderEntry>().filter { entry ->
                    entry.library?.getUrls(OrderRootType.CLASSES)?.any { it.matches(Regex(""".*posix.*""")) } ?: false
                }

                if (posixDependencies.isEmpty()) {
                    report("Missing dependency on posix")
                }

                if (posixDependencies.size > 2) {
                    // Gradle plugin detail whether it decides to use commonized expect/actual, or just the original klib
                    report("Expected one or two dependencies on posix")
                }
            }
        }
    }


    @Test
    @TargetVersions("7.6.3+")
    fun testLibraryNamesAndLevel() {
        kotlinGradle.configureByFiles()
        kotlinGradle.importProject(true)

        kotlinGradle.checkProjectStructure(false, false, false) {
            module("project.p1.nativeMain") {

                /**
                 * Assert that a commonized Library, coming from the native distribution
                 * has a proper libraryName and is considered 'project level'
                 */
                run {
                    val posixLibraryNameRegex = kotlinGradle.nativeDistLibraryDependency("posix", libraryPlatform = null)

                    val posixEntriesMatchingNamingScheme = module.rootManager.orderEntries
                        .filterIsInstance<LibraryOrderEntry>()
                        .filter { it.libraryName.orEmpty().matches(posixLibraryNameRegex) }

                    assertEquals(
                        1,
                        posixEntriesMatchingNamingScheme.size, "Expected exactly one library matching the posix naming schema"
                    )

                    val posix = posixEntriesMatchingNamingScheme.single()

                    assertEquals(
                        LibraryLevel.PROJECT.name.lowercase(Locale.getDefault()),
                        posix.libraryLevel.lowercase(Locale.getDefault()),
                        "Expected posix being 'PROJECT' level",
                    )
                }

                /**
                 * Assert that a commonized library, coming from a project's c-interop
                 * has a proper libraryName and is *not* considered 'project level'
                 */
                run {
                    val withPosixLibraryNameRegex = Regex(
                        """(Gradle: )?project:p1-cinterop-withPosix.*\(linux_arm64, linux_x64, macos_x64, mingw_x64\).*"""
                    )

                    val libraryOrderEntries = module.rootManager.orderEntries
                        .filterIsInstance<LibraryOrderEntry>()

                    val withPosixEntriesMatchingNamingScheme = libraryOrderEntries
                        .filter { it.libraryName.orEmpty().matches(withPosixLibraryNameRegex) }

                    assertEquals(
                        1,
                        withPosixEntriesMatchingNamingScheme.size, "Expected exactly one library matching 'withPosix' naming schema\n" +
                                "Libraries: ${libraryOrderEntries.map { it.libraryName }}"
                    )

                    val withPosix = withPosixEntriesMatchingNamingScheme.single()

                    if (!kotlinGradle.isKgpDependencyResolutionEnabled()) { // FIXME: KTIJ-24560
                        assertEquals(
                            LibraryLevel.MODULE.name.lowercase(Locale.getDefault()),
                            withPosix.libraryLevel.lowercase(Locale.getDefault()),
                            "Expected 'withPosix' (c-interop) to be 'module level'"
                        )
                    }
                }
            }

            module("project.p1.linuxX64Main") {

                /**
                 * Assert that a library coming from the native distribution has the correct libraryName
                 * and is considered 'project level' for a leaf source set
                 */
                run {
                    val posixLibraryNameRegex = kotlinGradle.nativeDistLibraryDependency("posix", null)

                    val posixEntriesMatchingNamingScheme = module.rootManager.orderEntries
                        .filterIsInstance<LibraryOrderEntry>()
                        .filter { it.libraryName.orEmpty().matches(posixLibraryNameRegex) }

                    assertTrue(
                        posixEntriesMatchingNamingScheme.isNotEmpty() && posixEntriesMatchingNamingScheme.size <= 2,
                        "Expected one or two posix order entries for posix on a leaf source set"
                    )

                    posixEntriesMatchingNamingScheme.forEach { posix ->
                        assertEquals(
                            LibraryLevel.PROJECT.name.lowercase(Locale.getDefault()),
                            posix.libraryLevel.lowercase(Locale.getDefault()),
                            "Expected posix being 'PROJECT' level",
                        )
                    }
                }

                /**
                 * Assert that a c-interop library has the correct libraryName and scope on a leaf source set.
                 */
                run {
                    val withPosixLibraryNameRegex = Regex(
                        """(Gradle: )?project:p1-cinterop-withPosix( \| |:)linux_x64"""
                    )

                    val withPosixEntriesMatchingNamingScheme = module.rootManager.orderEntries
                        .filterIsInstance<LibraryOrderEntry>()
                        .filter { it.libraryName.orEmpty().matches(withPosixLibraryNameRegex) }

                    assertEquals(
                        1,
                        withPosixEntriesMatchingNamingScheme.size, "Expected exactly one library matching 'withPosixLibraryNameRegex'"
                    )

                    val withPosix = withPosixEntriesMatchingNamingScheme.single()

                    if (!kotlinGradle.isKgpDependencyResolutionEnabled()) { // FIXME: KTIJ-24560
                        assertEquals(
                            LibraryLevel.MODULE.name.lowercase(Locale.getDefault()),
                            withPosix.libraryLevel.lowercase(Locale.getDefault()),
                            "Expected 'withPosix' (c-interop) to be 'module level'"
                        )
                    }
                }
            }
        }
    }
}
