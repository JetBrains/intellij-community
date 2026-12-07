/*
 * Use of this source code is governed by the MIT license that can be
 * found in the LICENSE file.
 */

package org.toml.ide.annotator

import com.intellij.codeInspection.InspectionProfileEntry
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import kotlin.reflect.KClass

class TomlAnnotationTestFixture(
    codeInsightFixture: CodeInsightTestFixture,
    annotatorClasses: List<KClass<out AnnotatorBase>> = emptyList(),
    inspectionClasses: List<KClass<out InspectionProfileEntry>> = emptyList()
) : AnnotationTestFixtureBase(codeInsightFixture, annotatorClasses, inspectionClasses) {
    override val baseFileName: String = "example.toml"
}

/**
 * Creates a [TomlAnnotationTestFixture] on the code insight fixture of [codeInsightFixture] for each test.
 */
@TestOnly
fun tomlAnnotationTestFixture(
    codeInsightFixture: TestFixture<CodeInsightTestFixture>,
    annotatorClasses: List<KClass<out AnnotatorBase>>,
): TestFixture<TomlAnnotationTestFixture> = testFixture("tomlAnnotationTestFixture") {
    val annotationFixture = TomlAnnotationTestFixture(codeInsightFixture.init(), annotatorClasses = annotatorClasses)
    try {
        annotationFixture.setUp()
    } catch (e: Throwable) {
        try {
            annotationFixture.tearDown()
        } catch (tearDownError: Throwable) {
            e.addSuppressed(tearDownError)
        }
        throw e
    }
    initialized(annotationFixture) {
        annotationFixture.tearDown()
    }
}
