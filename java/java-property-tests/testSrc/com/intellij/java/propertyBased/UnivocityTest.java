// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.propertyBased;

import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ex.ProjectEx;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiImportList;
import com.intellij.psi.PsiImportStatement;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.impl.PsiDocumentManagerEx;
import com.intellij.psi.search.FilenameIndex;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.util.PsiModificationTracker;
import com.intellij.testFramework.CompilerTester;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.SkipSlowTestLocally;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.propertyBased.ActionOnFile;
import com.intellij.testFramework.propertyBased.DeleteRange;
import com.intellij.testFramework.propertyBased.FilePropertiesChanged;
import com.intellij.testFramework.propertyBased.InvokeCompletion;
import com.intellij.testFramework.propertyBased.InvokeIntention;
import com.intellij.testFramework.propertyBased.MadTestingAction;
import com.intellij.testFramework.propertyBased.MadTestingUtil;
import com.intellij.testFramework.propertyBased.RehighlightAllEditors;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.jetCheck.Generator;
import org.jetbrains.jetCheck.IntDistribution;
import org.jetbrains.jetCheck.PropertyChecker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static com.intellij.java.propertyBased.UnivocityProjectFixtureKt.univocityProjectFixture;
import static com.intellij.testFramework.propertyBased.MadTestingUtil.withWriteIntent;

@SkipSlowTestLocally
@TestApplication
public class UnivocityTest {
  private final TestFixture<UnivocityProject> univocity = univocityProjectFixture();

  @TestDisposable
  private Disposable testDisposable;

  @BeforeEach
  void setUp() {
    Project project = univocity.get().getProject();
    ((PsiDocumentManagerEx)PsiDocumentManager.getInstance(project)).disableBackgroundCommit(testDisposable);
    MadTestingUtil.enableAllInspections(project, JavaLanguage.INSTANCE, "GrazieInspection", "GrazieStyle");
  }

  @AfterEach
  void tearDown() {
    Disposer.dispose(((ProjectEx)univocity.get().getProject()).getEarlyDisposable());
  }

  @Test
  public void testCompilabilityAfterIntentions() {
    UnivocityProject univocityProject = univocity.get();
    Project project = univocityProject.getProject();
    JavaPsiFacade facade = JavaPsiFacade.getInstance(project);
    GlobalSearchScope allScope = GlobalSearchScope.allScope(project);
    Assumptions.assumeTrue(ReadAction.computeBlocking(() ->
                             facade.findClass("java.lang.Object", allScope) != null && // verify that JDK is attached
                             facade.findClass("org.testng.Assert", allScope) != null &&
                             facade.findClass("com.univocity.test.OutputTester", allScope) != null),
                           "Maven import failed");

    CompilerTester compilerTester = univocityProject.initCompiler();
    PsiModificationTracker tracker = PsiManager.getInstance(project).getModificationTracker();

    AtomicLong rebuildStamp = new AtomicLong();

    EdtTestUtil.runInEdtAndWait(() -> PropertyChecker.customized()
      .withIterationCount(30).checkScenarios(() -> env -> {
      long startModCount = tracker.getModificationCount();

      if (rebuildStamp.getAndSet(startModCount) != startModCount) {
        EdtTestUtil.runInEdtAndWait(() -> univocityProject.checkCompiles(compilerTester.rebuild()));
      }

      MadTestingUtil.changeAndRevert(project, () -> {
        env.executeCommands(Generator.constant(env1 -> {
          PsiJavaFile file = EdtTestUtil.runInEdtAndGet(() -> {
            PsiJavaFile selected = env1.generateValue(univocityProject.psiJavaFiles(), null);
            env1.logMessage("Open " + selected.getVirtualFile().getPath() + " in editor");
            if ("Example.java".equals(selected.getName())) {
              env1.logMessage("OutputTester class: " + facade.findClass("com.univocity.test.OutputTester", allScope));
              env1.logMessage("OutputTester files: " + FilenameIndex.getVirtualFilesByName("OutputTester.java", allScope));
              env1.logMessage("content roots: " + Arrays.toString(
                ModuleRootManager.getInstance(ModuleManager.getInstance(project).getModules()[0]).getSourceRoots(true)));
            }
            return selected;
          });
          env1.executeCommands(IntDistribution.uniform(1, 5), Generator.constant(new InvokeIntention(file, new JavaGreenIntentionPolicy())));
        }));

        if (tracker.getModificationCount() != startModCount) {
          EdtTestUtil.runInEdtAndWait(() -> univocityProject.checkCompiles(compilerTester.make()));
        }
      });
    }), false);
  }

