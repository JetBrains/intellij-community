// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.properties.editor;

import com.intellij.codeInspection.options.OptDropdown;
import com.intellij.codeInspection.options.OptPane;
import com.intellij.lang.properties.BundleNameEvaluator;
import com.intellij.lang.properties.IProperty;
import com.intellij.lang.properties.PropertiesBundle;
import com.intellij.lang.properties.PropertiesImplUtil;
import com.intellij.lang.properties.PropertiesReferenceManager;
import com.intellij.lang.properties.PropertiesUtil;
import com.intellij.lang.properties.ResourceBundle;
import com.intellij.lang.properties.psi.PropertiesFile;
import com.intellij.model.SymbolPointer;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.search.ProjectScope;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.modplan.ModPlan;
import com.intellij.refactoring.modplan.ModPlanAnalysisResult;
import com.intellij.refactoring.modplan.ModPlanChain;
import com.intellij.refactoring.modplan.ModPlanChainBuilder;
import com.intellij.refactoring.modplan.ModPlanConflicts;
import com.intellij.refactoring.modplan.ModPlanEdit;
import com.intellij.refactoring.modplan.ModPlanFinalStep;
import com.intellij.refactoring.modplan.ModPlanOption;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.modplan.ModPlanRefactoring;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.refactoring.modplan.copy.ModPlanCopyOptions;
import com.intellij.refactoring.modplan.impl.ModPlanFlow;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.containers.ContainerUtil;
import kotlin.Unit;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The copy of a property on the ModPlan engine, as {@link PropertiesCopyHandler} copies it: the key goes under a new name to another
 * resource bundle, with its value of each locale, into the file of the same locale of that bundle. The question is the dialog of the
 * legacy copy; a client without it, such as LSP, gets a form of the new name and of the bundle. A locale that the target bundle has no
 * file of is not copied, and a conflict tells it, where the legacy copy asks whether to go on.
 * <p>
 * For example, {@code key=v} of {@code a.properties} and {@code key=w} of {@code a_de.properties}, copied as {@code key2} to the bundle of
 * {@code b.properties} and {@code b_de.properties}, adds {@code key2=v} to {@code b.properties} and {@code key2=w} to {@code b_de.properties}.
 */
@ApiStatus.Internal
public final class ModPlanPropertyCopyRefactoring implements ModPlanRefactoring {
  public static final ModPlanPropertyCopyRefactoring INSTANCE = new ModPlanPropertyCopyRefactoring();

  /** The URL of a file of the target bundle; the dialog and the form give its default file, see {@link ResourceBundle#getDefaultPropertiesFile}. */
  public static final ModPlanOption<String> TARGET_BUNDLE =
    ModPlanOption.text("targetBundle", "", PropertiesBundle.messagePointer("copy.destination.resource.bundle.label"));

  private static final String REFACTORING_ID = "refactoring.copyProperty";

  /** The copy of the IDE shares the registry key of the copy of files and classes on the engine. */
  private static final String REGISTRY_KEY = "refactoring.copyClass.modPlan";

  private ModPlanPropertyCopyRefactoring() {
  }

  /**
   * Runs the copy of the property of {@code elements} if the registry key is on and the engine supports them.
   *
   * @return true if the flow handled the copy, also if the user cancelled it or it failed; false if the legacy copy has to run
   */
  @RequiresEdt
  static boolean run(@NotNull PsiElement @NotNull [] elements) {
    if (!Registry.is(REGISTRY_KEY)) return false;
    Project project = elements[0].getProject();
    ModPlanRequest request = ReadAction.computeBlocking(
      () -> new ModPlanRequest(project, ContainerUtil.map(elements, SymbolPointer::of), ModPlanOptionValues.EMPTY));
    ModPlanFlow flow = new ModPlanFlow(INSTANCE) {
      /** The copy only reads the property; the engine refuses to write a target file that is read-only. */
      @Override
      protected @NotNull Set<VirtualFile> filesOf(@NotNull Collection<? extends PsiElement> elements) {
        return Set.of();
      }
    };
    return flow.run(request, true, () -> Unit.INSTANCE) != ModPlanFlow.Result.LEGACY;
  }

  @Override
  public @NotNull String id() {
    return REFACTORING_ID;
  }

  @Override
  public @NotNull String title() {
    return RefactoringBundle.message("copy.files.copy.title");
  }

  /** Every subject is a property of one key, as {@link PropertiesCopyHandler#canCopy} checks; in dumb mode the legacy copy decides. */
  @Override
  public boolean isSupported(@NotNull ModPlanRequest request) {
    if (!ModPlanRefactoring.super.isSupported(request) || DumbService.isDumb(request.project())) return false;
    List<IProperty> properties = ContainerUtil.map(request.subjects(), subject -> PropertiesImplUtil.getProperty(subject.element()));
    IProperty first = ContainerUtil.getFirstItem(properties);
    String key = first == null ? null : first.getKey();
    return key != null && ContainerUtil.and(properties, property -> property != null && key.equals(property.getKey()));
  }

