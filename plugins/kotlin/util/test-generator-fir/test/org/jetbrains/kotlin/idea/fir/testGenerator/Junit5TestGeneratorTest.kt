// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.testGenerator

import org.jetbrains.kotlin.testGenerator.generator.TestGenerator
import org.jetbrains.kotlin.testGenerator.model.Junit5Suite
import org.jetbrains.kotlin.testGenerator.model.model
import org.jetbrains.kotlin.testGenerator.model.testClass
import org.jetbrains.kotlin.testGenerator.model.testGroup
import org.jetbrains.kotlin.testGenerator.model.workspace
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class Junit5TestGeneratorTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun keepsTestApplicationByDefault() {
        val code = generate(Junit5Suite())

        assertTrue(code.contains("import com.intellij.testFramework.junit5.TestApplication"))
        assertTrue(code.contains("@TestApplication"))
        assertTrue(code.contains("runTest(\"testData/warning.kt\")"))
    }

    @Test
    fun usesAnalysisHostWithoutTestApplication() {
        val code = generate(
            Junit5Suite(
                classAnnotations = listOf("AnalysisHostTest"),
                imports = listOf("com.intellij.testFramework.junit5.AnalysisHostTest"),
                useTestApplication = false
            )
        )

        assertTrue(code.contains("import com.intellij.testFramework.junit5.AnalysisHostTest"))
        assertTrue(code.contains("@AnalysisHostTest"))
        assertFalse(code.contains("TestApplication"))
        assertTrue(code.contains("@TestMetadata(\"warning.kt\")"))
        assertTrue(code.contains("fun testWarning()"))
        assertTrue(code.contains("runTest(\"testData/warning.kt\")"))
    }

    @Test
    fun groupsInspectionModelsInOneSuite() {
        val code = generate(Junit5Suite(useTestApplication = false), listOf("redundantSemicolon", "unusedVariable"))

        assertTrue(code.contains("abstract class WarningTest {"))
        assertTrue(code.contains("class RedundantSemicolon : Object()"))
        assertTrue(code.contains("class UnusedVariable : Object()"))
        assertTrue(code.contains("runTest(\"testData/redundantSemicolon/warning.kt\")"))
        assertTrue(code.contains("runTest(\"testData/unusedVariable/warning.kt\")"))
        assertEquals(2, Regex("fun testWarning\\(").findAll(code).count())
        assertFalse(code.contains("TestApplication"))
    }

    @Test
    fun rejectsDuplicateModelClassNames() {
        val error = assertThrows(IllegalStateException::class.java) {
            generate(Junit5Suite(), listOf("inspectionsLocal/foo", "inspections/foo"))
        }

        assertTrue(error.message.orEmpty().contains("unique model class names"))
    }

    @Test
    fun allowsIgnoredModelWithDuplicateClassName() {
        val junit5 = Junit5Suite()
        val activeModel = "quickfix/addVarianceModifier"
        val ignoredModel = "ignored/addVarianceModifier"
        val code = generate(junit5, listOf(ignoredModel, activeModel), setOf(ignoredModel))

        assertEquals(generate(junit5, listOf(activeModel)), code)
    }

    @Test
    fun rejectsSuiteWithOnlyIgnoredModel() {
        val error = assertThrows(IllegalStateException::class.java) {
            generate(Junit5Suite(), listOf("ignored"), setOf("ignored"))
        }

        assertTrue(error.message.orEmpty().contains("at least one model"))
    }

    @Test
    fun rejectsSuiteWithAllModelsIgnored() {
        val models = listOf("ignoredBefore", "ignoredAfter")
        val error = assertThrows(IllegalStateException::class.java) {
            generate(Junit5Suite(), models, models.toSet())
        }

        assertTrue(error.message.orEmpty().contains("at least one model"))
    }

    @Test
    fun omitsIgnoredModelsAndTheirSeparators() {
        val junit5 = Junit5Suite()
        val activeModels = listOf("redundantSemicolon", "unusedVariable")
        val ignoredModels = setOf("ignoredBefore", "ignoredBetween", "ignoredAfter")
        val code = generate(
            junit5,
            listOf("ignoredBefore", activeModels[0], "ignoredBetween", activeModels[1], "ignoredAfter"),
            ignoredModels
        )

        assertEquals(generate(junit5, activeModels), code)
    }

    @Test
    fun passesModelConstructorArgsToTheBase() {
        val code = generate(Junit5Suite(useTestApplication = false), listOf("gradle8", "gradle7")) { path ->
            "\"${path.removePrefix("gradle")}\""
        }

        assertTrue(code.contains("class Gradle8 : Object(\"8\")"))
        assertTrue(code.contains("class Gradle7 : Object(\"7\")"))
    }

    @Test
    fun rejectsSetUpStatements() {
        val error = assertThrows(IllegalStateException::class.java) {
            val workspace = workspace {
                testGroup("module", kotlinRoot = directory) {
                    File(testDataRoot, "warning.kt").apply { parentFile.mkdirs() }.writeText("fun test() = Unit")
                    testClass<Any>(generatedClassName = "generated.WarningTest", junit5 = Junit5Suite()) {
                        model("", isRecursive = false, setUpStatements = listOf("setUp();"))
                    }
                }
            }
            TestGenerator.write(workspace)
        }

        assertTrue(error.message.orEmpty().contains("does not support setUpStatements"))
    }

    private fun generate(
        junit5: Junit5Suite,
        models: List<String> = listOf(""),
        ignoredModels: Set<String> = emptySet(),
        superConstructorArgs: (String) -> String? = { null },
    ): String {
        val workspace = workspace {
            testGroup("module", kotlinRoot = directory) {
                for (path in models) {
                    val dataDirectory = File(testDataRoot, path).apply { mkdirs() }
                    File(dataDirectory, "warning.kt").writeText("fun test() = Unit")
                }
                testClass<Any>(generatedClassName = "generated.WarningTest", junit5 = junit5) {
                    for (path in models) {
                        model(path, isRecursive = false, isIgnored = path in ignoredModels, superConstructorArgs = superConstructorArgs(path))
                    }
                }
            }
        }
        TestGenerator.write(workspace)
        val group = workspace.groups.single()
        return File(group.testSourcesRoot, "generated/WarningTest.kt").readText()
    }
}
