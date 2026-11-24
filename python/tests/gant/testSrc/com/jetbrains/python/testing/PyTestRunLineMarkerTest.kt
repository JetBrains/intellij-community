// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/pyTestLineMarker")
@Subsystems.TestRunner
@Components.Pytest
@Layers.Functional
open class PyTestRunLineMarkerTest : PyTestRunLineMarkerTestCase()