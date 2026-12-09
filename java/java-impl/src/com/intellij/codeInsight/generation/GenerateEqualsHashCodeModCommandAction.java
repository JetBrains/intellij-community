// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.generation;

import com.intellij.CommonBundle;
import com.intellij.analysis.AnalysisBundle;
import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.codeInsight.Nullability;
import com.intellij.codeInsight.NullableNotNullManager;
import com.intellij.codeInsight.options.JavaConfigurationDialogKind;
import com.intellij.codeInspection.dataFlow.NullabilityUtil;
import com.intellij.codeInspection.options.OptDropdown;
import com.intellij.codeInspection.options.OptMultiSelector;
import com.intellij.codeInspection.options.OptPane;
import com.intellij.codeInspection.options.OptRegularComponent;
import com.intellij.codeInspection.options.OptionContainer;
import com.intellij.codeInspection.options.OptionController;
import com.intellij.codeInspection.options.OptionControllerProvider;
import com.intellij.java.JavaBundle;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModEditOptions;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcommand.Presentation;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.text.HtmlChunk;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiAnonymousClass;
import com.intellij.psi.PsiArrayType;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiCompiledElement;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiImplicitClass;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiPrimitiveType;
import com.intellij.psi.SyntheticElement;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.indexing.DumbModeAccessType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.java.generate.exception.GenerateCodeException;
import org.jetbrains.java.generate.template.TemplateResource;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Generates {@code equals()} and {@code hashCode()} with {@link ModEditOptions} forms instead of the wizard of {@link GenerateEqualsHandler}.
 * Thus, the action works in each client that shows a {@link ModEditOptions} form, for example, in LSP.
 * <p>
 * The forms are the steps of the wizard, one after another:
 * <ol>
 *   <li>the template with the button to edit the templates, the type comparison and the "Use getters" checkbox,</li>
 *   <li>the fields of {@code equals()} and the fields of {@code hashCode()}, as two lists;
 *   OK is refused when {@code hashCode()} has a field that {@code equals()} does not compare,</li>
 *   <li>the non-null fields, among the fields of {@code equals()}.</li>
 * </ol>
 * The action leaves out the list of a method that the class has already.
 * It shows the form of the non-null fields only when the template checks the nullability of the fields.
 * Otherwise, the non-null fields are the fields with a not-null annotation or a not-null initializer, as in the wizard.
 * When the class has both methods, the action first asks whether to replace them.
 * As the wizard, the action makes the selected template the default one, and stores the type comparison and the checkbox.
 */
public final class GenerateEqualsHashCodeModCommandAction implements ModCommandAction {
  private static final String SETTINGS_PROVIDER_NAME = "GenerateEqualsHashCode";
  private static final String HELP_ID = "editing.altInsert.equals";
  private static final Pattern NOT_NULL_CHECK = Pattern.compile("\\.notNull\\W");

  private final boolean myReplaceExisting;

  public GenerateEqualsHashCodeModCommandAction() {
    this(false);
  }

  /**
   * @param replaceExisting true for the step that deletes the methods of the class and generates new ones
   */
  private GenerateEqualsHashCodeModCommandAction(boolean replaceExisting) {
    myReplaceExisting = replaceExisting;
  }

  @Override
  public @NotNull String getFamilyName() {
    return JavaBundle.message(myReplaceExisting ? "generate.equals.and.hashcode.replace" : "generate.equals.hashcode.wizard.title");
  }

  /**
   * @return the presentation that names only the missing method when the class has the other one, as the title of the wizard does
   */
  @Override
  public @Nullable Presentation getPresentation(@NotNull ActionContext context) {
    PsiClass aClass = findTargetClass(context);
    if (aClass == null) return null;
    if (myReplaceExisting) return Presentation.of(getFamilyName());
    boolean needEquals = needToGenerate(aClass, true);
    boolean needHashCode = needToGenerate(aClass, false);
    if (needEquals == needHashCode) return Presentation.of(getFamilyName());
    return Presentation.of(JavaBundle.message(needEquals ? "generate.equals.wizard.title" : "generate.hashcode.wizard.title"));
  }

