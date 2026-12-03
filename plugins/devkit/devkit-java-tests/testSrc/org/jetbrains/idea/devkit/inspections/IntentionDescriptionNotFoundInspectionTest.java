// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections;

import com.intellij.codeInsight.daemon.impl.analysis.HighlightFixUtil;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInsight.intention.IntentionActionBean;
import com.intellij.java.codeserver.highlighting.errors.JavaCompilationError;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Iconable;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.PathUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.idea.devkit.DevkitJavaTestsUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestDataPath("$CONTENT_ROOT/testData/inspections/intentionDescription")
@TestApplication
public class IntentionDescriptionNotFoundInspectionTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaModuleCodeInsightFixture(PathManager.getHomePath() + DevkitJavaTestsUtil.TESTDATA_PATH + "inspections/intentionDescription", true, moduleBuilder -> {
      moduleBuilder.setLanguageLevel(LanguageLevel.JDK_17);
      moduleBuilder.addJdkVersion(LanguageLevel.JDK_1_8);
      moduleBuilder.addLibrary("core", PathUtil.getJarPathForClass(Project.class));
      moduleBuilder.addLibrary("editor", PathUtil.getJarPathForClass(Editor.class));
      moduleBuilder.addLibrary("analysis-api", PathUtil.getJarPathForClass(IntentionActionBean.class));
      moduleBuilder.addLibrary("platform-rt", PathUtil.getJarPathForClass(IncorrectOperationException.class));
      moduleBuilder.addLibrary("platform-util", PathUtil.getJarPathForClass(Iconable.class));
      moduleBuilder.addLibrary("java-analysis-impl", PathUtil.getJarPathForClass(HighlightFixUtil.class));
      moduleBuilder.addLibrary("java-codeserver-highlighter", PathUtil.getJarPathForClass(JavaCompilationError.class));
      moduleBuilder.addLibrary("java-annotations", PathUtil.getJarPathForClass(NotNull.class));
    });

  @BeforeEach
  void setUp() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(IntentionDescriptionNotFoundInspection.class);
    myFixture.copyDirectoryToProject("resources", "resources");
  }

  @Test
  public void testHighlightingForDescription() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("MyIntentionAction.java");
  }

  @Test
  public void testHighlightingNotRegisteredInPluginXml() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("MyIntentionActionNotRegisteredInPluginXml.java");
  }

  @Test
  public void testHighlightingJavaErrorFixExtension() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("MyJavaErrorFix.java");
  }

  @Test
  public void testNoHighlighting() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyDirectoryToProject("intentionDescriptions", "intentionDescriptions");
    myFixture.testHighlighting("MyIntentionActionWithDescription.java");
  }

  @Test
  public void testNoHighlightingModCommand() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyDirectoryToProject("intentionDescriptions", "intentionDescriptions");
    myFixture.testHighlighting("MyModCommandIntentionWithDescription.java");
  }

  @Test
  public void testNoHighlightingDescriptionDirectoryName() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyDirectoryToProject("intentionDescriptions", "intentionDescriptions");
    myFixture.testHighlighting("MyIntentionActionWithDescriptionDirectoryName.java");
  }

  @Test
  public void testHighlightingForBeforeAfter() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyDirectoryToProject("intentionDescriptions", "intentionDescriptions");
    myFixture.testHighlighting("MyIntentionActionWithoutBeforeAfter.java");
  }

  @Test
  public void testHighlightingOptionalBeforeAfter() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyDirectoryToProject("intentionDescriptions", "intentionDescriptions");
    myFixture.testHighlighting("MyIntentionActionOptionalBeforeAfter.java");
  }

  @Test
  public void testQuickFix() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("MyQuickFixIntentionAction.java");
    IntentionAction item = myFixture.findSingleIntention("Create description file description.html");
    myFixture.launchAction(item);

    VirtualFile path = myFixture.findFileInTempDir("intentionDescriptions/MyQuickFixIntentionAction/description.html");
    assertNotNull(path);
    assertTrue(path.exists());
  }

  @Test
  public void testDescriptionDirectoryNameCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyDirectoryToProject("descriptionDirectoryNameCompletion", "");
    myFixture.testCompletionVariants("plugin.xml",
                                     "IntentionDescriptionDirectory_1", "IntentionDescriptionDirectory_2");
  }
}
