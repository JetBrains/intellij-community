// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.completion.modcommand;

import com.intellij.codeInsight.completion.CompletionUtil;
import com.intellij.codeInsight.completion.JavaCompletionUtil;
import com.intellij.codeInsight.completion.JavaGenerateMemberCompletionContributor;
import com.intellij.codeInsight.completion.JavaMemberNameCompletionContributor;
import com.intellij.codeInsight.completion.PrefixMatcher;
import com.intellij.codeInsight.generation.GenerateMembersUtil;
import com.intellij.codeInsight.generation.GenerationInfo;
import com.intellij.codeInsight.generation.GetterSetterPrototypeProvider;
import com.intellij.codeInsight.generation.OverrideImplementExploreUtil;
import com.intellij.codeInsight.generation.OverrideImplementUtil;
import com.intellij.codeInsight.generation.PsiGenerationInfo;
import com.intellij.codeInsight.generation.TemplateGenerationInfo;
import com.intellij.icons.AllIcons;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcompletion.CommonCompletionItem;
import com.intellij.modcompletion.ModCompletionItem;
import com.intellij.modcompletion.ModCompletionItemPresentation;
import com.intellij.modcompletion.ModCompletionResult;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.util.Iconable;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.text.MarkupText;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiIdentifier;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiModifierList;
import com.intellij.psi.PsiNameHelper;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeElement;
import com.intellij.psi.SyntheticElement;
import com.intellij.psi.infos.CandidateInfo;
import com.intellij.psi.util.MethodSignature;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.TypeConversionUtil;
import com.intellij.ui.IconManager;
import com.intellij.util.SmartList;
import com.intellij.util.VisibilityUtil;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.UnknownNullability;
import org.jetbrains.java.generate.exception.GenerateCodeException;

import javax.swing.Icon;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

import static com.intellij.patterns.PlatformPatterns.psiElement;

@NotNullByDefault
final class GenerateMemberItemProvider extends JavaModCompletionItemProvider {
  @Override
  public void provideItems(CompletionContext context, ModCompletionResult sink) {
    PsiElement position = context.getPosition();
    if (JavaMemberNameCompletionContributor.INSIDE_TYPE_PARAMS_PATTERN.accepts(position)) return;
    if (psiElement(PsiIdentifier.class).withParents(PsiJavaCodeReferenceElement.class, PsiTypeElement.class, PsiClass.class).
      andNot(JavaCompletionUtil.AFTER_DOT).accepts(position)) {
      PsiElement prevLeaf = PsiTreeUtil.prevVisibleLeaf(position);
      PsiModifierList modifierList = PsiTreeUtil.getParentOfType(prevLeaf, PsiModifierList.class);
      suggestGeneratedMethods(sink, context.matcher(), position, modifierList);
    }
    else if (JavaGenerateMemberCompletionContributor.isTypingAnnotationForNewMember(position)) {
      PsiAnnotation annotation = Objects.requireNonNull(PsiTreeUtil.getParentOfType(position, PsiAnnotation.class));

      //sink.accept(itemWithOverrideImplementDialog());

      suggestGeneratedMethods(
        sink,
        context.matcher(),
        position,
        (PsiModifierList)annotation.getParent());
    }
  }

  private static void suggestGeneratedMethods(ModCompletionResult sink,
                                              PrefixMatcher matcher,
                                              PsiElement position,
                                              @Nullable PsiModifierList modifierList) {
    PsiClass parent = CompletionUtil.getOriginalElement(Objects.requireNonNull(PsiTreeUtil.getParentOfType(position, PsiClass.class)));
    if (parent != null) {
      Set<MethodSignature> addedSignatures = new HashSet<>();
      addGetterSetterElements(sink, matcher, parent, addedSignatures);
      boolean generateDefaultMethods = modifierList != null && modifierList.hasModifierProperty(PsiModifier.DEFAULT);
      addSuperSignatureElements(parent, true, sink, addedSignatures, generateDefaultMethods);
      addSuperSignatureElements(parent, false, sink, addedSignatures, generateDefaultMethods);
    }
  }