  @Override
  public @NotNull ModCommand perform(@NotNull ActionContext context) {
    PsiClass aClass = findTargetClass(context);
    if (aClass == null) return ModCommand.nop();
    boolean needEquals = myReplaceExisting || needToGenerate(aClass, true);
    boolean needHashCode = myReplaceExisting || needToGenerate(aClass, false);
    if (!needEquals && !needHashCode) {
      return ModCommand.chooseAction(JavaBundle.message("generate.equals.and.hashcode.already.defined.popup.title"),
                                     new GenerateEqualsHashCodeModCommandAction(true), new CancelStep());
    }
    List<PsiFieldMember> fields = ContainerUtil.map(
      ContainerUtil.filter(aClass.getFields(), field -> !field.hasModifierProperty(PsiModifier.STATIC)), PsiFieldMember::new);
    if (fields.isEmpty()) return ModCommand.error(JavaBundle.message("generate.equals.no.fields.for.generation"));

    Wizard wizard = new Wizard(context.offset(), myReplaceExisting, needEquals, needHashCode, fields, findInvalidTemplates(aClass));
    CodeInsightSettings settings = CodeInsightSettings.getInstance();
    String template = EqualsHashCodeTemplatesManager.getInstance().getDefaultTemplateBaseName();
    return wizard.editOptions(aClass, () -> new TemplateOptions(wizard, template, settings.USE_INSTANCEOF_ON_EQUALS_PARAMETER,
                                                               settings.USE_ACCESSORS_IN_EQUALS_HASHCODE),
                              (cls, options) -> askFields(cls, wizard.withTemplate(options)));
  }

  /**
   * @return the class at the caret, like {@code GenerateEqualsAction#getTargetClass} and {@code BaseGenerateAction#isValidForClass}
   * find it from the editor, or null when the class is an interface, an anonymous class, an implicitly declared class or an enum
   */
  private static @Nullable PsiClass findTargetClass(@NotNull ActionContext context) {
    if (!(context.file() instanceof PsiJavaFile file) || file instanceof PsiCompiledElement) return null;
    PsiClass aClass = OverrideImplementUtil.getContextClass(file, context.offset(), false);
    if (aClass == null || aClass.isInterface() || aClass.isEnum() || aClass instanceof SyntheticElement ||
        aClass instanceof PsiAnonymousClass || aClass instanceof PsiImplicitClass) {
      return null;
    }
    return aClass;
  }

  /**
   * @return true when the class has no {@code equals()}, or no {@code hashCode()}, written in the code
   */
  private static boolean needToGenerate(@NotNull PsiClass aClass, boolean equals) {
    Project project = aClass.getProject();
    PsiMethod method = DumbService.getInstance(project).computeWithAlternativeResolveEnabled(() -> GenerateEqualsHelper.findMethod(
      aClass, equals ? GenerateEqualsHelper.getEqualsSignature(project, aClass.getResolveScope()) : GenerateEqualsHelper.getHashCodeSignature()));
    return GenerateEqualsHandler.needToGenerateMethod(method);
  }

  /**
   * @return the base names of the templates that need a class that the resolve scope of {@code aClass} does not have
   */
  private static @NotNull Set<String> findInvalidTemplates(@NotNull PsiClass aClass) {
    JavaPsiFacade facade = JavaPsiFacade.getInstance(aClass.getProject());
    DumbService dumbService = DumbService.getInstance(aClass.getProject());
    GlobalSearchScope resolveScope = aClass.getResolveScope();
    Set<String> result = new LinkedHashSet<>();
    for (TemplateResource template : EqualsHashCodeTemplatesManager.getInstance().getAllTemplates()) {
      String className = template.getClassName();
      if (className != null && dumbService.computeWithAlternativeResolveEnabled(() -> facade.findClass(className, resolveScope)) == null) {
        result.add(EqualsHashCodeTemplatesManagerBase.getTemplateBaseName(template));
      }
    }
    return result;
  }

