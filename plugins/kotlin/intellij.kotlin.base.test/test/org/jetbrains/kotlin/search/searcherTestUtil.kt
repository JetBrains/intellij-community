// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("SearcherTestUtil")

package org.jetbrains.kotlin.search

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiParameter
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.ClassInheritorsSearch
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.util.Query
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.test.TestMetadataUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import java.io.File

/**
 * Finds the class [className] in all the scope of [project]. Call it in a read action.
 */
@TestOnly
fun findPsiClass(project: Project, className: String): PsiClass {
    val psiClass = JavaPsiFacade.getInstance(project).findClass(className, GlobalSearchScope.allScope(project))
    assertNotNull(psiClass, "Couldn't find a psiClass: $className")
    return psiClass!!
}

/**
 * Compares the results of [actual] with the `// SEARCH: ` directives of [file]. The order does not matter.
 * A class whose qualified name starts with a value of the `// IGNORE_CLASSES: ` directive is not a result.
 * The function runs the search in a read action.
 */
@TestOnly
fun checkSearchResult(file: File, actual: Query<*>) {
    val text = FileUtil.loadFile(file, true)

    val classFqnFilters = InTextDirectivesUtils.findListWithPrefixes(text, "// IGNORE_CLASSES: ")

    val actualModified = runReadAction {
        actual.asIterable().mapNotNull { member ->
            if (member is PsiClass) {
                val qualifiedName = member.qualifiedName ?: return@mapNotNull null
                if (classFqnFilters.any { qualifiedName.startsWith(it) }) return@mapNotNull null
            }
            stringRepresentation(member!!)
        }
    }.sorted()

    val expected = InTextDirectivesUtils.findListWithPrefixes(text, "// SEARCH: ").sorted()

    assertEquals(expected, actualModified)
}

/**
 * Configures the test file [fileName] of the test data directory of [testClass] in [fixture].
 * Then it compares the direct inheritors of the class of the `// CLASS: ` directive in the project scope with [checkSearchResult].
 */
@TestOnly
fun checkClassWithDirectives(fixture: CodeInsightTestFixture, testClass: Class<*>, fileName: String) {
    val testDataFile = File(TestMetadataUtil.getTestDataPath(testClass), fileName)
    fixture.configureByFile(fileName)
    val directives = InTextDirectivesUtils.findListWithPrefixes(FileUtil.loadFile(testDataFile, true), "// CLASS: ")
    assertFalse(directives.isEmpty(), "Specify CLASS directive in test file")
    val superClassName = directives[0]
    val project = fixture.project
    val psiClass = runReadAction { findPsiClass(project, superClassName) }
    checkSearchResult(testDataFile, ClassInheritorsSearch.search(psiClass, GlobalSearchScope.projectScope(project), false))
}

private fun stringRepresentation(member: Any): String = when (member) {
    is PsiClass -> "class:" + member.name
    is PsiMethod -> "method:" + member.name
    is PsiField -> "field:" + member.name
    is PsiParameter -> "param:" + member.name
    else -> throw IllegalStateException("Do not know how to render member of type: " + member.javaClass.name)
}
