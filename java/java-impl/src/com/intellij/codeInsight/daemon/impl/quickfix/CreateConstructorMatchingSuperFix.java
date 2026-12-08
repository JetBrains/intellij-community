// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl.quickfix;

import com.intellij.codeInsight.daemon.QuickFixBundle;
import com.intellij.codeInsight.generation.ConstructorBodyGenerator;
import com.intellij.codeInsight.generation.GenerateMembersUtil;
import com.intellij.codeInsight.generation.OverrideImplementUtil;
import com.intellij.codeInsight.generation.PsiGenerationInfo;
import com.intellij.codeInsight.generation.PsiMethodMember;
import com.intellij.codeInsight.intention.impl.BaseIntentionAction;
import com.intellij.codeInspection.options.OptMultiSelector;
import com.intellij.codeInspection.options.OptPane;
import com.intellij.codeInspection.options.OptionContainer;
import com.intellij.codeInspection.options.PropertiesComponentOptionControllerProvider;
import com.intellij.ide.IdeBundle;
import com.intellij.ide.util.MemberChooser;
import com.intellij.lang.jvm.JvmModifier;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.Presentation;
import com.intellij.modcommand.PsiBasedModCommandAction;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.undo.UndoUtil;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.psi.JVMElementFactories;
import com.intellij.psi.JVMElementFactory;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.psi.codeStyle.JavaCodeStyleManager;
import com.intellij.psi.javadoc.PsiDocComment;
import com.intellij.psi.util.PsiUtil;
import com.intellij.psi.util.TypeConversionUtil;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;


/**
 * Creates a constructor for each chosen constructor of the super class, with the same parameters, which calls it.
 * When the super class has more than one constructor, a form asks for the constructors and the "Copy JavaDoc" option,
 * as {@link MemberChooser} did; otherwise, the fix creates the constructor at once and copies its Javadoc.
 * The fix also serves Groovy, so the constructors come from the factory of the language of the class.
 */
public class CreateConstructorMatchingSuperFix extends PsiBasedModCommandAction<PsiClass> {
  private static final Logger LOG = Logger.getInstance(CreateConstructorMatchingSuperFix.class);
  private static final String COPY_JAVADOC_OPTION = PropertiesComponentOptionControllerProvider.applicationBindId(MemberChooser.PROP_COPYJAVADOC);

  public CreateConstructorMatchingSuperFix(@NotNull PsiClass aClass) {
    super(aClass);
  }

  @Override
  public @NotNull String getFamilyName() {
    return QuickFixBundle.message("create.constructor.matching.super");
  }

  @Override
  protected @Nullable Presentation getPresentation(@NotNull ActionContext context, @NotNull PsiClass aClass) {
    if (!BaseIntentionAction.canModify(aClass)) return null;
    PsiClass base = aClass.getSuperClass();
    if (base == null) return null;
    PsiSubstitutor substitutor = TypeConversionUtil.getSuperClassSubstitutor(base, aClass, PsiSubstitutor.EMPTY);
    for (PsiMethod baseConstructor: base.getConstructors()) {
      if (PsiUtil.isAccessible(baseConstructor, aClass, null)) {
        PsiMethod derived = GenerateMembersUtil.substituteGenericMethod(baseConstructor, substitutor, aClass);
        String className = aClass.getName();
        LOG.assertTrue(className != null);
        derived.setName(className);
        if (aClass.findMethodBySignature(derived, false) == null) {
          return Presentation.of(getFamilyName());
        }
      }
    }
    return null;
  }

  @Override
  protected @NotNull ModCommand perform(@NotNull ActionContext context, @NotNull PsiClass aClass) {
    List<PsiMethodMember> constructors = List.of(calculateConstructors(aClass));
    if (constructors.size() == 1) return insert(aClass, constructors, true);
    return ModCommand.editOptions(
      aClass, QuickFixBundle.message("super.class.constructors.chooser.title"),
      () -> new ConstructorOptions(constructors, PropertiesComponentOptionControllerProvider.getBoolean(aClass, COPY_JAVADOC_OPTION)),
      true,
      (cls, options) -> insert(cls, ContainerUtil.filter(constructors, options.constructors::contains), options.copyJavadoc)
        .andThen(PropertiesComponentOptionControllerProvider.setValue(cls, COPY_JAVADOC_OPTION, options.copyJavadoc)));
  }

  private static @NotNull ModCommand insert(@NotNull PsiClass aClass, @NotNull List<PsiMethodMember> constructors, boolean copyJavadoc) {
    return ModCommand.psiUpdate(aClass, (cls, updater) -> {
      PsiMethod last = insertConstructor(cls.getProject(), cls, copyJavadoc, constructors.toArray(PsiMethodMember[]::new));
      if (last != null) {
        updater.moveCaretTo(last);
      }
    });
  }

  private static PsiMethodMember @NotNull[] calculateConstructors(PsiClass aClass) {
    PsiClass baseClass = aClass.getSuperClass();
    LOG.assertTrue(baseClass != null);
    PsiSubstitutor substitutor = TypeConversionUtil.getSuperClassSubstitutor(baseClass, aClass, PsiSubstitutor.EMPTY);
    List<PsiMethodMember> baseConstructors = new ArrayList<>();
    PsiMethod[] baseConstrs = baseClass.getConstructors();
    for (PsiMethod baseConstr : baseConstrs) {
      if (PsiUtil.isAccessible(baseConstr, aClass, aClass)) baseConstructors.add(new PsiMethodMember(baseConstr, substitutor));
    }

    PsiMethodMember[] constructors = baseConstructors.toArray(new PsiMethodMember[0]);
    if (constructors.length == 0) {
      constructors = new PsiMethodMember[baseConstrs.length];
      for (int i = 0; i < baseConstrs.length; i++) {
        constructors[i] = new PsiMethodMember(baseConstrs[i], substitutor);
      }
    }
    return constructors;
  }

