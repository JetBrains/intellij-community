// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.rename;

import com.intellij.lang.java.JavaLanguage;
import com.intellij.model.SymbolPointer;
import com.intellij.openapi.util.io.FileUtilRt;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.JavaResolveResult;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementFactory;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiImportStatementBase;
import com.intellij.psi.PsiImportStaticReferenceElement;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiLabeledStatement;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiMethodReferenceExpression;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiReference;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.PsiReferenceParameterList;
import com.intellij.psi.impl.light.LightRecordMethod;
import com.intellij.psi.impl.source.PsiJavaCodeReferenceElementImpl;
import com.intellij.psi.impl.source.PsiJavaCodeReferenceElementImpl.ChangedClassForm;
import com.intellij.psi.impl.source.resolve.ChangedClassView;
import com.intellij.psi.impl.source.resolve.ResolveAfterChangeUtil;
import com.intellij.psi.impl.source.tree.CompositeElement;
import com.intellij.psi.impl.source.tree.TreeElement;
import com.intellij.psi.util.InheritanceUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.refactoring.ModPlanOptimizeImportsListener;
import com.intellij.refactoring.modplan.ModPlanAnalysisResult;
import com.intellij.refactoring.modplan.ModPlanConflicts;
import com.intellij.refactoring.modplan.ModPlanEdit;
import com.intellij.refactoring.modplan.rename.ModPlanBridgeRenameProvider;
import com.intellij.refactoring.modplan.rename.ModPlanRenameEditsUtil;
import com.intellij.refactoring.modplan.rename.ModPlanWritableUsageInfo;
import com.intellij.refactoring.util.NonCodeUsageInfo;
import com.intellij.usageView.UsageInfo;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The rename of Java classes, methods, variables and labels on the ModPlan engine. It finds what is renamed and the usages through the
 * legacy processors, and decides before the write what their {@code renameElement} decides after it, as the copy of a file sees the
 * other files under the old names: the form of a reference to a renamed class, the qualifier of a reference that another member takes,
 * the imports left unused, the {@code @Override} of a method that overrides nothing.
 * <p>
 * For example, the call {@code run()} of the inner class would mean the method {@code Inner.execute} after the rename of {@code A.run}.
 * The write qualifies it with the class that inherits the renamed method, see {@code hiddenAfterRenameEdit}:
 * <pre>{@code
 * class A { public void run() {} }
 * class Outer extends A { class Inner { void execute() {} void f() { run(); } } }
 * // rename A.run to execute
 * class A { public void execute() {} }
 * class Outer extends A { class Inner { void execute() {} void f() { Outer.this.execute(); } } }
 * }</pre>
 * <p>
 * Each subclass is the provider of one legacy processor. A Java element belongs to the provider of the processor that
 * {@code RenamePsiElementProcessor.forElement} gives. An element that the legacy rename gives to a processor of another plugin, such as
 * a field of a JavaFX controller, has no owner here.
 */
@ApiStatus.Internal
public abstract class ModPlanJavaRenameProvider extends ModPlanBridgeRenameProvider {
  protected ModPlanJavaRenameProvider(@NotNull RenamePsiElementProcessor processor) {
    super(processor);
  }

  /**
   * The legacy rename gives {@code subject}, a Java element, to the processor of this provider, not to a subclass of it. Each nested
   * provider has its own processor, so the answer is yes for at most one of them.
   * <p>
   * For example, the field {@code Counter.hits}: {@code RenamePsiElementProcessor.forElement} gives {@code RenameJavaVariableProcessor},
   * which takes any {@code PsiVariable}. So {@code ModPlanJavaVariableRenameProvider} owns it, and the providers of the classes and of
   * the methods answer no.
   */
  @Override
  public boolean isOwner(@NotNull SymbolPointer subject) {
    PsiElement element = subject.element();
    return element != null && element.getLanguage().is(JavaLanguage.INSTANCE) && ModPlanRenameEditsUtil.isGivenToProcessor(element, getProcessor());
  }

