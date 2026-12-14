// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.parcelize.k2.debugger.test.cases

import com.intellij.jarRepository.RemoteRepositoryDescription
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.codegen.googleMavenRepository
import org.jetbrains.kotlin.idea.debugger.test.KotlinDebuggerTestOptions
import org.jetbrains.kotlin.idea.k2.debugger.test.cases.AbstractK2IdeK2CodeKotlinEvaluateExpressionTest

private const val PARCELIZE_RUNTIME_BAZEL_COORDINATES = "@kotlin_test_deps//:kotlin-parcelize-runtime-1.8.20.jar"

abstract class AbstractK2ParcelizeDebuggerEvaluationTest : AbstractK2IdeK2CodeKotlinEvaluateExpressionTest(
    KotlinDebuggerTestOptions()
        // Downloading the parcelize runtime requires also specifying the Google repository.
        .withJarRepositories(listOf(RemoteRepositoryDescription.MAVEN_CENTRAL, googleMavenRepository))
        .withConfigureCompilerFacility { fixture, facility ->
            // We're looking up the 'parcelize compiler plugin' from the IntelliJ dependencies provided by kotlinc
            facility.addCompilerPlugin(listOf(TestKotlinArtifacts.parcelizeRuntime))
            fixture.addDependenciesByLabels(
                facility,
                listOf("classes(${PARCELIZE_RUNTIME_BAZEL_COORDINATES})"),
                emptyList()
            )
        }
)
