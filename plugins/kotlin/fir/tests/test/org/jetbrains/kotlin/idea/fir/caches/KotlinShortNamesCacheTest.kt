// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.caches

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiShortNamesCache
import com.intellij.psi.util.PsiUtil
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.asJava.elements.KtLightField
import org.jetbrains.kotlin.asJava.elements.KtLightMethod
import org.jetbrains.kotlin.idea.base.psi.kotlinFqName
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.caches.KotlinShortNamesCache
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.load.java.JvmAbi
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestRoot("idea/tests")
@TestMetadata("testData/cache")
@TestApplication
class KotlinShortNamesCacheTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)

    private lateinit var cacheInstance: PsiShortNamesCache

    @BeforeEach
    fun setUp() {
        cacheInstance = KotlinShortNamesCache(myFixture.project)
    }

    @Test
    fun testGetMethodsByNameIfNotMoreThanLimits() {
        myFixture.configureByFile("kotlinShortNamesCacheTestData1.kt")
        val scope = GlobalSearchScope.allScope(myFixture.project)
        runReadAction {
            assertThat(cacheInstance.getMethodsByNameIfNotMoreThan("foobar", scope, 2)).hasSize(2)
            assertThat(cacheInstance.getMethodsByNameIfNotMoreThan("foobar", scope, 3)).hasSize(3)
            assertThat(cacheInstance.getMethodsByNameIfNotMoreThan("foobar", scope, Int.MAX_VALUE)).hasSize(3)
        }
    }

    @Test
    fun testGetFieldsByNameIfNotMoreThanLimits() {
        myFixture.configureByFile("kotlinShortNamesCacheTestData1.kt")
        val scope = GlobalSearchScope.allScope(myFixture.project)
        runReadAction {
            assertThat(cacheInstance.getFieldsByNameIfNotMoreThan("barfoo", scope, 2)).hasSize(2)
            assertThat(cacheInstance.getFieldsByNameIfNotMoreThan("barfoo", scope, 3)).hasSize(3)
            assertThat(cacheInstance.getFieldsByNameIfNotMoreThan("barfoo", scope, Int.MAX_VALUE)).hasSize(3)
        }
    }

    @Test
    fun testGetAllFields() {
        myFixture.configureByFile("kotlinShortNamesCacheTestData2.kt")
        val allFieldNameList = runReadAction { cacheInstance.allFieldNames.asList() }
        assertThat(allFieldNameList).contains("foobar")
        assertThat(allFieldNameList).contains("barfoo")
    }

    @Test
    fun testGetAllMethods() {
        myFixture.configureByFile("kotlinShortNamesCacheTestData2.kt")
        val allMethodNameList = runReadAction { cacheInstance.allMethodNames.asList() }
        assertThat(allMethodNameList).contains("getFoobar")
        assertThat(allMethodNameList).contains("getBarfoo")
        assertThat(allMethodNameList).contains("setFoobar")
        assertThat(allMethodNameList).contains("setBarfoo")
        assertThat(allMethodNameList).contains("method1")
        assertThat(allMethodNameList).contains("method2")
        assertThat(allMethodNameList).contains("methodInBoth")
    }

    @Test
    fun testGetAllClasses() {
        myFixture.configureByFile("kotlinShortNamesCacheTestDataClasses.kt")
        val allClassNameList = runReadAction { cacheInstance.allClassNames.asList() }
        assertThat(allClassNameList).contains("C1")
        assertThat(allClassNameList).contains("O1")
    }

    fun PsiMember.fqName() = PsiUtil.getMemberQualifiedName(this)

    fun methodArrayDebugToString(a: Array<PsiMethod>) =
        a.map { "${(it as KtLightMethod).kotlinFqName} static=${it.hasModifierProperty(PsiModifier.STATIC)}" }.joinToString("\n")

    fun accessorArrayDebugToString(a: Array<PsiMethod>) = a.map {
        "${(it as KtLightMethod).fqName()} property=${(it.lightMemberOrigin
            ?.originalElement as KtProperty).fqName} static=${it.hasModifierProperty(PsiModifier.STATIC)}"
    }.joinToString("\n")

    fun checkMethodFound(methods: Array<PsiMethod>, stringFqName: String, static: Boolean) {
        assertNotNull(
            methods.find {
                stringFqName == (it as KtLightMethod).fqName().toString() && it.hasModifierProperty(PsiModifier.STATIC) == static
            },
            "Method $stringFqName with static=$static not found\n" + methodArrayDebugToString(methods)
        )
    }

    fun checkIsSingleMethodFound(scope: GlobalSearchScope, stringFqName: String, static: Boolean, query: String = shortName(stringFqName)) {
        cacheInstance.getMethodsByName(query, scope).let {
            checkMethodFound(it, stringFqName, static)
            assertThat(it).hasSize(1)
        }
    }

    fun checkIsSingleMethodFoundCompanion(
        scope: GlobalSearchScope,
        originalFqName: String,
        query: String = shortName(originalFqName)
    ) {
        cacheInstance.getMethodsByName(query, scope).let {
            checkMethodFound(it, originalFqName, false)
            assertThat(it).hasSize(1)
        }
    }

    fun checkIsVarAccessorsFound(scope: GlobalSearchScope, stringVarFqName: String, getFqName: String, setFqName: String, static: Boolean) {
        val varName = shortName(stringVarFqName)

        cacheInstance.getMethodsByName(JvmAbi.getterName(varName), scope).let {
            checkAccessorFound(it, getFqName, stringVarFqName, static)
            assertThat(it).hasSize(1)
        }
        cacheInstance.getMethodsByName(JvmAbi.setterName(varName), scope).let {
            checkAccessorFound(it, setFqName, stringVarFqName, static)
            assertThat(it).hasSize(1)
        }
    }

    fun checkIsVarAccessorsFound(scope: GlobalSearchScope, stringVarFqName: String, static: Boolean) {
        val (getter, setter) = accessorsFqNameStringFor(stringVarFqName)
        checkIsVarAccessorsFound(scope, stringVarFqName, getter, setter, static)
    }

    fun checkIsVarAccessorsFoundCompanion(
        scope: GlobalSearchScope, stringVarFqName: String, getterFqName: String, setterFqName: String,
        delegateGetterFqName: String, delegateSetterFqName: String
    ) {
        val varName = shortName(stringVarFqName)


        cacheInstance.getMethodsByName(JvmAbi.getterName(varName), scope).let {
            checkAccessorFound(it, delegateGetterFqName, stringVarFqName, true)
            checkAccessorFound(it, getterFqName, stringVarFqName, false)
            assertThat(it).hasSize(2)
        }
        cacheInstance.getMethodsByName(JvmAbi.setterName(varName), scope).let {
            checkAccessorFound(it, delegateSetterFqName, stringVarFqName, true)
            checkAccessorFound(it, setterFqName, stringVarFqName, false)
            assertThat(it).hasSize(2)
        }
    }

    fun checkIsVarAccessorsFoundCompanion(scope: GlobalSearchScope, stringVarFqName: String) {
        val (getter, setter) = accessorsFqNameStringFor(stringVarFqName)
        val varFqName = FqName(stringVarFqName)
        val varName = varFqName.shortName().asString()
        val companionParent = varFqName.parent().parent().asString()

        checkIsVarAccessorsFoundCompanion(
            scope, stringVarFqName, getter, setter,
            companionParent + "." + JvmAbi.getterName(varName),
            companionParent + "." + JvmAbi.setterName(varName)
        )
    }

    fun accessorsFqNameStringFor(stringVarFqName: String): Pair<String, String> {
        val varFqName = FqName(stringVarFqName)
        val varShortName = varFqName.shortName().asString()
        val stringVarParentFqName = varFqName.parent().asString()
        return Pair(
            stringVarParentFqName + "." + JvmAbi.getterName(varShortName),
            stringVarParentFqName + "." + JvmAbi.setterName(varShortName)
        )
    }

    fun checkAccessorFound(methods: Array<PsiMethod>, stringFqName: String, propertyFqName: String, static: Boolean) {
        assertNotNull(methods.find {
                          stringFqName == (it as KtLightMethod).fqName().toString()
                                  &&
                                  (it.lightMemberOrigin?.originalElement as KtProperty).fqName?.asString() == propertyFqName
                                  &&
                                  it.hasModifierProperty(PsiModifier.STATIC) == static
                      }, "Accessor $stringFqName property=$propertyFqName static=$static not found\n" + accessorArrayDebugToString(methods))
    }

    @Test
    fun testGetMethodsByNameWithFunctions() {
        myFixture.configureByFile("kotlinShortNamesCacheTestDataMethods.kt")
        val scope = GlobalSearchScope.moduleWithDependenciesAndLibrariesScope(myFixture.module)
        runReadAction {
            checkIsSingleMethodFound(scope, "KotlinShortNamesCacheTestDataMethodsKt.topLevelFunction", true)
            checkIsSingleMethodFound(scope, "B1.staticMethodOfObject", true)
            checkIsSingleMethodFound(scope, "B1.nonStaticMethodOfObject", false)
            checkIsSingleMethodFound(scope, "C1.methodOfClass", false)
            checkIsSingleMethodFoundCompanion(scope, "C1.Companion.staticMethodOfCompanion")
            checkIsSingleMethodFound(scope, "C1.Companion.nonStaticMethodOfCompanion", false)
        }
    }

    fun doTestGetMethodsByNameWithAccessors(file: String) {
        myFixture.configureByFile(file)
        val scope = GlobalSearchScope.moduleWithDependenciesAndLibrariesScope(myFixture.module)
        runReadAction {
            checkIsVarAccessorsFound(
                scope, "topLevelVar", "KotlinShortNameCacheTestData.getTopLevelVar",
                "KotlinShortNameCacheTestData.setTopLevelVar", true
            )

            checkIsVarAccessorsFound(scope, "B1.staticObjectVar", true)
            checkIsVarAccessorsFound(scope, "B1.nonStaticObjectVar", false)
            checkIsVarAccessorsFound(scope, "C1.classVar", false)
            checkIsVarAccessorsFoundCompanion(scope, "C1.Companion.staticCompanionVar")
            checkIsVarAccessorsFound(scope, "C1.Companion.nonStaticCompanionVar", false)
        }
    }

    @Test
    fun testGetMethodsByNameWithDefaultPropertyAccessors() {
        doTestGetMethodsByNameWithAccessors("kotlinShortNamesCacheTestDataDefaultProperties.kt")
    }

    @Test
    fun testGetMethodsByNameWithCustomPropertyAccessors() {
        doTestGetMethodsByNameWithAccessors("kotlinShortNamesCacheTestDataCustomProperties.kt")
    }

    fun checkFieldFound(methods: Array<PsiField>, stringFqName: String, static: Boolean) {
        assertNotNull(methods.find {
                          stringFqName == (it as KtLightField).fqName().toString()
                                  &&
                                  it.hasModifierProperty(PsiModifier.STATIC) == static
                      }, "Field $stringFqName with static=$static not found\n" + fieldArrayDebugToString(methods))
    }

    fun fieldArrayDebugToString(a: Array<PsiField>) = a.joinToString("\n") {
        "${(it as KtLightField).fqName()} property=${(it.kotlinOrigin as KtProperty).fqName} static=${it.hasModifierProperty(PsiModifier.STATIC)}"
    }


    fun checkIsSingleFieldFound(scope: GlobalSearchScope, stringFqName: String, static: Boolean, query: String = shortName(stringFqName)) {
        cacheInstance.getFieldsByName(query, scope).let {
            checkFieldFound(it, stringFqName, static)
            assertThat(it).hasSize(1)
        }
    }

    @Test
    fun testGetFieldsByName() {
        myFixture.configureByFile("kotlinShortNamesCacheTestDataFields.kt")
        val scope = GlobalSearchScope.moduleWithDependenciesAndLibrariesScope(myFixture.module)
        runReadAction {
            checkIsSingleFieldFound(scope, "KotlinShortNamesCacheTestDataFieldsKt.topLevelVar", true)
            checkIsSingleFieldFound(scope, "B1.objectVar", true)
            checkIsSingleFieldFound(scope, "C1.classVar", false)
            checkIsSingleFieldFound(scope, "C1.companionVar", true)
        }
    }

    private fun shortName(fqName: String): String {
        return FqName(fqName).shortName().asString()
    }

    companion object {
        private val descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(descriptor)
    }
}