  /**
   * Gives each reference that the write leaves in another form than the new name the usage of that form, see {@link #createReferenceUsageOf}.
   * The other usages pass as they are, in their places. The references of an import go last.
   * <p>
   * For example, {@code p.Old} is renamed to {@code New}, and the file of the usages has a member class {@code New}. The write
   * qualifies the references {@code Old o} and {@code new Old()}, so both become a {@link JavaReferenceUsage.ClassReferenceUsage}:
   * <pre>{@code
   * package q;
   * import p.Old;                                          // the reference in the import is the last usage of the result
   * class User { static class New {} Old o = new Old(); }   // after: p.New o = new p.New()
   * }</pre>
   *
   * @param usages the usages that the user kept
   * @param renamed every element that the run renames, also the ones that a renamer added after the search
   * @return {@code usages} in which a reference that the write leaves in another form than the new name is a {@link JavaReferenceUsage}
   */
  private static @NotNull List<UsageInfo> replaceReferencesWithJavaReferenceUsages(@NotNull PsiElement element,
                                                                                   @NotNull String newName,
                                                                                   @NotNull List<UsageInfo> usages,
                                                                                   @NotNull Map<PsiElement, String> renamed) {
    // Only a reference can change its form. The other usages pass as they are: a non-code usage, a collision, a usage with its own edit.
    //   Old o, new Old()             -> references
    //   the word Old in a comment    -> passes, a non-code usage
    Set<UsageInfo> references = Collections.newSetFromMap(new IdentityHashMap<>());
    references.addAll(filterReferences(usages, renamed));
    // The imports that CollidingClassImportUsageInfo deletes: the form of a class reference is decided as if they were gone.
    //   pack1.MyList renamed to List, import java.util.List;  -> deletedImports is [import java.util.List;]
    List<PsiImportStatementBase> deletedImports = new ArrayList<>();
    for (UsageInfo usage : usages) {
      if (usage instanceof CollidingClassImportUsageInfo info) deletedImports.add(info.getImportStatement());
    }
    List<UsageInfo> result = new ArrayList<>();
    List<UsageInfo> importReferences = new ArrayList<>();
    for (UsageInfo usage : usages) {
      if (!references.contains(usage)) {
        result.add(usage);
        continue;
      }
      // The references of an import go after the others: handleElementRename of a call decides by the import it comes through.
      //   import static p.A.m;  m(1);  -> the usage of m(1) comes before the usage of the import
      boolean inImport = PsiTreeUtil.getParentOfType(usage.getElement(), PsiImportStatementBase.class, false) != null;
      if (inImport) {
        importReferences.add(createReferenceUsageOf(element, newName, usage, renamed, deletedImports));
      }
      else {
        result.add(createReferenceUsageOf(element, newName, usage, renamed, deletedImports));
      }
    }
    result.addAll(importReferences);
    return result;
  }

  /**
   * The usage of the reference of {@code usage} in the form that the write gives it, see {@link JavaReferenceUsage}; {@code usage} itself
   * if the reference only gets the new name. The first case that fits:
   * <ol>
   *   <li>a usage with no reference, or a collision that has an edit of its own: {@code usage} itself;</li>
   *   <li>a static import of a method that has other members under its name:
   *   {@link JavaReferenceUsage.SeveralMembersStaticImportUsage};</li>
   *   <li>a reference to the renamed class that does not keep its form: {@link JavaReferenceUsage.ClassReferenceUsage};</li>
   *   <li>an unqualified reference to the renamed field or method that another member takes under the new name:
   *   {@link JavaReferenceUsage.HiddenMemberUsage};</li>
   *   <li>else {@code usage} itself.</li>
   * </ol>
   * <pre>{@code
   * // 2. rename p.A.m(int) to n, and m(String) keeps its name
   * import static p.A.m;               // SeveralMembersStaticImportUsage: the import stays
   * // 3. rename p.Old to New, and the class User has a member class New
   * Old o;                             // ClassReferenceUsage: written p.New o
   * // 4. rename Outer.count to total, and the class Inner has a field total
   * int twice() { return count * 2; }  // HiddenMemberUsage: written Outer.this.total * 2
   * }</pre>
   *
   * @param deletedImports the imports that the edits of {@link CollidingClassImportUsageInfo} delete
   */
  private static @NotNull UsageInfo createReferenceUsageOf(@NotNull PsiElement element,
                                                           @NotNull String newName,
                                                           @NotNull UsageInfo usage,
                                                           @NotNull Map<PsiElement, String> renamed,
                                                           @NotNull List<PsiImportStatementBase> deletedImports) {
    PsiReference reference = usage.getReference();
    // 1. No reference, or a collision: its own edit writes it, so it needs no form.
    //   LocalHidesFieldUsageInfo  -> as it is
    if (reference == null || usage instanceof ResolvableCollisionUsageInfo) return usage;
    // 2. A static import of a method that has other members under its name: the import keeps its name if one of them keeps it.
    //   import static p.A.m;, rename m(int) to n while m(String) keeps its name  -> SeveralMembersStaticImportUsage
    if (element instanceof PsiMethod && reference instanceof PsiImportStaticReferenceElement importReference &&
        isImportOfOtherMembers(importReference, newName, renamed)) {
      return new JavaReferenceUsage.SeveralMembersStaticImportUsage(importReference, element);
    }
    if (reference.getElement() != usage.getElement()) return usage;
    // 3. A reference to the renamed class: the form after the rename is decided here, and the write decides it again in the copy.
    //   rename p.Old to New, User has a member class New  -> Old o is a ClassReferenceUsage, written p.New o
    if (element instanceof PsiClass aClass && usage.getElement() instanceof PsiJavaCodeReferenceElement classReference) {
      ChangedClassForm form =
        PsiJavaCodeReferenceElementImpl.formAfterChange(classReference, new ChangedClassView(aClass, newName, deletedImports, null));
      if (form != ChangedClassForm.KEPT) {
        return new JavaReferenceUsage.ClassReferenceUsage(reference, aClass, form);
      }
    }
    // 4. An unqualified reference that another member takes under the new name: the edit that qualifies it is made here.
    //   rename Outer.count to total, Inner has a field total  -> count * 2 is a HiddenMemberUsage, written Outer.this.total * 2
    if (usage.getElement() instanceof PsiReferenceExpression expression &&
        hiddenAfterRenameEdit(element, newName, expression, renamed) instanceof ModPlanEdit edit) {
      return new JavaReferenceUsage.HiddenMemberUsage(reference, element, edit);
    }
    return usage;
  }

