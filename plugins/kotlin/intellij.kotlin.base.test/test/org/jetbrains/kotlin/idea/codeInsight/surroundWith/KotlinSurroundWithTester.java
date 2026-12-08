// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.codeInsight.surroundWith;

import com.intellij.codeInsight.generation.surroundWith.SurroundWithHandler;
import com.intellij.lang.LanguageSurrounders;
import com.intellij.lang.surroundWith.SurroundDescriptor;
import com.intellij.lang.surroundWith.Surrounder;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.SelectionModel;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.platform.testFramework.core.FileComparisonFailedError;
import com.intellij.psi.PsiElement;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils;
import org.jetbrains.kotlin.idea.codeInsight.surroundWith.expression.KotlinIfElseExpressionSurrounder;
import org.jetbrains.kotlin.idea.codeInsight.surroundWith.expression.KotlinNotSurrounder;
import org.jetbrains.kotlin.idea.codeInsight.surroundWith.expression.KotlinParenthesesSurrounder;
import org.jetbrains.kotlin.idea.codeInsight.surroundWith.expression.KotlinStringTemplateSurrounder;
import org.jetbrains.kotlin.idea.codeInsight.surroundWith.expression.KotlinTryExpressionSurrounder;
import org.jetbrains.kotlin.idea.codeInsight.surroundWith.expression.KotlinWhenSurrounder;
import org.jetbrains.kotlin.idea.codeInsight.surroundWith.expression.KotlinWithIfExpressionSurrounder;
import org.jetbrains.kotlin.idea.codeInsight.surroundWith.statement.KotlinDoWhileSurrounder;
import org.jetbrains.kotlin.idea.codeInsight.surroundWith.statement.KotlinForSurrounder;
import org.jetbrains.kotlin.idea.codeInsight.surroundWith.statement.KotlinFunctionLiteralSurrounder;
import org.jetbrains.kotlin.idea.codeInsight.surroundWith.statement.KotlinIfElseSurrounder;
import org.jetbrains.kotlin.idea.codeInsight.surroundWith.statement.KotlinIfSurrounder;
import org.jetbrains.kotlin.idea.codeInsight.surroundWith.statement.KotlinTryCatchFinallySurrounder;
import org.jetbrains.kotlin.idea.codeInsight.surroundWith.statement.KotlinTryCatchSurrounder;
import org.jetbrains.kotlin.idea.codeInsight.surroundWith.statement.KotlinTryFinallySurrounder;
import org.jetbrains.kotlin.idea.codeInsight.surroundWith.statement.KotlinWhileSurrounder;
import org.jetbrains.kotlin.idea.test.KotlinTestUtils;

