/*
 * Use of this source code is governed by the MIT license that can be
 * found in the LICENSE file.
 */

package org.toml

import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import org.intellij.lang.annotations.Language

@Suppress("TestFunctionName")
fun CodeInsightTestFixture.InlineFile(@Language("TOML") text: String, name: String = "example.toml") {
    configureByText(name, text.trimIndent())
}

fun CodeInsightTestFixture.checkByText(
    @Language("TOML") before: String,
    @Language("TOML") after: String,
    action: () -> Unit
) {
    InlineFile(before)
    action()
    checkResult(after)
}
