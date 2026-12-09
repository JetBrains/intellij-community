// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.fir.uast.test

import com.intellij.openapi.project.Project
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.KtAssert
import org.jetbrains.uast.test.common.kotlin.UastResolveApiFixtureTestBase
import org.junit.jupiter.api.Test

@TestApplication
class FirUastResolveApiFixtureTest : UastResolveApiFixtureTestBase {
    companion object {
        private val descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(descriptor)
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)

    private val whitelist : Set<String> = setOf(
        // TODO: multiResolve
        "MultiInvokableObjectResolve",
    )

    private fun isExpectedToFail(key: String): Boolean {
        return key in whitelist
    }

    private fun doCheckRunner(key: String, checkCallback: () -> Unit) {
        try {
            checkCallback()
        } catch (e: AssertionError) {
            if (isExpectedToFail(key))
                return
            else
                throw e
        }
        if (isExpectedToFail(key)) {
            KtAssert.fail("This test seems not fail anymore. Drop this from the white-list and re-run the test.")
        }
    }

    private fun doCheck(key: String, checkCallback: (JavaCodeInsightTestFixture, Project) -> Unit) {
        doCheckRunner(key) {
            checkCallback(myFixture, myFixture.project)
        }
    }

    private fun doCheck(key: String, checkCallback: (JavaCodeInsightTestFixture) -> Unit) {
        doCheckRunner(key) {
            checkCallback(myFixture)
        }
    }

    @Test
    fun testResolveStringFromUast() {
        checkResolveStringFromUast(myFixture, myFixture.project)
    }

    @Test
    fun testResolveBuiltinOperator() {
        checkResolveBuiltinOperator(myFixture, myFixture.project)
    }

    @Test
    fun testResolveBuiltinClass() {
        checkResolveBuiltinClass(myFixture, myFixture.project)
    }

    @Test
    fun testMultiResolve() {
        checkMultiResolve(myFixture)
    }

    @Test
    fun testMultiResolveJava() {
        checkMultiResolveJava(myFixture)
    }

    @Test
    fun testMultiResolveJavaAmbiguous() {
        checkMultiResolveJavaAmbiguous(myFixture)
    }

    @Test
    fun testResolveFromBaseJava() {
        checkResolveFromBaseJava(myFixture)
    }

    @Test
    fun testMultiResolveInClass() {
        checkMultiResolveInClass(myFixture)
    }

    @Test
    fun testResolveToFacade() {
        checkResolveToFacade(myFixture)
    }

    @Test
    fun testMultiConstructorResolve() {
        checkMultiConstructorResolve(myFixture, myFixture.project)
    }

    @Test
    fun testMultiInvokableObjectResolve() {
        doCheck("MultiInvokableObjectResolve", ::checkMultiInvokableObjectResolve)
    }

    @Test
    fun testMultiResolveJvmOverloads() {
        checkMultiResolveJvmOverloads(myFixture)
    }

    @Test
    fun testLocalResolve_class() {
        checkLocalResolve_class(myFixture)
    }

    @Test
    fun testLocalResolve_function() {
        checkLocalResolve_function(myFixture)
    }

    @Test
    fun testGetJavaClass() {
        checkGetJavaClass(myFixture)
    }

    @Test
    fun testResolveLocalDefaultConstructor() {
        checkResolveLocalDefaultConstructor(myFixture)
    }

    @Test
    fun testResolveJavaDefaultConstructor() {
        checkResolveJavaDefaultConstructor(myFixture)
    }

    @Test
    fun testResolveKotlinDefaultConstructor() {
        checkResolveKotlinDefaultConstructor(myFixture)
    }

    @Test
    fun testResolveJavaClassAsAnonymousObjectSuperType() {
        checkResolveJavaClassAsAnonymousObjectSuperType(myFixture)
    }

    @Test
    fun testResolveCompiledAnnotation() {
        checkResolveCompiledAnnotation(myFixture)
    }

    @Test
    fun testResolveExplicitLambdaParameter() {
        checkResolveExplicitLambdaParameter(myFixture)
    }

    @Test
    fun testResolveImplicitLambdaParameter() {
        checkResolveImplicitLambdaParameter(myFixture)
    }

    @Test
    fun testResolveImplicitLambdaParameter_binary() {
        checkResolveImplicitLambdaParameter_binary(myFixture)
    }

    @Test
    fun testNullityOfResolvedLambdaParameter() {
        checkNullityOfResolvedLambdaParameter(myFixture)
    }

    @Test
    fun testResolveSyntheticMethod() {
        checkResolveSyntheticMethod(myFixture)
    }