  private static @NotNull ModCommand askFields(@NotNull PsiClass aClass, @NotNull Wizard wizard) {
    return wizard.editOptions(aClass, () -> new EqualsHashCodeFieldOptions(wizard),
                              (cls, options) -> askNonNullFields(cls, wizard.withFields(options.equalsFields, options.hashCodeFields)));
  }

  /**
   * Shows the form of the non-null fields when the template checks the nullability of the fields, as the wizard does.
   * The candidates are the fields of {@code equals()}, or the fields of {@code hashCode()} when the class has {@code equals()} already,
   * without the fields of a primitive or an array type.
   */
  private static @NotNull ModCommand askNonNullFields(@NotNull PsiClass aClass, @NotNull Wizard wizard) {
    List<PsiFieldMember> candidates = ContainerUtil.filter(wizard.needEquals() ? wizard.equalsFields() : wizard.hashCodeFields(),
                                                           member -> mayNeedNullCheck(member.getElement()));
    List<PsiFieldMember> notNullFields = DumbModeAccessType.RELIABLE_DATA_ONLY.ignoreDumbMode(
      () -> ContainerUtil.filter(candidates, member -> isNotNull(member.getElement())));
    if (candidates.isEmpty() || !wizard.templateChecksNullability()) {
      return generate(aClass, wizard.withNonNullFields(notNullFields));
    }
    return wizard.editOptions(aClass,
                              () -> new FieldOptions(candidates, notNullFields, OptMultiSelector.SelectionMode.MULTIPLE_OR_EMPTY,
                                                     JavaBundle.message("generate.equals.hashcode.non.null.fields.chooser.title")),
                              (cls, options) -> generate(cls, wizard.withNonNullFields(options.fields)));
  }

  private static boolean mayNeedNullCheck(@NotNull PsiField field) {
    return !(field.getType() instanceof PsiPrimitiveType) && !(field.getType() instanceof PsiArrayType);
  }

  private static boolean isNotNull(@NotNull PsiField field) {
    return NullableNotNullManager.isNotNull(field) ||
           NullabilityUtil.getNullabilityFromFieldInitializers(field).second == Nullability.NOT_NULL;
  }

  private static @NotNull ModCommand generate(@NotNull PsiClass aClass, @NotNull Wizard wizard) {
    return storeOptions(aClass, wizard).andThen(ModCommand.psiUpdate(aClass, (cls, updater) -> insert(cls, wizard, updater)));
  }

  /**
   * Makes the selected template the default one and stores the type comparison and the checkbox, as the wizard does.
   */
  private static @NotNull ModCommand storeOptions(@NotNull PsiClass aClass, @NotNull Wizard wizard) {
    CodeInsightSettings settings = CodeInsightSettings.getInstance();
    ModCommand command = EqualsHashCodeTemplatesManager.getInstance().updateDefaultTemplate(
      aClass, EqualsHashCodeTemplatesManagerBase.toEqualsName(wizard.template()));
    if (wizard.needEquals() && wizard.useInstanceof() != settings.USE_INSTANCEOF_ON_EQUALS_PARAMETER) {
      command = command.andThen(ModCommand.updateOption(aClass, SETTINGS_PROVIDER_NAME + ".USE_INSTANCEOF_ON_EQUALS_PARAMETER",
                                                        wizard.useInstanceof()));
    }
    if (wizard.useGetters() != settings.USE_ACCESSORS_IN_EQUALS_HASHCODE) {
      command = command.andThen(ModCommand.updateOption(aClass, SETTINGS_PROVIDER_NAME + ".USE_ACCESSORS_IN_EQUALS_HASHCODE",
                                                        wizard.useGetters()));
    }
    return command;
  }