  /**
   * @param matcher the prefix matcher of the completion. The sink drops each item whose lookup strings do not match it.
   */
  private static void addGetterSetterElements(ModCompletionResult sink,
                                              PrefixMatcher matcher,
                                              PsiClass parent,
                                              Set<? super MethodSignature> addedSignatures) {
    int count = 0;
    for (PsiField field : parent.getFields()) {
      if (isConstant(field)) continue;

      List<GetterSetter> prototypes = new SmartList<>();
      try {
        addGetterSetters(prototypes, field, true);
        if (!field.hasModifierProperty(PsiModifier.FINAL)) {
          addGetterSetters(prototypes, field, false);
        }
      }
      catch (GenerateCodeException ignore) {
      }
      for (GetterSetter getterSetter : prototypes) {
        GenerateMembersUtil.PrototypeDraft draft = getterSetter.draft;
        if (draft != null && draft.hasSignatureOfPrototype()) {
          if (!addDraftElement(sink, matcher, draft, parent, addedSignatures)) continue;
        }
        else {
          // An extension gave the prototype, or the draft does not have the signature of the prototype.
          final PsiMethod prototype = getterSetter.prototype != null ? getterSetter.prototype : Objects.requireNonNull(draft).finish();
          PsiMethod existingMethod = parent.findMethodBySignature(prototype, false);
          if (existingMethod != null && !(existingMethod instanceof SyntheticElement) ||
              !addedSignatures.add(prototype.getSignature(PsiSubstitutor.EMPTY))) {
            continue;
          }
          sink.accept(createGenerateMethodElement(prototype, PsiSubstitutor.EMPTY,
                                                  () -> prototype.getIcon(Iconable.ICON_FLAG_VISIBILITY),
                                                  "", insertPrototype(() -> prototype), false, parent));
        }
        if (count++ > 100) return;
      }
    }
  }

  /**
   * Adds the item of the prototype that the draft becomes. The item has the texts of the prototype: the draft knows the name,
   * the parameters, the visibility and the return type. The draft becomes the prototype only when the item is inserted,
   * or when its icon is shown: this step runs the code style and copies annotations, and a class has many fields.
   * Until then, the context object of the item is the draft: a method with the name, the parameters and the visibility modifier
   * of the prototype, but without its annotations and its format.
   * An item whose lookup strings do not match the prefix is not made, but the next items still need its signature
   * and its part of the limit.
   *
   * @return false if the class has a method with the signature of the draft, or an item with this signature was added before
   */
  private static boolean addDraftElement(ModCompletionResult sink,
                                         PrefixMatcher matcher,
                                         GenerateMembersUtil.PrototypeDraft draft,
                                         PsiClass parent,
                                         Set<? super MethodSignature> addedSignatures) {
    PsiMethod draftMethod = draft.getDraft();
    PsiMethod existingMethod = parent.findMethodBySignature(draftMethod, false);
    if (existingMethod != null && !(existingMethod instanceof SyntheticElement) ||
        !addedSignatures.add(draftMethod.getSignature(PsiSubstitutor.EMPTY))) {
      return false;
    }
    String visibility = draft.getVisibility();
    PsiType returnType = draft.getReturnType();
    String signature = signature(visibility, returnType, draftMethod.getName(), false, parent);
    boolean unitTestMode = ApplicationManager.getApplication().isUnitTestMode() && !ApplicationManagerEx.isInStressTest();
    if (!unitTestMode && !prefixMatches(matcher, lookupStrings(signature, draftMethod.getName()))) return true;

    Supplier<PsiMethod> prototype = new Supplier<>() {
      private @Nullable PsiMethod myPrototype;

      @Override
      public synchronized PsiMethod get() {
        PsiMethod result = myPrototype;
        if (result == null) {
          result = draft.finish();
          myPrototype = result;
        }
        return result;
      }
    };
    CommonCompletionItem item = createGenerateMethodElement(draftMethod, signature, parameters(draftMethod, PsiSubstitutor.EMPTY),
                                                            draftMethod.isDeprecated(),
                                                            () -> prototype.get().getIcon(Iconable.ICON_FLAG_VISIBILITY),
                                                            "", insertPrototype(prototype));
    if (unitTestMode) {
      // Tests make each draft the prototype and check that the item of the draft has the texts of the item of the prototype.
      // The parameter types of the draft come first: the draft becomes the prototype.
      String erasedParameterTypes = erasedParameterTypes(draftMethod);
      PsiMethod finished = prototype.get();
      CommonCompletionItem expected = createGenerateMethodElement(finished, PsiSubstitutor.EMPTY, () -> null, "", (start, updater) -> { },
                                                                  false, parent);
      String texts = texts(item) + erasedParameterTypes;
      String expectedTexts = texts(expected) + erasedParameterTypes(finished);
      if (!texts.equals(expectedTexts) || draftMethod.isDeprecated() != finished.isDeprecated()) {
        throw new AssertionError("The draft gives the item '" + texts + "', and the prototype gives '" + expectedTexts + "'");
      }
    }
    sink.accept(item);
    return true;
  }

