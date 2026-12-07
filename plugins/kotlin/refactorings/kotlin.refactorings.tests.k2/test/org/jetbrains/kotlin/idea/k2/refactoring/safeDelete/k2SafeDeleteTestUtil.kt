// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.safeDelete

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiParameter
import com.intellij.psi.PsiTypeParameter
import com.intellij.refactoring.modplan.ModPlanOption
import com.intellij.refactoring.modplan.safeDelete.ModPlanSafeDeleteOptions
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.jetbrains.kotlin.idea.refactoring.safeDelete.InteractiveSafeDeleteFlow
import org.jetbrains.kotlin.idea.refactoring.safeDelete.SafeDeleteFlow
import org.jetbrains.kotlin.idea.refactoring.safeDelete.doSafeDeleteTest
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtTypeParameter
import java.nio.file.Files
import java.nio.file.Path

/**
 * The kind of a K2 safe delete test: the class of the element to delete, and if the test also opens the `*WithJava` second file.
 * Each kind has a `doXTest` method in the K2 safe delete bases.
 */
internal enum class K2SafeDeleteTestKind(val elementClass: Class<out PsiElement>, val withJava: Boolean) {
    CLASS(KtClass::class.java, false),
    CLASS_WITH_JAVA(KtClass::class.java, true),
    JAVA_CLASS(PsiClass::class.java, true),
    JAVA_TYPE_PARAMETER(PsiTypeParameter::class.java, true),
    OBJECT(KtObjectDeclaration::class.java, false),
    FUNCTION(KtFunction::class.java, false),
    FUNCTION_WITH_JAVA(KtFunction::class.java, true),
    JAVA_METHOD(PsiMethod::class.java, true),
    JAVA_PARAMETER(PsiParameter::class.java, true),
    PROPERTY(KtProperty::class.java, false),
    PROPERTY_WITH_JAVA(KtProperty::class.java, true),
    JAVA_PROPERTY(PsiMethod::class.java, true),
    TYPE_ALIAS(KtTypeAlias::class.java, false),
    TYPE_PARAMETER(KtTypeParameter::class.java, false),
    TYPE_PARAMETER_WITH_JAVA(KtTypeParameter::class.java, true),
    VALUE_PARAMETER(KtParameter::class.java, false),
    VALUE_PARAMETER_WITH_JAVA(KtParameter::class.java, true),
}

/**
 * The options that the `// SAFE_DELETE_OPTIONS: id=value` directive of the K2 test data may set.
 */
private val K2_KNOWN_OPTIONS: List<ModPlanOption<*>> = listOf(
    ModPlanSafeDeleteOptions.SEARCH_IN_COMMENTS,
    ModPlanSafeDeleteOptions.SEARCH_IN_NON_CODE,
    ModPlanSafeDeleteOptions.DELETE_HIERARCHY,
    ModPlanKotlinSafeDeleteOptions.DELETE_EXPECT_ACTUAL,
    ModPlanKotlinSafeDeleteOptions.DELETE_SUPER_DECLARATIONS
)

/**
 * Runs [doSafeDeleteTest] for [path] with the element class of [kind], the K2 known options and [flow].
 * A [K2SafeDeleteTestKind.VALUE_PARAMETER] test first adds the `<test>.kt.dependency` file to the project as `Dependency.kt`, if it exists.
 */
internal fun doK2SafeDeleteTest(
    fixture: JavaCodeInsightTestFixture,
    path: String,
    kind: K2SafeDeleteTestKind,
    flow: SafeDeleteFlow = InteractiveSafeDeleteFlow,
) {
    if (kind == K2SafeDeleteTestKind.VALUE_PARAMETER) {
        val dependency = Path.of("$path.dependency")
        if (Files.exists(dependency)) {
            fixture.addFileToProject("Dependency.kt", Files.readString(dependency))
        }
    }
    doSafeDeleteTest(fixture, path, kind.elementClass, kind.withJava, K2_KNOWN_OPTIONS, flow)
}