  @Test
  public void testRandomActivity() {
    UnivocityProject univocityProject = univocity.get();
    Project project = univocityProject.getProject();
    RecursionManager.disableMissedCacheAssertions(testDisposable);
    Generator<PsiJavaFile> javaFiles = univocityProject.psiJavaFiles();
    univocityProject.initCompiler();
    EdtTestUtil.runInEdtAndWait(() -> PropertyChecker.customized()
      .withIterationCount(30).checkScenarios(() -> env ->
      MadTestingUtil.changeAndRevert(project, () ->
        env.executeCommands(Generator.constant(env1 -> {
          LinkedHashMap<Generator<? extends MadTestingAction>, Integer> actionWeights = EdtTestUtil.runInEdtAndGet(() -> {
            PsiJavaFile file = env1.generateValue(javaFiles, "Open %s in editor");
            LinkedHashMap<Generator<? extends MadTestingAction>, Integer> weights = new LinkedHashMap<>();
            List<ActionOnFile> psiMutations = List.of(new DeleteRange(file),
                                                      new AddNullArgument(file),
                                                      new DeleteForeachInitializers(file),
                                                      new DeleteSecondArgument(file),
                                                      new MakeAllMethodsVoid(file));
            for (ActionOnFile mutation : psiMutations) {
              weights.put(Generator.constant(withWriteIntent(mutation)), 1);
            }

            weights.put(Generator.constant(new InvokeCompletion(file, new JavaCompletionPolicy())), 1);
            weights.put(Generator.constant(new RehighlightAllEditors(project)), 2);
            weights.put(javaFiles.flatMap(f -> EdtTestUtil.runInEdtAndGet(() ->
              Generator.sampledFrom(withWriteIntent(new FilePropertiesChanged(f)), withWriteIntent(new AddImportExternally(f))))), 5);
            weights.put(Generator.constant(new InvokeIntention(file, new JavaIntentionPolicy())), 10);
            return weights;
          });
          env1.executeCommands(IntDistribution.uniform(1, 7), Generator.frequency(actionWeights));
        })))), false);
  }

  private static class AddImportExternally extends ActionOnFile {
    AddImportExternally(PsiJavaFile file) {super(file);}

    @Override
    public void performCommand(@NotNull Environment env) {
      PsiDocumentManager.getInstance(getProject()).commitDocument(getDocument());
      PsiFile file = getFile();
      if (file instanceof PsiJavaFile javaFile) {
        PsiImportList importList = javaFile.getImportList();
        if (importList != null) {
          PsiImportStatement[] statements = importList.getImportStatements();
          if (statements.length > 0) {
            int offset = statements[0].getTextRange().getStartOffset();

            String text = file.getText();
            String toInsert = "import unresolved.*;\n";
            env.logMessage("AddImportExternally: inserting " + StringUtil.escapeStringCharacters(toInsert) + " at " + file.getName() + ":" + offset);
            FileDocumentManager.getInstance().saveDocument(getDocument());

            try {
              WriteAction.run(() -> VfsUtil.saveText(getVirtualFile(), text.substring(0, offset) + toInsert + text.substring(offset)));
            }
            catch (IOException e) {
              throw new RuntimeException(e);
            }
          }
        }
      }
    }
  }
}