  public static void chooseConstructor2Delegate(final Project project,
                                                final Editor editor,
                                                final PsiClass targetClass) {
    PsiMethodMember[] constructors = calculateConstructors(targetClass);
    LOG.assertTrue(constructors.length >=1); // Otherwise we won't have been messing with all this stuff
    boolean isCopyJavadoc;
    if (constructors.length > 1 && !ApplicationManager.getApplication().isUnitTestMode()) {
      MemberChooser<PsiMethodMember> chooser = new MemberChooser<>(constructors, false, true, project);
      chooser.setTitle(QuickFixBundle.message("super.class.constructors.chooser.title"));
      chooser.show();
      if (chooser.getExitCode() != DialogWrapper.OK_EXIT_CODE) return;
      constructors = chooser.getSelectedElements(new PsiMethodMember[0]);
      isCopyJavadoc = chooser.isCopyJavadoc();
    }
    else {
      isCopyJavadoc = true;
    }

    final PsiMethodMember[] constructors1 = constructors;
    
    ApplicationManager.getApplication().runWriteAction (
      () -> {
        PsiMethod last = insertConstructor(project, targetClass, isCopyJavadoc, constructors1);
        if (last != null) {
          editor.getCaretModel().moveToOffset(last.getTextRange().getStartOffset());
          editor.getScrollingModel().scrollToCaret(ScrollType.RELATIVE);
        }

        UndoUtil.markPsiFileForUndo(targetClass.getContainingFile());
      }
    );
  }

  /**
   * @return the last inserted constructor, or null when the class got no constructor
   */
  private static @Nullable PsiMethod insertConstructor(Project project,
                                                       PsiClass targetClass,
                                                       boolean isCopyJavadoc,
                                                       PsiMethodMember[] constructors) {
    try {
      if (targetClass.getLBrace() == null) {
        PsiClass psiClass = JavaPsiFacade.getElementFactory(targetClass.getProject()).createClass("X");
        targetClass.addRangeAfter(psiClass.getLBrace(), psiClass.getRBrace(), targetClass.getLastChild());
      }
      JVMElementFactory factory = JVMElementFactories.getFactory(targetClass.getLanguage(), project);
      CodeStyleManager formatter = CodeStyleManager.getInstance(project);
      PsiMethod derived = null;
      for (PsiMethodMember candidate : constructors) {
        PsiMethod base = candidate.getElement();
        derived = GenerateMembersUtil.substituteGenericMethod(base, candidate.getSubstitutor(), targetClass);

        if (!isCopyJavadoc) {
          final PsiDocComment docComment = derived.getDocComment();
          if (docComment != null) {
            docComment.delete();
          }
        }

        final String targetClassName = targetClass.getName();
        LOG.assertTrue(targetClassName != null, targetClass);
        derived.setName(targetClassName);

        ConstructorBodyGenerator generator = ConstructorBodyGenerator.INSTANCE.forLanguage(derived.getLanguage());
        if (generator != null) {
          StringBuilder buffer = new StringBuilder();
          generator.start(buffer, derived.getName(), PsiParameter.EMPTY_ARRAY);
          generator.generateSuperCallIfNeeded(buffer, derived.getParameterList().getParameters());
          generator.finish(buffer);
          PsiMethod stub = factory.createMethodFromText(buffer.toString(), targetClass);
          derived.getBody().replace(stub.getBody());
        }
        derived = (PsiMethod)formatter.reformat(derived);
        derived = (PsiMethod)JavaCodeStyleManager.getInstance(project).shortenClassReferences(derived);
        if (targetClass.hasModifier(JvmModifier.FINAL) && derived.hasModifier(JvmModifier.PROTECTED)) {
          derived.getModifierList().setModifierProperty(PsiModifier.PROTECTED, false);
        }
        PsiGenerationInfo<PsiMethod> info = OverrideImplementUtil.createGenerationInfo(derived);
        info.insert(targetClass, null, true);
        derived = info.getPsiMember();
      }
      return derived;
    }
    catch (IncorrectOperationException e) {
      LOG.error(e);
      return null;
    }
  }

  /**
   * The form of the constructors of the super class. The default option controller binds a control to the field with the name of its bind ID.
   * The first constructor is selected at first, as in {@link MemberChooser}.
   */
  private static final class ConstructorOptions implements OptionContainer {
    private final @NotNull List<PsiMethodMember> myAllConstructors;

    @SuppressWarnings("FieldMayBeFinal") private @NotNull List<PsiMethodMember> constructors;
    @SuppressWarnings("FieldMayBeFinal") private boolean copyJavadoc;

    private ConstructorOptions(@NotNull List<PsiMethodMember> allConstructors, boolean copyJavadoc) {
      myAllConstructors = allConstructors;
      constructors = new ArrayList<>(List.of(allConstructors.getFirst()));
      this.copyJavadoc = copyJavadoc;
    }

    @Override
    public @NotNull OptPane getOptionsPane() {
      return OptPane.pane(OptPane.multiSelector("constructors", myAllConstructors, OptMultiSelector.SelectionMode.MULTIPLE),
                          OptPane.checkbox("copyJavadoc", IdeBundle.message("checkbox.copy.javadoc")));
    }
  }
}
