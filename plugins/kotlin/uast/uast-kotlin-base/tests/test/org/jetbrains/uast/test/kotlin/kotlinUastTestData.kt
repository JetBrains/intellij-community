// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.uast.test.kotlin

import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import java.io.File
import java.nio.file.Path

private const val relativePathString = "uast/uast-kotlin/tests/testData"
val TEST_KOTLIN_MODEL_DIR: File = KotlinRoot.DIR.resolve(relativePathString)
val TEST_KOTLIN_MODEL_PATH: Path = KotlinRoot.PATH.resolve(relativePathString)
