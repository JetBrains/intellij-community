// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.propertyBased

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.projectRoots.impl.JavaAwareProjectJdkTableImpl
import com.intellij.openapi.util.RecursionManager
import com.intellij.psi.PsiFile
import com.intellij.testFramework.SkipSlowTestLocally
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.propertyBased.DeleteRange
import com.intellij.testFramework.propertyBased.InvokeIntention
import com.intellij.testFramework.propertyBased.MadTestingAction
import com.intellij.testFramework.propertyBased.MadTestingUtil
import com.intellij.testFramework.propertyBased.StripTestDataMarkup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.jetCheck.Generator
import org.jetbrains.jetCheck.PropertyChecker
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.propertyBased.KotlinIntentionPolicy
import org.jetbrains.kotlin.idea.quickfix.AbstractImportFixInfo
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.util.function.Function
import java.util.function.Supplier
import kotlin.time.Duration

@SkipSlowTestLocally
@TestApplication
class FirKotlinCodeInsightSanityTest {
    companion object {
        private val DESCRIPTOR = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    private val seed: String? = System.getProperty("seed")

    @BeforeEach
    fun setUp() {
        // to avoid failures from some plugins
        assertEquals(
            "com.sun.org.apache.xerces.internal.jaxp.SAXParserFactoryImpl",
            System.getProperty("javax.xml.parsers.SAXParserFactory"),
            "Set system property -Djavax.xml.parsers.SAXParserFactory=com.sun.org.apache.xerces.internal.jaxp.SAXParserFactoryImpl",
        )

        RecursionManager.disableMissedCacheAssertions(myFixture.testRootDisposable)
    }

    @AfterEach
    fun tearDown(): Unit = timeoutRunBlocking {
        // remove jdk if it was created during highlighting to avoid leaks
        withContext(Dispatchers.EDT) {
            JavaAwareProjectJdkTableImpl.removeInternalJdkInTests()
        }
    }

    @Test
    fun testRandomActivity(): Unit = timeoutRunBlocking(Duration.INFINITE) {
        MadTestingUtil.enableAllInspections(myFixture.project, KotlinLanguage.INSTANCE)
        AbstractImportFixInfo.ignoreModuleError(myFixture.testRootDisposable)
        val actionSupplier = actionOnKotlinFiles { file: PsiFile ->
            Generator.sampledFrom(
                InvokeIntention(file, createIntentionPolicy()),
                //TODO: support completion mutators
                //InvokeCompletion(file, KotlinCompletionPolicy()),
                StripTestDataMarkup(file),
                DeleteRange(file)
            )
        }
        withContext(Dispatchers.EDT) {
            PropertyChecker
                .customized()
                .run {
                    seed?.let { this.rechecking(it) } ?: this
                }
                .checkScenarios(actionSupplier)
        }
    }

    private fun createIntentionPolicy(): KotlinIntentionPolicy = K2IntentionPolicy()

    private fun actionOnKotlinFiles(fileActions: Function<PsiFile, Generator<out MadTestingAction>>): Supplier<MadTestingAction?> {
        return MadTestingUtil.actionsOnFileContents(myFixture, PathManager.getHomePath(),
                                                    { f: File -> f.name.endsWith(".kt") }, fileActions)
    }
}
