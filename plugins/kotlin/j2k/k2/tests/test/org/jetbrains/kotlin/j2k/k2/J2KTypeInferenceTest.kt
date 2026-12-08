// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.j2k.k2

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiNamedElement
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.j2k.J2KTypeInference
import org.jetbrains.kotlin.j2k.J2K_PROJECT_DESCRIPTOR
import org.jetbrains.kotlin.j2k.Nullability
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class J2KTypeInferenceTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = J2K_PROJECT_DESCRIPTOR)

    @Test
    fun testFieldAssignedOnOnePathStaysNullable() {
        val decisions = decisionsByName(
            """
            public class C {
                private String assignedOnOnePath;
                private String assignedOnEveryPath;

                public C(boolean c) {
                    if (c) assignedOnOnePath = "x";
                    assignedOnEveryPath = "y";
                }
            }
            """
        )
        assertEquals(Nullability.Nullable, decisions["assignedOnOnePath"])
        assertEquals(Nullability.NotNull, decisions["assignedOnEveryPath"])
    }

    @Test
    fun testLibraryMethodAnnotationReachesLocal() {
        val decisions = decisionsByName(
            """
            public class C {
                void test() {
                    Integer boxed = Integer.valueOf(100);
                }
            }
            """
        )
        assertEquals(Nullability.NotNull, decisions["boxed"])
    }

    @Test
    fun testThrowingContractBranchGivesNoValue() {
        val decisions = decisionsByName(
            """
            import java.util.List;

            class C {
                void test(List<String> list) {
                    String first = list.get(0);
                }
            }
            """
        )
        assertEquals(Nullability.Default, decisions["first"])
    }

    @Test
    fun testWildcardElementsLinkOneWay() {
        val decisions = decisionsByName(
            """
            import java.util.List;

            class C {
                void test(List<String> withNull, List<String> clean, List<String> target) {
                    withNull.add(null);
                    List<? extends String> either = withNull;
                    either = clean;
                    String fromEither = either.get(0);
                    String fromClean = clean.get(0);

                    List<? super String> sink = target;
                    sink.add(null);
                    String fromTarget = target.get(0);
                }
            }
            """
        )
        assertEquals(Nullability.Nullable, decisions["fromEither"])
        assertEquals(Nullability.Default, decisions["fromClean"])
        assertEquals(Nullability.Nullable, decisions["fromTarget"])
    }

    @Test
    fun testPackagePrivateMembersUseTheWholePackage() {
        myFixture.addFileToProject(
            "p/Other.java", """
            package p;

            class Other {
                void use(C c) {
                    c.packageMethod("y");
                    c.publicMethod("y");
                    c.packageField = null;
                }
            }
            """.trimIndent()
        )
        val decisions = decisionsByName(
            """
            package p;

            public class C {
                String packageField = "x";

                void packageMethod(String packageParameter) {}

                public void publicMethod(String publicParameter) {}

                void call() {
                    packageMethod("x");
                    publicMethod("x");
                }
            }
            """, "p/C.java"
        )
        assertEquals(Nullability.NotNull, decisions["packageParameter"])
        assertEquals(Nullability.Default, decisions["publicParameter"])
        assertEquals(Nullability.Nullable, decisions["packageField"])
    }

    private fun decisionsByName(javaCode: String, path: String = "C.java"): Map<String?, Nullability> {
        val file = myFixture.addFileToProject(path, javaCode.trimIndent())
        return runReadAction { J2KTypeInference(file).decisions.mapKeys { (it.key as? PsiNamedElement)?.name } }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(J2K_PROJECT_DESCRIPTOR)
    }
}
