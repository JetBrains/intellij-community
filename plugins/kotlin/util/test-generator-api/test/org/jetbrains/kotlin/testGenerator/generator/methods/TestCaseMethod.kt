// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.testGenerator.generator.methods

import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.kotlin.testGenerator.generator.Code
import org.jetbrains.kotlin.testGenerator.generator.TestMethod
import org.jetbrains.kotlin.testGenerator.generator.appendAnnotation
import org.jetbrains.kotlin.testGenerator.generator.appendBlock
import org.jetbrains.kotlin.testGenerator.generator.appendLine
import org.jetbrains.kotlin.testGenerator.model.TAnnotation
import org.jetbrains.kotlin.testGenerator.model.makeJavaIdentifier
import java.io.File

data class TestCaseMethod(
    private val methodNameBase: String,
    private val contentRootPath: String,
    private val localPath: String,
    private val passTestDataPath: Boolean,
    val file: File,
    val ignored: Boolean,
    private val annotations: List<TAnnotation> = emptyList()
) : TestMethod {
    override val methodName = run {
        "test" + when (val qualifier = File(localPath).parentFile?.path?.replace(File.separatorChar, '/') ?: "") {
            "" -> methodNameBase
            else -> makeJavaIdentifier(qualifier).capitalize() + "_" + methodNameBase
        }
    }

    fun embed(path: String): TestCaseMethod {
        val f = File(path, localPath)
        return TestCaseMethod(
            methodNameBase,
            contentRootPath,
            f.path.replace(File.separatorChar, '/'),
            passTestDataPath,
            f,
            ignored,
            annotations
        )
    }

    fun testDataPath(parent: File): File =
        File(parent, localPath)

    override fun Code.render() {
        if (ignored) return
        appendAnnotation(TAnnotation<TestMetadata>(localPath))
        annotations.forEach { appendAnnotation(it) }

        appendBlock("public void $methodName() throws Exception") {
            if (!passTestDataPath) {
                append("performTest();")
            } else {
                append("runTest(\"$contentRootPath\");")
            }
        }
    }

    /**
     * JUnit 5 counterpart of [render]: a `@Test fun` that delegates to the base's `runTest` bridge.
     * When [testMethodName] is set, the call also passes a reference to that method of the base.
     * Without [passTestDataPath], the method calls `performTest()` of the base, as [render] does.
     * [testAnnotation] is the name of the `@Test` annotation in the generated class.
     */
    fun Code.renderKotlin(testMethodName: String? = null, testAnnotation: String = "Test") {
        if (ignored) return
        appendLine("@$testAnnotation")
        appendLine("@TestMetadata(\"$localPath\")")
        appendBlock("fun $methodName()") {
            if (!passTestDataPath) {
                append("performTest()")
            } else if (testMethodName == null) {
                append("runTest(\"$contentRootPath\")")
            } else {
                append("runTest(\"$contentRootPath\", ::$testMethodName)")
            }
        }
    }
}