  /** True if a lookup string of the item matches the prefix, as the sink checks it for each item. */
  private static boolean prefixMatches(PrefixMatcher matcher, ModCompletionItem item) {
    return matcher.prefixMatches(item.mainLookupString()) || ContainerUtil.exists(item.additionalLookupStrings(), matcher::prefixMatches);
  }

  private static String texts(CommonCompletionItem item) {
    return item.mainLookupString() + "|" + item.presentation().mainText().toText() + "|" +
           StringUtil.join(ContainerUtil.sorted(item.additionalLookupStrings()), "|");
  }

  /** Deletes the lookup string and inserts the prototype. */
  private static CommonCompletionItem.UpdateHandler insertPrototype(Supplier<PsiMethod> prototype) {
    return (completionStart, updater) -> {
      removeLookupString(completionStart, updater);

      insertGenerationInfos(completionStart, updater, Collections.singletonList(new PsiGenerationInfo<>(prototype.get())));
    };
  }

  private static void addGetterSetters(List<GetterSetter> result, PsiField field, boolean getter) {
    GenerateMembersUtil.PrototypeDraft draft = GetterSetterPrototypeProvider.generateGetterSetterDraft(field, getter, false);
    if (draft != null) {
      result.add(new GetterSetter(null, draft));
      return;
    }
    for (PsiMethod method : GetterSetterPrototypeProvider.generateGetterSetters(field, getter, false)) {
      result.add(new GetterSetter(method, null));
    }
  }

  /** A getter or a setter of a field: the prototype that an extension gives, or the draft of the prototype of the template. */
  private record GetterSetter(@Nullable PsiMethod prototype, GenerateMembersUtil.@Nullable PrototypeDraft draft) {
  }

  private static String erasedParameterTypes(PsiMethod method) {
    return "(" + StringUtil.join(method.getParameterList().getParameters(),
                                 p -> TypeConversionUtil.erasure(p.getType()).getCanonicalText(), ",") + ")";
  }

  private static String signature(String visibility,
                                  @Nullable PsiType returnType,
                                  String methodName,
                                  boolean generateDefaultMethod,
                                  PsiClass targetClass) {
    String modifiers = (visibility.equals(PsiModifier.PACKAGE_LOCAL) || visibility.equals(PsiModifier.PUBLIC) && targetClass.isInterface()
                        ? ""
                        : visibility + " ");
    if (generateDefaultMethod) {
      modifiers = "default " + modifiers;
    }
    return modifiers + (returnType == null ? "" : returnType.getPresentableText() + " ") + methodName;
  }

  /** An item with the lookup strings of the item of a method with the given signature. */
  private static CommonCompletionItem lookupStrings(String signature, String methodName) {
    String overrideSignature = " @Override " + signature; // leading space to make it a middle match, under all annotation suggestions
    return new CommonCompletionItem(signature)
      .addLookupString(methodName)
      .addLookupString(signature)
      .addLookupString(overrideSignature);
  }

  private static boolean isConstant(PsiField field) {
    return field.hasModifierProperty(PsiModifier.FINAL) &&
           field.hasModifierProperty(PsiModifier.PUBLIC) &&
           field.hasModifierProperty(PsiModifier.STATIC);
  }

  private static void removeLookupString(int completionStart, ModPsiUpdater updater) {
    Document document = updater.getDocument();
    document.deleteString(completionStart, updater.getCaretOffset());
    PsiDocumentManager.getInstance(updater.getProject()).commitDocument(document);
  }

  private static void addSuperSignatureElements(PsiClass parent,
                                                boolean implemented,
                                                ModCompletionResult sink,
                                                Set<? super MethodSignature> addedSignatures,
                                                boolean generateDefaultMethods) {
    for (CandidateInfo candidate : OverrideImplementExploreUtil.getMethodsToOverrideImplement(parent, implemented)) {
      PsiMethod baseMethod = (PsiMethod)candidate.getElement();
      PsiClass baseClass = baseMethod.getContainingClass();
      PsiSubstitutor substitutor = candidate.getSubstitutor();
      if (!baseMethod.isConstructor() && baseClass != null && addedSignatures.add(baseMethod.getSignature(substitutor))) {
        sink.accept(
          createOverridingLookupElement(implemented, baseMethod, baseClass, substitutor, generateDefaultMethods, parent));
      }
    }
  }