    @Test
    fun testMapFunctions() {
        checkMapFunctions(myFixture)
    }

    @Test
    fun testListIterator() {
        checkListIterator(myFixture)
    }

    @Test
    fun testStringJVM() {
        checkStringJVM(myFixture)
    }

    @Test
    fun testArgumentMappingDefaultValue() {
        checkArgumentMappingDefaultValue(myFixture)
    }

    @Test
    fun testArgumentMappingExtensionFunction() {
        checkArgumentMappingExtensionFunction(myFixture)
    }

    @Test
    fun testArgumentMappingVararg() {
        checkArgumentMappingVararg(myFixture)
    }

    @Test
    fun testArgumentMappingOOBE() {
        checkArgumentMappingOOBE(myFixture)
    }

    @Test
    fun testArgumentMappingSAM() {
        checkArgumentMappingSAM(myFixture)
    }

    @Test
    fun testArgumentMappingSAM_methodReference() {
        checkArgumentMappingSAM_methodReference(myFixture)
    }

    @Test
    fun testParameterForArgument_extensionReceiver_suspend() {
        checkParameterForArgument_extensionReceiver_suspend(myFixture)
    }

    @Test
    fun testSyntheticEnumMethods() {
        checkSyntheticEnumMethods(myFixture)
    }

    @Test
    fun testArrayAccessOverloads() {
        checkArrayAccessOverloads(myFixture)
    }

    @Test
    fun testPrimitiveOperator() {
        checkPrimitiveOperator(myFixture)
    }

    @Test
    fun testOperatorOverloads() {
        checkOperatorOverloads(myFixture)
    }

    @Test
    fun testOperatorMultiResolvable() {
        checkOperatorMultiResolvable(myFixture)
    }

    @Test
    fun testResolveAnnotationOnSetparam() {
        checkResolveAnnotationOnSetparam(myFixture)
    }

    @Test
    fun testResolveDataClassSyntheticMember() {
        checkResolveDataClassSyntheticMember(myFixture, isK2 = true)
    }

    @Test
    fun testResolveSyntheticJavaPropertyCompoundAccess() {
        checkResolveSyntheticJavaPropertyCompoundAccess(myFixture)
    }

    @Test
    fun testResolveKotlinPropertyCompoundAccess() {
        checkResolveKotlinPropertyCompoundAccess(myFixture)
    }

    @Test
    fun testResolveSyntheticJavaPropertyAccessor_setter() {
        checkResolveSyntheticJavaPropertyAccessor_setter(myFixture)
    }

    @Test
    fun testResolveSyntheticJavaPropertyAccessor_getter() {
        checkResolveSyntheticJavaPropertyAccessor_getter(myFixture)
    }

    @Test
    fun testResolveKotlinPropertyAccessor() {
        checkResolveKotlinPropertyAccessor(myFixture)
    }

    @Test
    fun testResolveKotlinPropertyAccessor_binary() {
        checkResolveKotlinPropertyAccessor_binary(myFixture)
    }

    @Test
    fun testResolveBackingField() {
        checkResolveBackingField(myFixture)
    }

    @Test
    fun testResolveBackingFieldInCompanionObject() {
        checkResolveBackingFieldInCompanionObject(myFixture)
    }

    @Test
    fun testResolveStaticImportFromObject() {
        checkResolveStaticImportFromObject(myFixture)
    }

    @Test
    fun testResolveToSubstituteOverride() {
        checkResolveToSubstituteOverride(myFixture)
    }

    @Test
    fun testResolveEnumEntrySuperType() {
        checkResolveEnumEntrySuperType(myFixture)
    }

    @Test
    fun testResolveFunInterfaceSamWithValueClassInSignature() {
        checkResolveFunInterfaceSamWithValueClassInSignature(myFixture, isK2 = true)
    }

    @Test
    fun testResolveLambdaInvoke() {
        checkLambdaInvoke(myFixture)
    }

    @Test
    fun testIsMethodCallCanBeOneOfInvoke() {
        checkIsMethodCallCanBeOneOfInvoke(myFixture)
    }

    @Test
    fun testIsMethodCallCanBeOneOfRegularMethod() {
        checkIsMethodCallCanBeOneOfRegularMethod(myFixture)
    }

    @Test
    fun testCheckIsMethodCallCanBeOneOfConstructor() {
        checkIsMethodCallCanBeOneOfConstructor(myFixture)
    }

    @Test
    fun testIsMethodCallCanBeOneOfImportAliased() {
        checkIsMethodCallCanBeOneOfImportAliased(myFixture)
    }

