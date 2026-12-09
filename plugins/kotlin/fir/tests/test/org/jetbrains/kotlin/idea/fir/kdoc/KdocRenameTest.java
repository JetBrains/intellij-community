// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.kdoc;

import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.refactoring.rename.RenameProcessor;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.kotlin.idea.base.test.TestRoot;
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor;
import org.jetbrains.kotlin.test.TestMetadata;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static org.jetbrains.kotlin.idea.test.KotlinCodeInsightFixturesKt.kotlinLightCodeInsightFixture;
import static org.jetbrains.kotlin.idea.test.KotlinCodeInsightFixturesKt.kotlinProjectFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestRoot("idea/tests")
@TestMetadata("testData/kdoc/rename")
@TestApplication
public class KdocRenameTest {
    private static final TestFixture<LightJavaProject> projectFixture = kotlinProjectFixture(KotlinLightProjectDescriptor.INSTANCE);
    private final TestFixture<LightJavaCodeInsightTestFixture> fixture =
            kotlinLightCodeInsightFixture(projectFixture, KotlinLightProjectDescriptor.INSTANCE, null, null);

    private String testName;

    @BeforeEach
    void setUp(TestInfo testInfo) {
        testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().get().getName(), false);
    }

    @Test
    public void testParamReference() {
        doTest("bar");
    }

    @Test
    public void testTypeParamReference() {
        doTest("R");
    }

    @Test
    public void testCodeReference() {
        doTest("xyzzy");
    }

    private void doTest(String newName) {
        LightJavaCodeInsightTestFixture myFixture = fixture.get();
        myFixture.configureByFile(testName + ".kt");
        PsiElement element = ReadAction.compute(() -> TargetElementUtil
                .findTargetElement(myFixture.getEditor(),
                                   TargetElementUtil.ELEMENT_NAME_ACCEPTED | TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED));
        assertNotNull(element);
        EdtTestUtil.runInEdtAndWait(() -> rename(myFixture.getProject(), element, newName));
        myFixture.checkResultByFile(testName + ".kt.after");
    }

    /** Renames {@code element} to {@code newName}, with the search in comments and in text occurrences; a subclass renames with another engine. */
    protected void rename(Project project, PsiElement element, String newName) {
        new RenameProcessor(project, element, newName, true, true).run();
    }
}