  /**
   * The edits of the rename of {@code element} and of its {@code usages}, as {@code renameElement} of the processor writes them. The
   * collisions are written after the rename, as there: an inserted Java reference binds to what its name means in the copy at that moment.
   * Only the edits of {@link CollidingClassImportUsageInfo} come first, as {@code renameElement} deletes these imports first: the bind of a
   * reference sees the copy without them. A reference that the edit of a collision with a static import writes gets no other edit. The
   * imports that the optimization of the imports decides go last. Refuses the plan if a collision has no edit of its own.
   * <p>
   * The steps, as the comments of the body number them:
   * <ol>
   *   <li>a reference that needs more than the new name becomes a {@link JavaReferenceUsage};</li>
   *   <li>a collision with no edit of its own refuses the plan;</li>
   *   <li>the usages that get no edit of their own are dropped;</li>
   *   <li>the deletes of the colliding single imports;</li>
   *   <li>the references, the declaration and the usages with their own edits, written by the base class;</li>
   *   <li>for a class, the references to another class of the new name; for a method, the delete of an {@code @Override} that
   *   overrides nothing;</li>
   *   <li>the imports.</li>
   * </ol>
   * <pre>{@code
   * package pack2; import java.util.List; import pack1.*; class Usage { List list; MyList a; pack1.MyList b; }
   * // rename pack1.MyList to List
   * // 4: delete import java.util.List;
   * // 5: List list -> java.util.List list, MyList a -> List a, pack1.MyList b -> List b
   * package pack2; import pack1.*; class Usage { java.util.List list; List a; List b; }
   * }</pre>
   *
   * <p>First each reference that needs more than the new name becomes a {@link JavaReferenceUsage}, see
   * {@link #replaceReferencesWithJavaReferenceUsages}. This reads every renamed element, so the search does not do it: a renamer can add an
   * element after the search.
   *
   * <p>A collision usage that does not implement {@link ModPlanWritableUsageInfo} has no edit. The engine would write it as a plain
   * reference, but the legacy rename calls its {@code resolveCollision} after the write. So the plan is refused. Each collision usage of
   * this module has an edit, so only a collision that a processor of another plugin adds is refused.
   *
   * <p>A reference to a constructor, {@code Foo::new}, gets no edit. Its {@code handleElementRename} does nothing, and the reference to
   * the class in front of it has an edit of its own.
   * <pre>{@code
   * class Foo {}
   * Supplier<Foo> factory = Foo::new;
   * // rename Foo to Bar
   * class Bar {}
   * Supplier<Bar> factory = Bar::new;   // the edit of the class reference writes Bar, ::new stays
   * }</pre>
   */
  @Override
  protected @NotNull ModPlanAnalysisResult analyze(@NotNull PsiElement element,
                                                   @NotNull String newName,
                                                   @NotNull List<UsageInfo> usages,
                                                   @NotNull Map<PsiElement, String> renamed) {
    // 1. A reference that the write leaves in another form than the new name becomes a JavaReferenceUsage.
    //   rename p.Old to New, User has a member class New  -> Old o is a ClassReferenceUsage
    List<UsageInfo> usagesWithJavaReferences = replaceReferencesWithJavaReferenceUsages(element, newName, usages, renamed);
    // 2. A collision that has no edit of its own: the legacy rename calls its resolveCollision after the write, the engine would write
    // it as a plain reference. filterReferences leaves it, as it is no ModPlanWritableUsageInfo.
    if (ContainerUtil.exists(filterReferences(usagesWithJavaReferences, renamed), usage -> usage instanceof ResolvableCollisionUsageInfo)) {
      return new ModPlanAnalysisResult.Refused(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED);
    }
    // The elements that the edits of the collisions with a static import write, see 3a below.
    Set<PsiElement> writtenByCollisions = new HashSet<>();
    for (UsageInfo usage : usagesWithJavaReferences) {
      if (usage instanceof MemberHidesStaticImportUsageInfo info && renamed.containsKey(info.getReferencedElement())) {
        writtenByCollisions.add(usage.getElement());
      }
    }
    // 3. The usages that get no edit of their own:
    // 3a. A reference that the edit of a collision with a static import writes. One run renames p.A.foo to bar, and User has bar():
    //      import static p.A.foo;
    //      class User { void bar() {} void f() { foo(); } }
    //    The edit of the collision writes A.bar() at the call, so the call gets no edit as a usage of foo.
    // 3b. A reference to a constructor: Foo::new stays, and the edit of the class reference Foo writes Bar, see the Javadoc.
    // 3c. A reference of another language through an import alias, see ModPlanRenameAliasFilter. Groovy gives:
    //      import p.Widget as W
    //      print new W()      // rename Widget to Gadget: W stays
    List<UsageInfo> keptUsages =
      ContainerUtil.filter(usagesWithJavaReferences, usage -> usage instanceof ModPlanWritableUsageInfo ||
                                                         usage instanceof NonCodeUsageInfo ||
                                                         !writtenByCollisions.contains(usage.getElement()) &&
                                                         !(usage.getElement() instanceof PsiMethodReferenceExpression reference &&
                                                           reference.isConstructor()) &&
                                                         !(element instanceof PsiClass aClass && isAliasReference(usage, aClass)));
    List<ModPlanEdit> edits = new ArrayList<>();
    // 4. The deletes of the colliding single imports come first: the bind of a reference sees the copy without them.
    //   pack1.MyList renamed to List, import java.util.List;  -> deleted before the references are written
    for (UsageInfo usage : keptUsages) {
      if (usage instanceof CollidingClassImportUsageInfo info) edits.addAll(info.asModPlanEdits(newName, renamed));
    }
    // 5. The base class writes the references, the declaration and the usages with their own edits. The colliding imports are done above.
    //   MyList a, pack1.MyList b  -> List a, List b
    ModPlanAnalysisResult result =
      super.analyze(element, newName, ContainerUtil.filter(keptUsages, usage -> !(usage instanceof CollidingClassImportUsageInfo)), renamed);
    if (!(result instanceof ModPlanAnalysisResult.Found(List<ModPlanEdit> foundEdits, ModPlanConflicts conflicts))) return result;
    edits.addAll(foundEdits);
    // 6. A class: a reference in its scope to another class of the new name gets the qualified name of that class.
    //   rename Old to String: String s  -> java.lang.String s
    if (element instanceof PsiClass aClass) {
      edits.addAll(keepReferentEdits(aClass, newName));
    }
    // 6. A method: the @Override goes if the method overrides nothing under the new name.
    //   Bar.foo keeps its name, rename Foo.foo to bar: @Override public void foo()  -> public void bar()
    if (element instanceof PsiMethod method &&
        RenameJavaMethodProcessor.findOverrideAfterRenameToDelete(method, newName, renamed) instanceof PsiAnnotation override) {
      edits.add(ModPlanEdit.delete(override));
    }
    // 7. The imports go last: they depend on which references are qualified or shortened.
    //   rename p.Old to New, User has a member class New: import p.Old;  -> deleted, Old o is written p.New o
    edits.addAll(createImportEdits(keptUsages, renamed));
    return new ModPlanAnalysisResult.Found(edits, conflicts);
  }

