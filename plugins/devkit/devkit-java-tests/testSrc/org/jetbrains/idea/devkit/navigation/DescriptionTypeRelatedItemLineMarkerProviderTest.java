// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.navigation;

import com.intellij.codeInsight.daemon.GutterMark;
import com.intellij.devkit.core.icons.DevkitCoreIcons;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.util.IconLoader;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.IconManager;
import com.intellij.ui.icons.CoreIconManager;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.idea.devkit.DevkitJavaTestsUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.jetbrains.idea.devkit.navigation.DescriptionTypeRelatedItemLineMarkerFixtureKt.descriptionTypeRelatedItemLineMarkerFixture;

@TestDataPath("$CONTENT_ROOT/testData/navigation/descriptionType")
@TestApplication
public class DescriptionTypeRelatedItemLineMarkerProviderTest {
  private final TestFixture<DescriptionTypeRelatedItemLineMarkerFixture> descriptionType =
    descriptionTypeRelatedItemLineMarkerFixture(PathManager.getHomePath() + DevkitJavaTestsUtil.TESTDATA_PATH + "navigation/descriptionType");

  @BeforeEach
  void setUp() {
    IconManager.Companion.activate(new CoreIconManager());
  }

  @AfterEach
  void tearDown() {
    IconManager.Companion.deactivate();
    IconLoader.INSTANCE.clearCacheInTests();
  }

  @Test
  public void testInspectionDescription() {
    descriptionType.get().doTestInspectionDescription("MyWithDescriptionInspection.java", "MyWithDescription.html");
  }

  @Test
  public void testInspectionDescriptionFromFieldReference() {
    descriptionType.get().doTestInspectionDescription("MyWithDescriptionFromFieldReferenceInspection.java", "MyWithDescriptionFromFieldReferenceInspection.html");
  }

  @Test
  public void testMustNotProvideGutterIconsWhenInspectionDescriptionNameIsNotCaseSensitiveEqualToClassName() {
    JavaCodeInsightTestFixture myFixture = descriptionType.get().getFixture();
    myFixture.copyDirectoryToProject("inspectionDescriptions", "inspectionDescriptions");
    List<GutterMark> gutters = myFixture.findAllGutters("caseSensitive/MywithDescriptionInspection.java");
    assertThat(gutters).isEmpty();
  }

  @Test
  public void testIntentionDescription() {
    JavaCodeInsightTestFixture myFixture = descriptionType.get().getFixture();
    myFixture.copyDirectoryToProject("intentionDescriptions", "intentionDescriptions");

    List<GutterMark> allGutters = myFixture.findAllGutters("MyIntentionActionWithDescription.java");
    List<GutterMark> gutters = ReadAction.computeBlocking(() -> ContainerUtil.sorted(allGutters, Comparator.comparing(GutterMark::getTooltipText)));
    assertThat(gutters.size()).isEqualTo(2);
    ReadAction.runBlocking(() -> {
      DevKitGutterTargetsChecker.checkGutterTargets(gutters.get(1), "Description", DevkitCoreIcons.Gutter.DescriptionFile, "description.html");
      DevKitGutterTargetsChecker.checkGutterTargets(gutters.get(0), "Before/After Templates", DevkitCoreIcons.Gutter.Diff,
                                                    "after.java.template", "before.java.template");
    });
  }

  @Test
  public void testMustNotProvideGutterIconsWhenIntentionDescriptionFolderNameIsNotCaseSensitiveEqualToClassName() {
    JavaCodeInsightTestFixture myFixture = descriptionType.get().getFixture();
    myFixture.copyDirectoryToProject("intentionDescriptions", "intentionDescriptions");

    List<GutterMark> gutters = myFixture.findAllGutters("caseSensitive/MyIntentionActionwithDescription.java");
    assertThat(gutters).isEmpty();
  }
}
