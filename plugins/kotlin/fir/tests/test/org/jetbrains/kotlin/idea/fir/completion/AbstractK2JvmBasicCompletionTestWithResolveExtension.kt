// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.completion

import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.resolve.extensions.KaResolveExtensionProvider
import org.jetbrains.kotlin.idea.fir.extensions.KtResolveExtensionProviderForTests
import org.junit.jupiter.api.BeforeEach

/**
 * Runs the tests of [AbstractK2JvmBasicCompletionTest] with the declarations of [KtResolveExtensionProviderForTests].
 * The provider reads them from the `data.xml` file of the project.
 */
abstract class AbstractK2JvmBasicCompletionTestWithResolveExtension : AbstractK2JvmBasicCompletionTest() {
    @BeforeEach
    fun registerResolveExtension() {
        myFixture.addFileToProject("data.xml",
        """
            <xml>
                <package>generated.pckg</package>
                <function name = "aaaa"/>
                <function name = "bbbb"/>
                <class name = "CCCC">
                    <function name = "dddd"/>
                </class>
            </xml>
        """.trimIndent())

        @OptIn(KaExperimentalApi::class)
        myFixture.project.extensionArea.getExtensionPoint(KaResolveExtensionProvider.EP_NAME)
            .registerExtension(KtResolveExtensionProviderForTests(), myFixture.testRootDisposable)
    }
}