  /**
   * @return whether a filter of another language says that {@code usage} comes through an import alias of that language, see
   * {@link ModPlanRenameAliasFilter}
   * <p>
   * For example, Groovy: {@code p.Widget} is renamed to {@code Gadget}. The reference {@code W} is an alias reference, so it gets no edit,
   * and only the import changes.
   * <pre>{@code
   * import p.Widget as W     // after: import p.Gadget as W
   * print new W()            // stays
   * }</pre>
   */
  private static boolean isAliasReference(@NotNull UsageInfo usage, @NotNull PsiClass aClass) {
    return ModPlanRenameAliasFilter.EP_NAME.findFirstSafe(filter -> filter.isAliasReference(usage, aClass)) != null;
  }

  /**
   * The qualifier is the class of a static member, and for another member {@code this} or {@code Outer.this}, as
   * {@code RenameJavaMemberProcessor.qualifyMember} makes it in the legacy rename.
   * <pre>{@code
   * // rename A.run to execute: Outer extends A, and the inner class has its own execute()
   * run();                // -> Outer.this.execute();
   * // rename p.A.foo to bar: import static p.A.foo;, and the class User has a method bar()
   * foo();                // -> A.bar();
   * }</pre>
   *
   * @return the edit that qualifies {@code occurrence}, a reference to a member of {@code containingClass}, and gives it {@code newName}
   */
  static @NotNull ModPlanEdit qualifyMemberEdit(@NotNull PsiElement occurrence,
                                                @NotNull String newName,
                                                @NotNull PsiClass containingClass,
                                                boolean isStatic) {
    return ModPlanEdit.update(occurrence, copy -> RenameJavaMemberProcessor.qualifyMember(copy, newName, containingClass, isStatic));
  }