    @Test
    fun testParentOfParameterOfCatchClause() {
        checkParentOfParameterOfCatchClause(myFixture)
    }

    @Test
    fun testCompanionConstantAsVarargAnnotationValue() {
        checkCompanionConstantAsVarargAnnotationValue(myFixture)
    }

    @Test
    fun testResolveThisExpression() {
        checkResolveThisExpression(myFixture)
    }

    @Test
    fun testResolveThisExpressionAsLambdaReceiver() {
        checkResolveThisExpressionAsLambdaReceiver(myFixture)
    }

    @Test
    fun testResolveThisExpressionForExtensionFunctionType() {
        checkResolveThisExpressionForExtensionFunctionType(myFixture)
    }

    @Test
    fun testResolvePropertiesInCompanionObjectFromBinaryDependency() {
        checkResolvePropertiesInCompanionObjectFromBinaryDependency(myFixture)
    }

    @Test
    fun testResolvePropertiesInInnerClass() {
        checkResolvePropertiesInInnerClass(myFixture)
    }

    @Test
    fun testResolvePropertiesInInnerClassFromBinaryDependency() {
        checkResolvePropertiesInInnerClassFromBinaryDependency(myFixture)
    }

    @Test
    fun testResolveConstructorCallFromLibrary() {
        checkResolveConstructorCallFromLibrary(myFixture)
    }

    @Test
    fun testResolveAnnotationConstructorCallFromLibrary() {
        checkResolveAnnotationConstructorCallFromLibrary(myFixture)
    }

    @Test
    fun testResolveTopLevelInlineReifiedFromLibrary() {
        checkResolveTopLevelInlineReifiedFromLibrary(myFixture, withJvmName = false)
    }

    @Test
    fun testResolveTopLevelInlineReifiedFromLibraryWithJvmName() {
        checkResolveTopLevelInlineReifiedFromLibrary(myFixture, withJvmName = true)
    }

    @Test
    fun testResolveTopLevelInlineReifiedFromLibraryRecursiveTypeParameter() {
        checkResolveTopLevelInlineReifiedFromLibrary_recursiveTypeParameter(myFixture, isK2 = true)
    }

    @Test
    fun testResolveTopLevelInlineReifiedFromLibraryErrorTypeArgument() {
        checkResolveTopLevelInlineReifiedFromLibrary_errorTypeArgument(myFixture)
    }

    @Test
    fun testResolveTopLevelInlineInFacadeFromLibrary() {
        checkResolveTopLevelInlineInFacadeFromLibrary(myFixture, isK2 = true)
    }

    @Test
    fun testResolveTopLevelInlineReifiedPropertyFromLibrary() {
        checkResolveTopLevelInlineReifiedPropertyFromLibrary(myFixture, isK2 = true)
    }

    @Test
    fun testResolveInnerInlineFromLibrary() {
        checkResolveInnerInlineFromLibrary(myFixture)
    }

    @Test
    fun testResolveJvmNameOnFunctionFromLibrary() {
        checkResolveJvmNameOnFunctionFromLibrary(myFixture)
    }

    @Test
    fun testResolveJvmNameOnGetterFromLibrary() {
        checkResolveJvmNameOnGetterFromLibrary(myFixture)
    }

    @Test
    fun testResolveJvmNameOnSetterFromLibrary() {
        checkResolveJvmNameOnSetterFromLibrary(myFixture)
    }

    @Test
    fun testResolveProtoDSL() {
        checkResolveProtoDSL(myFixture, isK2 = true)
    }

    @Test
    fun testResolveCompiledKotlinProperty_pairFirst() {
        checkResolveCompiledKotlinProperty_pairFirst(myFixture)
    }

    @Test
    fun testResolveCompiledKotlinProperty_customLibrary() {
        checkResolveCompiledKotlinProperty_customLibrary(myFixture)
    }

    @Test
    fun testResolveCompiledKotlinProperty_var() {
        checkResolveCompiledKotlinProperty_var(myFixture)
    }

    @Test
    fun testResolveCompiledKotlinProperty_BooleanVarWithIsConvention() {
        checkResolveCompiledKotlinProperty_BooleanVarWithIsConvention(myFixture)
    }

    @Test
    fun testResolveSourceKotlinProperty() {
        checkResolveSourceKotlinProperty(myFixture)
    }

    @Test
    fun testResolveSourceKotlinProperty_var() {
        checkResolveSourceKotlinProperty_var(myFixture)
    }

    @Test
    fun testResolveSourceKotlinProperty_BooleanVarWithIsConvention() {
        checkResolveSourceKotlinProperty_BooleanVarWithIsConvention(myFixture)
    }
}
