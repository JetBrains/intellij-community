// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections.internal;

import com.intellij.openapi.application.PathManager;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.idea.devkit.DevkitJavaTestsUtil;
import org.junit.jupiter.api.Test;

import static org.jetbrains.idea.devkit.inspections.internal.UnsafeReturnStatementVisitorInspectionFixtureKt.unsafeReturnStatementVisitorInspectionFixture;

@TestDataPath("$CONTENT_ROOT/testData/inspections/unsafeReturnStatementVisitor")
@TestApplication
public class UnsafeReturnStatementVisitorInspectionTest {
  private final TestFixture<UnsafeReturnStatementVisitorInspectionFixture> unsafeReturn =
    unsafeReturnStatementVisitorInspectionFixture(PathManager.getHomePath() + DevkitJavaTestsUtil.TESTDATA_PATH + "inspections/unsafeReturnStatementVisitor", "java");

  @Test
  public void testUnsafeVisitReturnStatementUsedInJavaRecursiveElementVisitor() {
    unsafeReturn.get().doTest();
  }

  @Test
  public void testUnsafeVisitReturnStatementUsedInJavaRecursiveElementWalkingVisitor() {
    unsafeReturn.get().doTest();
  }

  @Test
  public void testNoUnsafeVisitReturnStatements() {
    unsafeReturn.get().doTest();
  }
}
