// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.codeInsight

import com.intellij.codeInsight.generation.OverrideImplementsAnnotationsFilter
import com.intellij.psi.PsiFile
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.config.ApiVersion
import org.jetbrains.kotlin.config.LanguageVersion
import org.jetbrains.kotlin.idea.base.analysis.api.utils.allowAnalysisFromWriteActionInEdt
import org.jetbrains.kotlin.idea.codeInsight.KotlinOverrideImplementTester
import org.jetbrains.kotlin.idea.refactoring.isAbstract
import org.jetbrains.kotlin.idea.searching.inheritors.DirectKotlinClassInheritorsSearch
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.idea.test.withCustomLanguageAndApiVersion
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Runs the override and implement members tests of [KotlinOverrideImplementTester] with the K2 handlers.
 * The members of an abstract class go to its first direct inheritor, when it has one.
 */
@TestApplication
internal class FirOverrideImplementTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    private val tester by lazy { KotlinOverrideImplementTester(myFixture, FirOverrideImplementTestMixIn, ::findInheritor) }

    @BeforeEach
    fun setUpTestDataPath() {
        myFixture.testDataPath = IDEA_TEST_DATA_DIR.resolve("codeInsight/overrideImplement").slashedPath
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    private fun findInheritor(classOrObject: KtClassOrObject): KtClassOrObject {
        val inheritor = if (classOrObject is KtClass && classOrObject.isAbstract()) {
            allowAnalysisFromWriteActionInEdt(classOrObject) {
                DirectKotlinClassInheritorsSearch.search(classOrObject).firstOrNull() as? KtClass
            }
        } else {
            null
        }

        return inheritor ?: classOrObject
    }

    // K2 only tests

    @Test
    fun testImplementFromInterface() {
        tester.doImplementDirectoryTest(memberToOverride = "foo")
    }

    @Test
    fun testContextParameters() {
        tester.doImplementFileTest()
    }

    @Test
    fun testImplementContextFunction() {
        tester.doImplementFileTest()
    }

    @Test
    fun testAnnotatedContextFunction() {
        tester.doImplementFileTest()
    }

    @Test
    fun testImplementDeprecatedFunction() {
        tester.doImplementFileTest()
    }

    @Test
    fun testSubstitutionOverrideOutProjection() {
        tester.doImplementFileTest()
    }

    @Test
    fun testImplementFromMultipleSupers() {
        tester.doMultiImplementFileTest()
    }

    @Test
    fun testOverrideLateinitVal() {
        tester.doOverrideFileTest("name")
    }

    // Shared with K1

    @Test
    fun testNoCallToAbstractSuper() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testNoCallToAbstractSuper2() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testAndroidxNotNull() {
        tester.doOverrideDirectoryTest("foo")
    }

    @Test
    fun testEmptyClassBodyFunctionMethod() {
        tester.doImplementFileTest()
    }

    @Test
    fun testFunctionMethod() {
        tester.doImplementFileTest()
    }

    @Test
    fun testFunctionProperty() {
        tester.doImplementFileTest()
    }

    @Test
    fun testFunctionWithTypeParameters() {
        tester.doImplementFileTest()
    }

    @Test
    fun testGenericTypesSeveralMethods() {
        tester.doImplementFileTest()
    }

    @Test
    fun testSuspendOverride() {
        tester.doImplementFileTest()
    }

    @Test
    fun testJavaInterfaceMethod() {
        tester.doImplementDirectoryTest()
    }

    @Test
    fun testJavaClassWithField() {
        tester.doOverrideDirectoryTest()
    }

    @Test
    fun testJavaInterfaceMethodInCorrectOrder() {
        tester.doMultiImplementDirectoryTest()
    }

    @Test
    fun testJavaInterfaceMethodWithTypeParameters() {
        tester.doMultiImplementDirectoryTest()
    }

    @Test
    fun testJavaParameters() {
        tester.doImplementDirectoryTest()
    }

    @Test
    fun testFunctionFromInterfaceInJava() {
        tester.doImplementJavaDirectoryTest("foo.KotlinInterface", "bar")
    }

    @Test
    fun testGenericMethod() {
        tester.doImplementFileTest()
    }

    @Test
    fun testImplementJavaRawSubclass() {
        tester.doImplementDirectoryTest()
    }

    @Test
    fun testProperty() {
        tester.doImplementFileTest()
    }

    @Test
    fun testPropertyWithGetter() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testInterfaceGenericImplement() {
        tester.doImplementFileTest()
    }

    @Test
    fun testDefaultValues() {
        tester.doImplementFileTest()
    }

    @Test
    fun testRespectCaretPosition() {
        tester.doMultiImplementFileTest()
    }

    @Test
    fun testGenerateMulti() {
        tester.doMultiImplementFileTest()
    }

    @Test
    fun testInterfaceNullableFunction() {
        tester.doImplementFileTest()
    }

    @Test
    fun testKtij16175() {
        tester.doImplementFileTest()
    }

    @Test
    fun testOverrideUnitFunction() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testOverrideNonUnitFunction() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testOverrideFunctionProperty() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testOverrideFunctionPropertyWithoutBody() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testOverridePrimitiveProperty() {
        tester.doMultiImplementFileTest()
    }

    @Test
    fun testOverrideGenericFunction() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testMultiOverride() {
        tester.doMultiOverrideFileTest()
    }

    @Test
    fun testDelegatedMembers() {
        tester.doMultiOverrideFileTest()
    }

    @Test
    fun testOverrideExplicitFunction() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testOverrideExtensionFunction() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testOverrideExtensionProperty() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testOverrideMutableExtensionProperty() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testComplexMultiOverride() {
        tester.doMultiOverrideFileTest()
    }

    @Test
    fun testOverrideRespectCaretPosition() {
        tester.doMultiOverrideFileTest()
    }

    @Test
    fun testOverrideJavaMethod() {
        tester.doOverrideDirectoryTest("getAnswer")
    }

    @Test
    fun testJavaMethodWithPackageVisibility() {
        tester.doOverrideDirectoryTest("getFooBar")
    }

    @Test
    fun testJavaMethodWithPackageVisibilityFromOtherPackage() {
        tester.doMultiOverrideDirectoryTest()
    }

    @Test
    fun testJavaMethodWithPackageProtectedVisibility() {
        tester.doOverrideDirectoryTest("getFooBar")
    }

    @Test
    fun testPrivateJavaMethod() {
        tester.doMultiOverrideDirectoryTest()
    }

    @Test
    fun testImplementSamAdapters() {
        tester.doImplementDirectoryTest()
    }

    @Test
    fun testOverrideFromFunctionPosition() {
        tester.doMultiOverrideFileTest()
    }

    @Test
    fun testOverrideFromClassName() {
        tester.doMultiOverrideFileTest()
    }

    @Test
    fun testOverrideFromLBrace() {
        tester.doMultiOverrideFileTest()
    }

    @Test
    fun testOverrideSamAdapters() {
        tester.doOverrideDirectoryTest("foo")
    }

    @Test
    fun testSameTypeName() {
        tester.doOverrideDirectoryTest()
    }

    @Test
    fun testPropagationKJK() {
        tester.doOverrideDirectoryTest()
    }

    @Test
    fun testMultipleSupers() {
        tester.doMultiOverrideFileTest()
    }

    @Test
    fun testNoAnyMembersInInterface() {
        tester.doMultiOverrideFileTest()
    }

    @Test
    fun testNoAnyMembersInAnnotation() {
        tester.doMultiOverrideFileTest()
    }

    @Test
    fun testNoAnyMembersInValueClass() {
        tester.doMultiOverrideFileTest()
    }

    @Test
    fun testNoAnyMembersInValueClassWithGenerics() {
        tester.doMultiOverrideFileTest()
    }

    @Test
    fun testLocalClass() {
        tester.doImplementFileTest()
    }

    @Test
    fun testStarProjections() {
        tester.doImplementFileTest()
    }

    @Test
    fun testEscapeIdentifiers() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testValueClass() {
        tester.doImplementFileTest()
    }

    @Test
    fun testLongPackageName() {
        tester.doImplementFileTest()
    }

    @Test
    fun testVarArgs() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testSuspendFun() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testDoNotOverrideFinal() {
        tester.doMultiOverrideFileTest()
    }

    @Test
    fun testSuperPreference() {
        tester.doMultiOverrideFileTest()
    }

    @Test
    fun testAmbiguousSuper() {
        tester.doMultiOverrideFileTest()
    }

    @Test
    fun testImplementFunctionType() {
        tester.doMultiImplementFileTest()
    }

    @Test
    fun testQualifySuperType() {
        tester.doOverrideFileTest("f")
    }

    @Test
    fun testGenericSuperClass() {
        tester.doOverrideFileTest("iterator")
    }

    @Test
    fun testDuplicatedAnyMembersBug() {
        tester.doMultiOverrideFileTest()
    }

    @Test
    fun testEqualsInInterface() {
        tester.doOverrideFileTest("equals")
    }

    @Test
    fun testCopyKDoc() {
        tester.doOverrideFileTest("foo")
    }

    @Test
    fun testConvertJavaDoc() {
        tester.doOverrideDirectoryTest("foo")
    }

    @Test
    fun testPlatformTypes() {
        tester.doOverrideDirectoryTest("foo")
    }

    @Test
    fun testPlatformCollectionTypes() {
        tester.doOverrideDirectoryTest("foo")
    }

    @Test
    fun testNullableJavaType() {
        tester.doOverrideDirectoryTest("foo")
    }

    @Test
    fun testJavaxNonnullJavaType() {
        tester.doOverrideDirectoryTest("foo")
    }

    @Test
    fun testNullableKotlinType() {
        tester.doOverrideDirectoryTest("foo")
    }

    @Test
    fun testAbstractAndNonAbstractInheritedFromInterface() {
        tester.doImplementFileTest("getFoo")
    }

    @Test
    fun testTypeAliasNotExpanded() {
        tester.doOverrideFileTest("test")
    }

    @Test
    fun testDataClassEquals() {
        tester.doOverrideFileTest("equals")
    }

    @Test
    fun testCopyExperimental() {
        withCustomLanguageAndApiVersion(myFixture.project, myFixture.module, LanguageVersion.KOTLIN_1_3, ApiVersion.KOTLIN_1_3) {
            tester.doOverrideFileTest("targetFun")
        }
    }

    @Test
    fun testDropAnnotations() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testCopyAnnotationsAllowedByExtension() {
        val filterExtension = object : OverrideImplementsAnnotationsFilter {
            override fun getAnnotations(file: PsiFile) = arrayOf("AllowedAnnotation")
        }

        OverrideImplementsAnnotationsFilter.EP_NAME.point.registerExtension(filterExtension, myFixture.testRootDisposable)

        tester.doOverrideFileTest()
    }

    @Test
    fun testUnresolvedType() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testUnresolvedType2() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testImplementFromClassName() {
        tester.doMultiImplementFileTest()
    }

    @Test
    fun testImplementFromClassName2() {
        tester.doMultiImplementFileTest()
    }

    @Test
    fun testImplementFromClassName3() {
        tester.doMultiImplementFileTest()
    }

    @Test
    fun testImplementFromClassName4() {
        tester.doMultiImplementFileTest()
    }

    @Test
    fun testImplementFromClassName5() {
        tester.doMultiImplementFileTest()
    }

    @Test
    fun testImplementFromClassName6() {
        tester.doMultiImplementFileTest()
    }

    @Test
    fun testEnumClass() {
        tester.doOverrideFileTest("toString")
    }

    @Test
    fun testEnumClass2() {
        tester.doOverrideFileTest("toString")
    }

    @Test
    fun testEnumClass3() {
        tester.doOverrideFileTest("toString")
    }

    @Test
    fun testEnumClass4() {
        tester.doOverrideFileTest("toString")
    }

    @Test
    fun testEnumEntry() {
        tester.doOverrideFileTest("foo")
    }

    @Test
    fun testOverrideExternalFunction() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testImplementWithComment() {
        tester.doMultiImplementFileTest()
    }

    @Test
    fun testImplementWithComment2() {
        tester.doMultiImplementFileTest()
    }

    @Test
    fun testImplementWithComment3() {
        tester.doMultiImplementFileTest()
    }

    @Test
    fun testImplementWithComment4() {
        tester.doMultiImplementFileTest()
    }

    @Test
    fun testGenericClass() {
        tester.doMultiImplementFileTest()
    }

    @Test
    fun testDoNotRenderRedundantModifiers() {
        tester.doMultiOverrideFileTest()
    }

    private companion object {
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
