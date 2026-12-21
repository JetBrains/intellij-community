// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.fir.testGenerator

import org.jetbrains.kotlin.idea.k2.injection.AbstractK2AnnotationInjectionTest
import org.jetbrains.kotlin.idea.k2.injection.AbstractK2InjectionAnnotationInsertionTest
import org.jetbrains.kotlin.idea.k2.injection.AbstractK2KDocSectionManipulatorTest
import org.jetbrains.kotlin.idea.k2.injection.AbstractK2KotlinInMarkdownAnalysisTest
import org.jetbrains.kotlin.idea.k2.injection.AbstractK2KotlinInMarkdownHighlightingTest
import org.jetbrains.kotlin.testGenerator.generator.TestGenerator
import org.jetbrains.kotlin.testGenerator.model.GroupCategory.HIGHLIGHTING
import org.jetbrains.kotlin.testGenerator.model.Junit5Suite
import org.jetbrains.kotlin.testGenerator.model.MutableTWorkspace
import org.jetbrains.kotlin.testGenerator.model.Patterns
import org.jetbrains.kotlin.testGenerator.model.model
import org.jetbrains.kotlin.testGenerator.model.testClass
import org.jetbrains.kotlin.testGenerator.model.testGroup
import org.jetbrains.kotlin.testGenerator.model.withPrecondition
import org.jetbrains.kotlin.testGenerator.model.workspace

fun main() {
    TestGenerator.write(workspace { generateK2InjectionTests() })
}

internal fun MutableTWorkspace.generateK2InjectionTests() {
    testGroup("injection/k2/tests", category = HIGHLIGHTING) {
        testClass<AbstractK2KDocSectionManipulatorTest>(junit5 = Junit5Suite()) {
            model("kDocSectionManipulator", testMethodName = "doTestContentChange")
        }

        testClass<AbstractK2AnnotationInjectionTest>(
            generatedClassName = "org.jetbrains.kotlin.idea.k2.injection.K2KotlinAnnotationInjectionTestGenerated",
            junit5 = Junit5Suite()
        ) {
            model("languageAnnotatedKotlinAnnotation", pattern = Patterns.forRegex("^(.+)\\.(kt|java|md)$").withPrecondition { it != "Declarations.kt" })
        }

        testClass<AbstractK2AnnotationInjectionTest>(
            generatedClassName = "org.jetbrains.kotlin.idea.k2.injection.K2JavaAnnotationInjectionTestGenerated",
            junit5 = Junit5Suite()
        ) {
            model("languageAnnotatedJavaAnnotation")
        }

        testClass<AbstractK2AnnotationInjectionTest>(
            generatedClassName = "org.jetbrains.kotlin.idea.k2.injection.K2JavaAnnotationInjectionWithCallableNameIndexTestGenerated",
            junit5 = Junit5Suite(
                classAnnotations = listOf(
                    "RegistryKey(key = \"kotlin.highlighting.injection.use.probably.injected.callable.names\", value = \"true\")"
                ),
                imports = listOf("com.intellij.testFramework.junit5.RegistryKey")
            )
        ) {
            model("languageAnnotatedJavaAnnotation", pattern = Patterns.forRegex("^(named|default)\\.kt$"))
        }

        testClass<AbstractK2KotlinInMarkdownHighlightingTest>(junit5 = Junit5Suite()) {
            model("kotlinInjectedInMarkdownHighlighting", pattern = Patterns.MD)
        }

        for (callableNameIndex in listOf(false, true)) {
            val suffix = if (callableNameIndex) "WithCallableNameIndex" else ""
            val testPackage = "org.jetbrains.kotlin.idea.k2.injection"
            val suite = Junit5Suite(
                classAnnotations = listOf(
                    "RegistryKey(key = \"kotlin.highlighting.injection.use.probably.injected.callable.names\", value = \"$callableNameIndex\")"
                ),
                imports = listOf("com.intellij.testFramework.junit5.RegistryKey")
            )
            testClass<AbstractK2AnnotationInjectionTest>(
                generatedClassName = "$testPackage.K2KotlinMethodInjectionWithJavaRules${suffix}TestGenerated",
                junit5 = suite
            ) {
                model("javaRulesOnKotlinMethods", pattern = Patterns.KT.withPrecondition { it != "Declarations.kt" })
            }
            testClass<AbstractK2AnnotationInjectionTest>(
                generatedClassName = "$testPackage.K2KotlinDeclarationInjectionWithJavaRules${suffix}TestGenerated",
                junit5 = suite
            ) {
                model("javaRulesOnKotlinDeclarations", pattern = Patterns.KT.withPrecondition { it != "Declarations.kt" })
            }
        }

        testClass<AbstractK2KotlinInMarkdownAnalysisTest>(junit5 = Junit5Suite()) {
            model("kotlinInjectedInMarkdownHighlighting", pattern = Patterns.MD)
        }

        for (group in listOf("Calls", "Fallbacks", "Annotations", "Persistence")) {
            testClass<AbstractK2InjectionAnnotationInsertionTest>(
                generatedClassName = "org.jetbrains.kotlin.idea.k2.injection.K2InjectionAnnotationInsertion${group}TestGenerated",
                junit5 = Junit5Suite()
            ) {
                model("injectionAnnotationInsertion/${group.lowercase()}", pattern = Patterns.KT.withPrecondition { it != "Declarations.kt" })
            }
        }
    }
}
