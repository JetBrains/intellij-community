// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.introduceParameter;

import com.intellij.java.refactoring.JavaRefactoringBundle;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.refactoring.IntroduceParameterRefactoring;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.introduceVariable.IntroduceVariableBase;
import com.intellij.refactoring.modplan.ModPlanOption;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;

/**
 * The options of {@link ModPlanIntroduceParameterRefactoring}: the arguments of {@link IntroduceParameterProcessor}, in three groups.
 * <ul>
 *   <li>Where the parameter comes from and which method gets it, as the editor and the popups of {@link IntroduceParameterHandler} give
 *   them: {@link #EXPRESSION}, {@link #LOCAL_VARIABLE}, {@link #CARET}, {@link #FUNCTIONAL}, {@link #ENCLOSING_METHOD},
 *   {@link #FUNCTIONAL_TARGET_CLASS}, {@link #FUNCTIONAL_INTERFACE}. The IDE handler and LSP set the place; the chain asks the rest.</li>
 *   <li>The fields of the dialog of {@link IntroduceParameterDialog}, {@link ModPlanIntroduceParameterQuestion#OPTIONS}: the IDE asks the
 *   dialog, LSP takes the values that the dialog starts with, and a test sets them up front.</li>
 *   <li>What changes after the change of the method: {@link #DUPLICATES}, which the IDE and a test answer, and LSP sets to none.</li>
 * </ul>
 * The defaults are the defaults of that dialog for an expression that occurs once.
 */
@ApiStatus.Internal
public final class ModPlanIntroduceParameterOptions {
  private static final @NotNull String REPLACE_NONE = "none";
  private static final @NotNull String REPLACE_ALL = "all";
  private static final @NotNull String REPLACE_INSIDE = "inside ";
  /**
   * The expression to turn into a parameter, as {@code <url of the file>:<offset>:<length>}; empty for a local variable. With
   * {@link #FUNCTIONAL}, the selected statements or expression that the functional parameter wraps.
   */
  public static final @NotNull ModPlanOption<String> EXPRESSION =
    ModPlanOption.text("expression", "", JavaRefactoringBundle.messagePointer("introduce.parameter.modplan.expression"));

  /** The local variable that the refactoring is invoked on, in the format of {@link #EXPRESSION}. Empty if there is none. */
  public static final @NotNull ModPlanOption<String> LOCAL_VARIABLE =
    ModPlanOption.text("localVariable", "", JavaRefactoringBundle.messagePointer("introduce.parameter.modplan.local.variable"));

  /**
   * The caret of a request without a selection, in the format of {@link #EXPRESSION} with the length 0, if several expressions around it
   * can become the parameter: the refactoring asks which one, as {@code IntroduceTargetChooser} of the handler, and the answer is
   * {@link #EXPRESSION}; with {@link #FUNCTIONAL}, the expressions of the chooser of the functional parameter. Only LSP sets it; the IDE
   * asks the chooser before the request.
   */
  public static final @NotNull ModPlanOption<String> CARET =
    ModPlanOption.text("caret", "", RefactoringBundle.messagePointer("introduce.target.chooser.expressions.title"));

  /** Whether the parameter is functional: {@link #EXPRESSION} is wrapped in a functional interface, as Introduce Functional Parameter does. */
  public static final @NotNull ModPlanOption<Boolean> FUNCTIONAL =
    ModPlanOption.bool("functional", false, JavaRefactoringBundle.messagePointer("introduce.parameter.modplan.functional"));

  /** The name of the new parameter. */
  public static final @NotNull ModPlanOption<String> PARAMETER_NAME =
    ModPlanOption.text("parameterName", "", RefactoringBundle.messagePointer("name.prompt"));

  /** The canonical text of the type of the new parameter. Empty takes the type of the expression. */
  public static final @NotNull ModPlanOption<String> PARAMETER_TYPE =
    ModPlanOption.text("parameterType", "", JavaRefactoringBundle.messagePointer("parameter.of.type"));

