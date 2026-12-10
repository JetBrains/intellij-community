// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.copyright

import com.intellij.openapi.application.runReadActionBlocking
import com.maddyhome.idea.copyright.CopyrightProfile
import com.maddyhome.idea.copyright.psi.UpdateCopyrightFactory
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import java.io.File

abstract class AbstractFirUpdateKotlinCopyrightTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    /**
     * Runs [doTest] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String) {
        val testName = File(path).name
        myFixture.configureByFile(testName)
        configureCopyright()
        myFixture.checkResultByFile("$testName.after")
    }

    private fun configureCopyright() {
        val profile = CopyrightProfile().apply {
            notice = "Copyright notice\nOver multiple lines"
        }
        val updateCopyright = runReadActionBlocking {
            UpdateCopyrightFactory.createUpdateCopyright(myFixture.project, myFixture.module, myFixture.file, profile)!!.apply {
                prepare()
            }
        }
        updateCopyright.complete()
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
