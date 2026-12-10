// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeInsight.lineMarkers.test

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.impl.InheritorsLineMarkerNavigator
import com.intellij.codeInsight.navigation.GotoImplementationHandler
import org.jetbrains.kotlin.idea.codeInsight.KotlinLineMarkersTester
import org.jetbrains.kotlin.idea.codeInsight.lineMarkers.SuperDeclarationPopupHandler
import org.jetbrains.kotlin.idea.k2.codeinsight.KotlinGoToSuperDeclarationsHandler
import org.jetbrains.kotlin.idea.navigation.NavigationTestUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.jetbrains.kotlin.test.util.renderAsGotoImplementation
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.fail

/**
 * The base of the generated K2 line marker tests. The generated `@Test` methods call [runTest].
 * The navigation check supports the inheritor markers and the super declaration markers of K2.
 */
abstract class AbstractLineMarkersK2Test {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the line marker test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ KotlinLineMarkersTester(fixture, ::checkK2Navigation).doTest(it) }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateProjectCaches() {
        fixture.project.invalidateCaches()
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

private fun checkK2Navigation(tester: KotlinLineMarkersTester, lineMarker: LineMarkerInfo<*>, expectedNavigationText: String) {
    val fixture = tester.fixture
    when (val handler = lineMarker.navigationHandler) {
        is InheritorsLineMarkerNavigator -> {
            val gotoData =
                GotoImplementationHandler().createDataForSourceForTests(fixture.editor, lineMarker.element!!.parent!!)
            val targets = gotoData.targets.toMutableList().sortedBy {
                it.renderAsGotoImplementation()
            }
            val actualNavigationData = NavigationTestUtils.getNavigateElementsText(fixture.project, targets)

            KotlinTestUtils.assertSameLines(expectedNavigationText, actualNavigationData)
        }

        is SuperDeclarationPopupHandler -> {
            val ktDeclaration = lineMarker.element!!.getParentOfType<KtDeclaration>(false)!!

            val superDeclarations =
                KotlinGoToSuperDeclarationsHandler.findSuperDeclarations(ktDeclaration)!!.items.map { it.declaration.element }

            val actualNavigationData = NavigationTestUtils.getNavigateElementsText(fixture.project, superDeclarations)

            KotlinTestUtils.assertSameLines(expectedNavigationText, actualNavigationData)
        }

        else -> {
            fail("$handler is not supported for navigate check")
        }
    }
}
