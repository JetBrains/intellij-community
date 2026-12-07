/*
 * Use of this source code is governed by the MIT license that can be
 * found in the LICENSE file.
 */

package org.toml

import com.intellij.testFramework.PlatformTestUtil
import java.nio.file.Path

interface TestCase {
    companion object {
        const val testResourcesPath = "resources"

        @JvmStatic
        fun camelOrWordsToSnake(name: String): String {
            if (' ' in name) return name.trim().replace(" ", "_")

            return name.split("(?=[A-Z])".toRegex()).joinToString("_", transform = String::lowercase)
        }
    }
}

fun getTomlTestsResourcesPath(): Path =
    Path.of(PlatformTestUtil.getCommunityPath(), "plugins/toml/tests/src/test", TestCase.testResourcesPath)
