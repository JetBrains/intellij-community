// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections

import com.intellij.openapi.components.ComponentManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.ModificationTracker
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.kotlin.KotlinTester
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.PathUtil
import com.intellij.util.ThreeState
import com.intellij.util.xmlb.annotations.OptionTag

/**
 * Creates a [JavaCodeInsightTestFixture] for the [PersistentStatePropertyNotSerializedInspection] tests, with a new heavy project
 * for each test. Declare it as an instance field.
 *
 * [testDataPath] is the absolute test data path. The module has the real platform libraries of the persistent state API,
 * the Kotlin standard library and the JetBrains annotations. The fixture enables the inspection.
 */
fun persistentStatePropertyNotSerializedInspectionFixture(testDataPath: String): TestFixture<JavaCodeInsightTestFixture> =
  testFixture("persistentStatePropertyNotSerializedInspectionFixture") {
    val fixture = javaModuleCodeInsightFixture(testDataPath, true) { moduleBuilder ->
      // The test uses the real classes, because a state class binds a stored property through a delegate of `BaseState`.
      moduleBuilder.addLibrary("platform-projectModel-api", PathUtil.getJarPathForClass(PersistentStateComponent::class.java))
      moduleBuilder.addLibrary("platform-util", PathUtil.getJarPathForClass(OptionTag::class.java))
      moduleBuilder.addLibrary("platform-util-base", PathUtil.getJarPathForClass(Logger::class.java))
      // The compiler resolves every parameter type of `@Storage`, so the test needs the real `ThreeState`.
      moduleBuilder.addLibrary("platform-util-multiplatform", PathUtil.getJarPathForClass(ThreeState::class.java))
      moduleBuilder.addLibrary("platform-core-api", PathUtil.getJarPathForClass(ModificationTracker::class.java))
      // The inspection skips a member that holds a dependency of the component, so the test needs the real `Project`.
      moduleBuilder.addLibrary("platform-project-api", PathUtil.getJarPathForClass(Project::class.java))
      moduleBuilder.addLibrary("platform-extensions", PathUtil.getJarPathForClass(ComponentManager::class.java))
    }.init()
    ModuleRootModificationUtil.updateModel(fixture.module) {
      KotlinTester.configureKotlinStdLib(it)
      DefaultLightProjectDescriptor.addJetBrainsAnnotations(it)
    }
    IndexingTestUtil.waitUntilIndexesAreReady(fixture.project)
    fixture.enableInspections(PersistentStatePropertyNotSerializedInspection())
    initialized(fixture) {}
  }
