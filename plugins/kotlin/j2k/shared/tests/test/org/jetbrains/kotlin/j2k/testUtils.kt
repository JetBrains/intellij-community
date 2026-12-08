// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.j2k

import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import de.plushnikov.intellij.plugin.LombokTestUtil
import org.jetbrains.kotlin.analysis.api.diagnostics.KaSeverity
import org.jetbrains.kotlin.analysis.api.diagnostics.diagnostics
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.base.test.IgnoreTests.DIRECTIVES.IGNORE_K2
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.util.trimTrailingWhitespacesAndAddNewlineAtEOF
import org.jetbrains.kotlin.psi.KtFile
import java.io.File

val J2K_PROJECT_DESCRIPTOR: KotlinWithJdkAndRuntimeLightProjectDescriptor =
    object : KotlinWithJdkAndRuntimeLightProjectDescriptor() {
        override fun getSdk(): Sdk = IdeaTestUtil.getMockJdk21()

        override fun addDefaultLibraries(model: ModifiableRootModel) {
            DefaultLightProjectDescriptor.addJetBrainsAnnotationsWithTypeUse(model)
        }
    }

val J2K_LOMBOK_PROJECT_DESCRIPTOR: KotlinWithJdkAndRuntimeLightProjectDescriptor =
    object : KotlinWithJdkAndRuntimeLightProjectDescriptor() {
        override fun getSdk(): Sdk = IdeaTestUtil.getMockJdk21()

        override fun addDefaultLibraries(model: ModifiableRootModel) {
            DefaultLightProjectDescriptor.addJetBrainsAnnotationsWithTypeUse(model)
            LombokTestUtil.addLombokDependency(model)
        }
    }

/**
 * Returns the descriptor of the single-file J2K test of [mainFile].
 * It is [J2K_LOMBOK_PROJECT_DESCRIPTOR] when the file has the `ADD_LOMBOK_ANNOTATIONS` directive, and [J2K_PROJECT_DESCRIPTOR] otherwise.
 */
fun j2kSingleFileProjectDescriptor(mainFile: File): LightProjectDescriptor {
    val usesLombok = mainFile.exists() && KotlinTestUtils.parseDirectives(mainFile.readText()).contains(LOMBOK_ANNOTATIONS_DIRECTIVE)
    return if (usesLombok) J2K_LOMBOK_PROJECT_DESCRIPTOR else J2K_PROJECT_DESCRIPTOR
}

private val ignoreDirectives: Set<String> = setOf(IGNORE_K2)

internal fun String.getTextWithoutDirectives(): String =
    split("\n").filterNot { it.trim() in ignoreDirectives }.joinToString(separator = "\n")

// 1. ".k1.kt" testdata is for trivial differences between K1 and K2 (for example, different wording of error messages).
// Such files will be deleted along with the whole K1 plugin.
// In such tests, the K2 testdata with the default ".kt" suffix is considered completely correct.
//
// 2. ".k2.kt" testdata is for tests that are mostly good on K2, but there are differences due to minor missing post-processings
// that we may support later in "idiomatic" mode.
// Still, we don't want to completely ignore such tests in K2.
//
// 3. If the test only has a default version of testdata ".kt", then:
//   - it may have "IGNORE_K2" directive, in this case the test is completely ignored in K2
//   - or, if no IGNORE directives are present, the K1 and K2 results are identical for such a test
internal fun getExpectedFile(testFile: File, isCopyPaste: Boolean): File {
    val prefix = if (isCopyPaste) ".expected" else ""
    val testFileExtension = ".${testFile.extension}"

    val defaultFile = File(testFile.path.replace(testFileExtension, "$prefix.kt"))
    if (!defaultFile.exists()) {
        throw AssertionError("Expected file doesn't exist: ${defaultFile.path}.")
    }

    val customFileExtension = "$prefix.k2.kt"
    val customFile = File(testFile.path.replace(testFileExtension, customFileExtension)).takeIf(File::exists)
    if (customFile == null) return defaultFile

    val defaultText = defaultFile.readText().trimTrailingWhitespacesAndAddNewlineAtEOF()
    val customText = customFile.readText().trimTrailingWhitespacesAndAddNewlineAtEOF()
    if (defaultText != customText) return customFile

    customFile.delete()
    throw AssertionError(
        """
            Custom expected file text is the same as the default one.
            Deleting custom file: ${customFile.path}.
            Please rerun the test now.""".trimIndent()
    )
}

// TODO: adapted from `org.jetbrains.kotlin.idea.test.TestUtilsKt.dumpTextWithErrors`
@OptIn(KaAllowAnalysisOnEdt::class)
fun getK2FileTextWithErrors(file: KtFile): String {
    val errors: List<String> = allowAnalysisOnEdt {
        analyze(file) {
            val diagnostics = file.diagnostics()
            diagnostics
                // TODO KTIJ-29640: For some reason, there is a "redeclaration" error on every declaration for K2 tests
                .filter { it.factoryName != "CLASSIFIER_REDECLARATION" && it.factoryName != "PACKAGE_CONFLICTS_WITH_CLASSIFIER" }
                .filter { it.severity == KaSeverity.ERROR }
                .map { it.factoryName }
                .sorted()
                .toList()
        }
    }

    if (errors.isEmpty()) return file.text
    val header = errors.joinToString(separator = "\n", postfix = "\n") { "// ERROR: $it" }
    return header + file.text
}