  @Override
  public @NotNull ModPlanChain<ModPlanFinalStep<ModPlan>> chain(@NotNull ModPlanChainBuilder chainBuilder) {
    IProperty property = findCopiedProperty(chainBuilder.getRequest());
    if (property == null) {
      ModPlan refusedPlan = new ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, (PsiElement)null, null);
      ModPlanFinalStep<ModPlan> refusedStep = request -> refusedPlan;
      return chainBuilder.passValue(refusedStep);
    }
    CopyPropertyQuestion question = new CopyPropertyQuestion(SymbolPointer.of(property.getPsiElement()), Objects.requireNonNull(property.getKey()),
                                                             findBundleUrl(property.getPropertiesFile().getResourceBundle()),
                                                             collectBundleChoices(property.getPsiElement().getProject()));
    return chainBuilder.ask(question, answered -> answered.finish(ModPlanPropertyCopyRefactoring::buildCopyPlan));
  }

  /**
   * The plan: the new key in each file of the target bundle whose locale has the property. It is refused for an empty name or a key that
   * the target bundle has, as the legacy dialog does not accept them.
   */
  private static @NotNull ModPlan buildCopyPlan(@NotNull ModPlanRequest request) {
    IProperty property = findCopiedProperty(request);
    if (property == null) return new ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, (PsiElement)null, null);
    PsiElement anchor = property.getPsiElement();
    String newName = request.optionValues().get(ModPlanCopyOptions.NEW_NAME);
    if (newName.isEmpty()) {
      return new ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, anchor,
                                     PropertiesBundle.message("copy.property.name.must.be.not.empty.error"));
    }
    ResourceBundle targetBundle = findBundle(request.project(), request.optionValues().get(TARGET_BUNDLE));
    if (targetBundle == null) return new ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, anchor, null);
    if (PropertiesUtil.containsProperty(targetBundle, newName)) {
      return new ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, anchor,
                                     PropertiesBundle.message("copy.property.with.name.0.already.exists.conflict", newName));
    }
    List<ModPlanEdit> edits = new ArrayList<>();
    for (IProperty copiedProperty : findPropertiesOfKey(property)) {
      PropertiesFile targetFile = PropertiesCopyHandler.findWithMatchedSuffix(copiedProperty.getPropertiesFile(), targetBundle);
      if (targetFile == null) continue;
      String value = Objects.requireNonNullElse(copiedProperty.getValue(), "");
      edits.add(new ModPlanEdit.Update(List.of(SmartPointerManager.createPointer(targetFile.getContainingFile())), copies -> {
        PropertiesFile targetCopy = PropertiesImplUtil.getPropertiesFile((PsiFile)copies.getFirst());
        if (targetCopy != null) {
          targetCopy.addProperty(newName, value);
        }
      }));
    }
    ModPlanConflicts conflicts = edits.size() == findPropertiesOfKey(property).size()
                                 ? ModPlanConflicts.EMPTY
                                 : ModPlanConflicts.builder()
                                   .fixable(anchor, PropertiesBundle.message("copy.resource.bundles.are.not.matched.message")).build();
    return ModPlan.createPlan(edits, conflicts, RefactoringBundle.message("command.name.copy"), REFACTORING_ID, anchor, false);
  }

  /** @return the property of the first subject; null if it is gone */
  private static @Nullable IProperty findCopiedProperty(@NotNull ModPlanRequest request) {
    SymbolPointer subject = ContainerUtil.getFirstItem(request.subjects());
    IProperty property = subject == null ? null : PropertiesImplUtil.getProperty(subject.element());
    return property == null || property.getKey() == null ? null : property;
  }

  /** @return the property of the key of {@code property} in each file of its bundle */
  private static @NotNull List<IProperty> findPropertiesOfKey(@NotNull IProperty property) {
    String key = Objects.requireNonNull(property.getKey());
    return ContainerUtil.mapNotNull(property.getPropertiesFile().getResourceBundle().getPropertiesFiles(),
                                    propertiesFile -> propertiesFile.findPropertyByKey(key));
  }

  /** @return the bundle of the file of {@code url}; null if it is not a properties file */
  private static @Nullable ResourceBundle findBundle(@NotNull Project project, @NotNull String url) {
    VirtualFile file = url.isEmpty() ? null : VirtualFileManager.getInstance().findFileByUrl(url);
    PsiFile psiFile = file == null ? null : PsiManager.getInstance(project).findFile(file);
    PropertiesFile propertiesFile = psiFile == null ? null : PropertiesImplUtil.getPropertiesFile(psiFile);
    return propertiesFile == null ? null : propertiesFile.getResourceBundle();
  }

  /** @return the URL of the default file of {@code bundle}; empty if the file is not physical */
  private static @NotNull String findBundleUrl(@NotNull ResourceBundle bundle) {
    VirtualFile file = bundle.getDefaultPropertiesFile().getVirtualFile();
    return file == null ? "" : file.getUrl();
  }

  /**
   * @return the bundles of the content of the project, as the combo box of the legacy dialog lists them: the key is the URL of the
   * default file, the text its path in the project, which tells apart two bundles of one base name
   */
  private static @NotNull List<OptDropdown.Option> collectBundleChoices(@NotNull Project project) {
    List<ResourceBundle> bundles = new ArrayList<>();
    PropertiesReferenceManager.getInstance(project).processPropertiesFiles(ProjectScope.getContentScope(project), (baseName, file) -> {
      bundles.add(file.getResourceBundle());
      return true;
    }, BundleNameEvaluator.BASE_NAME);
    return bundles.stream()
      .distinct()
      .filter(bundle -> bundle.getBaseDirectory() != null)
      .sorted(Comparator.comparing(ResourceBundle::getBaseName))
      .map(bundle -> {
        String url = findBundleUrl(bundle);
        @NlsSafe String text = ModPlanCopyOptions.getTargetPath(project, url);
        return OptPane.option(url, text);
      })
      .filter(option -> !option.key().isEmpty())
      .toList();
  }

  /**
   * The dialog of the legacy copy of a property, see {@link PropertiesCopyHandler}. The answers are {@link ModPlanCopyOptions#NEW_NAME}
   * and {@link #TARGET_BUNDLE}.
   */
  private static final class CopyPropertyQuestion implements ModPlanQuestion.Custom {
    private final @NotNull SymbolPointer myProperty;
    private final @NotNull String myKey;
    private final @NotNull String mySourceBundleUrl;
    private final @NotNull List<OptDropdown.Option> myBundleChoices;

    private CopyPropertyQuestion(@NotNull SymbolPointer property,
                                 @NotNull String key,
                                 @NotNull String sourceBundleUrl,
                                 @NotNull List<OptDropdown.Option> bundleChoices) {
      myProperty = property;
      myKey = key;
      mySourceBundleUrl = sourceBundleUrl;
      myBundleChoices = bundleChoices;
    }

    @Override
    public @NotNull @Unmodifiable List<ModPlanOption<?>> options() {
      return List.of(ModPlanCopyOptions.NEW_NAME, TARGET_BUNDLE);
    }

    @RequiresEdt
    @Override
    public @Nullable ModPlanOptionValues ask(@NotNull Project project, @NotNull ModPlanOptionValues currentValues) {
      IProperty property = PropertiesImplUtil.getProperty(myProperty.element());
      if (property == null || property.getKey() == null) return null;
      ResourceBundle bundle = property.getPropertiesFile().getResourceBundle();
      PropertiesCopyHandler.PropertiesCopyDialog dialog = new PropertiesCopyHandler.PropertiesCopyDialog(findPropertiesOfKey(property), bundle);
      if (!dialog.showAndGet()) return null;
      return currentValues
        .with(ModPlanCopyOptions.NEW_NAME, dialog.getCurrentPropertyName())
        .with(TARGET_BUNDLE, findBundleUrl(dialog.getCurrentResourceBundle()));
    }

    /** The form starts with the key and the bundle of the property, as the dialog does. */
    @Override
    public @NotNull Form fallback() {
      OptPane pane = OptPane.pane(OptPane.string(ModPlanCopyOptions.NEW_NAME.getId(), ModPlanCopyOptions.NEW_NAME.getDescription().get()),
                                  OptPane.dropdown(TARGET_BUNDLE.getId(), TARGET_BUNDLE.getDescription().get(),
                                                   myBundleChoices.toArray(OptDropdown.Option[]::new)));
      return new Form(pane, options(), new Storage() {
        @Override
        public @NotNull ModPlanOptionValues load(@NotNull ModPlanOptionValues optionValues) {
          ModPlanOptionValues loaded = optionValues;
          if (!loaded.has(ModPlanCopyOptions.NEW_NAME)) {
            loaded = loaded.with(ModPlanCopyOptions.NEW_NAME, myKey);
          }
          if (!loaded.has(TARGET_BUNDLE)) {
            loaded = loaded.with(TARGET_BUNDLE, mySourceBundleUrl);
          }
          return loaded;
        }

        @Override
        public void store(@NotNull ModPlanOptionValues answers) {
        }
      });
    }
  }
}
