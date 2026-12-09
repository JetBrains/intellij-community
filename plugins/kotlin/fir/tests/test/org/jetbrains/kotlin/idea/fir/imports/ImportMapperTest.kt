// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.imports

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiElement
import com.intellij.psi.impl.java.stubs.index.JavaFullClassNameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.config.ApiVersion
import org.jetbrains.kotlin.idea.imports.ImportMapper
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTypeAliasShortNameIndex
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtUserType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class ImportMapperTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)

    private fun findInIndex(fqName: FqName, scope: GlobalSearchScope): PsiElement? =
        JavaFullClassNameIndex.getInstance().getClasses(fqName.asString(), myFixture.project, scope)
            .firstOrNull() ?: KotlinFullClassNameIndex.get(fqName.asString(), myFixture.project, scope).firstOrNull()

    @Test
    fun test() {
        val project = myFixture.project
        runReadAction {
            val scope = GlobalSearchScope.everythingScope(project)
            val importsMap = ImportMapper.getImport2AliasMap()
            for ((oldName, aliasFqName) in importsMap) {
                val aliases = KotlinTypeAliasShortNameIndex.get(aliasFqName.shortName().asString(), project, scope).map {
                    it.getTypeReference() ?: error("Type reference is not found: ${it.text}")
                }.distinctBy { it.text }

                assertTrue(aliases.size == 1, "Wrong alias number for $aliasFqName: $aliases")
                val ktUserType = aliases.single().typeElement as? KtUserType ?: error("KtUserType is not found in $aliases")
                val resolvedClass = ktUserType.referenceExpression?.mainReference?.resolve()?.navigationElement
                    ?: error("Result class is not found: ${ktUserType.text}")
                val oldClass = findInIndex(oldName, scope)?.navigationElement
                assertEquals(oldClass, resolvedClass, "$oldName is not equivalent to $aliasFqName")
            }
        }
    }

    @Test
    fun `test old version`() {
        assertNull(ImportMapper.findCorrespondingKotlinFqName(FqName("kotlin.jvm.Throws"), ApiVersion.KOTLIN_1_3))
    }

    @Test
    fun `test new version`() {
        assertNotNull(ImportMapper.findCorrespondingKotlinFqName(FqName("kotlin.jvm.Throws"), ApiVersion.KOTLIN_1_4))
    }

    companion object {
        private val descriptor: LightProjectDescriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceFullJdk()

        private val projectFixture = kotlinProjectFixture(descriptor)
    }
}
