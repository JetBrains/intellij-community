// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.completion.test.confidence;

import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.codeInsight.completion.CodeCompletionHandlerBase;
import com.intellij.codeInsight.completion.CompletionConfidence;
import com.intellij.codeInsight.completion.CompletionConfidenceEP;
import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.completion.LightCompletionTestFixture;
import com.intellij.codeInsight.editorActions.CompletionAutoPopupHandler;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.codeInsight.lookup.impl.LookupImpl;
import com.intellij.lang.Language;
import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.projectRoots.JavaSdk;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.util.NotNullLazyValue;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestModeFlags;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtil;
import com.intellij.util.SystemProperties;
import com.intellij.util.ThreeState;
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils;
import org.jetbrains.kotlin.idea.completion.test.CompletionTestUtilKt;
import org.jetbrains.kotlin.idea.test.TestUtilsKt;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;

import static com.intellij.codeInsight.completion.LightCompletionTestFixtureKt.lightCompletionTestFixture;
import static com.intellij.codeInsight.completion.LightCompletionTestFixtureKt.lightCompletionTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class KotlinConfidenceTest {

    private static final String TYPE_DIRECTIVE_PREFIX = "// TYPE:";
    private static final NotNullLazyValue<Sdk> JDK = NotNullLazyValue.atomicLazy(
            () -> JavaSdk.getInstance().createJdk("JDK", new File(SystemProperties.getJavaHome()).getAbsolutePath()));
    private static final TestFixture<LightJavaProject> projectFixture =
            lightCompletionTestProjectFixture(() -> JDK.getValue());
    private final TestFixture<LightCompletionTestFixture> completion = lightCompletionTestFixture(
            projectFixture, new File(CompletionTestUtilKt.COMPLETION_TEST_DATA_BASE, "/confidence/").getPath() + File.separator);

    @Test
    public void testCompleteOnDotOutOfRanges() {
        doTest();
    }

    @Test
    public void testImportAsConfidence() {
        doTest();
    }

    @Test
    public void testInBlockOfFunctionLiteral() {
        doTest();
    }

    @Test
    public void testInModifierList() {
        doTest();
    }

    @Test
    public void testNoAutoCompletionForRangeOperator() {
        doTest();
    }

    @Test
    public void testNoAutoPopupInString() {
        doTest();
    }

    @Test
    public void testAutoPopupInStringTemplate() {
        doTest();
    }

    @Test
    public void testAutoPopupInStringTemplateAfterDollar() {
        doTest();
    }

    @Test
    public void testNoAutoPopupInStringTemplateAfterSpace() {
        doTest();
    }

    @Test
    public void testNoAutoPopupInRawStringTemplateAfterNewLine() {
        doTest();
    }

    @BeforeEach
    void setUp() {
        TestUtilsKt.invalidateLibraryCache(completion.get().getProject());
    }

    private void doTest() {
        LightCompletionTestFixture fixture = completion.get();
        boolean completeByChars = CodeInsightSettings.getInstance().SELECT_AUTOPOPUP_SUGGESTIONS_BY_CHARS;

        CodeInsightSettings.getInstance().SELECT_AUTOPOPUP_SUGGESTIONS_BY_CHARS = true;

        try {
            fixture.configureFromTestDataFile(getBeforeFileName());

            String text = ReadAction.computeBlocking(() -> fixture.getEditor().getDocument().getText());
            boolean noLookup = InTextDirectivesUtils.isDirectiveDefined(text, "// NO_LOOKUP");
            if (!noLookup) complete(); //This will cause NPE in case of absence of autopopup completion

            List<String> expectedElements = InTextDirectivesUtils.findLinesWithPrefixesRemoved(text, "// ELEMENT:");
            assertFalse(!expectedElements.isEmpty() && noLookup, "Can't both expect lookup elements and no lookup");

            if (noLookup) {
                assertTrue(ReadAction.computeBlocking(() -> shouldSkipAutoPopup(fixture.getEditor(), fixture.getFile())),
                           "Should skip autopopup completion");
                return;
            }

            String typeText = getTypeText(text);
            if (!expectedElements.isEmpty()) {
                fixture.assertContainsItems(ArrayUtil.toStringArray(expectedElements));
                return;
            }
            assertNotNull(typeText, "You must type something, use // TYPE:");

            EdtTestUtil.runInEdtAndWait(() -> {
                TestModeFlags.runWithFlag(CompletionAutoPopupHandler.ourTestingAutopopup, true, () -> fixture.type(typeText));

                fixture.checkResultByFile(getAfterFileName());
            });
        } finally {
            CodeInsightSettings.getInstance().SELECT_AUTOPOPUP_SUGGESTIONS_BY_CHARS = completeByChars;
        }
    }

    private static String getTypeText(String text) {
        String[] directives = InTextDirectivesUtils.findArrayWithPrefixes(text, TYPE_DIRECTIVE_PREFIX);
        if (directives.length == 0) return null;
        assertEquals(1, directives.length, "One directive with \"" + TYPE_DIRECTIVE_PREFIX + "\" expected");

        return StringUtil.unquoteString(directives[0]);
    }

    private String getBeforeFileName() {
        return completion.get().getTestName(false) + ".kt";
    }

    private String getAfterFileName() {
        return completion.get().getTestName(false) + ".kt.after";
    }

    private void complete() {
        LightCompletionTestFixture fixture = completion.get();
        fixture.getFixture().runInCommand(() -> {
            new CodeCompletionHandlerBase(CompletionType.BASIC, false, true, true).invokeCompletion(
                    fixture.getProject(), fixture.getEditor(), 0, false);

            LookupImpl lookup = (LookupImpl) LookupManager.getActiveLookup(fixture.getEditor());
            fixture.setItems(lookup == null ? null : lookup.getItems().toArray(LookupElement.EMPTY_ARRAY));
        });
    }

    private static boolean shouldSkipAutoPopup(Editor editor, PsiFile psiFile) {
        int offset = editor.getCaretModel().getOffset();
        int psiOffset = Math.max(0, offset - 1);

        PsiElement elementAt = InjectedLanguageManager.getInstance(psiFile.getProject()).findInjectedElementAt(psiFile, psiOffset);
        if (elementAt == null) {
            elementAt = psiFile.findElementAt(psiOffset);
        }
        if (elementAt == null) return true;

        Language language = PsiUtilCore.findLanguageFromElement(elementAt);

        for (CompletionConfidence confidence : CompletionConfidenceEP.forLanguage(language)) {
            ThreeState result = confidence.shouldSkipAutopopup(editor, elementAt, psiFile, offset);
            if (result != ThreeState.UNSURE) {
                return result == ThreeState.YES;
            }
        }

        return false;
    }
}