  /**
   * Generates the methods in the writable copy of the class, inserts them at the caret, like {@link GenerateMembersHandlerBase} does,
   * runs the code cleanup on them, and puts the caret into the first generated method.
   * When the wizard replaces the existing methods, it deletes them first, so the generation does not skip them.
   */
  private static void insert(@NotNull PsiClass aClass, @NotNull Wizard wizard, @NotNull ModPsiUpdater updater) {
    PsiElement anchor = aClass.getContainingFile().findElementAt(wizard.offset());
    // The updater gives the writable fields only before the first change of the file, so they come before the deletion.
    PsiField[] equalsFields = wizard.needEquals() ? toFields(wizard.equalsFields(), updater) : null;
    PsiField[] hashCodeFields = wizard.needHashCode() ? toFields(wizard.hashCodeFields(), updater) : null;
    PsiField[] nonNullFields = toFields(wizard.nonNullFields(), updater);
    if (wizard.replaceExisting()) {
      Project project = aClass.getProject();
      PsiMethod equals = GenerateEqualsHelper.findMethod(aClass, GenerateEqualsHelper.getEqualsSignature(project, aClass.getResolveScope()));
      PsiMethod hashCode = GenerateEqualsHelper.findMethod(aClass, GenerateEqualsHelper.getHashCodeSignature());
      if (equals != null) equals.delete();
      if (hashCode != null) hashCode.delete();
    }
    int offset = anchor != null && anchor.isValid() ? anchor.getTextRange().getStartOffset() : aClass.getTextRange().getEndOffset() - 1;
    Collection<PsiMethod> methods;
    try {
      methods = new GenerateEqualsHelper(aClass.getProject(), aClass, equalsFields, hashCodeFields, nonNullFields,
                                         wizard.useInstanceof(), wizard.useGetters(), wizard.template()).generateMembers();
    }
    catch (GenerateCodeException e) {
      updater.cancel(Objects.requireNonNullElse(e.getMessage(), JavaBundle.message("generate.equals.hashcode.internal.error")));
      return;
    }
    List<PsiGenerationInfo<PsiMethod>> inserted =
      GenerateMembersUtil.insertMembersAtOffset(aClass, offset, OverrideImplementUtil.convert2GenerationInfos(methods));
    GenerateMembersUtil.cleanupAndPositionCaret(inserted, updater, false);
  }

  /**
   * @return the fields of the copy of the class that the updater edits
   */
  private static PsiField @NotNull [] toFields(@NotNull List<PsiFieldMember> members, @NotNull ModPsiUpdater updater) {
    return ContainerUtil.map2Array(members, PsiField.class, member -> updater.getWritable(member.getElement()));
  }