  private static CommonCompletionItem createOverridingLookupElement(boolean implemented,
                                                                    PsiMethod baseMethod,
                                                                    PsiClass baseClass,
                                                                    PsiSubstitutor substitutor,
                                                                    boolean generateDefaultMethods,
                                                                    PsiClass targetClass) {

    CommonCompletionItem.UpdateHandler handler = (int completionStart, ModPsiUpdater updater) -> {
      PsiElement prev = PsiTreeUtil.skipWhitespacesBackward(updater.getPsiFile().findElementAt(completionStart));
      if (prev instanceof PsiAnnotation annotation && annotation.textMatches("@Override")) {
        completionStart = annotation.getTextRange().getStartOffset();
      }
      removeLookupString(completionStart, updater);

      PsiClass parent = PsiTreeUtil.findElementOfClassAtOffset(updater.getPsiFile(), completionStart, PsiClass.class, false);
      if (parent == null) return;

      List<PsiMethod> prototypes = OverrideImplementUtil.overrideOrImplementMethod(parent, baseMethod, false);
      insertGenerationInfos(completionStart, updater, OverrideImplementUtil.convert2GenerationInfos(prototypes));
    };
    Supplier<Icon> iconSupplier = () -> IconManager
      .getInstance()
      .createRowIcon(baseMethod.getIcon(0), implemented ? AllIcons.Gutter.ImplementingMethod : AllIcons.Gutter.OverridingMethod);
    return createGenerateMethodElement(baseMethod, substitutor, iconSupplier, baseClass.getName(), handler,
                                       generateDefaultMethods, targetClass);
  }

  private static void insertGenerationInfos(int completionStart,
                                            ModPsiUpdater updater,
                                            List<PsiGenerationInfo<PsiMethod>> infos) {
    List<PsiGenerationInfo<PsiMethod>> newInfos = GenerateMembersUtil
      .insertMembersAtOffset(updater.getPsiFile(), completionStart, infos);
    if (!newInfos.isEmpty()) {
      final List<PsiElement> elements = new ArrayList<>();
      for (GenerationInfo member : newInfos) {
        if (!(member instanceof TemplateGenerationInfo)) {
          ContainerUtil.addIfNotNull(elements, member.getPsiMember());
        }
      }

      newInfos.getFirst().positionCaret(updater, true);
    }
  }

  private static CommonCompletionItem createGenerateMethodElement(PsiMethod prototype,
                                                                  PsiSubstitutor substitutor,
                                                                  @UnknownNullability Supplier<Icon> icon,
                                                                  @Nullable @NlsSafe String typeText,
                                                                  CommonCompletionItem.UpdateHandler insertHandler,
                                                                  boolean generateDefaultMethod,
                                                                  PsiClass targetClass) {
    String visibility = VisibilityUtil.getVisibilityModifier(prototype.getModifierList());
    PsiType type = substitutor.substitute(prototype.getReturnType());
    String signature = signature(visibility, type, prototype.getName(), generateDefaultMethod, targetClass);
    return createGenerateMethodElement(prototype, signature, parameters(prototype, substitutor), prototype.isDeprecated(), icon, typeText,
                                       insertHandler);
  }

  /**
   * @param method     the context object of the item: the method that the item generates, or its draft
   * @param signature  the modifiers, the return type and the name of the generated method
   * @param parameters the parameter list of the generated method, as the item shows it
   */
  private static CommonCompletionItem createGenerateMethodElement(PsiMethod method,
                                                                  String signature,
                                                                  String parameters,
                                                                  boolean deprecated,
                                                                  @UnknownNullability Supplier<Icon> icon,
                                                                  @Nullable @NlsSafe String typeText,
                                                                  CommonCompletionItem.UpdateHandler insertHandler) {
    String tailText = " {...}";
    MarkupText text = MarkupText.plainText(signature + parameters)
      .highlightAll(deprecated ? MarkupText.Kind.STRIKEOUT : MarkupText.Kind.NORMAL)
      .concat(tailText, MarkupText.Kind.GRAYED);
    ModCompletionItemPresentation presentation = new ModCompletionItemPresentation(text)
      .withMainIcon(icon)
      .withDetailText(MarkupText.plainText(typeText == null ? "" : typeText));
    return lookupStrings(signature, method.getName())
      .withObject(method)
      .withPresentation(presentation)
      .withPriority(-1)
      .withAdditionalUpdater(insertHandler);
  }

  private static String parameters(PsiMethod method, PsiSubstitutor substitutor) {
    return "(" + StringUtil.join(method.getParameterList().getParameters(),
                                 p -> getShortParameterName(substitutor, p) + " " + p.getName(),
                                 ", ") + ")";
  }

  private static String getShortParameterName(PsiSubstitutor substitutor, PsiParameter p) {
    return PsiNameHelper.getShortClassName(substitutor.substitute(p.getType()).getPresentableText(false));
  }
}