  /**
   * The edit that writes {@code name} instead of the name of {@code reference}, with its type arguments and annotations.
   * <pre>{@code
   * // rename Old to String: the file of the renamed class, shorten is true
   * String s;                   // -> java.lang.String s;
   * // rename pack1.MyList to List: another file, shorten is false
   * import java.util.List;
   * List list;                  // -> java.util.List list;
   * }</pre>
   *
   * @param shorten whether the written name may become shorter, as an inserted reference does where its short name means the class; right
   *                in the file of the renamed class only, whose copy has the rename
   */
  static @NotNull ModPlanEdit createNameEdit(@NotNull PsiJavaCodeReferenceElement reference, @NotNull String name, boolean shorten) {
    return ModPlanEdit.update(reference, copy -> {
      List<PsiAnnotation> annotations = PsiTreeUtil.getChildrenOfTypeAsList(copy, PsiAnnotation.class);
      String annotatedName = annotations.isEmpty() ? name : StringUtil.getQualifiedName(
        StringUtil.getPackageName(name), StringUtil.join(annotations, PsiElement::getText, " ") + " " + StringUtil.getShortName(name));
      PsiReferenceParameterList parameters = copy.getParameterList();
      String text = annotatedName + (parameters == null ? "" : parameters.getText());
      PsiElementFactory factory = JavaPsiFacade.getElementFactory(copy.getProject());
      PsiElement replacement = copy instanceof PsiReferenceExpression ? factory.createExpressionFromText(text, copy)
                                                                      : factory.createReferenceFromText(text, copy);
      if (shorten) {
        copy.replace(replacement);
      }
      else {
        // As PsiJavaCodeReferenceElementImpl.bindToClass writes the qualified name: replace() would shorten it by what it resolves to in
        // this copy, which does not see the class renamed in another file.
        ((CompositeElement)copy.getNode().getTreeParent()).replaceChildInternal(copy.getNode(), (TreeElement)replacement.getNode());
      }
    });
  }

  /**
   * What {@code ChangeContextUtil} keeps in {@code renameElement}: a reference in the scope of the renamed class to another class of the
   * new name gets the qualified name of that class. Without it, the reference would mean the renamed class after the rename, and the code
   * would change its meaning. The scope is the file of a top-level class, or the top-level class of a nested one.
   * <pre>{@code
   * import java.io.*;
   * class Loader { Reader reader; }
   * // rename Loader to Reader
   * class Reader { java.io.Reader reader; }
   * }</pre>
   */
  private static @NotNull List<ModPlanEdit> keepReferentEdits(@NotNull PsiClass aClass, @NotNull String newName) {
    // The scope is the file of a top-level class, or the top-level class of a nested one, as in the Javadoc.
    PsiElement scope = aClass.getContainingClass() != null ? PsiTreeUtil.getTopmostParentOfType(aClass, PsiClass.class)
                                                           : aClass.getContainingFile();
    List<ModPlanEdit> result = new ArrayList<>();
    if (scope == null) return result;
    for (PsiJavaCodeReferenceElement reference : PsiTreeUtil.findChildrenOfType(scope, PsiJavaCodeReferenceElement.class)) {
      // An unqualified reference of the new name that resolves to another class would mean the renamed class after the rename.
      //   rename Old to String: String s, String.valueOf(1)  -> java.lang.String s, java.lang.String.valueOf(1)
      if (!reference.isQualified() && newName.equals(reference.getReferenceName()) && reference.resolve() instanceof PsiClass referenced &&
          referenced != aClass && referenced.getQualifiedName() != null) {
        result.add(createNameEdit(reference, referenced.getQualifiedName(), true));
      }
    }
    return result;
  }