  /**
   * The answers of the forms so far. Each form gives a new instance with its answer.
   *
   * @param offset           the caret offset, where the methods go
   * @param fields           the non-static fields of the class
   * @param invalidTemplates the base names of the templates that need a class that the class cannot use
   */
  private record Wizard(int offset,
                        boolean replaceExisting,
                        boolean needEquals,
                        boolean needHashCode,
                        @NotNull List<PsiFieldMember> fields,
                        @NotNull Set<String> invalidTemplates,
                        @NotNull String template,
                        boolean useInstanceof,
                        boolean useGetters,
                        @NotNull List<PsiFieldMember> equalsFields,
                        @NotNull List<PsiFieldMember> hashCodeFields,
                        @NotNull List<PsiFieldMember> nonNullFields) {
    Wizard(int offset, boolean replaceExisting, boolean needEquals, boolean needHashCode,
           @NotNull List<PsiFieldMember> fields, @NotNull Set<String> invalidTemplates) {
      this(offset, replaceExisting, needEquals, needHashCode, fields, invalidTemplates, "", false, false, List.of(), List.of(), List.of());
    }

    @NotNull Wizard withTemplate(@NotNull TemplateOptions options) {
      return new Wizard(offset, replaceExisting, needEquals, needHashCode, fields, invalidTemplates, options.template,
                        options.typeComparison == TypeComparison.INSTANCEOF, options.useGetters, equalsFields, hashCodeFields,
                        nonNullFields);
    }

    @NotNull Wizard withFields(@NotNull List<PsiFieldMember> equalsSelection, @NotNull List<PsiFieldMember> hashCodeSelection) {
      return new Wizard(offset, replaceExisting, needEquals, needHashCode, fields, invalidTemplates, template,
                        useInstanceof, useGetters, equalsSelection, hashCodeSelection, nonNullFields);
    }

    @NotNull Wizard withNonNullFields(@NotNull List<PsiFieldMember> selection) {
      return new Wizard(offset, replaceExisting, needEquals, needHashCode, fields, invalidTemplates, template,
                        useInstanceof, useGetters, equalsFields, hashCodeFields, selection);
    }

    /**
     * @return the title of the wizard, which names only the methods to generate
     */
    @NotNull @NlsContexts.PopupTitle String title() {
      if (needEquals && needHashCode) return JavaBundle.message("generate.equals.hashcode.wizard.title");
      return JavaBundle.message(needEquals ? "generate.equals.wizard.title" : "generate.hashcode.wizard.title");
    }

    /**
     * @return true when the selected template checks the nullability of the fields, as {@code GenerateEqualsWizard} finds it
     */
    boolean templateChecksNullability() {
      EqualsHashCodeTemplatesManager manager = EqualsHashCodeTemplatesManager.getInstance();
      TemplateResource equals = manager.findTemplateByName(EqualsHashCodeTemplatesManagerBase.toEqualsName(template));
      TemplateResource hashCode = manager.findTemplateByName(EqualsHashCodeTemplatesManagerBase.toHashCodeName(template));
      return equals != null && NOT_NULL_CHECK.matcher(equals.getTemplate()).find() ||
             hashCode != null && NOT_NULL_CHECK.matcher(hashCode.getTemplate()).find();
    }

    /**
     * Shows the form, then runs {@code next}. The forms restore the class from a pointer, but the wizard keeps the fields.
     * The file can change while a form is open, for example, in an LSP client, so a deleted field stops the wizard with an error.
     */
    <T extends OptionContainer> @NotNull ModCommand editOptions(@NotNull PsiClass aClass,
                                                                @NotNull Supplier<T> container,
                                                                @NotNull BiFunction<PsiClass, T, ModCommand> next) {
      return ModCommand.editOptions(aClass, title(), container, true, (cls, options) -> {
        if (!ContainerUtil.all(fields, member -> member.getElement().isValid())) {
          return ModCommand.error(AnalysisBundle.message("tooltip.element.not.valid.anymore.try.again"));
        }
        return next.apply(cls, options);
      });
    }
  }

  private enum TypeComparison {INSTANCEOF, GET_CLASS}

  /**
   * The first form of the wizard. The default option controller binds a control to the field with the name of its bind ID.
   * <p>
   * {@link #getOptionsPane()} reads the current templates. Thus, the drop-down shows the changes of the template settings
   * after the renderer refreshes the pane, and selects the template that the settings make the default one.
   */
  private static final class TemplateOptions implements OptionContainer {
    private final @NotNull Wizard myWizard;
    private @NotNull String myDefaultTemplate;

    private @NotNull String template;
    @SuppressWarnings("FieldMayBeFinal") private @NotNull TypeComparison typeComparison;
    @SuppressWarnings("FieldMayBeFinal") private boolean useGetters;

    private TemplateOptions(@NotNull Wizard wizard, @NotNull String template, boolean useInstanceof, boolean useGetters) {
      myWizard = wizard;
      myDefaultTemplate = template;
      this.template = template;
      this.typeComparison = useInstanceof ? TypeComparison.INSTANCEOF : TypeComparison.GET_CLASS;
      this.useGetters = useGetters;
    }

