// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.tools.projectWizard

import com.intellij.openapi.progress.Cancellation
import org.jetbrains.kotlin.tools.projectWizard.compatibility.KotlinWizardVersionState
import org.jetbrains.kotlin.tools.projectWizard.compatibility.KotlinWizardVersionStore
import org.jetbrains.kotlin.tools.projectWizard.settings.version.Version

@Suppress("ClassName", "SpellCheckingInspection", "Unused")
object Versions {
    // Most of the versions in this file are not used anymore in favour of the Dependencies object
    // However, we are keeping these fields for API compatibility reasons

    private fun loadVersion(default: String, f: (KotlinWizardVersionState).() -> String?): Version {
        val store = Cancellation.forceNonCancellableSectionInClassInitializer {
            KotlinWizardVersionStore.getInstance()
        }
        val version = store.state?.let(f) ?: default
        return Version.fromString(version)
    }

    val KOTLIN: Version by lazy { loadVersion("2.4.21") { kotlinPluginVersion } }
    val KOTLIN_FOR_COMPOSE: Version by lazy { loadVersion("1.7.20") { kotlinForComposeVersion } }
    val COMPOSE_COMPILER_EXTENSION: Version by lazy { loadVersion("1.3.2") { composeCompilerExtension } }
    val GRADLE = Version.fromString("8.1.1")
    val JUNIT: Version by lazy { Dependencies.JUNIT.version }
    val JUNIT5: Version by lazy { Dependencies.JUNIT5.version }

    object ANDROID {
        val ANDROID_MATERIAL: Version by lazy { Dependencies.ANDROID.MATERIAL.version }
        val ANDROIDX_APPCOMPAT: Version by lazy { Dependencies.ANDROID.APP_COMPAT.version }
        val ANDROIDX_CONSTRAINTLAYOUT: Version by lazy { Dependencies.ANDROID.CONSTRAINT_LAYOUT.version }
        val ANDROIDX_COMPOSE: Version by lazy { Dependencies.ANDROID.COMPOSE_UI.version }
        val ANDROIDX_ACTIVITY: Version by lazy { Dependencies.ANDROID.ACTIVITY.version }
    }

    object KOTLINX {
        val KOTLINX_HTML: Version by lazy { Dependencies.KOTLINX.KOTLINX_HTML.version }
        val KOTLINX_NODEJS: Version by lazy { Dependencies.KOTLINX.KOTLINX_NODEJS.version }
    }

    object JS_WRAPPERS {
        val KOTLIN_REACT: Version by lazy { Dependencies.JS_WRAPPERS.KOTLIN_REACT.version }
        val KOTLIN_REACT_DOM: Version by lazy { Dependencies.JS_WRAPPERS.KOTLIN_REACT_DOM.version }
        val KOTLIN_EMOTION: Version by lazy { Dependencies.JS_WRAPPERS.KOTLIN_EMOTION.version }
        val KOTLIN_REACT_ROUTER_DOM: Version by lazy { Dependencies.JS_WRAPPERS.KOTLIN_REACT_ROUTER_DOM.version }
        val KOTLIN_REDUX: Version by lazy { Dependencies.JS_WRAPPERS.KOTLIN_REDUX.version }
        val KOTLIN_REACT_REDUX: Version by lazy { Dependencies.JS_WRAPPERS.KOTLIN_REACT_REDUX.version }
    }

    /**
     * For storing compatibility between Gradle and plugins,
     * use [org.jetbrains.kotlin.tools.projectWizard.compatibility.GradleToPluginsCompatibilityStore]
     */
    object GRADLE_PLUGINS {
        val ANDROID: Version by lazy { loadVersion("7.3.1") { gradleAndroidVersion } }
        val MIN_KOTLIN_FOOJAY_VERSION: Version by lazy { loadVersion("1.5.30") { minKotlinFoojayVersion } }
    }

    object MAVEN_PLUGINS {
        val SUREFIRE: Version by lazy { loadVersion("2.22.2") { surefireVersion } }
        val FAILSAFE: Version by lazy { loadVersion("2.22.2") { failsafeVersion } }
        val CODEHAUS_MOJO_EXEC: Version by lazy { loadVersion("1.6.0") { codehausMojoExecVersion } }
    }
}