  /**
   * What {@code fixNameCollisionsWithInnerClassMethod} and {@code fixPossibleNameCollisionsForFieldRenaming} find after the write: an
   * occurrence that another member takes under the new name gets the qualifier of the renamed member.
   *
   * <p>A method: an inner class has a method of the new name, and an outer class inherits the renamed method. The occurrence gets the
   * outer class as the qualifier.
   * <pre>{@code
   * class RenameCollisions {
   *   public void method() {}
   *   class InnerClass {
   *     public void innerMethod() {}
   *     void m() { method(); }
   *   }
   * }
   * // rename RenameCollisions.method to innerMethod
   * class RenameCollisions {
   *   public void innerMethod() {}
   *   class InnerClass {
   *     public void innerMethod() {}
   *     void m() { RenameCollisions.this.innerMethod(); }
   *   }
   * }
   * }</pre>
   *
   * <p>A field: a local variable or another field has the new name, so the occurrence would refer to it. It gets the class of the field as
   * the qualifier.
   * <pre>{@code
   * class RenameCollisions {
   *   private int myField = 7;
   *   private class InnerClass {
   *     void m() { int localVar3 = 0; int sum = localVar3 + myField; }
   *   }
   * }
   * // rename myField to localVar3
   * class RenameCollisions {
   *   private int localVar3 = 7;
   *   private class InnerClass {
   *     void m() { int localVar3 = 0; int sum = localVar3 + RenameCollisions.this.localVar3; }
   *   }
   * }
   * }</pre>
   *
   * <p>The result is null, as the occurrence keeps its form, if it has a qualifier, if nothing else takes the new name at the place, or
   * if the renamed element is not a member. Here {@code InnerClass} has no member of the new name:
   * <pre>{@code
   * class RenameCollisions {
   *   public static final int STATIC_FIELD = 5;
   *   private class InnerClass {
   *     public static final int INNER_STATIC_FIELD = 13;
   *     void m() { int var1 = INNER_STATIC_FIELD + STATIC_FIELD; }
   *   }
   * }
   * // rename RenameCollisions.STATIC_FIELD to SI_STATIC_FIELD
   * class RenameCollisions {
   *   public static final int SI_STATIC_FIELD = 5;
   *   private class InnerClass {
   *     public static final int INNER_STATIC_FIELD = 13;
   *     void m() { int var1 = INNER_STATIC_FIELD + SI_STATIC_FIELD; }
   *   }
   * }
   * }</pre>
   *
   * @return null if the occurrence keeps its form
   */
  private static @Nullable ModPlanEdit hiddenAfterRenameEdit(@NotNull PsiElement element,
                                                            @NotNull String newName,
                                                            @NotNull PsiReferenceExpression occurrence,
                                                            @NotNull Map<PsiElement, String> renamed) {
    // A qualified occurrence keeps its form. So does the occurrence of a renamed element that is no member, such as a local variable.
    //   this.count  -> null
    if (occurrence.getQualifierExpression() != null || !(element instanceof PsiMember member)) return null;
    boolean isStatic = member.hasModifierProperty(PsiModifier.STATIC);
    if (element instanceof PsiMethod) {
      List<PsiMethod> renamedMethods =
        ContainerUtil.filter(ContainerUtil.filterIsInstance(renamed.keySet(), PsiMethod.class), method -> method.getContainingClass() != null);
      // The nearest class around the occurrence that has a method of the new name or inherits a renamed method.
      //   rename A.run to execute, Outer extends A, Inner has execute()  -> for run() in Inner: Inner
      PsiClass methodClass = ResolveAfterChangeUtil.findMethodClass(renamedMethods, newName, occurrence);
      // No such class, or that class inherits the renamed method itself: the call keeps its form.
      //   no class around has execute() or inherits run()  -> null
      if (methodClass == null || isRenamedInheritor(methodClass, renamedMethods)) return null;
      // That class has a method of the new name of its own: the nearest class around it that inherits the renamed method is named.
      //   Inner has execute(), Outer extends A  -> Outer.this.execute()
      for (PsiClass outer = PsiTreeUtil.getParentOfType(methodClass, PsiClass.class); outer != null;
           outer = PsiTreeUtil.getParentOfType(outer, PsiClass.class)) {
        if (isRenamedInheritor(outer, renamedMethods)) {
          return qualifyMemberEdit(occurrence, newName, outer, isStatic);
        }
      }
      return null;
    }
    // Another member, such as a class, keeps the form here: a reference to a class is changed in another way, see ClassReferenceUsage.
    if (!(element instanceof PsiField field) || !(field.getContainingClass() instanceof PsiClass fieldClass)) return null;
    // What the new name means at the occurrence, see ResolveAfterChangeUtil.resolveField.
    //   CHANGED, NONE     -> null: the occurrence still means the renamed field, or nothing else has the name
    //   OTHER, AMBIGUOUS  -> qualified with the class of the field: rename Outer.count to total, Inner has total  -> Outer.this.total
    return switch (ResolveAfterChangeUtil.resolveField(field, newName, occurrence).kind()) {
      case CHANGED, NONE -> null;
      case OTHER, AMBIGUOUS -> qualifyMemberEdit(occurrence, newName, fieldClass, isStatic);
    };
  }

  /**
   * @return whether {@code aClass} is the class of a renamed method or inherits it
   * <p>
   * For example, {@code A.run} is renamed, and {@code Outer extends A} has the inner class {@code Inner}: the result is true for
   * {@code Outer}, and false for {@code Inner}, which does not inherit {@code run}.
   */
  private static boolean isRenamedInheritor(@NotNull PsiClass aClass, @NotNull List<PsiMethod> renamedMethods) {
    return ContainerUtil.exists(renamedMethods, method -> InheritanceUtil.isInheritorOrSelf(aClass, method.getContainingClass(), true));
  }

