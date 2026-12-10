// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.search

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiParameter
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.Query
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import java.io.File

/**
 * Returns the class [className] in the whole scope of [project]. It fails when the class is not found.
 */
@RequiresReadLock
internal fun findPsiClass(project: Project, className: String): PsiClass {
    val psiClass = JavaPsiFacade.getInstance(project).findClass(className, GlobalSearchScope.allScope(project))
    assertNotNull(psiClass, "Couldn't find a psiClass: $className")
    return psiClass!!
}

/**
 * Compares the members that [actual] finds with the `// SEARCH: ` directives of [file].
 * It skips a class whose qualified name starts with a prefix of the `// IGNORE_CLASSES: ` directive.
 */
@RequiresReadLock
internal fun checkSearchResult(file: File, actual: Query<*>) {
    val text = FileUtil.loadFile(file, true)

    val classFqnFilters = InTextDirectivesUtils.findListWithPrefixes(text, "// IGNORE_CLASSES: ")

    val actualModified = mutableListOf<String>()
    for (member in actual.asIterable()) {
        if (member is PsiClass) {
            val qualifiedName = member.qualifiedName ?: continue
            if (classFqnFilters.any { qualifiedName.startsWith(it) }) {
                continue
            }
        }

        actualModified.add(stringRepresentation(member))
    }
    actualModified.sort()

    val expected = InTextDirectivesUtils.findListWithPrefixes(text, "// SEARCH: ").sorted()

    assertEquals(expected, actualModified)
}

private fun stringRepresentation(member: Any?): String = when (member) {
    is PsiClass -> "class:" + member.name
    is PsiMethod -> "method:" + member.name
    is PsiField -> "field:" + member.name
    is PsiParameter -> "param:" + member.name
    else -> throw IllegalStateException("Do not know how to render member of type: " + member?.javaClass?.name)
}
