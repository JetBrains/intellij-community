// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.Application
import com.intellij.openapi.components.ComponentManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.pom.java.LanguageLevel
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.kotlin.KotlinTester
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.Alarm
import com.intellij.util.PathUtil

/**
 * Creates a [JavaCodeInsightTestFixture] for the [PotentialDeadlockInServiceInitializationInspection] tests, with a new heavy project
 * for each test. Declare it as an instance field.
 *
 * [testDataPath] is the absolute test data path. The module has the real platform libraries, the mock JDK 1.8,
 * the language level 17 and the Kotlin standard library. The fixture enables the inspection.
 */
fun potentialDeadlockInServiceInitializationInspectionFixture(testDataPath: String): TestFixture<JavaCodeInsightTestFixture> =
  testFixture("potentialDeadlockInServiceInitializationInspectionFixture") {
    val fixture = javaModuleCodeInsightFixture(testDataPath, true) { moduleBuilder ->
      // too many classes to add manually via addClass, so using the slower libraries approach:
      moduleBuilder.addLibrary("core-api", PathUtil.getJarPathForClass(Application::class.java))
      moduleBuilder.addLibrary("projectModel-api", PathUtil.getJarPathForClass(PersistentStateComponent::class.java))
      moduleBuilder.addLibrary("platform-ide-core", PathUtil.getJarPathForClass(Alarm::class.java))
      moduleBuilder.addLibrary("platform-util", PathUtil.getJarPathForClass(Disposable::class.java))
      moduleBuilder.addLibrary("platform-extensions", PathUtil.getJarPathForClass(ComponentManager::class.java))
      moduleBuilder.addLibrary("platform-util-base", PathUtil.getJarPathForClass(ProcessCanceledException::class.java))
      moduleBuilder.addLibrary("util-rt", PathUtil.getJarPathForClass(ThrowableComputable::class.java))
      // mock JDK is required for getting `CancellationException`, otherwise `ProcessCancelledException` does not inherit from `RuntimeException`
      moduleBuilder.addJdkVersion(LanguageLevel.JDK_1_8)
      moduleBuilder.setLanguageLevel(LanguageLevel.JDK_17)
    }.init()
    ModuleRootModificationUtil.updateModel(fixture.module) {
      KotlinTester.configureKotlinStdLib(it)
    }
    IndexingTestUtil.waitUntilIndexesAreReady(fixture.project)
    fixture.enableInspections(PotentialDeadlockInServiceInitializationInspection())
    initialized(fixture) {}
  }
