// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.refactoring.memberPullUp;

import com.intellij.lang.LanguageExtensionPoint;
import com.intellij.model.SymbolPointer;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.util.Disposer;
import com.intellij.psi.JavaDirectoryService;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiPackage;
import com.intellij.refactoring.BaseRefactoringProcessor;
import com.intellij.refactoring.memberPullUp.JavaPullUpHandler;
import com.intellij.refactoring.memberPullUp.ModPlanJavaPullUpOptions;
import com.intellij.refactoring.memberPullUp.PullUpConflictsUtil;
import com.intellij.refactoring.memberPullUp.PullUpHelperFactory;
import com.intellij.refactoring.memberPullUp.PullUpProcessor;
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpFlow;
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpOptions;
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpRefactoring;
import com.intellij.refactoring.modplan.ModPlan;
import com.intellij.refactoring.modplan.ModPlanConflict;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.refactoring.util.classMembers.MemberInfo;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.util.containers.MultiMap;
import org.jetbrains.plugins.groovy.refactoring.GroovyRefactoringSupportProvider;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * {@link GrPullUpTest} on the ModPlan engine, with the same test data. The members of the legacy test become the options of a request,
 * the engine plans the pull up, and the flow writes it. The flow fails the test if the legacy pull up would run instead.
 */
@TestApplication
public class GrPullUpOnModPlanTest extends GrPullUpTest {
  /** The IDE entry of a Groovy class is the Java handler, which starts the flow of the engine: no Groovy handler is part of it. */
  @Test
  public void testGroovyUsesTheJavaPullUpHandler() {
    assertInstanceOf(JavaPullUpHandler.class, new GroovyRefactoringSupportProvider().getPullUpHandler());
  }

  /** The Java and Groovy factories are the ones in this configuration, and both are on the engine. Kotlin has its own test for it. */
  @Test
  public void testEveryHelperFactoryIsOnTheEngine() {
    ExtensionPointName<LanguageExtensionPoint<PullUpHelperFactory>> factoryPoint =
      new ExtensionPointName<>("com.intellij.refactoring.pullUpHelperFactory");
    List<LanguageExtensionPoint<PullUpHelperFactory>> factories = factoryPoint.getExtensionList();
    assertTrue(factories.size() >= 2, "Java and Groovy register a factory");
    List<String> unsupportedLanguages = new ArrayList<>();
    for (LanguageExtensionPoint<PullUpHelperFactory> factory : factories) {
      if (!factory.getInstance().isModPlanSupported()) {
        unsupportedLanguages.add(factory.language);
      }
    }
    assertEquals(List.of(), unsupportedLanguages);
  }

  /** The engine names the class that its pointer restores after the write: the same class, maybe another instance. */
  @Override
  protected void assertSourceOfMovedMember(PsiClass expectedSource, PsiClass actualSource) {
    assertEquals(expectedSource.getQualifiedName(), actualSource.getQualifiedName());
  }

  @Override
  protected void pullUp(PsiClass sourceClass, PsiClass targetClass, MemberInfo[] infos) {
    ModPlanRequest request = ReadAction.computeBlocking(() -> createRequest(sourceClass, targetClass, infos));
    ModPlan plan = PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(
      () -> ReadAction.computeBlocking(() -> ModPlanPullUpRefactoring.getInstance().plan(request))));
    if (!(plan instanceof ModPlan.AcceptedPlan acceptedPlan)) {
      fail("refused: " + ((ModPlan.RefusedPlan)plan).getReason());
      return;
    }
    assertEquals(ReadAction.computeBlocking(() -> findLegacyConflictMessages(sourceClass, targetClass, infos)),
                 findConflictMessages(acceptedPlan));
    Disposable disposable = Disposer.newDisposable();
    try {
      ModPlanPullUpFlow.failOnLegacyInTests(disposable);
      ModPlanPullUpFlow.answerInTests(_ -> request.optionValues(), disposable);
      BaseRefactoringProcessor.ConflictsInTestsException.withIgnoredConflicts(
        () -> assertTrue(ModPlanPullUpFlow.start(request.project(), sourceClass, List.of(), false)));
    }
    finally {
      Disposer.dispose(disposable);
    }
  }

  private static ModPlanRequest createRequest(PsiClass sourceClass, PsiClass targetClass, MemberInfo[] infos) {
    String targetName = targetClass.getQualifiedName();
    assertNotNull(targetName, "The target class has no qualified name: " + targetClass);
    StringBuilder members = new StringBuilder();
    StringBuilder abstractMembers = new StringBuilder();
    for (MemberInfo info : infos) {
      String key = ModPlanJavaPullUpOptions.createMemberInfoKey(info);
      assertNotNull(key, "The member has no key: " + info.getMember());
      members.append(key).append('\n');
      if (info.isToAbstract()) abstractMembers.append(key).append('\n');
    }
    ModPlanOptionValues optionValues = ModPlanOptionValues.EMPTY
      .with(ModPlanPullUpOptions.TARGET_CLASS, targetName)
      .with(ModPlanPullUpOptions.MEMBERS, members.toString())
      .with(ModPlanPullUpOptions.ABSTRACT_MEMBERS, abstractMembers.toString())
      .with(ModPlanJavaPullUpOptions.DOC_COMMENT_POLICY, ModPlanJavaPullUpOptions.DocCommentChoice.AS_IS)
      .with(ModPlanJavaPullUpOptions.FIND_DUPLICATES, true);
    return new ModPlanRequest(sourceClass.getProject(), List.of(SymbolPointer.of(sourceClass)), optionValues);
  }

  /** The conflicts that the legacy dialog of a Groovy class finds: the handler of Groovy is the Java one, so the check is the Java one. */
  private static Set<String> findLegacyConflictMessages(PsiClass sourceClass, PsiClass targetClass, MemberInfo[] infos) {
    PsiDirectory targetDirectory = targetClass.getContainingFile().getContainingDirectory();
    PsiPackage targetPackage = targetDirectory != null ? JavaDirectoryService.getInstance().getPackage(targetDirectory) : null;
    if (targetDirectory == null || targetPackage == null) return Set.of();
    MultiMap<PsiElement, String> conflicts =
      PullUpConflictsUtil.checkConflicts(infos, sourceClass, targetClass, targetPackage, targetDirectory,
                                         method -> PullUpProcessor.checkedInterfacesContain(Arrays.asList(infos), method));
    return new TreeSet<>(conflicts.values());
  }

  private static Set<String> findConflictMessages(ModPlan.AcceptedPlan plan) {
    Set<String> messages = new TreeSet<>();
    for (ModPlanConflict conflict : plan.getConflicts().getConflicts()) {
      messages.addAll(conflict.getMessages());
    }
    return messages;
  }
}