import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Runs a "Surround With" test on a fixture.
 * <p>
 * The main file of a test holds the selection to surround. Each {@code doTestWith*} method surrounds it with one surrounder
 * and compares the result with the {@code .after} file.
 * The {@code // IS_APPLICABLE: false} directive expects a surrounder that is not applicable to the selection.
 * <p>
 * When the result differs from the {@code .after} file, {@link KotlinTestUtils#assertEqualsToFile} compares it again.
 * <p>
 * The tester runs on a background thread. It surrounds the selection and checks the result on the EDT.
 * Off the EDT, {@code checkResultByFile} wraps the comparison failure in a {@code RuntimeException}, and the second comparison does not run.
 */
@TestOnly
public final class KotlinSurroundWithTester {
    private final JavaCodeInsightTestFixture fixture;

    public KotlinSurroundWithTester(@NotNull JavaCodeInsightTestFixture fixture) {
        this.fixture = fixture;
    }

    public void doTestWithIfSurrounder(String path) throws Exception {
        doTest(path, new KotlinIfSurrounder());
    }

    public void doTestWithIfElseSurrounder(String path) throws Exception {
        doTest(path, new KotlinIfElseSurrounder());
    }

    public void doTestWithIfElseExpressionSurrounder(String path) throws Exception {
        doTest(path, new KotlinIfElseExpressionSurrounder(false));
    }

    public void doTestWithIfElseExpressionBracesSurrounder(String path) throws Exception {
        doTest(path, new KotlinIfElseExpressionSurrounder(true));
    }

    public void doTestWithNotSurrounder(String path) throws Exception {
        doTest(path, new KotlinNotSurrounder());
    }

    public void doTestWithParenthesesSurrounder(String path) throws Exception {
        doTest(path, new KotlinParenthesesSurrounder());
    }

    public void doTestWithStringTemplateSurrounder(String path) throws Exception {
        doTest(path, new KotlinStringTemplateSurrounder());
    }

    public void doTestWithWhenSurrounder(String path) throws Exception {
        doTest(path, new KotlinWhenSurrounder());
    }

    public void doTestWithTryCatchSurrounder(String path) throws Exception {
        doTest(path, new KotlinTryCatchSurrounder());
    }

    public void doTestWithTryCatchExpressionSurrounder(String path) throws Exception {
        doTest(path, new KotlinTryExpressionSurrounder.TryCatch());
    }

    public void doTestWithTryFinallyExpressionSurrounder(String path) throws Exception {
        doTest(path, new KotlinTryExpressionSurrounder.TryFinally());
    }

    public void doTestWithTryCatchFinallySurrounder(String path) throws Exception {
        doTest(path, new KotlinTryCatchFinallySurrounder());
    }

    public void doTestWithTryCatchFinallyExpressionSurrounder(String path) throws Exception {
        doTest(path, new KotlinTryExpressionSurrounder.TryCatchFinally());
    }

    public void doTestWithTryFinallySurrounder(String path) throws Exception {
        doTest(path, new KotlinTryFinallySurrounder());
    }

    public void doTestWithFunctionLiteralSurrounder(String path) throws Exception {
        doTest(path, new KotlinFunctionLiteralSurrounder());
    }

    public void doTestWithSurroundWithIfExpression(String path) throws Exception {
        doTest(path, new KotlinWithIfExpressionSurrounder(false));
    }

    public void doTestWithSurroundWithIfElseExpression(String path) throws Exception {
        doTest(path, new KotlinWithIfExpressionSurrounder(true));
    }

    public void doTestWithWhileSurrounder(String path) throws Exception {
        doTest(path, new KotlinWhileSurrounder());
    }

    public void doTestWithDoWhileSurrounder(String path) throws Exception {
        doTest(path, new KotlinDoWhileSurrounder());
    }

    public void doTestWithForSurrounder(String path) throws Exception {
        doTest(path, new KotlinForSurrounder());
    }

    private void doTest(String path, Surrounder surrounder) throws Exception {
        File testFile = new File(path);
        fixture.setTestDataPath(testFile.getParent());
        fixture.configureByFile(testFile.getName());

        String fileText = FileUtil.loadFile(testFile, true);
        String isApplicableString = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// IS_APPLICABLE: ");

        if (isApplicableString != null) {
            boolean isApplicableExpected = isApplicableString.equals("true");
            boolean isApplicable = ReadAction.computeBlocking(() -> {
                PsiElement[] elementsToSurround = getElementsToSurround(surrounder);
                assertNotNull(elementsToSurround, "Couldn't find elements to surround");
                return surrounder.isApplicable(elementsToSurround);
            });
            assertEquals(isApplicableExpected, isApplicable,
                         "isApplicable() for " + surrounder.getClass() + " should return " + isApplicableExpected);
            if (isApplicableExpected) {
                invokeSurroundAndCheck(testFile, surrounder);
            }
        }
        else {
            invokeSurroundAndCheck(testFile, surrounder);
        }
    }

    private void invokeSurroundAndCheck(@NotNull File testFile, @NotNull Surrounder surrounder) {
        EdtTestUtil.runInEdtAndWait(() -> SurroundWithHandler.invoke(fixture.getProject(), fixture.getEditor(), fixture.getFile(), surrounder));

        File afterFile = new File(testFile.getParentFile(), testFile.getName() + ".after");
        EdtTestUtil.runInEdtAndWait(() -> {
            try {
                fixture.checkResultByFile(afterFile.getName());
            } catch (FileComparisonFailedError exception) {
                KotlinTestUtils.assertEqualsToFile(afterFile, fixture.getEditor());
            }
        });
    }

    private PsiElement @Nullable [] getElementsToSurround(@NotNull Surrounder surrounder) {
        List<SurroundDescriptor> surroundDescriptors =
                LanguageSurrounders.INSTANCE.allForLanguage(fixture.getFile().getViewProvider().getBaseLanguage());

        String surrounderDescription = surrounder.getTemplateDescription();
        for (SurroundDescriptor descriptor : surroundDescriptors) {
            Surrounder[] surrounders = descriptor.getSurrounders();
            for (Surrounder surrounderInDescriptor : surrounders) {
                if (surrounderInDescriptor.getTemplateDescription().equals(surrounderDescription)) {
                    SelectionModel selection = fixture.getEditor().getSelectionModel();
                    PsiElement[] elements = descriptor.getElementsToSurround(
                            fixture.getFile(), selection.getSelectionStart(), selection.getSelectionEnd());
                    return elements;
                }
            }
        }

        return null;
    }
}