  /** Which occurrences of the expression are replaced, see {@link #formatReplaceChoice}. */
  public static final @NotNull ModPlanOption<String> REPLACE_OCCURRENCES =
    ModPlanOption.text("replaceOccurrences", REPLACE_ALL, JavaRefactoringBundle.messagePointer("introduce.parameter.modplan.replace.all"));

  /** Whether the new parameter is final. */
  public static final @NotNull ModPlanOption<Boolean> DECLARE_FINAL =
    ModPlanOption.bool("declareFinal", false, JavaRefactoringBundle.messagePointer("declare.final"));

  /** Whether the method stays and a new method with the new parameter delegates to it. */
  public static final @NotNull ModPlanOption<Boolean> GENERATE_DELEGATE =
    ModPlanOption.bool("generateDelegate", false, RefactoringBundle.messagePointer("delegation.panel.delegate.via.overloading.method"));

  /** Whether an anonymous class that is the expression becomes a lambda. */
  public static final @NotNull ModPlanOption<Boolean> CONVERT_TO_LAMBDA =
    ModPlanOption.bool("convertToLambda", false, JavaRefactoringBundle.messagePointer("introduce.parameter.convert.lambda"));

  /** Whether the declaration of the local variable is deleted. */
  public static final @NotNull ModPlanOption<Boolean> DELETE_LOCAL_VARIABLE =
    ModPlanOption.bool("deleteLocalVariable", false, JavaRefactoringBundle.messagePointer("delete.variable.declaration"));

  /** Whether the initializer of the local variable, not the variable, initializes the parameter. */
  public static final @NotNull ModPlanOption<Boolean> USE_INITIALIZER =
    ModPlanOption.bool("useInitializer", false,
                       JavaRefactoringBundle.messagePointer("use.variable.initializer.to.initialize.parameter"));

  /** Which fields of the expression become calls of their getters. */
  public static final @NotNull ModPlanOption<ReplaceFieldsWithGetters> REPLACE_FIELDS_WITH_GETTERS =
    ModPlanOption.choice("replaceFieldsWithGetters", ReplaceFieldsWithGetters.class, ReplaceFieldsWithGetters.INACCESSIBLE,
                         JavaRefactoringBundle.messagePointer("replace.fields.used.in.expressions.with.their.getters"),
                         ReplaceFieldsWithGetters::getText);

  /** The indexes of the removed parameters of the method, one per line or separated by commas; {@code -1} is ignored. */
  public static final @NotNull ModPlanOption<String> PARAMETERS_TO_REMOVE =
    ModPlanOption.text("parametersToRemove", "", JavaRefactoringBundle.messagePointer("introduce.parameter.modplan.parameters.to.remove"));

  /**
   * The method whose signature changes, as the list of the popup of the handler with its checkbox "Refactor super method": a method around
   * the expression, or a deepest super method of one, in the format of {@link #EXPRESSION}. Empty is the method of the request, or its
   * deepest super method if it has one, as the checkbox starts checked.
   */
  public static final @NotNull ModPlanOption<String> ENCLOSING_METHOD =
    ModPlanOption.text("enclosingMethod", "", RefactoringBundle.messagePointer("refactoring.introduce.parameter.popup.title"));

  /** The class of the method that the functional parameter extracts, in the format of {@link #EXPRESSION}; empty is the first one. */
  public static final @NotNull ModPlanOption<String> FUNCTIONAL_TARGET_CLASS =
    ModPlanOption.text("functionalTargetClass", "", RefactoringBundle.messagePointer("choose.destination.class"));

  /** The canonical text of the functional interface, such as {@code java.util.function.IntSupplier}; empty is the first one that fits. */
  public static final @NotNull ModPlanOption<String> FUNCTIONAL_INTERFACE =
    ModPlanOption.text("functionalInterface", "", JavaRefactoringBundle.messagePointer("introduce.parameter.modplan.functional.interface"));

  /** The value of {@link #DUPLICATES} that replaces all of them, as the legacy processor does in a unit test. */
  public static final @NotNull String ALL_DUPLICATES = "all";

