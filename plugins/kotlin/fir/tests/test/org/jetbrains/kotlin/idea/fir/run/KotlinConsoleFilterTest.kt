// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.run

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.run.KotlinConsoleFilter
import org.jetbrains.kotlin.idea.run.LocalFileHyperlinkInfo
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class KotlinConsoleFilterTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = KotlinLightProjectDescriptor.INSTANCE)

    @Test
    fun testWindowsPath() {
        val project = myFixture.project
        val filter = KotlinConsoleFilter(project, GlobalSearchScope.allScope(project))
        val line = """w: E:\Work\src\settings\jmx\JMX.kt: (54, 56): This cast can never succeed"""
        val result = runReadAction { filter.applyFilter(line, line.length) }!!
        val resultItem = result.resultItems.single()
        assertEquals(3, resultItem.getHighlightStartOffset())
        assertEquals(44, resultItem.getHighlightEndOffset())
        val hyperlinkInfo = resultItem.getHyperlinkInfo() as LocalFileHyperlinkInfo
        assertEquals("E:\\Work\\src\\settings\\jmx\\JMX.kt", hyperlinkInfo.path)
    }

    @Test
    fun testLinuxPath() {
        val project = myFixture.project
        val filter = KotlinConsoleFilter(project, GlobalSearchScope.allScope(project))
        val line =
            """e: /Users/Work/app-web/src/main/kotlin/services/teamDirectory/NewOrEditTeamPageDescriptor.kt: (58, 52): The boolean literal does not conform to the expected type TeamMemberBuilder.() -> Unit"""
        val result = runReadAction { filter.applyFilter(line, line.length) }!!
        val resultItem = result.resultItems.single()
        assertEquals(3, resultItem.getHighlightStartOffset())
        assertEquals(102, resultItem.getHighlightEndOffset())
    }

    @Test
    fun testNoStringIndexOutOfBoundsException() {
        val project = myFixture.project
        val filter = KotlinConsoleFilter(project, GlobalSearchScope.allScope(project))
        val line = """NewOrEditTeamPageDescriptor.kt: (58, 52): The message with something/looks/like/a/path"""
        assertEquals(null, runReadAction { filter.applyFilter(line, line.length) })
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinLightProjectDescriptor.INSTANCE)
    }
}
