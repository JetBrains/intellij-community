// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.usages.impl;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.components.ComponentManagerEx;
import com.intellij.openapi.extensions.ExtensionPoint;
import com.intellij.openapi.fileEditor.FileEditorLocation;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.util.coroutines.CoroutineScopeKt;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.usageView.UsageInfo;
import com.intellij.usages.TextChunk;
import com.intellij.usages.Usage;
import com.intellij.usages.UsageGroup;
import com.intellij.usages.UsageInfo2UsageAdapter;
import com.intellij.usages.UsagePresentation;
import com.intellij.usages.UsageTarget;
import com.intellij.usages.UsageViewPresentation;
import com.intellij.usages.impl.rules.FileGroupingRule;
import com.intellij.usages.impl.rules.UsageType;
import com.intellij.usages.impl.rules.UsageWithType;
import com.intellij.usages.rules.SingleParentUsageGroupingRule;
import com.intellij.usages.rules.UsageGroupingRule;
import com.intellij.usages.rules.UsageGroupingRuleProvider;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ui.UIUtil;
import kotlin.coroutines.EmptyCoroutineContext;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.Icon;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.stream.IntStream;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class UsageNodeTreeBuilderTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  @TestDisposable
  Disposable testRootDisposable;

  @BeforeEach
  void setUp() {
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get());
  }

  @Test
  public void testNoGroupingRules() {
    GroupNode groupNode = buildUsageTree(testRootDisposable, new int[]{2, 3, 0}, UsageGroupingRule.EMPTY_ARRAY);

    assertNotNull(groupNode);

    assertNull(groupNode.getParent());

    assertEquals("Root [0, 2, 3]", groupNode.toString());
  }

  @Test
  public void testOneGroupingRuleOnly() {
    GroupNode groupNode = buildUsageTree(testRootDisposable, new int[]{0, 1, 0, 1 , 1}, new UsageGroupingRule[] {new OddEvenGroupingRule()});
    assertEquals("Root [Even[0, 0], Odd[1, 1, 1]]", groupNode.toString());
  }

  @Test
  public void testNotGroupedItemsComeToEnd() {
    GroupNode groupNode = buildUsageTree(testRootDisposable, new int[]{0, 1, 0, 1 , 1, 1003, 1002, 1001}, new UsageGroupingRule[] {new OddEvenGroupingRule()});
    assertEquals("Root [Even[0, 0], Odd[1, 1, 1], 1001, 1002, 1003]", groupNode.toString());
  }

  @Test
  public void test2Groupings() {
    GroupNode groupNode = buildUsageTree(testRootDisposable, new int[]{0, 1, 2, 3, 12, 13, 14, 15, 101, 103, 102, 105, 10001, 10002, 10003}, new UsageGroupingRule[] {
      new OddEvenGroupingRule(),
      new LogGroupingRule()});

    assertEquals("Root [Even[1[0, 2], 2[12, 14], 3[102]], Odd[1[1, 3], 2[13, 15], 3[101, 103, 105]], 5[10001, 10002, 10003]]", groupNode.toString());
  }

  @Test
  public void testDifferentRulesDontDependOnOrder() {
    GroupNode groupNode = buildUsageTree(testRootDisposable, new int[]{10003, 0}, new UsageGroupingRule[] {
      new OddEvenGroupingRule(),
      new LogGroupingRule()});

    assertEquals("Root [Even[1[0]], 5[10003]]", groupNode.toString());
  }

  @Test
  public void testGroupsFromDifferentRulesAreCorrectlySorted() {
    GroupNode groupNode = buildUsageTree(testRootDisposable, new int[]{10003, 0, 1, 2, 3, 12, 13, 14, 15, 101, 103, 102, 105, 10001, 10002}, new UsageGroupingRule[] {
      new OddEvenGroupingRule(),
      new LogGroupingRule()});

    assertEquals("Root [Even[1[0, 2], 2[12, 14], 3[102]], Odd[1[1, 3], 2[13, 15], 3[101, 103, 105]], 5[10001, 10002, 10003]]", groupNode.toString());
  }

  @Test
  public void testTypeGroupsInDumbMode() {
    Project project = projectFixture.get();
    UsageType type = new UsageType(() -> "Mock type");
    List<Usage> usages = List.of(new MockUsageWithType(1, type), new MockUsageWithType(2, type), new MockUsageWithType(3, null), createUsage(4));
    // The rule by type is one of the default rules
    DumbModeTestUtils.runInDumbModeSynchronously(project, () -> {
      GroupNode root = buildUsageTree(testRootDisposable, usages, UsageGroupingRule.EMPTY_ARRAY);
      assertEquals("Root [Mock type[1, 2], 3, 4]", root.toString());
    });
  }

  private static Usage createUsage(int index) {
    return new MockUsage(index);
  }

  private static GroupNode buildUsageTree(Disposable testDisposable, int[] indices, UsageGroupingRule[] rules) {
    return buildUsageTree(testDisposable, IntStream.of(indices).mapToObj(UsageNodeTreeBuilderTest::createUsage).toList(), rules);
  }

  private static GroupNode buildUsageTree(Disposable testDisposable, List<Usage> usages, UsageGroupingRule[] rules) {
    UsageViewPresentation presentation = new UsageViewPresentation();
    presentation.setUsagesString("searching for mock usages");

    ExtensionPoint<UsageGroupingRuleProvider> point = UsageGroupingRuleProvider.EP_NAME.getPoint();
    UsageGroupingRuleProvider provider = new UsageGroupingRuleProvider() {
      @Override
      public @NotNull UsageGroupingRule @NotNull [] getActiveRules(@NotNull Project project) {
        return rules;
      }
    };

    Disposable disposable = Disposer.newDisposable();
    point.registerExtension(provider, disposable);
    try {
      Project project = projectFixture.get();
      return EdtTestUtil.runInEdtAndGet(() -> {
        UsageViewImpl usageView = new UsageViewImpl(project, CoroutineScopeKt.childScope(((ComponentManagerEx)project).getCoroutineScope(),
                                                                                         "UsageView",
                                                                                         EmptyCoroutineContext.INSTANCE, true), presentation,
                                                    UsageTarget.EMPTY_ARRAY, null);
        Disposer.register(testDisposable, () -> EdtTestUtil.runInEdtAndWait(() -> Disposer.dispose(usageView)));
        usageView.appendUsagesInBulk(usages);
        UIUtil.dispatchAllInvocationEvents();
        ProgressManager.getInstance().run(new Task.Modal(project, "Waiting", false) {
          @Override
          public void run(@NotNull ProgressIndicator indicator) {
            usageView.waitForUpdateRequestsCompletion();
          }
      });
      UIUtil.dispatchAllInvocationEvents();

      return usageView.getRoot();
      });
    }
    finally {
      Disposer.dispose(disposable);
    }
  }

  private static class LogGroupingRule extends SingleParentUsageGroupingRule {
    @Nullable
    @Override
    protected UsageGroup getParentGroupFor(@NotNull Usage usage, UsageTarget @NotNull [] targets) {
      return new LogUsageGroup(usage.toString().length());
    }
  }

  private static class LogUsageGroup implements UsageGroup {
    private final int myPower;

    LogUsageGroup(int power) {
      myPower = power;
    }

    @Override
    @NotNull
    public String getPresentableGroupText() { return String.valueOf(myPower); }

    @Override
    public String toString() {
      return getPresentableGroupText();
    }

    @Override
    public int compareTo(@NotNull UsageGroup o) {
      if (!(o instanceof LogUsageGroup)) return 1;
      return myPower - ((LogUsageGroup)o).myPower;
    }

    @Override
    public boolean equals(Object o) {
      return o instanceof LogUsageGroup && myPower == ((LogUsageGroup)o).myPower;
    }
    @Override
    public int hashCode() { return myPower; }
  }

  private static class OddEvenGroupingRule extends SingleParentUsageGroupingRule {
    private static final UsageGroup EVEN = new UsageGroup() {

      @Override
      @NotNull
      public String getPresentableGroupText() { return "Even"; }

      @Override
      public int compareTo(@NotNull UsageGroup o) { return o == ODD ? -1 : 0; }
      @Override
      public String toString() { return getPresentableGroupText(); }
    };

    private static final UsageGroup ODD = new UsageGroup() {

      @Override
      @NotNull
      public String getPresentableGroupText() { return "Odd"; }

      @Override
      public int compareTo(@NotNull UsageGroup o) { return o == EVEN ? 1 : 0; }
      @Override
      public String toString() { return getPresentableGroupText(); }
    };

    @Nullable
    @Override
    protected UsageGroup getParentGroupFor(@NotNull Usage usage, UsageTarget @NotNull [] targets) {
      MockUsage mockUsage = (MockUsage)usage;

      if (mockUsage.getId() > 1000) return null;

      return mockUsage.getId() % 2 == 0 ? EVEN : ODD;
    }
  }

  private static class MockUsage implements Usage {
    private final int myId;

    MockUsage(int index) {
      myId = index;
    }

    public int getId() {
      return myId;
    }

    @Override
    @NotNull
    public UsagePresentation getPresentation() {
      return new UsagePresentation() {
        @Override
        public TextChunk @NotNull [] getText() {
          return TextChunk.EMPTY_ARRAY;
        }

        @Override
        @NotNull
        public String getPlainText() {
          return "";
        }

        @Override
        public Icon getIcon() {
          return null;
        }

        @Override
        public String getTooltipText() {
          return null;
        }
      };
    }

    @Override
    public boolean isValid() {
      return true;
    }

    @Override
    public FileEditorLocation getLocation() {
      return null;
    }

    @Override
    public void selectInEditor() {
    }

    @Override
    public void highlightInEditor() {
    }

    @Override
    public String toString() {
      return String.valueOf(myId);
    }

    @Override
    public boolean isReadOnly() {
      return false;
    }
  }

  private static class MockUsageWithType extends MockUsage implements UsageWithType {
    private final UsageType myType;

    MockUsageWithType(int index, @Nullable UsageType type) {
      super(index);
      myType = type;
    }

    @Override
    public @Nullable UsageType getUsageType() {
      return myType;
    }
  }

  @Test
  public void testFilesWithTheSameNameButDifferentPathsEndUpInDifferentGroups() throws IOException {
    File ioDir = FileUtil.createTempDirectory("t", null, false);
    VirtualFile dir = null;
    try {
      dir = StandardFileSystems.local().refreshAndFindFileByPath(ioDir.getAbsolutePath());
      Project project = projectFixture.get();
      VirtualFile file1 = VfsTestUtil.createFile(dir, "/x/X.java", "class X{}");
      VirtualFile file2 = VfsTestUtil.createFile(dir, "/y/X.java", "class X{}");
      int compareTo = ReadAction.computeBlocking(() -> {
        PsiFile f1 = PsiManager.getInstance(project).findFile(file1);
        PsiFile f2 = PsiManager.getInstance(project).findFile(file2);
        PsiElement class1 = ArrayUtil.getLastElement(f1.getChildren());
        PsiElement class2 = ArrayUtil.getLastElement(f2.getChildren());
        FileGroupingRule fileGroupingRule = new FileGroupingRule(project, false);
        UsageGroup group1 = fileGroupingRule.getParentGroupFor(new UsageInfo2UsageAdapter(new UsageInfo(class1)), UsageTarget.EMPTY_ARRAY);
        UsageGroup group2 = fileGroupingRule.getParentGroupFor(new UsageInfo2UsageAdapter(new UsageInfo(class2)), UsageTarget.EMPTY_ARRAY);
        return group1.compareTo(group2);
      });
      assertTrue(compareTo < 0, String.valueOf(compareTo));
    }
    finally {
      if (dir != null) {
        VfsTestUtil.deleteFile(dir);
      }
      FileUtil.delete(ioDir);
    }
  }
}
