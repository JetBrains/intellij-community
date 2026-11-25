// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections

import com.intellij.testFramework.junit5.AnalysisHostRuntime
import com.intellij.testFramework.junit5.AnalysisHostTest
import com.intellij.testFramework.junit5.fixture.TestFixture
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import java.util.ServiceLoader

/** Creates Kotlin fixtures for the host selected by [AnalysisHostTest]. */
@TestOnly
interface KotlinHostFixtures {
    val host: AnalysisHostTest.Host

    /**
     * Creates the project that the tests of one class share, with the configuration of [descriptor].
     * The default descriptor provides the mock JDK and the Kotlin runtime.
     */
    fun projectFixture(
        descriptor: KotlinLightProjectDescriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
    ): TestFixture<KotlinTestProject>

    /**
     * Creates the inspection fixture of one test in [project].
     */
    fun inspectionFixture(project: TestFixture<KotlinTestProject>): TestFixture<KotlinInspectionFixture>

    companion object {
        private val provider: KotlinHostFixtures by lazy {
            val host = AnalysisHostRuntime.current().host
            val registeredProvider = ServiceLoader
                .load(KotlinHostFixtures::class.java, KotlinHostFixtures::class.java.classLoader)
                .firstOrNull { it.host == host }

            registeredProvider ?: when (host) {
                AnalysisHostTest.Host.IDE -> IdeKotlinHostFixtures()
                AnalysisHostTest.Host.LSP -> error("No KotlinHostFixtures provider for $host")
            }
        }

        /**
         * Returns the implementation for the current host.
         *
         * @throws IllegalStateException when the classpath has no implementation for a host other than the IDE
         */
        fun current(): KotlinHostFixtures = provider
    }
}
