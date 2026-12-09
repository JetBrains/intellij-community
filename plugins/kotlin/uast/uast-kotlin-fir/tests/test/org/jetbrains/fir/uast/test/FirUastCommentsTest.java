// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.fir.uast.test;

import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import org.jetbrains.kotlin.idea.base.test.TestRoot;
import org.jetbrains.kotlin.test.TestMetadata;
import org.junit.jupiter.api.Test;

@TestApplication
@TestRoot("uast/uast-kotlin-fir/tests")
@TestMetadata("testData/declaration")
@TestDataPath("$PROJECT_ROOT/community/plugins/kotlin/uast/uast-kotlin-fir/tests")
public class FirUastCommentsTest extends AbstractFirUastCommentsTest {
    @Test
    @TestMetadata("commentsOnDataClass.kt")
    public void testCommentsOnDataClass() {
        runTest("testData/declaration/commentsOnDataClass.kt");
    }

    @Test
    @TestMetadata("commentsOnProperties.kt")
    public void testCommentsOnProperties() {
        runTest("testData/declaration/commentsOnProperties.kt");
    }

    @Test
    @TestMetadata("facade.kt")
    public void testFacade() {
        runTest("testData/declaration/facade.kt");
    }

    @Test
    @TestMetadata("objects.kt")
    public void testObjects() {
        runTest("testData/declaration/objects.kt");
    }
}
