// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.memberPullUp;

import com.intellij.codeInsight.highlighting.HighlightManager;
import com.intellij.codeInspection.options.OptMultiSelector;
import com.intellij.codeInspection.options.OptPane;
import com.intellij.find.FindManager;
import com.intellij.java.refactoring.JavaRefactoringBundle;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleUtilCore;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.pom.java.JavaFeature;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeElement;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.codeStyle.JavaCodeStyleManager;
import com.intellij.psi.search.searches.ClassInheritorsSearch;
import com.intellij.psi.search.searches.OverridingMethodsSearch;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpOptions;
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpProvider.Duplicate;
import com.intellij.refactoring.modplan.ModPlanOption;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.util.classMembers.MemberInfo;
import com.intellij.refactoring.util.duplicates.DuplicatesImpl;
import com.intellij.refactoring.util.duplicates.Match;
import com.intellij.refactoring.util.duplicates.MatchProvider;
import com.intellij.refactoring.util.duplicates.MethodDuplicatesHandler;
import com.intellij.refactoring.util.duplicates.MethodDuplicatesMatchProvider;
import com.intellij.ui.ReplacePromptDialog;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * The step "Replace Code Duplicates" of the Java pull up, as {@link PullUpProcessor} runs it after the write: the code in the heirs of the
 * target class that equals the body of a moved method becomes a call of the method.
 * <p>
 * It has two parts, as the other decisions of the provider. {@link #findDuplicates} runs in the preparation, on the physical PSI before
 * the write. It makes the one search, with the finder of {@link MethodDuplicatesHandler#hasDuplicates} and the filters of the legacy
 * step. {@link #replaceOnCopies} runs in the edit, after the move on the copies.
 * <p>
 * <b>Why the edit searches.</b> A ModPlan edit usually only writes what the analysis decided. It does not resolve or search. This step
 * is an exception, for two reasons:
 * <ol>
 *   <li>The analysis finds a {@link Match} on the physical PSI. A {@code Match} holds physical elements, and the edit writes into copies.
 *   A {@code Match} cannot move to a copy.</li>
 *   <li>The replacement needs the method in its new class. {@link MethodDuplicatesMatchProvider} checks whether the call needs a
 *   qualifier, whether the method must become static, and which visibility the call needs. Before the write, the method is still in
 *   the source class.</li>
 * </ol>
 * So the edit runs the finder again, on the copy of the file, with the copy of the moved method in the target class. It reads only
 * that copy and makes no index search. It replaces a match only if its first and last elements are the copies of a match that the
 * analysis recorded and that the user chose. For example, the analysis records the match "statements 1 to 3 of {@code bar}". On the
 * copy, the finder gives "statements 1 to 4". The ends differ, so {@code bar} does not change.
 * <p>
 * For example, {@code foo} of {@code AImpl1} goes to {@code A}, and {@code AImpl2.bar} has the same statements as the body of {@code foo}:
 * <pre>{@code
 * class A {}
 * class AImpl1 extends A {
 *   void foo() { print(); print(); }
 * }
 * class AImpl2 extends A {
 *   void bar() { print(); print(); }
 * }
 * }</pre>
 * After:
 * <pre>{@code
 * class A {
 *   void foo() { print(); print(); }
 * }
 * class AImpl1 extends A {}
 * class AImpl2 extends A {
 *   void bar() { foo(); }
 * }
 * }</pre>
 * A match that needs a change of the signature of the method other than the return type, or the change of a method that other methods
 * override, is not offered: the legacy step runs {@code ChangeSignatureProcessor} for it, and it cannot run in an edit.
 */
final class ModPlanJavaDuplicates {
  /**
   * The index of the {@link ModPlanJavaPullUpProvider} member write on the copy of a method that has duplicates; it moves with the copy.
   */
  private static final Key<Integer> MEMBER_WRITE_INDEX = Key.create("pullUp.duplicates.memberWriteIndex");

  /**
   * The match of the analysis, as indexes into the copies of the edit.
   *
   * @param memberWriteIndex  the place of the member of the match among the member writes
   * @param startIndex        the place of the first element of the match among the copies
   * @param endIndex          the place of the last element of the match among the copies
   * @param changedReturnType the canonical text of the new return type of the moved method, or null if the match keeps it
   */
  record DuplicateWrite(int memberWriteIndex, int startIndex, int endIndex, @Nullable String changedReturnType) {
  }

  private ModPlanJavaDuplicates() {
  }

  /**
   * The search of the legacy step, before the write: the finder over the files of the inheritors of the target class, for each moved method
   * with a body. It drops what {@code computeProviderMap} of the legacy step drops: a match inside a moved method, a match in a file
   * of a module that the module of the target class does not reach, and a match outside the inheritors, see
   * {@link PullUpProcessor#isInsideInheritor}. The check of the static context of a method with super methods is
   * not made here, because the method is not yet in the target class: the edit makes it.
   *
   * @return the matches, each with the key of its moved method, in the order of the files; none if the target is not a Java class
   */
  static @NotNull List<Duplicate> findDuplicates(@NotNull PsiClass targetClass, @NotNull List<MemberInfo> infos) {
    if (!targetClass.getLanguage().is(JavaLanguage.INSTANCE)) return List.of();
    // An interface with no default methods gets each method as abstract, with no body to call.
    if (targetClass.isInterface() && !PsiUtil.isAvailable(JavaFeature.EXTENSION_METHODS, targetClass)) return List.of();
    // Only a Java method that keeps its body in the target class can have duplicates:
    //   void foo() { print(); print(); }        // yes
    //   void foo() { print(); print(); }        // no, if the answer makes it abstract: the target class gets no body to call
    //   abstract void foo();                     // no: there is no body
    List<MemberInfo> methodInfos = new ArrayList<>();
    Set<PsiMethod> movedMethods = new HashSet<>();
    for (MemberInfo info : infos) {
      if (info.getMember() instanceof PsiMethod method &&
          method.getLanguage().is(JavaLanguage.INSTANCE) &&
          method.getBody() != null &&
          !info.isToAbstract()) {
        methodInfos.add(info);
        movedMethods.add(method);
      }
    }
    Module targetModule = ModuleUtilCore.findModuleForPsiElement(targetClass);
    if (methodInfos.isEmpty() || targetModule == null) return List.of();
    Set<Module> dependentModules = new HashSet<>();
    ModuleUtilCore.collectModulesDependsOn(targetModule, dependentModules);

    // The search covers the files of the inheritors of the target class, as the legacy step does. With foo of Source going to Base:
    //   class First extends Base { void bar() { <the body of foo> } }    // a match in First.java
    //   class Source extends Base { void foo() { <the body of foo> } }   // no match: it is inside the moved method
    List<PsiClass> inheritors = new ArrayList<>(ClassInheritorsSearch.search(targetClass).findAll());
    Map<PsiMethod, Boolean> isOverriddenByMethod = new HashMap<>();
    List<Duplicate> duplicates = new ArrayList<>();
    for (PsiJavaFile file : findInheritorFiles(inheritors)) {
      Module module = ModuleUtilCore.findModuleForPsiElement(file);
      if (module == null || !dependentModules.contains(module)) continue;
      for (MemberInfo info : methodInfos) {
        PsiMethod method = (PsiMethod)info.getMember();
        for (Match match : MethodDuplicatesHandler.hasDuplicates(file, method)) {
          if (isInsideAny(match, movedMethods) || !PullUpProcessor.isInsideInheritor(match, inheritors)) continue;
          Duplicate duplicate = createDuplicate(info, method, match, () -> isOverriddenByMethod.computeIfAbsent(
            method, key -> isOverriddenAfterMove(key, inheritors)));
          if (duplicate != null) duplicates.add(duplicate);
        }
      }
    }
    return duplicates;
  }

  /** @return the Java files of the inheritors of {@code targetClass} that the legacy scope has, in the order of their paths */
  private static @NotNull List<PsiJavaFile> findInheritorFiles(@NotNull List<PsiClass> inheritors) {
    Map<String, PsiJavaFile> filesByPath = new LinkedHashMap<>();
    for (PsiClass inheritor : inheritors) {
      ProjectFileIndex fileIndex = ProjectFileIndex.getInstance(inheritor.getProject());
      PsiFile file = inheritor.getContainingFile();
      VirtualFile virtualFile = file == null ? null : file.getVirtualFile();
      if (virtualFile != null && file instanceof PsiJavaFile javaFile && !fileIndex.isExcluded(virtualFile)) {
        filesByPath.put(virtualFile.getPath(), javaFile);
      }
    }
    List<PsiJavaFile> files = new ArrayList<>(filesByPath.values());
    files.sort(Comparator.comparing(file -> file.getVirtualFile().getPath()));
    return files;
  }

  private static boolean isInsideAny(@NotNull Match match, @NotNull Collection<PsiMethod> methods) {
    for (PsiMethod method : methods) {
      if (PsiTreeUtil.isAncestor(method, match.getMatchStart(), false) || PsiTreeUtil.isAncestor(method, match.getMatchEnd(), false)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Whether the method, after the move to the target class, is overridden by a method of an inheritor of the target class. The legacy step
   * changes the return type of such a method too. Two kinds of method override it: the ones that override it before the move, in the heirs
   * of the source class, and the ones of the classes beside the source class, which override it only after the move.
   * <p>
   * For example, {@code foo} of {@code AImpl1} goes to {@code A}, and {@code AImpl4 extends A} has {@code Object foo()}. After the move,
   * {@code AImpl4.foo} overrides {@code A.foo}.
   */
  private static boolean isOverriddenAfterMove(@NotNull PsiMethod method, @NotNull List<PsiClass> targetInheritors) {
    if (OverridingMethodsSearch.search(method).findFirst() != null) return true;
    PsiClass sourceClass = method.getContainingClass();
    for (PsiClass inheritor : targetInheritors) {
      if (inheritor != sourceClass && inheritor.findMethodBySignature(method, false) != null) return true;
    }
    return false;
  }

  /**
   * @param isOverridden says whether the method is {@linkplain #isOverriddenAfterMove overridden after the move}. The search runs only if
   *                     a match changes the return type, and once for each method.
   * @return the duplicate of {@code match}; null if the match needs a change of the signature that the edit cannot make, or has no key
   */
  private static @Nullable Duplicate createDuplicate(@NotNull MemberInfo info,
                                                     @NotNull PsiMethod method,
                                                     @NotNull Match match,
                                                     @NotNull BooleanSupplier isOverridden) {
    // The matches that the edit cannot replace, because the legacy step changes the signature of the method for them:
    // 1. A match that needs another parameter type:
    //      class AImpl1 extends A { void foo(String... a) { System.out.println(a.length); } }    // foo goes up to A
    //      class AImpl2 extends A { void bar(int[] x) { System.out.println(x.length); } }       // needs foo(int[] a)
    // 2. A match that needs a narrower return type of a method that another method overrides after the move:
    //      class AImpl1 extends A { Object foo() { return "x"; } }                  // foo goes up to A
    //      class AImpl2 extends A { String bar() { String s = "x"; return s; } }    // needs String foo()
    //      class AImpl4 extends A { Object foo() { return "z"; } }                  // would not compile with String foo()
    if (!match.changedParams.isEmpty()) return null;
    PsiType changedReturnType = match.getChangedReturnType(method);
    if (changedReturnType != null && isOverridden.getAsBoolean()) return null;
    PsiElement start = match.getMatchStart();
    String matchKey = ModPlanPullUpOptions.createPlaceKey(method.getName(), start);
    String memberKey = ModPlanJavaPullUpOptions.createMemberInfoKey(info);
    if (matchKey == null || memberKey == null) return null;
    SmartPointerManager pointerManager = SmartPointerManager.getInstance(method.getProject());
    return new Duplicate(memberKey, method.getName(), matchKey, pointerManager.createSmartPsiElementPointer(start),
                         pointerManager.createSmartPsiElementPointer(match.getMatchEnd()),
                         changedReturnType == null ? null : changedReturnType.getCanonicalText());
  }

  /**
   * @param found         the duplicates that {@link #findDuplicates} gave
   * @param optionValues  hold {@link ModPlanJavaPullUpOptions#CHOSEN_DUPLICATES}
   * @return the duplicates that the answer names. A duplicate that the answer does not name is not replaced, also in a unit test: a
   * caller that wants every duplicate answers with all the keys.
   */
  static @NotNull List<Duplicate> findChosen(@NotNull List<Duplicate> found, @NotNull ModPlanOptionValues optionValues) {
    Set<String> chosenKeys = optionValues.chosenKeys(ModPlanJavaPullUpOptions.CHOSEN_DUPLICATES);
    return ContainerUtil.filter(found, duplicate -> chosenKeys.contains(duplicate.matchKey()));
  }

  /**
   * Tags the copy of a method that has duplicates, so that {@link #replaceOnCopies} finds its moved copy in the target class.
   * {@code memberCopy} is the copy of the method in the copy of the source file. The legacy write adds {@code memberCopy.copy()} to the
   * target class, and the tag goes with the copy.
   * <p>
   * For example, {@code foo} of {@code AImpl1} goes to {@code A}, and {@code AImpl2.bar} is a duplicate of its body. The recorded match
   * names {@code foo} by the index of its member write. After the move, {@code A} has a new method {@code foo}, and nothing else links
   * it to that index. The tag on the new {@code foo} gives the index, so the edit replaces the body of {@code bar} with a call of this
   * {@code foo}.
   */
  static void tagMember(@NotNull PsiMember memberCopy, int memberWriteIndex) {
    memberCopy.putCopyableUserData(MEMBER_WRITE_INDEX, memberWriteIndex);
  }

  /**
   * The legacy replacement of {@link MethodDuplicatesMatchProvider#processMatch}, on the copies: for each moved method with a body, the
   * finder runs on the copies of the files of its duplicates, and each match that the analysis recorded is replaced.
   *
   * @param copies       the copies of the edit
   * @param movedMembers the members of the target class copy after the move, see {@link PullUpProcessor#getMovedMembers}
   */
  static void replaceOnCopies(@NotNull List<PsiElement> copies,
                              @NotNull Collection<PsiMember> movedMembers,
                              @NotNull List<DuplicateWrite> duplicateWrites) {
    Map<Integer, PsiMethod> movedMethods = new HashMap<>();
    for (PsiMember member : movedMembers) {
      Integer index = member.getCopyableUserData(MEMBER_WRITE_INDEX);
      if (index != null && member instanceof PsiMethod method && method.getBody() != null) movedMethods.put(index, method);
    }
    // For each moved method, in three steps:
    // 1. Find the copies of the files that have a recorded match of the method.
    // 2. Run the finder on each such file, with the copy of the method in the target class, and keep the recorded matches.
    // 3. Replace each kept match. The finder runs on all files of the method before the first replacement.
    for (Map.Entry<Integer, PsiMethod> entry : movedMethods.entrySet()) {
      PsiMethod movedMethod = entry.getValue();
      Map<Match, DuplicateWrite> chosenMatches = new LinkedHashMap<>();
      Set<PsiFile> files = new HashSet<>();
      for (DuplicateWrite write : duplicateWrites) {
        if (write.memberWriteIndex() == entry.getKey() && copies.get(write.startIndex()).isValid()) {
          files.add(copies.get(write.startIndex()).getContainingFile());
        }
      }
      for (PsiFile file : files) {
        for (Match match : MethodDuplicatesHandler.hasDuplicates(file, movedMethod)) {
          DuplicateWrite write = findWrite(duplicateWrites, entry.getKey(), match, copies);
          if (write != null) chosenMatches.put(match, write);
        }
      }
      for (Map.Entry<Match, DuplicateWrite> chosen : chosenMatches.entrySet()) {
        replace(movedMethod, chosen.getKey(), chosen.getValue().changedReturnType());
      }
    }
  }

  /**
   * The strict check of the edit: a match of the finder on the copy is replaced only if its first and its last element are the copies of
   * the ones that the analysis recorded.
   * <p>
   * For example, the body of {@code foo} has four statements, and the recorded match in {@code First} ends at the third one:
   * <pre>{@code
   * void bar() { println("hello"); println("hello"); println("hello"); println("hello"); }
   * // the recorded match: statements 1 to 3; the match on the copy: statements 1 to 4. The ends differ, so bar stays as it is.
   * }</pre>
   *
   * @return the recorded write of {@code match}; null if the analysis recorded no match with the same first and last element
   */
  private static @Nullable DuplicateWrite findWrite(@NotNull List<DuplicateWrite> duplicateWrites,
                                                    int memberWriteIndex,
                                                    @NotNull Match match,
                                                    @NotNull List<PsiElement> copies) {
    for (DuplicateWrite write : duplicateWrites) {
      if (write.memberWriteIndex() == memberWriteIndex &&
          copies.get(write.startIndex()) == match.getMatchStart() &&
          copies.get(write.endIndex()) == match.getMatchEnd()) {
        return write;
      }
    }
    return null;
  }

  private static void replace(@NotNull PsiMethod movedMethod, @NotNull Match match, @Nullable String changedReturnType) {
    if (!match.getMatchStart().isValid() || !match.getMatchEnd().isValid()) return;
    // The legacy step drops a match in a static context for a method with super methods: it cannot make such a method static. The
    // check needs the method in the target class, so it runs here and not in the analysis. For example, a match inside
    //   static void baz() { <the body of foo> }
    // stays, if foo overrides another method, because foo cannot become static.
    if (movedMethod.findDeepestSuperMethods().length > 0 &&
        MethodDuplicatesMatchProvider.isEssentialStaticContextAbsent(match, movedMethod)) {
      return;
    }
    // The type comes as text from the analysis, as the edit resolves nothing: Object foo() becomes String foo() for
    //   String bar() { String s = "x"; return s; }    // after: String bar() { return foo(); }
    if (changedReturnType != null) {
      PsiTypeElement returnTypeElement = movedMethod.getReturnTypeElement();
      // Only a constructor has no return type element, and a constructor never moves. The test ReplaceDuplicatesChangingReturnType
      // covers this branch.
      if (returnTypeElement != null) {
        PsiElement newType = returnTypeElement.replace(
          JavaPsiFacade.getElementFactory(movedMethod.getProject()).createTypeElementFromText(changedReturnType, movedMethod));
        JavaCodeStyleManager.getInstance(movedMethod.getProject()).shortenClassReferences(newType);
      }
    }
    MatchProvider.create(movedMethod, List.of(match)).processMatch(match);
  }

  /**
   * The question of the duplicates of the moved methods: which of the found code fragments become a call. The answer is
   * {@link ModPlanJavaPullUpOptions#CHOSEN_DUPLICATES}.
   * <p>
   * The IDE asks as the legacy step does, see {@link DuplicatesImpl}: for each fragment it opens the editor, highlights the fragment, and
   * shows {@link ReplacePromptDialog}. The group of the fragments of one method has its own "All". "Cancel" ends the questions of this
   * method only. The dialog has no text about the change that the replacement makes to the method, because that change is decided after
   * the move. A client with no Swing UI gets a multi-selector, one row for each fragment, with the file and the line.
   * <p>
   * The question keeps the duplicates, which hold pointers and texts, no live PSI.
   */
  static final class Question implements ModPlanQuestion.Custom {
    /** The duplicates, grouped by the key of their moved method: the fragments of one method form one group of prompts. */
    private final @NotNull Map<String, List<Duplicate>> myDuplicatesByMethod = new LinkedHashMap<>();

    Question(@NotNull List<Duplicate> duplicates) {
      for (Duplicate duplicate : duplicates) {
        myDuplicatesByMethod.computeIfAbsent(duplicate.memberKey(), _ -> new ArrayList<>()).add(duplicate);
      }
    }

    @Override
    public @NotNull @Unmodifiable List<ModPlanOption<?>> options() {
      return List.of(ModPlanJavaPullUpOptions.CHOSEN_DUPLICATES);
    }

    @RequiresEdt
    @Override
    public @NotNull ModPlanOptionValues ask(@NotNull Project project, @NotNull ModPlanOptionValues currentValues) {
      // The buttons of the prompt, as in the legacy step, for the fragments 1, 2 and 3 of one method:
      // 1. "Replace" on 1, "Skip" on 2, "Replace" on 3: the answer chooses 1 and 3.
      // 2. "All" on 1: the answer chooses 1, 2 and 3, and the prompt does not open again for this method.
      // 3. "Cancel" on 2: the answer chooses what came before, here 1. The fragments of the next method get their prompts.
      List<String> allKeys = new ArrayList<>();
      List<String> chosenKeys = new ArrayList<>();
      for (List<Duplicate> methodDuplicates : myDuplicatesByMethod.values()) {
        boolean isAllChosen = false;
        boolean isCancelled = false;
        for (int index = 0; index < methodDuplicates.size(); index++) {
          Duplicate duplicate = methodDuplicates.get(index);
          allKeys.add(duplicate.matchKey());
          if (isCancelled) continue;
          if (!isAllChosen) {
            int answer = askAbout(project, duplicate, createTitle(duplicate, index, methodDuplicates.size()));
            if (answer == FindManager.PromptResult.CANCEL) {
              isCancelled = true;
              continue;
            }
            if (answer == FindManager.PromptResult.SKIP) continue;
            isAllChosen = answer == FindManager.PromptResult.ALL;
          }
          chosenKeys.add(duplicate.matchKey());
        }
      }
      return currentValues.withChosenKeys(ModPlanJavaPullUpOptions.CHOSEN_DUPLICATES, allKeys, chosenKeys);
    }

    /**
     * The rows of the fragments in a multi-selector, all chosen at the start: the legacy prompt also starts with the replacement. For
     * example, the method foo with fragments in First.bar() and Second.baz():
     * <pre>
     * Process Method foo Duplicate (1 of 2)    First.java:1
     * Process Method foo Duplicate (2 of 2)    Second.java:1
     * </pre>
     */
    @Override
    public @Nullable Form fallback() {
      List<Choice> choices = new ArrayList<>();
      for (List<Duplicate> methodDuplicates : myDuplicatesByMethod.values()) {
        for (int index = 0; index < methodDuplicates.size(); index++) {
          Duplicate duplicate = methodDuplicates.get(index);
          String location = findLocation(duplicate);
          if (location != null) {
            choices.add(new Choice(duplicate.matchKey(), createTitle(duplicate, index, methodDuplicates.size()), location));
          }
        }
      }
      if (choices.isEmpty()) return null;
      OptPane pane = OptPane.pane(OptPane.group(
        JavaRefactoringBundle.message("refactoring.extract.method.preview.group.duplicates"),
        OptPane.multiSelector(ModPlanJavaPullUpOptions.CHOSEN_DUPLICATES.getId(), choices,
                              OptMultiSelector.SelectionMode.MULTIPLE_OR_EMPTY)));
      return new Form(pane, List.of(ModPlanJavaPullUpOptions.CHOSEN_DUPLICATES),
                      Storage.chooseAll(ModPlanJavaPullUpOptions.CHOSEN_DUPLICATES, ContainerUtil.map(choices, Choice::key)));
    }

    /**
     * @param index the place of the fragment among the fragments of its method, from 0
     * @return the title of the prompt of the legacy step, such as "Process Method foo Duplicate (1 of 2)"
     */
    private static @NotNull @Nls String createTitle(@NotNull Duplicate duplicate, int index, int count) {
      return JavaRefactoringBundle.message("process.methods.duplicates.title", index + 1, count, duplicate.methodName());
    }

    /** @return the file and the line of the fragment, such as "First.java:1"; null if the fragment is gone */
    private static @Nullable @Nls String findLocation(@NotNull Duplicate duplicate) {
      PsiElement start = duplicate.start().getElement();
      PsiFile file = start == null ? null : start.getContainingFile();
      Document document = file == null ? null : PsiDocumentManager.getInstance(file.getProject()).getDocument(file);
      if (document == null) return null;
      return file.getName() + ":" + (document.getLineNumber(start.getTextOffset()) + 1);
    }

    /** @return the exit code of the prompt of the legacy step for the fragment; {@link FindManager.PromptResult#SKIP} if it has no editor */
    private static int askAbout(@NotNull Project project, @NotNull Duplicate duplicate, @NotNull @Nls String title) {
      PsiElement start = duplicate.start().getElement();
      PsiElement end = duplicate.end().getElement();
      PsiFile file = start == null ? null : start.getContainingFile();
      VirtualFile virtualFile = file == null ? null : file.getVirtualFile();
      Editor editor = virtualFile == null
                      ? null
                      : FileEditorManager.getInstance(project).openTextEditor(new OpenFileDescriptor(project, virtualFile), false);
      if (editor == null || end == null) return FindManager.PromptResult.SKIP;
      TextRange range = TextRange.create(start.getTextRange().getStartOffset(), end.getTextRange().getEndOffset());
      ArrayList<RangeHighlighter> highlighters = DuplicatesImpl.previewMatch(project, editor, range);
      try {
        ReplacePromptDialog dialog = new ReplacePromptDialog(false, title, project);
        dialog.show();
        return dialog.getExitCode();
      }
      finally {
        HighlightManager.getInstance(project).removeSegmentHighlighter(editor, highlighters.getFirst());
      }
    }
  }
}
