// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.test

import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.JavaTestFixtureFactory
import com.intellij.testFramework.fixtures.impl.LightTempDirTestFixtureImpl
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.framework.KotlinSdkType
import org.jetbrains.kotlin.idea.test.util.slashedPath
import java.io.File
import java.lang.reflect.Method

/**
 * Creates a [JavaCodeInsightTestFixture] for one test on the light multiplatform project of [descriptor],
 * as [KotlinLightMultiplatformCodeInsightFixtureTestCase] sets it up. Declare it as an instance field.
 *
 * The descriptor creates a module for each of its platforms, with a source root in `temp:///`.
 * So the fixture keeps the light project of the descriptor, and the test files are in `temp:///`, not on disk.
 * The light project lives for all the tests of all the classes with an equal descriptor, as in JUnit 3.
 * The test data path is the test data directory of the test class.
 * After the test, the fixture deletes the files of the source roots of the descriptor.
 * The Kotlin SDK of the descriptor lives only for the test, so the leak check of the test passes.
 *
 * See [the YT KB article](https://youtrack.jetbrains.com/articles/KTIJ-A-50/Light-Multiplatform-Tests).
 */
@TestOnly
fun kotlinLightMultiplatformCodeInsightFixture(
    descriptor: KotlinMultiPlatformProjectDescriptor = KotlinMultiPlatformProjectDescriptor.ALL_PLATFORMS,
): TestFixture<JavaCodeInsightTestFixture> = kotlinLightMultiplatformCodeInsightFixture { _, _ -> descriptor }

/**
 * Creates a [JavaCodeInsightTestFixture] for one test, as the overload with a fixed descriptor does.
 * [descriptorForTest] gives the descriptor for the test class and the test method of each test.
 * So each test can get the light project of its own descriptor, as with `getProjectDescriptor` of a JUnit 3 light test.
 */
@TestOnly
fun kotlinLightMultiplatformCodeInsightFixture(
    descriptorForTest: (testClass: Class<*>, testMethod: Method) -> KotlinMultiPlatformProjectDescriptor,
): TestFixture<JavaCodeInsightTestFixture> = testFixture("kotlinLightMultiplatformCodeInsightFixture") { context ->
    val testClass = context.extensionContext.requiredTestClass
    val testMethod = context.extensionContext.requiredTestMethod
    val descriptor = descriptorForTest(testClass, testMethod)
    // The descriptor registers the Kotlin SDK with no disposable, so that the light project keeps it.
    // The test registers it first with its own disposable, so that the SDK does not stay after the test.
    val sdkDisposable = Disposer.newDisposable("kotlinLightMultiplatformCodeInsightFixture Kotlin SDK")
    KotlinSdkType.setUpIfNeeded(sdkDisposable)
    val projectFixture = IdeaTestFixtureFactory.getFixtureFactory()
        .createLightFixtureBuilder(descriptor, PlatformTestUtil.getTestName(testMethod.name, false))
        .fixture
    val fixture = JavaTestFixtureFactory.getFixtureFactory().createCodeInsightFixture(projectFixture, LightTempDirTestFixtureImpl(true))
    fixture.testDataPath = File(TestMetadataUtil.getTestDataPath(testClass)).slashedPath
    fixture.setUp()

    // sync is necessary to detect unexpected disappearances of library files
    VfsTestUtil.syncRefresh()

    initialized(fixture) {
        runAll(
            { descriptor.cleanupSourceRoots() },
            { fixture.tearDown() },
            { runInEdtAndWait { Disposer.dispose(sdkDisposable) } },
        )
    }
}