  /**
   * As the legacy rename of a method: a static import of several members keeps the name of the ones that keep it.
   * <pre>{@code
   * import static p.A.m;      // m(int) and m(String)
   * // rename m(int) to n, m(String) keeps its name                                   -> true, the import keeps its name
   * // the renamer of the overloads renames m(String) to n too, as m(int) is renamed  -> false, the import gets n
   * }</pre>
   */
  private static boolean isImportOfOtherMembers(@NotNull PsiImportStaticReferenceElement reference,
                                                @NotNull String newName,
                                                @NotNull Map<PsiElement, String> renamed) {
    // All the members that the import names: the overloads of one name.
    //   import static p.A.m;  -> [m(int), m(String)]
    JavaResolveResult[] results = reference.multiResolve(false);
    // More than one member, and one of them is not renamed to the new name: the import keeps its name.
    return results.length > 1 && ContainerUtil.exists(results, result -> !newName.equals(renamed.get(result.getElement())));
  }

  /**
   * The edits of the imports that the optimization of the imports after the write decides, as the copy does not see the renamed elements
   * of the other files. An import on demand that a short reference comes through is kept, see
   * {@link ModPlanOptimizeImportsListener#keepImportEdit}. A single import of a renamed element is deleted in a file where every
   * reference to it is qualified now: by its form, see {@link JavaReferenceUsage#isQualified}, or by a collision with a static import.
   * The examples rename {@code p.Old} to {@code New}.
   * <p>
   * The copy does not see {@code p.New}, so the optimization would delete the import on demand. The edit keeps it.
   * <pre>{@code
   * package q; import p.*; class Use { Old o; }
   * // after the rename
   * package q; import p.*; class Use { New o; }
   * }</pre>
   * The member class {@code New} takes the short name, so the reference gets the qualified name, and the single import is unused.
   * <pre>{@code
   * package q; import p.Old; class Use { class New {} Old o; }
   * // after the rename
   * package q; class Use { class New {} p.New o; }
   * }</pre>
   * The user excluded the single import from the rename, so it keeps the old name. The short reference gets the new name, and an import of
   * it is added.
   * <pre>{@code
   * package q; import p.Old; class Use { Old o; }
   * // after the rename
   * package q; import p.Old; import p.New; class Use { New o; }
   * }</pre>
   *
   * @return the edits that keep an import, then the deletes
   */
  private static @NotNull List<ModPlanEdit> createImportEdits(@NotNull List<UsageInfo> usages, @NotNull Map<PsiElement, String> renamed) {
    // 1. The files where the write qualifies a reference, and the files where a reference is or becomes short.
    //   rename p.Old to New, User has a member class New  -> Old o is written p.New o: User.java is in qualifiedIn
    //   import p.Old;, rename p.Old to New                -> p.Old a is written New a: User.java is in shortIn
    Set<PsiFile> qualifiedIn = new HashSet<>();
    Set<PsiFile> shortIn = new HashSet<>();
    for (UsageInfo usage : usages) {
      if (usage instanceof JavaReferenceUsage referenceUsage && referenceUsage.isQualified() ||
          usage instanceof MemberHidesStaticImportUsageInfo info && renamed.containsKey(info.getReferencedElement())) {
        qualifiedIn.add(usage.getFile());
      }
      else if (usage instanceof JavaReferenceUsage.ClassReferenceUsage classUsage && classUsage.isShortened()) {
        shortIn.add(usage.getFile());
      }
    }
    // 2. The kept references sort the imports: a single import of a renamed element that the user did not exclude is a candidate to
    // delete; the import that a short reference comes through is kept, or gets an import of the new name next to it.
    //   import p.Old;                     -> singleImports
    //   import p.*;  Old o;               -> keptImports, the import on demand stays
    //   import p.Old; (excluded)  Old o;  -> singleImportsOfShortReferences
    Map<PsiImportStatementBase, PsiFile> singleImports = new LinkedHashMap<>();
    Map<PsiImportStatementBase, ModPlanEdit> keptImports = new LinkedHashMap<>();
    Map<PsiImportStatementBase, String> singleImportsOfShortReferences = new LinkedHashMap<>();
    for (UsageInfo usage : filterReferences(usages, renamed)) {
      if (usage.isNonCodeUsage || !(usage.getElement() instanceof PsiJavaCodeReferenceElement reference)) continue;
      if (reference.getParent() instanceof PsiImportStatementBase statement && !statement.isOnDemand()) {
        singleImports.put(statement, usage.getFile());
      }
      else if (!reference.isQualified()) {
        shortIn.add(usage.getFile());
        JavaResolveResult resolveResult = reference.advancedResolve(false);
        if (!(resolveResult.getCurrentFileResolveScope() instanceof PsiImportStatementBase statement)) continue;
        if (statement.isOnDemand()) {
          keptImports.computeIfAbsent(statement, ModPlanOptimizeImportsListener::keepImportEdit);
        }
        else if (resolveResult.getElement() instanceof PsiClass aClass && renamed.get(aClass) instanceof String newName) {
          singleImportsOfShortReferences.put(statement, PsiUtilCore.getQualifiedNameAfterRename(aClass.getQualifiedName(), newName));
        }
      }
    }
    List<ModPlanEdit> result = new ArrayList<>(keptImports.values());
    // As bindToElement in the legacy rename: a short reference whose single import keeps the old name gets an import of the new name.
    //   import p.Old; (excluded)  Old o;  -> import p.Old; import p.New;  New o;
    singleImportsOfShortReferences.forEach((statement, qualifiedName) -> {
      if (singleImports.containsKey(statement) || !(statement.getContainingFile() instanceof PsiJavaFile file)) return;
      result.add(ModPlanOptimizeImportsListener.keepImportEdit(statement));
      result.add(JavaReferenceUsage.createSingleImportEdit(file, qualifiedName));
    });
    // A single import is deleted in a file where every reference to it is qualified now.
    //   import p.Old;  Old o is written p.New o                   -> deleted
    //   import p.Old;  p.Old a is written New a, Old b is p.New b  -> stays, a short reference is left: import p.New;
    singleImports.forEach((statement, file) -> {
      if (qualifiedIn.contains(file) && !shortIn.contains(file)) result.add(ModPlanEdit.delete(statement));
    });
    return result;
  }

