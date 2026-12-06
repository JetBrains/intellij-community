// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.navigationToolbar

import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.platform.navbar.testFramework.contextNavBarPathStrings
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.test.KotlinLightCodeInsightFixtureTestCase
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions

abstract class AbstractKotlinNavBarTest : KotlinLightCodeInsightFixtureTestCase() {

    // inspired by: com.intellij.ide.navigationToolbar.JavaNavBarTest#assertNavBarModel
    protected fun doTest(testPath: String) {
        withCustomCompilerOptions(dataFile().readText(), project, module) {
            val psiFile = myFixture.configureByFile(dataFile().name)
            val actualItems = contextNavBarPathStrings((myFixture.editor as EditorEx).dataContext)
            val expectedItems = InTextDirectivesUtils.findListWithPrefixes(psiFile.text, "// NAV_BAR_ITEMS:")
            assertOrderedEquals(actualItems, expectedItems)
        }
    }
}