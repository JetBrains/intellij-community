// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.compose.k2.debugger.test.cases

import com.intellij.jarRepository.RemoteRepositoryDescription
import com.intellij.openapi.application.ApplicationManager
import com.intellij.testFramework.common.ThreadLeakTracker
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.codegen.googleMavenRepository
import org.jetbrains.kotlin.idea.compose.k2.test.K2ComposeTestProperties.ANDROID_COLLECTION_JVM_BAZEL_COORDINATES
import org.jetbrains.kotlin.idea.compose.k2.test.K2ComposeTestProperties.COMPOSE_RUNTIME_BAZEL_COORDINATES
import org.jetbrains.kotlin.idea.compose.k2.test.K2ComposeTestProperties.COROUTINES_CORE_BAZEL_COORDINATES
import org.jetbrains.kotlin.idea.compose.k2.test.K2ComposeTestProperties.COROUTINES_CORE_JVM_BAZEL_COORDINATES
import org.jetbrains.kotlin.idea.debugger.test.KotlinDebuggerTestOptions
import java.nio.file.Path

// Downloading the compose runtime requires also specifying the Google repository.
internal fun jarRepositoriesForCompose(): List<RemoteRepositoryDescription> = listOf(
    RemoteRepositoryDescription.MAVEN_CENTRAL, googleMavenRepository
)

/**
 * We're looking up the 'compose compiler' from the IntelliJ dependencies provided by kotlinc
 */
internal val composeCompilerJars: List<Path> by lazy {
    listOf(TestKotlinArtifacts.composeCompilerPluginForIde)
}

/** The options of a test that compiles the test app with the compose compiler plugin and the compose runtime. */
internal fun composeTestOptions(): KotlinDebuggerTestOptions = KotlinDebuggerTestOptions()
    .withJarRepositories(jarRepositoriesForCompose())
    .withConfigureCompilerFacility { fixture, facility ->
        facility.addCompilerPlugin(composeCompilerJars)
        fixture.addDependenciesByLabels(
            facility,
            listOf(
                "classes(${COMPOSE_RUNTIME_BAZEL_COORDINATES})",
                "classes(${COROUTINES_CORE_BAZEL_COORDINATES})",
                "classes(${COROUTINES_CORE_JVM_BAZEL_COORDINATES})",
                "classes(${ANDROID_COLLECTION_JVM_BAZEL_COORDINATES})",
            ),
            emptyList()
        )
    }

/** Registers the Android threads that live until the IDE exits. The Android plugin starts the ADB session host during a compose test. */
internal fun registerLongRunningAndroidThreads() {
    ThreadLeakTracker.longRunningThreadCreated(ApplicationManager.getApplication(), "AndroidAdbSessionHost", "InnocuousThread-")
}