  /**
   * The edits of the declaration. The first case that fits:
   * <ol>
   *   <li>the implicit accessor of a record component: none, see {@code ModPlanJavaMethodRenameProvider#prepareRenaming};</li>
   *   <li>an element that is no class, or a class with no name identifier: the edit of its name;</li>
   *   <li>a class: the new name, with its constructors;</li>
   *   <li>the file of the class, if it has the name of the class: the file is renamed too, as the copy cannot rename the file.</li>
   * </ol>
   * <pre>{@code
   * // p/Old.java, rename p.Old to New
   * public class Old { public Old() {} }      // -> New.java: public class New { public New() {} }
   * // gauge.java, rename gauge to Gauge
   * public class gauge {}                     // -> Gauge.java
   * // Old.java, rename Helper to Util
   * public class Old {} class Helper {}       // -> class Util {}, the file keeps its name
   * }</pre>
   */
  @Override
  protected @NotNull List<ModPlanEdit> createDeclarationEdits(@NotNull PsiElement element, @NotNull String newName) {
    // 1. The implicit accessor of a record component has no text. The rename of the accessor renames its component, which has the text.
    if (element instanceof LightRecordMethod) return List.of();
    // 2. Not a class: the edit of its name.
    //   the field hits renamed to count  -> hits becomes count
    if (!(element instanceof PsiClass aClass) || aClass.getNameIdentifier() == null) {
      return List.of(ModPlanRenameEditsUtil.createDeclarationEdit(element, newName));
    }
    String oldName = aClass.getName();
    List<ModPlanEdit> result = new ArrayList<>();
    // 3. The class: setName renames the constructors with it.
    //   rename p.Old to New: public class Old { public Old() {} }  -> public class New { public New() {} }
    result.add(ModPlanEdit.update(aClass, copy -> copy.setName(newName)));
    // 4. The file of the class: a top-level class that has the name of its file renames the file.
    //   Old.java with class Old  -> New.java
    //   Old.java with class Helper (not the name of the file)  -> the file keeps its name
    if (aClass.getParent() instanceof PsiFile file && FileUtilRt.getNameWithoutExtension(file.getName()).equals(oldName)) {
      String extension = FileUtilRt.getExtension(file.getName());
      result.add(ModPlanRenameEditsUtil.createDeclarationEdit(file, extension.isEmpty() ? newName : newName + "." + extension));
    }
    return result;
  }

  /**
   * The rename of a label, which the default processor renames: the label and its {@code break} and {@code continue}.
   * <pre>{@code
   * outer: for (int i = 0; i < 10; i++) { if (i == 5) continue outer; break outer; }
   * // rename the label outer to loop
   * loop: for (int i = 0; i < 10; i++) { if (i == 5) continue loop; break loop; }
   * }</pre>
   */
  @ApiStatus.Internal
  public static final class ModPlanJavaLabelRenameProvider extends ModPlanJavaRenameProvider {
    public ModPlanJavaLabelRenameProvider() {
      super(RenamePsiElementProcessor.DEFAULT);
    }

    @Override
    public boolean isOwner(@NotNull SymbolPointer subject) {
      return subject.element() instanceof PsiLabeledStatement && super.isOwner(subject);
    }
  }
}