    @Override
    public @NotNull OptPane getOptionsPane() {
      EqualsHashCodeTemplatesManager manager = EqualsHashCodeTemplatesManager.getInstance();
      List<String> names = ContainerUtil.map(manager.getAllTemplates(), EqualsHashCodeTemplatesManagerBase::getTemplateBaseName);
      List<OptDropdown.Option> options = ContainerUtil.map(new LinkedHashSet<>(names), name -> OptPane.option(
        name, myWizard.invalidTemplates().contains(name) ? JavaBundle.message("generate.tostring.template.incompatible", name) : name));
      String currentDefault = manager.getDefaultTemplateBaseName();
      if (!currentDefault.equals(myDefaultTemplate) || !names.contains(template)) {
        // The template settings made another template the default one, or removed or renamed the selected template.
        template = currentDefault;
      }
      myDefaultTemplate = currentDefault;

      List<OptRegularComponent> components = new ArrayList<>();
      components.add(OptPane.horizontalStack(
        OptPane.dropdown("template", JavaBundle.message("generate.equals.hashcode.template"), options.toArray(OptDropdown.Option[]::new)),
        JavaConfigurationDialogKind.EQUALS_HASH_CODE_TEMPLATES.button()));
      if (myWizard.needEquals()) {
        String comparisonTable = StringUtil.trimEnd(StringUtil.trimStart(
          JavaBundle.message("generate.equals.hashcode.comparison.table"), "<html>"), "</html>");
        components.add(OptPane.group(
          JavaBundle.message("generate.equals.hashcode.type.comparison.label"),
          OptPane.radioButton("typeComparison", TypeComparison.INSTANCEOF,
                              JavaBundle.message("generate.equals.hashcode.instanceof.type.comparison"))
            .description(HtmlChunk.raw(comparisonTable)),
          OptPane.radioButton("typeComparison", TypeComparison.GET_CLASS,
                              JavaBundle.message("generate.equals.hashcode.getclass.type.comparison"))));
      }
      components.add(OptPane.checkbox("useGetters", JavaBundle.message("generate.equals.hashcode.use.getters")));
      return new OptPane(components, HELP_ID);
    }
  }

  /**
   * The fields step of the wizard: the list of the fields of {@code equals()} and the list of the fields of {@code hashCode()},
   * each one only when the action generates its method. All the fields are selected at first.
   * <p>
   * The wizard offered for {@code hashCode()} only the fields of {@code equals()}. A form cannot narrow one list by the selection
   * in the other one, so the validator of the {@code hashCode()} list refuses a field that the {@code equals()} list does not select.
   * For example, with the fields {@code x} and {@code s}, selecting only {@code x} for {@code equals()} and both for {@code hashCode()}
   * shows "hashCode() uses fields that equals() does not compare: s", and the form stays open.
   */
  private static final class EqualsHashCodeFieldOptions implements OptionContainer {
    private final @NotNull Wizard myWizard;

    @SuppressWarnings("FieldMayBeFinal") private @NotNull List<PsiFieldMember> equalsFields;
    @SuppressWarnings("FieldMayBeFinal") private @NotNull List<PsiFieldMember> hashCodeFields;

    private EqualsHashCodeFieldOptions(@NotNull Wizard wizard) {
      myWizard = wizard;
      equalsFields = new ArrayList<>(wizard.needEquals() ? wizard.fields() : List.of());
      hashCodeFields = new ArrayList<>(wizard.needHashCode() ? wizard.fields() : List.of());
    }

