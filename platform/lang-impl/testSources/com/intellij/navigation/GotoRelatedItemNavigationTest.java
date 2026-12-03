// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.navigation;

import com.intellij.codeInsight.navigation.NavigationUtil;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.ListPopup;
import com.intellij.openapi.util.Disposer;
import com.intellij.platform.backend.navigation.NavigationRequest;
import com.intellij.platform.backend.navigation.impl.SourceNavigationRequest;
import com.intellij.platform.ide.navigation.CaretPlacement;
import com.intellij.platform.ide.navigation.NavigateUtil;
import com.intellij.platform.ide.navigation.NavigationOptions;
import com.intellij.platform.ide.navigation.NavigationService;
import com.intellij.platform.ide.navigation.RequestedEditor;
import com.intellij.pom.Navigatable;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.SmartPointerManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.NavigationTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ui.EDT;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightModuleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the threading contract of {@link GotoRelatedItem#navigate()}.
 * The default implementation must resolve its target off the EDT and under a RA
 */
@TestApplication
public class GotoRelatedItemNavigationTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightModuleFixture(projectFixture);

  @Test
  public void testDeferredRequestHonorsTokenEnd() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByText("test.txt", "hello world");
      var request = deferredRequest();
      var options = NavigationOptions.defaultOptions().caretPlacement(CaretPlacement.TOKEN_END)
        .requestedEditor(new RequestedEditor.Specific(myFixture.getEditor()));

      var result = NavigationService.getInstance(myFixture.getProject()).requestNavigate(request, options);
      NavigationTestUtil.awaitPendingNavigation(myFixture.getProject());
      assertTrue(result.isDone());
      assertTrue(result.join());
      assertEquals(myFixture.getFile().getTextLength(), myFixture.getEditor().getCaretModel().getOffset());
    });
  }

  @Test
  public void testDeferredRequestPreservesCaretInsideElement() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByText("test.txt", "hello world");
      myFixture.getEditor().getCaretModel().moveToOffset(5);
      var request = deferredRequest();

      NavigateUtil.requestNavigate(myFixture.getProject(), request, NavigationOptions.defaultOptions().preserveCaret(true));
      NavigationTestUtil.awaitPendingNavigation(myFixture.getProject());
      assertSame(myFixture.getEditor(), FileEditorManager.getInstance(myFixture.getProject()).getSelectedTextEditor());
      assertEquals(5, myFixture.getEditor().getCaretModel().getOffset());
    });
  }

  private SourceNavigationRequest deferredRequest() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    return ReadAction.computeBlocking(() -> {
      var file = myFixture.getFile().getVirtualFile();
      var element = myFixture.getFile().findElementAt(0);
      assertNotNull(element);
      assertFalse(element instanceof PsiFile);
      return new SourceNavigationRequest(file, null, null, null, file.getModificationStamp(),
                                         myFixture.getEditor().getDocument().getModificationStamp(),
                                         SmartPointerManager.createPointer(element), false, false);
    });
  }

  @Test
  public void testTargetIsResolvedOnBackgroundThreadUnderReadAction() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByText("test.txt", "hello world");
      PsiFile file = myFixture.getFile();

      RecordingItem item = ReadAction.computeBlocking(() -> new RecordingItem(file));
      item.navigate();
      NavigationTestUtil.awaitPendingNavigation(myFixture.getProject());

      assertEquals(1, item.myResolveCount, "the target must be resolved exactly once");
      assertFalse(item.myResolvedOnEdt, "the target must not be resolved on the EDT");
      assertTrue(item.myResolvedUnderReadAction, "the target must be resolved under a read action");
    });
  }

  @Test
  public void testServiceResolvesTargetOnBackgroundThreadUnderReadAction() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByText("test.txt", "hello world");
      RecordingItem item = ReadAction.computeBlocking(() -> new RecordingItem(myFixture.getFile()));

      var result = NavigationService.getInstance(myFixture.getProject()).requestNavigate(item, NavigationOptions.defaultOptions());
      NavigationTestUtil.awaitPendingNavigation(myFixture.getProject());

      assertTrue(result.isDone());
      assertTrue(result.join());
      assertEquals(1, item.myResolveCount);
      assertFalse(item.myResolvedOnEdt);
      assertTrue(item.myResolvedUnderReadAction);
    });
  }

  @Test
  public void testDispatcherDoesNotCallLegacyOverride() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByText("test.txt", "hello world");
      AtomicInteger navigateCount = new AtomicInteger();
      RecordingItem item = ReadAction.computeBlocking(() -> new RecordingItem(myFixture.getFile()) {
        @Override
        public void navigate() {
          navigateCount.incrementAndGet();
          super.navigate();
        }
      });

      NavigationUtil.navigateToRelatedItem(myFixture.getProject(), item, NavigationOptions.defaultOptions());
      NavigationTestUtil.awaitPendingNavigation(myFixture.getProject());

      assertEquals(0, navigateCount.get());
      assertEquals(1, item.myResolveCount);
      assertFalse(item.myResolvedOnEdt);
      assertTrue(item.myResolvedUnderReadAction);
    });
  }

  @Test
  public void testNullRequestDoesNotCallLegacyOverride() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      AtomicInteger requestCount = new AtomicInteger();
      LegacyItem item = new LegacyItem() {
        @Override
        public @Nullable NavigationRequest navigationRequest() {
          assertFalse(EDT.isCurrentThreadEdt());
          assertTrue(ApplicationManager.getApplication().isReadAccessAllowed());
          requestCount.incrementAndGet();
          return null;
        }
      };

      NavigationUtil.navigateToRelatedItem(myFixture.getProject(), item, NavigationOptions.defaultOptions());
      NavigationTestUtil.awaitPendingNavigation(myFixture.getProject());

      assertEquals(1, requestCount.get());
      assertEquals(0, item.myNavigateCount);
    });
  }

  @Test
  public void testServiceReturnsFalseForNullRequest() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      var requests = new AtomicInteger();
      var target = new Navigatable() {
        @Override
        public @Nullable NavigationRequest navigationRequest() {
          requests.incrementAndGet();
          return null;
        }
      };

      var result = NavigationService.getInstance(myFixture.getProject()).requestNavigate(target, NavigationOptions.defaultOptions());
      NavigationTestUtil.awaitPendingNavigation(myFixture.getProject());

      assertTrue(result.isDone());
      assertFalse(result.join());
      assertEquals(1, requests.get());
    });
  }

  @SuppressWarnings("unchecked")
  @Test
  public void testPopupUsesRequestContractWithoutPsiElement() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      AtomicInteger requestCount = new AtomicInteger();
      LegacyItem item = new LegacyItem() {
        @Override
        public @NotNull String getCustomName() {
          return "target";
        }

        @Override
        public @Nullable NavigationRequest navigationRequest() {
          requestCount.incrementAndGet();
          return null;
        }
      };
      ListPopup popup = (ListPopup)NavigationUtil.getRelatedItemsPopup(
        List.of(item), null, false, myFixture.getProject(), NavigationOptions.defaultOptions());
      Disposer.register(myFixture.getTestRootDisposable(), popup);

      popup.getListStep().onChosen(item, true);
      NavigationTestUtil.awaitPendingNavigation(myFixture.getProject());

      assertEquals(1, requestCount.get());
      assertEquals(0, item.myNavigateCount);
    });
  }

  @Test
  public void testPlainItemKeepsOptionsForDirectAndPopupSelection() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByText("test.txt", "hello world");
      var item = ReadAction.computeBlocking(() -> new GotoRelatedItem(myFixture.getFile()));
      var options = NavigationOptions.defaultOptions()
        .requestFocus(false)
        .preserveCaret(true)
        .openInRightSplit(true)
        .recordAsBackHistory(false)
        .requestedEditor(new RequestedEditor.Specific(myFixture.getEditor()))
        .caretPlacement(CaretPlacement.TARGET_OFFSET);
      var calls = recordSubmissions(item, options);

      NavigationUtil.navigateToRelatedItem(myFixture.getProject(), item, options);
      NavigationTestUtil.awaitPendingNavigation(myFixture.getProject());
      assertEquals(1, calls.get());

      var popup = (ListPopup)NavigationUtil.getRelatedItemsPopup(List.of(item), null, false, myFixture.getProject(), options);
      choose(popup, myFixture.getFile());
      assertEquals(2, calls.get());
    });
  }

  @Test
  public void testUtilityKeepsOptionsAndCapturesEditorFromContext() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByText("test.txt", "hello world");
      var item = ReadAction.computeBlocking(() -> new GotoRelatedItem(myFixture.getFile()));
      var options = NavigationOptions.defaultOptions().requestFocus(false).openInRightSplit(true).recordAsBackHistory(false);
      var context = SimpleDataContext.getSimpleContext(OpenFileDescriptor.NAVIGATE_IN_EDITOR, myFixture.getEditor());
      var calls = recordSubmissions(item, options.requestedEditor(new RequestedEditor.Specific(myFixture.getEditor())));

      var result = NavigateUtil.requestNavigate(myFixture.getProject(), item, options, context);
      NavigationTestUtil.awaitPendingNavigation(myFixture.getProject());

      assertTrue(result.isDone());
      assertTrue(result.join());
      assertEquals(1, calls.get());
    });
  }

  @Test
  public void testSelectionCallbackIsOutsideRequestComputation() throws Exception {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      var selections = new AtomicInteger();
      var requests = new AtomicInteger();
      var item = new GotoRelatedItem(myFixture.getProject(), null, GotoRelatedItem.DEFAULT_GROUP_NAME, -1) {
        @Override
        public void onChosen() {
          assertTrue(EDT.isCurrentThreadEdt());
          selections.incrementAndGet();
        }

        @Override
        public @Nullable NavigationRequest navigationRequest() {
          assertFalse(EDT.isCurrentThreadEdt());
          assertTrue(ApplicationManager.getApplication().isReadAccessAllowed());
          requests.incrementAndGet();
          return null;
        }
      };

      NavigationUtil.navigateToRelatedItem(myFixture.getProject(), item, NavigationOptions.defaultOptions());
      NavigationTestUtil.awaitPendingNavigation(myFixture.getProject());
      assertEquals(1, selections.get());
      assertEquals(1, requests.get());

      ApplicationManager.getApplication().executeOnPooledThread(() -> ReadAction.computeBlocking(() -> {
        item.navigationRequest();
        item.navigationRequest();
        return null;
      })).get(10, TimeUnit.SECONDS);
      assertEquals(3, requests.get());
      assertEquals(1, selections.get());
    });
  }

  @Test
  public void testLegacyEntryResolvesNonPsiRequestInBackground() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      var requests = new AtomicInteger();
      var executions = new AtomicInteger();
      var focused = new AtomicBoolean();
      var item = new GotoRelatedItem(myFixture.getProject(), null, GotoRelatedItem.DEFAULT_GROUP_NAME, -1) {
        @Override
        public @Nullable NavigationRequest navigationRequest() {
          assertFalse(EDT.isCurrentThreadEdt());
          assertTrue(ApplicationManager.getApplication().isReadAccessAllowed());
          requests.incrementAndGet();
          return new Navigatable() {
            @Override
            public boolean canNavigate() {
              return true;
            }

            @Override
            public void navigate(boolean requestFocus) {
              assertTrue(EDT.isCurrentThreadEdt());
              focused.set(requestFocus);
              executions.incrementAndGet();
            }
          }.navigationRequest();
        }
      };

      item.navigate();
      NavigationTestUtil.awaitPendingNavigation(myFixture.getProject());
      assertEquals(1, requests.get());
      assertEquals(1, executions.get());
      assertTrue(focused.get());

      NavigationUtil.navigateToRelatedItem(myFixture.getProject(), item, NavigationOptions.defaultOptions().requestFocus(false));
      NavigationTestUtil.awaitPendingNavigation(myFixture.getProject());
      assertEquals(2, requests.get());
      assertEquals(2, executions.get());
      assertFalse(focused.get());
    });
  }

  private AtomicInteger recordSubmissions(GotoRelatedItem item, NavigationOptions options) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    var calls = new AtomicInteger();
    var service = (NavigationService)Proxy.newProxyInstance(
      NavigationService.class.getClassLoader(), new Class<?>[]{NavigationService.class}, (proxy, method, args) -> {
        if (method.getDeclaringClass() == Object.class) {
          return switch (method.getName()) {
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            default -> "RecordingNavigationService";
          };
        }
        assertEquals("navigate", method.getName());
        assertSame(item, args[0]);
        assertEquals(options, args[1]);
        calls.incrementAndGet();
        return true;
      });
    ServiceContainerUtil.replaceService(myFixture.getProject(), NavigationService.class, service, myFixture.getTestRootDisposable());
    return calls;
  }

  @SuppressWarnings("unchecked")
  private void choose(ListPopup popup, Object value) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    Disposer.register(myFixture.getTestRootDisposable(), popup);
    popup.getListStep().onChosen(value, true);
    NavigationTestUtil.awaitPendingNavigation(myFixture.getProject());
  }

  private static class LegacyItem extends GotoRelatedItem {
    int myNavigateCount;

    LegacyItem() {
      super(null, DEFAULT_GROUP_NAME, -1);
    }

    @Override
    public void navigate() {
      myNavigateCount++;
    }
  }

  private static class RecordingItem extends GotoRelatedItem {
    int myResolveCount;
    boolean myResolvedOnEdt;
    boolean myResolvedUnderReadAction;

    RecordingItem(@NotNull PsiElement element) {
      super(element);
    }

    @Override
    public @Nullable PsiElement getElement() {
      myResolveCount++;
      myResolvedOnEdt |= EDT.isCurrentThreadEdt();
      myResolvedUnderReadAction = ApplicationManager.getApplication().isReadAccessAllowed();
      return super.getElement();
    }
  }
}