  /**
   * The duplicates of the changed method in its file that become calls of it: the ranges {@code start:end} of the matches in the file after
   * the other edits, one per line, or {@link #ALL_DUPLICATES}; empty replaces none.
   */
  public static final @NotNull ModPlanOption<String> DUPLICATES =
    ModPlanOption.text("duplicates", "", JavaRefactoringBundle.messagePointer("process.duplicates.title"));

  private ModPlanIntroduceParameterOptions() {
  }

  /** The values of {@link IntroduceParameterRefactoring#REPLACE_FIELDS_WITH_GETTERS_ALL} and the others. */
  public enum ReplaceFieldsWithGetters {
    NONE(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, "do.not.replace"),
    INACCESSIBLE(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, "replace.fields.inaccessible.in.usage.context"),
    ALL(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_ALL, "replace.all.fields");

    private final int myLegacyValue;
    private final String myMessageKey;

    ReplaceFieldsWithGetters(int legacyValue, String messageKey) {
      myLegacyValue = legacyValue;
      myMessageKey = messageKey;
    }

    int getLegacyValue() {
      return myLegacyValue;
    }

    @NotNull String getText() {
      return JavaRefactoringBundle.message(myMessageKey);
    }

    public static @NotNull ReplaceFieldsWithGetters ofLegacyValue(int legacyValue) {
      return Arrays.stream(values()).filter(value -> value.myLegacyValue == legacyValue).findFirst().orElse(INACCESSIBLE);
    }
  }

  /** @return the value of {@link #EXPRESSION} that points at {@code element} */
  public static @NotNull String locationOf(@NotNull PsiElement element) {
    return locationOf(element.getContainingFile(), element.getTextRange());
  }

  public static @NotNull String locationOf(@NotNull PsiFile file, @NotNull TextRange range) {
    VirtualFile virtualFile = file.getVirtualFile();
    return virtualFile.getUrl() + ":" + range.getStartOffset() + ":" + range.getLength();
  }

  /**
   * @return the value of {@link #REPLACE_OCCURRENCES} for {@code choice}: {@code none}, {@code all} or {@code inside <location of the scope>},
   * as the processor uses only {@code isAll()} and {@code filter()} of the choice
   */
  public static @NotNull String formatReplaceChoice(@NotNull IntroduceVariableBase.JavaReplaceChoice choice) {
    PsiElement scope = choice.getScope();
    if (scope != null) return REPLACE_INSIDE + locationOf(scope);
    return choice.isAll() ? REPLACE_ALL : REPLACE_NONE;
  }

  /**
   * @return the choice of {@link #formatReplaceChoice}; null if {@code text} is no such value or the element of the scope is gone. For
   * example, {@code inside file:///A.java:120:45} is all the occurrences inside the element at 120..165 of the file.
   */
  public static @Nullable IntroduceVariableBase.JavaReplaceChoice findReplaceChoice(@NotNull Project project, @NotNull String text) {
    if (text.equals(REPLACE_NONE)) return IntroduceVariableBase.JavaReplaceChoice.NO;
    if (text.equals(REPLACE_ALL)) return IntroduceVariableBase.JavaReplaceChoice.ALL;
    if (!text.startsWith(REPLACE_INSIDE)) return null;
    PsiElement scope = ModPlanIntroduceParameterRefactoring.Located.findElement(project, text.substring(REPLACE_INSIDE.length()), PsiElement.class);
    // The description of the choice is shown only by the chooser, which builds its choices itself
    return scope == null ? null : IntroduceVariableBase.JavaReplaceChoice.allOccurrencesInside(scope, 0, "");
  }

  static @NotNull IntList parseParametersToRemove(@NotNull String text) {
    IntList result = new IntArrayList();
    for (String index : text.split("[,\n]")) {
      String trimmedIndex = index.trim();
      if (!trimmedIndex.isEmpty() && !trimmedIndex.startsWith("-")) {
        result.add(Integer.parseInt(trimmedIndex));
      }
    }
    return result;
  }

  public static @NotNull String formatParametersToRemove(@NotNull IntList indexes) {
    return String.join("\n", indexes.intStream().mapToObj(String::valueOf).toList());
  }
}