    @Override
    public @NotNull OptPane getOptionsPane() {
      List<OptRegularComponent> components = new ArrayList<>();
      if (myWizard.needEquals()) {
        components.add(OptPane.group(JavaBundle.message("generate.equals.hashcode.equals.fields.chooser.title"),
                                     OptPane.multiSelector("equalsFields", myWizard.fields(), OptMultiSelector.SelectionMode.MULTIPLE)));
      }
      if (myWizard.needHashCode()) {
        OptMultiSelector selector =
          OptPane.multiSelector("hashCodeFields", myWizard.fields(), OptMultiSelector.SelectionMode.MULTIPLE_OR_EMPTY);
        components.add(OptPane.group(JavaBundle.message("generate.equals.hashcode.hashcode.fields.chooser.title"),
                                     myWizard.needEquals() ? selector.validator(this::findHashCodeError) : selector));
      }
      return new OptPane(components, HELP_ID);
    }

    /**
     * @return the error when the {@code hashCode()} selection has a field that the {@code equals()} selection does not have, or null
     */
    private @Nullable @NlsContexts.DialogMessage String findHashCodeError(@NotNull List<? extends OptMultiSelector.OptElement> selection) {
      List<String> extraFields = ContainerUtil.mapNotNull(selection, field -> equalsFields.contains(field) ? null : field.getText());
      if (extraFields.isEmpty()) return null;
      return JavaBundle.message("generate.equals.hashcode.hashcode.fields.not.in.equals", String.join(", ", extraFields));
    }
  }

  /**
   * The step of the non-null fields.
   */
  private static final class FieldOptions implements OptionContainer {
    private final @NotNull List<PsiFieldMember> myAllFields;
    private final @NotNull OptMultiSelector.SelectionMode myMode;
    private final @NotNull @NlsContexts.Label String myLabel;

    @SuppressWarnings("FieldMayBeFinal") private @NotNull List<PsiFieldMember> fields;

    private FieldOptions(@NotNull List<PsiFieldMember> allFields,
                         @NotNull List<PsiFieldMember> selection,
                         @NotNull OptMultiSelector.SelectionMode mode,
                         @NotNull @NlsContexts.Label String label) {
      myAllFields = allFields;
      myMode = mode;
      myLabel = label;
      fields = new ArrayList<>(selection);
    }

    @Override
    public @NotNull OptPane getOptionsPane() {
      return new OptPane(List.of(OptPane.group(myLabel, OptPane.multiSelector("fields", myAllFields, myMode))), HELP_ID);
    }
  }

  /**
   * The step of the "already defined" question that keeps the methods of the class.
   */
  private static final class CancelStep implements ModCommandAction {
    @Override
    public @NotNull String getFamilyName() {
      return CommonBundle.getCancelButtonText();
    }

    @Override
    public @NotNull Presentation getPresentation(@NotNull ActionContext context) {
      return Presentation.of(getFamilyName());
    }

    @Override
    public @NotNull ModCommand perform(@NotNull ActionContext context) {
      return ModCommand.nop();
    }
  }

  /**
   * Provides the bindIds {@code GenerateEqualsHashCode.USE_INSTANCEOF_ON_EQUALS_PARAMETER} and
   * {@code GenerateEqualsHashCode.USE_ACCESSORS_IN_EQUALS_HASHCODE} of {@link CodeInsightSettings}.
   * Thus, the action can store the type comparison and the "Use getters" checkbox of its form.
   */
  public static final class SettingsProvider implements OptionControllerProvider {
    @Override
    public @NotNull OptionController forContext(@NotNull PsiElement context) {
      CodeInsightSettings settings = CodeInsightSettings.getInstance();
      return OptionController.empty()
        .onValue("USE_INSTANCEOF_ON_EQUALS_PARAMETER", () -> settings.USE_INSTANCEOF_ON_EQUALS_PARAMETER,
                 (Boolean value) -> settings.USE_INSTANCEOF_ON_EQUALS_PARAMETER = value)
        .onValue("USE_ACCESSORS_IN_EQUALS_HASHCODE", () -> settings.USE_ACCESSORS_IN_EQUALS_HASHCODE,
                 (Boolean value) -> settings.USE_ACCESSORS_IN_EQUALS_HASHCODE = value);
    }

    @Override
    public @NotNull String name() {
      return SETTINGS_PROVIDER_NAME;
    }
  }
}
