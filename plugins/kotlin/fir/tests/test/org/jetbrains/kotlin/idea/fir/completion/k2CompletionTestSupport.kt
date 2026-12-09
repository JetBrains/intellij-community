// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.completion

import com.intellij.testFramework.LoggedErrorProcessor
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.k2FileName
import java.io.File

/**
 * Returns the `.fir` file of [testFile] when it exists and the original file has no `FIR_COMPARISON` directive.
 * Otherwise it returns [testFile]. A K2 test with its own expectations reads this file.
 */
internal fun k2CompletionTestFile(testFile: File): File =
    File(testFile.parentFile, k2FileName(testFile.name, testFile.parentFile, IgnoreTests.FileExtension.FIR))

/**
 * Runs [test] when [testFile] has no `IGNORE_K2` directive. A test with the directive must fail.
 * With [cleanUpIdenticalK2File], a passed test then fails when the `.fir` file of [testFile] has the same text as [testFile].
 */
internal fun runK2CompletionTest(testFile: File, cleanUpIdenticalK2File: Boolean, test: () -> Unit) {
    IgnoreTests.runTestIfNotDisabledByFileDirective(testFile.toPath(), IgnoreTests.DIRECTIVES.IGNORE_K2) {
        test()
        if (cleanUpIdenticalK2File) {
            IgnoreTests.cleanUpIdenticalK2TestFile(testFile, IgnoreTests.FileExtension.FIR)
        }
    }
}

/**
 * Runs [test], and then fails when an error with an exception was logged in any thread during [test].
 * The errors also go to the default processor, as `captureExceptions` of the JUnit 3 Kotlin base collected them.
 */
internal fun failOnLoggedExceptions(test: () -> Unit) {
    val exceptions = ArrayList<Throwable>()
    LoggedErrorProcessor.executeWith<RuntimeException>(object : LoggedErrorProcessor() {
        override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
            if (t != null) {
                synchronized(exceptions) { exceptions.add(t) }
            }
            return super.processError(category, message, details, t)
        }
    }) {
        test()
    }
    if (exceptions.isNotEmpty()) {
        exceptions.forEach { it.printStackTrace() }
        throw AssertionError("Exceptions in other threads happened")
    }
}
