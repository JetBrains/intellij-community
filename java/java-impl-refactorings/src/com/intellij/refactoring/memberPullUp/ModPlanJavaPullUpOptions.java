// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.memberPullUp;

import com.intellij.java.refactoring.JavaRefactoringBundle;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiReference;
import com.intellij.psi.PsiReferenceList;
import com.intellij.psi.impl.light.LightRecordField;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpOptions;
import com.intellij.refactoring.modplan.ModPlanOption;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.util.DocCommentPolicy;
import com.intellij.refactoring.util.RefactoringUtil;
import com.intellij.refactoring.util.classMembers.MemberInfo;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * The options of the Java pull up, besides those of {@link ModPlanPullUpOptions}.
 */
@ApiStatus.Experimental
public final class ModPlanJavaPullUpOptions {
  /** What the pull up does with the Javadoc of a method that it makes abstract: the choices of the legacy dialog. */
  public enum DocCommentChoice {
    AS_IS(DocCommentPolicy.ASIS),
    COPY(DocCommentPolicy.COPY),
    MOVE(DocCommentPolicy.MOVE);

    private final int myPolicy;

    DocCommentChoice(int policy) {
      myPolicy = policy;
    }

    /** @return the policy of the legacy processor for this choice */
    public @NotNull DocCommentPolicy toPolicy() {
      return new DocCommentPolicy(myPolicy);
    }

    /** @return the choice of a policy of the legacy processor, {@link DocCommentPolicy#ASIS} for an unknown one */
    public static @NotNull DocCommentChoice fromPolicy(int policy) {
      for (DocCommentChoice choice : values()) {
        if (choice.myPolicy == policy) return choice;
      }
      return AS_IS;
    }
  }

  /**
   * The default is the default of the stored legacy setting {@code JavaRefactoringSettings.PULL_UP_MEMBERS_JAVADOC}, which is no Javadoc
   * for the abstract method. The dialog starts with the stored value.
   */
  public static final @NotNull ModPlanOption<DocCommentChoice> DOC_COMMENT_POLICY =
    ModPlanOption.choice("javaDocCommentPolicy", DocCommentChoice.class, DocCommentChoice.AS_IS,
                         JavaRefactoringBundle.messagePointer("javadoc.for.abstracts"),
                         choice -> switch (choice) {
                           case AS_IS -> RefactoringBundle.message("javadoc.as.is");
                           case COPY -> RefactoringBundle.message("javadoc.copy");
                           case MOVE -> RefactoringBundle.message("javadoc.move");
                         });

  /**
   * Whether the pull up runs the step "Replace Code Duplicates" of the legacy processor. This step replaces the code that equals the body
   * of a moved method with a call of it. If the option is on, the preparation searches for the duplicates and asks which of them to
   * replace. The answer goes to {@link #CHOSEN_DUPLICATES}. If the option is off, there is no search and no question.
   * <p>
   * Off by default, so a request from code does not pay for the search. The interactive flow and the language server turn it on, because
   * the legacy processor always runs the step.
   */
  @SuppressWarnings("DialogTitleCapitalization")
  public static final @NotNull ModPlanOption<Boolean> FIND_DUPLICATES =
    ModPlanOption.bool("findDuplicates", false, JavaRefactoringBundle.messagePointer("replace.method.code.duplicates.title"));

  /**
   * The duplicates to replace, from the duplicates that the search of {@link #FIND_DUPLICATES} found. It holds their keys, one per line.
   * The key is the name of the moved method and the place of the start of the
   * duplicate, in the form of {@link ModPlanPullUpOptions#createPlaceKey}, such as {@code foo /src/p/B.java:12:5}. A duplicate that no
   * line names is not replaced, in a unit test too.
   */
  public static final @NotNull ModPlanOption<String> CHOSEN_DUPLICATES =
    ModPlanOption.text("chosenDuplicates", "",
                       JavaRefactoringBundle.messagePointer("refactoring.extract.method.preview.group.duplicates"));

  private ModPlanJavaPullUpOptions() {
  }

  /**
   * For example, a method gets its name and its place, and a super interface gets its entry in the reference list with no white space:
   * <pre>{@code
   * class Source { void a() {} void b() {} }                   // b: "b /src/Source.java:1:33"
   * abstract class Source implements Comparable<String> {}     // the super interface: "Comparable<String> /src/Source.java:1:34"
   * record Source(String s) {}                                 // the accessor s(): "s /src/Source.java:1:22"
   * }</pre>
   *
   * @return the key of the member of {@code info}, see {@link ModPlanPullUpOptions}: the key of the member itself, and for a super
   * interface of the source class the key of its entry in the reference list; null if the member has no place or is the implicit
   * field of a record
   */
  public static @Nullable String createMemberInfoKey(@NotNull MemberInfo info) {
    PsiMember member = info.getMember();
    PsiReferenceList referenceList = info.getSourceReferenceList();
    PsiElement element = member instanceof PsiClass aClass && info.getOverrides() != null && referenceList != null
                         ? findReferenceToClass(referenceList, aClass)
                         : member;
    // The implicit field of a record cannot go to an interface, the only kind of base of a record. PullUpDialog disables it too.
    if (element instanceof LightRecordField) return null;
    return element == null ? null : ModPlanPullUpOptions.createMemberKey(element);
  }

  /**
   * @return the entry of {@code referenceList} that names {@code aClass}. The Java list gives its entries as Java references. The list of
   * another language, such as the Groovy one, gives none, so the search goes through the children that have a reference.
   */
  private static @Nullable PsiElement findReferenceToClass(@NotNull PsiReferenceList referenceList, @NotNull PsiClass aClass) {
    PsiElement javaReference = RefactoringUtil.findReferenceToClass(referenceList, aClass);
    if (javaReference != null) return javaReference;
    for (PsiElement child : referenceList.getChildren()) {
      PsiReference reference = child.getReference();
      if (reference != null && reference.isReferenceTo(aClass)) return child;
    }
    return null;
  }

  /** @return the value of {@link ModPlanPullUpOptions#TARGET_CLASS} for {@code targetClass}: its qualified name, else its key */
  public static @Nullable String createTargetValue(@NotNull PsiClass targetClass) {
    String qualifiedName = targetClass.getQualifiedName();
    return qualifiedName != null ? qualifiedName : ModPlanPullUpOptions.createMemberKey(targetClass);
  }

  /**
   * @param answers the option values to add the answers to
   * @param infos   the members to pull up, with {@link MemberInfo#isToAbstract} for the ones to make abstract
   * @return {@code answers} with the target class, the members, the abstract members and the Javadoc choice; null if the target class
   * or a member has no key
   */
  public static @Nullable ModPlanOptionValues createAnswers(@NotNull ModPlanOptionValues answers,
                                                            @NotNull PsiClass targetClass,
                                                            @NotNull Collection<MemberInfo> infos,
                                                            @NotNull DocCommentChoice docCommentChoice) {
    String target = createTargetValue(targetClass);
    if (target == null) return null;
    List<String> members = new ArrayList<>();
    List<String> abstractMembers = new ArrayList<>();
    for (MemberInfo info : infos) {
      String key = createMemberInfoKey(info);
      if (key == null) return null;
      members.add(key);
      if (info.isToAbstract()) abstractMembers.add(key);
    }
    return answers
      .with(ModPlanPullUpOptions.TARGET_CLASS, target)
      .with(ModPlanPullUpOptions.MEMBERS, String.join("\n", members))
      .with(ModPlanPullUpOptions.ABSTRACT_MEMBERS, String.join("\n", abstractMembers))
      .with(DOC_COMMENT_POLICY, docCommentChoice);
  }
}
