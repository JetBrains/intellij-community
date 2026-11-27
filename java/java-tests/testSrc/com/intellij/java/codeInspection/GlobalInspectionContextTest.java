// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.java.codeInspection;

import com.intellij.JavaTestUtil;
import com.intellij.analysis.AnalysisScope;
import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.codeInsight.daemon.impl.DaemonProgressIndicator;
import com.intellij.codeInspection.CommonProblemDescriptor;
import com.intellij.codeInspection.GlobalInspectionContext;
import com.intellij.codeInspection.GlobalInspectionTool;
import com.intellij.codeInspection.GlobalSimpleInspectionTool;
import com.intellij.codeInspection.InspectionManager;
import com.intellij.codeInspection.InspectionProfile;
import com.intellij.codeInspection.InspectionProfileEntry;
import com.intellij.codeInspection.LocalInspectionEP;
import com.intellij.codeInspection.LocalInspectionTool;
import com.intellij.codeInspection.LocalQuickFix;
import com.intellij.codeInspection.ProblemDescriptionsProcessor;
import com.intellij.codeInspection.ProblemHighlightType;
import com.intellij.codeInspection.ProblemsHolder;
import com.intellij.codeInspection.actions.RunInspectionIntention;
import com.intellij.codeInspection.ex.GlobalInspectionContextImpl;
import com.intellij.codeInspection.ex.GlobalInspectionToolWrapper;
import com.intellij.codeInspection.ex.InspectionManagerEx;
import com.intellij.codeInspection.ex.InspectionProfileImpl;
import com.intellij.codeInspection.ex.InspectionToolWrapper;
import com.intellij.codeInspection.ex.InspectionToolsSupplier;
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper;
import com.intellij.codeInspection.ex.Tools;
import com.intellij.codeInspection.reference.RefElement;
import com.intellij.codeInspection.reference.RefManager;
import com.intellij.codeInspection.reference.RefManagerImpl;
import com.intellij.codeInspection.reference.RefMethodImpl;
import com.intellij.codeInspection.ui.InspectionToolPresentation;
import com.intellij.codeInspection.visibility.VisibilityInspection;
import com.intellij.diagnostic.PluginException;
import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.ex.ApplicationEx;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressIndicatorProvider;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.util.ProgressWrapper;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassOwner;
import com.intellij.psi.PsiElementVisitor;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiMethod;
import com.intellij.testFramework.InspectionsKt;
import com.intellij.testFramework.LoggedErrorProcessor;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndGet;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.testFramework.assertions.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class GlobalInspectionContextTest {
  private final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture =
    heavyJavaCodeInsightFixture(JavaTestUtil.getJavaTestDataPath() + "/inspection/globalContext/");

  @BeforeEach
  void setUp() {
    InspectionProfileImpl.INIT_INSPECTIONS = true;
    assertFalse(ApplicationManager.getApplication().isWriteAccessAllowed());
  }

  @AfterEach
  void tearDown() {
    InspectionProfileImpl.INIT_INSPECTIONS = false;
  }

  /**
   * Starts the global inspection of {@code scope} and runs the queued EDT events until the inspection ends.
   * It runs on the EDT. {@code doInspections} cleans the tools and closes the old result view, and the event dispatch needs the EDT.
   * The dispatch runs the start of the inspection and its progress events, as the JUnit 3 test did.
   */
  private static void runInspectionsOnEdt(GlobalInspectionContextImpl context, AnalysisScope scope) {
    runInEdtAndWait(() -> {
      context.doInspections(scope);
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue(); // wait for launchInspections in invoke later
    });
  }

  /**
   * Cleans the context on the EDT. The context changes its tools and its result view only on the EDT.
   */
  private static void cleanupOnEdt(GlobalInspectionContextImpl context) {
    runInEdtAndWait(context::cleanup);
  }

  private static AnalysisScope fileScope(PsiFile file) {
    return ReadAction.computeBlocking(() -> new AnalysisScope(file));
  }

  @Test
  public void testProblemDuplication() throws Exception {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    String shortName = new VisibilityInspection().getShortName();
    InspectionProfileImpl profile = new InspectionProfileImpl("Foo");
    InspectionsKt.disableAllTools(profile);
    profile.enableTool(shortName, fixture.getProject());

    GlobalInspectionContextImpl context = ((InspectionManagerEx)InspectionManager.getInstance(fixture.getProject())).createNewGlobalContext();
    context.setExternalProfile(profile);
    fixture.configureByFile("Foo.java");

    AnalysisScope scope = fileScope(fixture.getFile());
    runInspectionsOnEdt(context, scope);

    Tools tools = context.getTools().get(shortName);
    GlobalInspectionToolWrapper toolWrapper = (GlobalInspectionToolWrapper)tools.getTool();
    InspectionToolPresentation presentation = context.getPresentation(toolWrapper);
    assertEquals(1, presentation.getProblemDescriptors().size());

    runInspectionsOnEdt(context, scope);

    tools = context.getTools().get(shortName);
    toolWrapper = (GlobalInspectionToolWrapper)tools.getTool();
    presentation = context.getPresentation(toolWrapper);
    assertEquals(1, presentation.getProblemDescriptors().size());
  }

  @Test
  public void testBatchInspectionMustBeRunUnderDaemonProgressIndicatorToAvoidSpammingStatusBarWithIrrelevantMessages() throws Throwable {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    AtomicBoolean run = new AtomicBoolean();
    AtomicReference<Throwable> throwable = new AtomicReference<>();
    LocalInspectionTool tool = new LocalInspectionTool() {
      @Nls
      @NotNull
      @Override
      public String getGroupDisplayName() {
        return "fegna2";
      }

      @Nls
      @NotNull
      @Override
      public String getDisplayName() {
        return getGroupDisplayName();
      }

      @NotNull
      @Override
      public String getShortName() {
        return getGroupDisplayName();
      }

      @NotNull
      @Override
      public PsiElementVisitor buildVisitor(@NotNull ProblemsHolder holder, boolean isOnTheFly) {
        return new PsiElementVisitor() {
          @Override
          public void visitFile(@NotNull PsiFile psiFile) {
            run.set(true);
            ProgressIndicator indicator = ProgressWrapper.unwrapAll(ProgressManager.getGlobalProgressIndicator());
            if (!(indicator instanceof DaemonProgressIndicator)) {
              throwable.set(new IllegalStateException("expected DaemonProgressIndicator but got: " + indicator +" "+indicator.getClass()));
            }
          }
        };
      }
    };
    InspectionProfileImpl profile = InspectionsKt.configureInspections(new InspectionProfileEntry[]{tool}, fixture.getProject(), fixture.getTestRootDisposable());

    GlobalInspectionContextImpl context = ((InspectionManagerEx)InspectionManager.getInstance(fixture.getProject())).createNewGlobalContext();
    context.setExternalProfile(profile);
    fixture.configureByText(PlainTextFileType.INSTANCE, "blah");

    AnalysisScope scope = fileScope(fixture.getFile());
    runInspectionsOnEdt(context, scope);

    assertTrue(run.get());
    if (throwable.get() != null) throw throwable.get();
  }

  @Test
  public void testRunInspectionContext() {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    InspectionProfile profile = new InspectionProfileImpl("foo");
    List<InspectionToolWrapper<?, ?>> tools = profile.getInspectionTools(null);
    PsiFile file = ReadAction.computeBlocking(() -> fixture.createDummyFile("xx.txt", "xxx"));
    for (InspectionToolWrapper<?, ?> toolWrapper : tools) {
      if (!toolWrapper.isEnabledByDefault()) {
        InspectionManagerEx instance = (InspectionManagerEx)InspectionManager.getInstance(fixture.getProject());
        GlobalInspectionContextImpl context = RunInspectionIntention.createContext(toolWrapper, instance, file);
        context.initializeTools(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        assertEquals(1, context.getTools().size());
        return;
      }
    }
    fail("No disabled tools found: " + tools);
  }

  @Test
  public void testToolThatCannotBeInstantiatedIsSkipped() {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    LocalInspectionEP ep = new LocalInspectionEP();
    ep.shortName = ep.displayName = ep.groupDisplayName = "BrokenTestInspection";
    ep.level = "WARNING";
    ep.enabledByDefault = true;
    ep.implementationClass = "com.intellij.java.codeInspection.NonExistentInspection";
    ep.setPluginDescriptor(PluginManagerCore.getPlugin(PluginManagerCore.CORE_ID));
    LocalInspectionToolWrapper brokenWrapper = new LocalInspectionToolWrapper(ep);
    LocalInspectionToolWrapper workingWrapper = new LocalInspectionToolWrapper(new WorkingTestInspection());

    InspectionToolsSupplier.Simple toolSupplier = new InspectionToolsSupplier.Simple(List.of(brokenWrapper, workingWrapper));
    Disposer.register(fixture.getTestRootDisposable(), toolSupplier);
    InspectionProfileImpl profile = new InspectionProfileImpl("Foo", toolSupplier, (InspectionProfileImpl)null);
    profile.enableTool(brokenWrapper.getShortName(), fixture.getProject());
    profile.enableTool(workingWrapper.getShortName(), fixture.getProject());

    GlobalInspectionContextImpl context = ((InspectionManagerEx)InspectionManager.getInstance(fixture.getProject())).createNewGlobalContext();
    context.setExternalProfile(profile);
    List<Tools> localTools = new ArrayList<>();
    Throwable error = LoggedErrorProcessor.executeAndReturnLoggedError(
      () -> context.initializeTools(new ArrayList<>(), localTools, new ArrayList<>()));

    assertInstanceOf(PluginException.class, error);
    assertEquals(PluginManagerCore.CORE_ID, ((PluginException)error).getPluginId());
    assertTrue(error.getMessage().contains(brokenWrapper.getShortName()), error.getMessage());
    Map<String, Tools> tools = context.getTools();
    assertFalse(tools.containsKey(brokenWrapper.getShortName()));
    assertTrue(tools.containsKey(workingWrapper.getShortName()));
    assertEquals(List.of(workingWrapper.getShortName()), ContainerUtil.map(localTools, Tools::getShortName));
  }

  public static final class WorkingTestInspection extends LocalInspectionTool {
  }

  @Test
  public void testJavaMethodExternalization() throws Exception {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    PsiFile file = fixture.createFile("Foo.java", """
      public class Foo {
          <T> void foo(T t) {
          }
      }""");
    GlobalInspectionContextImpl context = ((InspectionManagerEx)InspectionManager.getInstance(fixture.getProject())).createNewGlobalContext();
    context.setCurrentScope(fileScope(file));
    context.initializeTools(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
    RefManager refManager = context.getRefManager();
    PsiMethod fooMethod = ReadAction.computeBlocking(() -> {
      PsiClass[] classes = ((PsiClassOwner)file).getClasses();
      PsiClass fooClass = classes[0];
      return fooClass.findMethodsByName("foo", false)[0];
    });
    PsiMethod deserialized = ReadAction.computeBlocking(() -> {
      RefElement refMethod = refManager.getReference(fooMethod);
      String externalName = refMethod.getExternalName();
      return RefMethodImpl.findPsiMethod(fooMethod.getManager(), externalName);
    });
    assertEquals(deserialized, fooMethod);
  }

  @Test
  public void testGlobalInspectionContinuesAfterWriteAction() {
    doTestGlobalInspectionProgress(false, true, false);
  }

  @Test
  public void testGlobalInspectionExternalUsagesContinueAfterWriteAction() {
    doTestGlobalInspectionProgress(true, true, false);
  }

  @Test
  public void testGlobalInspectionCompletesWithoutWriteAction() {
    doTestGlobalInspectionProgress(false, false, false);
  }

  @Test
  public void testGlobalInspectionGetsCancelledByUser() {
    doTestGlobalInspectionProgress(false, false, true);
  }

  @Test
  public void testGlobalInspectionExternalUsagesGetCancelledByUser() {
    doTestGlobalInspectionProgress(true, false, true);
  }

  @Test
  public void testGlobalInspectionRestartsAndFinishesAfterTyping() {
    doTestGlobalInspectionTyping(1, false);
  }

  @Test
  public void testGlobalInspectionRestartsAndFinishesAfterRepeatedTyping() {
    doTestGlobalInspectionTyping(2, false);
  }

  @Test
  public void testGlobalInspectionGetsCancelledAfterRestart() {
    doTestGlobalInspectionTyping(1, true);
  }

  private void doTestGlobalInspectionTyping(int typingCount, boolean cancelAfterRestart) {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    fixture.configureByText(JavaFileType.INSTANCE, "class Foo {<caret>}");
    var application = ApplicationManager.getApplication();
    var modalityState = runInEdtAndGet(ModalityState::current);
    var document = fixture.getEditor().getDocument();
    var inspectionStarted = new AtomicInteger();
    var interruptedAttemptsExited = new AtomicInteger();
    var interruptedAttemptCompletedNormally = new AtomicBoolean();
    var typingCompleted = new AtomicInteger();
    var inspectionIndicator = new AtomicReference<ProgressIndicator>();
    var previousRefManager = new AtomicReference<RefManager>();
    var cleanupCount = new AtomicInteger();
    var testActive = new AtomicBoolean(true);
    var inspectionRuns = new AtomicInteger();
    var inspectionCompleted = new AtomicBoolean();
    var inspectedText = new AtomicReference<String>();
    var queryCompleted = new AtomicBoolean();
    var tool = new GlobalInspectionTool() {
      @Override
      public @NotNull String getShortName() {
        return "GlobalTypingRestartTest";
      }

      @Override
      public @NotNull String getDisplayName() {
        return getShortName();
      }

      @Override
      public void initialize(@NotNull GlobalInspectionContext context) {
        inspectionIndicator.set(ProgressIndicatorProvider.getGlobalProgressIndicator());
      }

      @Override
      public void cleanup(@NotNull Project project) {
        cleanupCount.incrementAndGet();
      }

      @Override
      public void runInspection(@NotNull AnalysisScope scope,
                                @NotNull InspectionManager manager,
                                @NotNull GlobalInspectionContext globalContext,
                                @NotNull ProblemDescriptionsProcessor processor) {
        ApplicationManager.getApplication().assertReadAccessAllowed();
        int attempt = inspectionRuns.incrementAndGet();
        var refManager = globalContext.getRefManager();
        assertTrue(((RefManagerImpl)refManager).isDeclarationsFound(), "The reference graph must be built for each attempt");
        assertNotSame(previousRefManager.getAndSet(refManager), refManager, "A restart must replace the reference manager");
        assertEquals(attempt - 1, cleanupCount.get(), "A restart must clean the inspection");
        if (attempt <= typingCount || cancelAfterRestart) {
          processor.addProblemElement(refManager.getRefProject(), manager.createProblemDescriptor("Partial result"));
          inspectionStarted.set(attempt);
          try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (testActive.get() && System.nanoTime() < deadline) {
              ProgressManager.checkCanceled();
              Thread.onSpinWait();
            }
            ProgressManager.checkCanceled();
            interruptedAttemptCompletedNormally.set(true);
          }
          finally {
            interruptedAttemptsExited.incrementAndGet();
          }
          return;
        }
        inspectedText.set(fixture.getFile().getText());
        processor.addProblemElement(globalContext.getRefManager().getRefProject(),
                                    manager.createProblemDescriptor("Finished after typing"));
        inspectionCompleted.set(true);
      }

      @Override
      public boolean queryExternalUsagesRequests(@NotNull InspectionManager manager,
                                                 @NotNull GlobalInspectionContext globalContext,
                                                 @NotNull ProblemDescriptionsProcessor processor) {
        queryCompleted.set(true);
        return false;
      }
    };
    var profile = InspectionsKt.configureInspections(new InspectionProfileEntry[]{tool}, fixture.getProject(), fixture.getTestRootDisposable());
    var context = ((InspectionManagerEx)InspectionManager.getInstance(fixture.getProject())).createNewGlobalContext();
    context.setExternalProfile(profile);
    try {
      application.invokeLater(new Runnable() {
        private final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);

        @Override
        public void run() {
          if (!testActive.get()) return;
          if (inspectionStarted.get() <= typingCompleted.get()) {
            if (System.nanoTime() < deadline) {
              application.invokeLater(this, modalityState);
            }
            return;
          }
          if (typingCompleted.get() < typingCount) {
            fixture.type(' ');
            typingCompleted.incrementAndGet();
            if (typingCompleted.get() < typingCount || cancelAfterRestart) {
              application.invokeLater(this, modalityState);
            }
          }
          else {
            assertNotNull(inspectionIndicator.get());
            inspectionIndicator.get().cancel();
          }
        }
      }, modalityState);
      runInspectionsOnEdt(context, fileScope(fixture.getFile()));

      assertEquals(typingCount, typingCompleted.get(), "The user must type during each interrupted attempt");
      var expectedText = "class Foo {" + " ".repeat(typingCount) + "}";
      assertEquals(expectedText, ReadAction.computeBlocking(() -> document.getText()));
      assertEquals(typingCount + 1, inspectionRuns.get());
      assertEquals(typingCount + (cancelAfterRestart ? 1 : 0), interruptedAttemptsExited.get());
      assertFalse(interruptedAttemptCompletedNormally.get(), "An interrupted attempt must not complete normally");
      assertEquals(!cancelAfterRestart, inspectionCompleted.get());
      assertEquals(cancelAfterRestart ? null : expectedText, inspectedText.get());
      assertEquals(!cancelAfterRestart, queryCompleted.get());
      assertEquals(cancelAfterRestart, inspectionIndicator.get().isCanceled());
      assertEquals(!cancelAfterRestart, context.areToolsInitialized());
      var wrapper = profile.getInspectionTool(tool.getShortName(), fixture.getProject());
      var descriptors = context.getPresentation(wrapper).getProblemDescriptors();
      if (cancelAfterRestart) {
        assertNull(context.getCurrentScope());
        assertThat(descriptors).isEmpty();
      }
      else {
        assertNotNull(context.getCurrentScope());
        assertEquals(typingCount, cleanupCount.get());
        assertEquals("Finished after typing", assertThat(descriptors).singleElement().actual().getDescriptionTemplate());
      }
    }
    finally {
      testActive.set(false);
      cleanupOnEdt(context);
    }
  }

  private void doTestGlobalInspectionProgress(boolean blockInQuery, boolean requestWrite, boolean cancelInspection) {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    var application = (ApplicationEx)ApplicationManager.getApplication();
    var inspectionStarted = new AtomicBoolean();
    var inspectionIndicator = new AtomicReference<ProgressIndicator>();
    var testActive = new AtomicBoolean(true);
    var writeCompleted = new AtomicBoolean();
    var inspectionCompleted = new AtomicBoolean();
    var queryCompleted = new AtomicBoolean();
    var inspectionRuns = new AtomicInteger();
    var queryRuns = new AtomicInteger();
    Runnable awaitAction = () -> {
      application.assertReadAccessAllowed();
      inspectionStarted.set(true);
      if (requestWrite || cancelInspection) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (testActive.get() && (!requestWrite || !writeCompleted.get()) && System.nanoTime() < deadline) {
          ProgressManager.checkCanceled();
          Thread.onSpinWait();
        }
        ProgressManager.checkCanceled();
        assertFalse(cancelInspection, "The inspection must stop when the user cancels it");
        fail("The write action must cancel the inspection attempt");
      }
    };
    class TestInspection extends GlobalInspectionTool {
      private final String shortName;
      private boolean firstInspection;

      private TestInspection(String shortName) {
        this.shortName = shortName;
      }

      @Override
      public @NotNull String getShortName() {
        return shortName;
      }

      @Override
      public @NotNull String getDisplayName() {
        return getShortName();
      }

      @Override
      public boolean isGraphNeeded() {
        return false;
      }

      @Override
      public void initialize(@NotNull GlobalInspectionContext context) {
        inspectionIndicator.set(ProgressIndicatorProvider.getGlobalProgressIndicator());
      }

      @Override
      public void runInspection(@NotNull AnalysisScope scope,
                                @NotNull InspectionManager manager,
                                @NotNull GlobalInspectionContext globalContext,
                                @NotNull ProblemDescriptionsProcessor processor) {
        firstInspection = inspectionRuns.incrementAndGet() == 1;
        processor.addProblemElement(globalContext.getRefManager().getRefProject(), manager.createProblemDescriptor("Result"));
        if (firstInspection) {
          if (!blockInQuery) {
            awaitAction.run();
          }
        }
        else if (requestWrite) {
          assertTrue(writeCompleted.get(), "The write action must finish before the next inspection");
        }
        inspectionCompleted.set(true);
      }

      @Override
      public boolean queryExternalUsagesRequests(@NotNull InspectionManager manager,
                                                 @NotNull GlobalInspectionContext globalContext,
                                                 @NotNull ProblemDescriptionsProcessor processor) {
        queryRuns.incrementAndGet();
        if (firstInspection) {
          if (blockInQuery) {
            awaitAction.run();
          }
        }
        queryCompleted.set(true);
        return false;
      }
    }
    var tools = new InspectionProfileEntry[]{new TestInspection("GlobalProgressTestOne"), new TestInspection("GlobalProgressTestTwo")};
    var profile = InspectionsKt.configureInspections(tools, fixture.getProject(), fixture.getTestRootDisposable());
    var context = ((InspectionManagerEx)InspectionManager.getInstance(fixture.getProject())).createNewGlobalContext();
    context.setExternalProfile(profile);
    fixture.configureByText(JavaFileType.INSTANCE, "class Foo {}");

    if (requestWrite || cancelInspection) {
      SwingUtilities.invokeLater(new Runnable() {
        @Override
        public void run() {
          if (!testActive.get()) return;
          if (!inspectionStarted.get()) {
            SwingUtilities.invokeLater(this);
            return;
          }
          if (cancelInspection) {
            inspectionIndicator.get().cancel();
          }
          else {
            WriteAction.run(() -> {
              assertEquals(blockInQuery, inspectionCompleted.get());
              assertFalse(queryCompleted.get());
              writeCompleted.set(true);
            });
          }
        }
      });
    }
    try {
      runInspectionsOnEdt(context, fileScope(fixture.getFile()));

      assertEquals(cancelInspection ? 1 : requestWrite ? 3 : 2, inspectionRuns.get());
      assertEquals(cancelInspection ? blockInQuery ? 1 : 0 : requestWrite && blockInQuery ? 3 : 2, queryRuns.get());
      assertEquals(!cancelInspection || blockInQuery, inspectionCompleted.get());
      assertEquals(!cancelInspection, queryCompleted.get());
      assertEquals(requestWrite, writeCompleted.get());
      if (cancelInspection) {
        assertFalse(context.areToolsInitialized());
        assertNull(context.getCurrentScope());
      }
      else {
        assertTrue(context.areToolsInitialized());
        assertNotNull(context.getCurrentScope());
      }
      for (var tool : tools) {
        var wrapper = profile.getInspectionTool(tool.getShortName(), fixture.getProject());
        var descriptors = context.getPresentation(wrapper).getProblemDescriptors();
        if (cancelInspection) {
          assertThat(descriptors).isEmpty();
        }
        else {
          assertEquals("Result", assertThat(descriptors).singleElement().actual().getDescriptionTemplate());
        }
      }
    }
    finally {
      testActive.set(false);
      cleanupOnEdt(context);
    }
  }

  @Test
  public void testGlobalSimpleInspectionGetsInterruptedOnWriteActionStart() {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    AtomicBoolean inspectionStarted = new AtomicBoolean();
    AtomicBoolean doRunInspection = new AtomicBoolean(true);
    GlobalSimpleInspectionTool myTool = new GlobalSimpleInspectionTool() {
      @Override
      public void checkFile(@NotNull PsiFile psiFile,
                            @NotNull InspectionManager manager,
                            @NotNull ProblemsHolder problemsHolder,
                            @NotNull GlobalInspectionContext globalContext,
                            @NotNull ProblemDescriptionsProcessor problemDescriptionsProcessor) {
        inspectionStarted.set(true);
        while (doRunInspection.get()) {
          ProgressManager.checkCanceled();
        }
        problemsHolder.registerProblem(manager.createProblemDescriptor(psiFile, "Finished: " + getShortName(), (LocalQuickFix)null, ProblemHighlightType.GENERIC_ERROR_OR_WARNING, true));
      }

      @NotNull
      @Override
      public String getShortName() {
        return "myTool";
      }

      @NotNull
      @Override
      public String getDisplayName() {
        return "A"+getShortName();
      }
    };
    String shortName = myTool.getShortName();
    InspectionProfileImpl profile = new InspectionProfileImpl("myTestProfile:"+fixture.getTestName(false));
    InspectionsKt.disableAllTools(profile);
    profile.addTool(fixture.getProject(), new GlobalInspectionToolWrapper(myTool), null);
    profile.enableTool(shortName, fixture.getProject());

    GlobalInspectionContextImpl context = ((InspectionManagerEx)InspectionManager.getInstance(fixture.getProject())).createNewGlobalContext();
    context.setExternalProfile(profile);
    @Language("JAVA")
    String text = "class Foo {}";
    fixture.configureByText(JavaFileType.INSTANCE, text);

    AnalysisScope scope = fileScope(fixture.getFile());
    //noinspection SSBasedInspection
    SwingUtilities.invokeLater(new Runnable() {
      @Override
      public void run() {
        if (!inspectionStarted.get()) {
          SwingUtilities.invokeLater(this);
          return;
        }

        inspectionStarted.set(false);
        WriteAction.run(() -> { });

        // have to restart
        while (!inspectionStarted.get()) {
          PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        }

        doRunInspection.set(false);
      }
    });

    runInspectionsOnEdt(context, scope);

    Tools tools = context.getTools().get(shortName);
    GlobalInspectionToolWrapper toolWrapper = (GlobalInspectionToolWrapper)tools.getTool();
    InspectionToolPresentation presentation = context.getPresentation(toolWrapper);
    CommonProblemDescriptor descriptor = assertThat(presentation.getProblemDescriptors()).singleElement().actual();
    assertEquals("Finished: "+shortName, descriptor.getDescriptionTemplate());
  }
}
