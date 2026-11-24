// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/folding")
@Subsystems.CodeInsight
@Layers.Functional
public class PyFoldingTest extends PyFoldingTestCase {
}
