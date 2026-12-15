// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hint.api.impls;

import com.intellij.codeInsight.hint.api.JavaParameterInfo;
import com.intellij.codeInsight.hint.api.JavaParameterPresentation;
import com.intellij.codeInsight.hint.api.JavaSignaturePresentation;
import com.intellij.codeInsight.hint.api.ReadOnlyJavaParameterInfoHandler;
import com.intellij.codeInsight.javadoc.JavaDocInfoGenerator;
import com.intellij.codeInsight.javadoc.JavaDocInfoGeneratorFactory;
import com.intellij.ide.highlighter.JavaHighlightingColors;
import com.intellij.lang.documentation.QuickDocHighlightingHelper;
import com.intellij.lang.parameterInfo.ParameterInfoContext;
import com.intellij.lang.parameterInfo.ParameterInfoHandlerWithColoredSyntax;
import com.intellij.lang.parameterInfo.ParameterInfoUtils;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.GenericsUtil;
import com.intellij.psi.JavaTokenType;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.PsiDiamondType;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiPrimitiveType;
import com.intellij.psi.PsiReferenceParameterList;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeElement;
import com.intellij.psi.PsiTypeParameter;
import com.intellij.psi.PsiTypeParameterListOwner;
import com.intellij.psi.util.PsiTypesUtil;
import com.intellij.util.Range;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * @author Maxim.Mossienko
 */
public final class ReferenceParameterInfoHandler
  extends ParameterInfoHandlerWithColoredSyntax<PsiReferenceParameterList, ReferenceParameterInfoHandler.TypeParametersPresentation>
  implements ReadOnlyJavaParameterInfoHandler {

  @Override
  protected @NotNull String getParameterListSeparator() {
    return ",";
  }

  @Override
  protected @Nullable PsiReferenceParameterList findParameterOwner(@NotNull PsiFile file, int offset) {
    return ParameterInfoUtils.findParentOfType(file, offset, PsiReferenceParameterList.class);
  }

  @Override
  protected @NotNull List<TypeParametersPresentation> buildSignaturePresentations(@NotNull PsiReferenceParameterList referenceParameterList) {
    PsiTypeParameter[] typeParameters = getTypeParameters(referenceParameterList);
    if (typeParameters == null) return List.of();
    JavaDocInfoGenerator typeGenerator =
      JavaDocInfoGeneratorFactory.getBuilder(referenceParameterList.getProject()).setDoHighlightSignatures(true).create();
    return List.of(new TypeParametersPresentation(
      ContainerUtil.map(typeParameters, typeParameter -> new TypeParameterPresentation(typeParameter, typeGenerator))));
  }

  /// The type parameters do not depend on the type arguments, so a change of the file does not change the presentation.
  @Override
  protected boolean getRebuildSignaturesOnFileChange() {
    return false;
  }

  @Override
  protected int getSignatureCurrentParameter(@NotNull TypeParametersPresentation signature,
                                             @NotNull PsiReferenceParameterList referenceParameterList,
                                             @NotNull ParameterInfoContext context) {
    int index = getCurrentParameterIndex(referenceParameterList, context.getOffset());
    return index < signature.getParameters().size() ? index : -1;
  }

  @Override
  protected @NotNull Set<ParameterHtmlPresentation> getMismatchedParameters(@NotNull TypeParametersPresentation signature,
                                                                            @NotNull PsiReferenceParameterList referenceParameterList) {
    if (!(referenceParameterList.getParent() instanceof PsiJavaCodeReferenceElement ref)) return Set.of();
    PsiTypeElement[] typeArguments = referenceParameterList.getTypeParameterElements();
    PsiSubstitutor substitutor = ref.advancedResolve(false).getSubstitutor();
    Set<ParameterHtmlPresentation> result = new HashSet<>();
    List<TypeParameterPresentation> parameters = signature.typeParameters();
    for (int i = 0; i < parameters.size() && i < typeArguments.length; i++) {
      PsiTypeParameter typeParameter = parameters.get(i).myTypeParameter;
      PsiType typeArgument = typeArguments[i].getType();
      if (!typeParameter.isValid() || PsiTypesUtil.hasUnresolvedComponents(typeArgument) || typeArgument instanceof PsiDiamondType) continue;
      if (typeArgument instanceof PsiPrimitiveType ||
          GenericsUtil.findTypeParameterBoundError(typeParameter, typeParameter.getExtendsListTypes(), substitutor, ref, false) != null) {
        result.add(parameters.get(i));
      }
    }
    return result;
  }

  private static int getCurrentParameterIndex(@NotNull PsiReferenceParameterList referenceParameterList, int offset) {
    return ParameterInfoUtils.getCurrentParameterIndex(referenceParameterList.getNode(), offset, JavaTokenType.COMMA);
  }

  private static @NotNull PsiTypeParameter @Nullable [] getTypeParameters(PsiReferenceParameterList referenceParameterList) {
    if (!(referenceParameterList.getParent() instanceof PsiJavaCodeReferenceElement ref)) return null;
    final PsiElement psiElement = ref.resolve();
    if (!(psiElement instanceof PsiTypeParameterListOwner)) return null;

    final PsiTypeParameter[] typeParams = ((PsiTypeParameterListOwner)psiElement).getTypeParameters();
    if (typeParams.length == 0) return null;
    return typeParams;
  }

  @Override
  public @Nullable JavaParameterInfo getParameterInfo(@NotNull PsiFile file, int offset) {
    final PsiReferenceParameterList referenceParameterList =
      ParameterInfoUtils.findParentOfType(file, offset, PsiReferenceParameterList.class);
    if (referenceParameterList == null) return null;

    PsiTypeParameter[] typeParameters = getTypeParameters(referenceParameterList);
    if (typeParameters == null) return null;

    int index = getCurrentParameterIndex(referenceParameterList, offset);
    return createLightJavaParameterInfo(typeParameters, index == -1 ? null : index);
  }

  private static @NotNull JavaParameterInfo createLightJavaParameterInfo(PsiTypeParameter @NotNull [] typeParameters,
                                                                         @Nullable Integer currentParameterIndex) {
    List<@NotNull UIPresentation> parameterPresentation =
      ContainerUtil.map(typeParameters, typeParameter -> getTypeParameterPresentation(typeParameter));

    StringBuilder buffer = new StringBuilder();
    List<JavaParameterPresentation> parameterPresentationList = new ArrayList<>(parameterPresentation.size());

    for (int i = 0; i < typeParameters.length; i++) {
      int highlightStartOffset = buffer.length();
      parameterPresentationList.add(new JavaParameterPresentation(
        new Range<>(highlightStartOffset, highlightStartOffset + parameterPresentation.get(i).highlightEndOffset), null)
      );
      buffer.append(parameterPresentation.get(i).label());
      if (i < typeParameters.length - 1) buffer.append(", ");
    }

    return new JavaParameterInfo(
      List.of(new JavaSignaturePresentation(buffer.toString(), parameterPresentationList, currentParameterIndex)),
      null,
      currentParameterIndex
    );
  }

  private static @NotNull UIPresentation getTypeParameterPresentation(PsiTypeParameter typeParameter) {
    @NonNls StringBuilder buffer = new StringBuilder();
    buffer.append(typeParameter.getName());
    int highlightEndOffset = buffer.length();
    buffer.append(" extends ");
    buffer.append(StringUtil.join(
      Arrays.asList(typeParameter.getSuperTypes()),
      t -> t.getPresentableText(), ", "));
    UIPresentation presentation = new UIPresentation(buffer.toString(), highlightEndOffset);
    return presentation;
  }

  private record UIPresentation(String label, int highlightEndOffset) {
  }

  /// The type parameters of a class or a method, as one signature.
  @ApiStatus.Internal
  public static final class TypeParametersPresentation implements SignatureHtmlPresentation {
    private final @NotNull List<TypeParameterPresentation> myParameters;

    private TypeParametersPresentation(@NotNull List<TypeParameterPresentation> parameters) {
      myParameters = parameters;
    }

    @Override
    public @NotNull List<ParameterHtmlPresentation> getParameters() {
      return Collections.unmodifiableList(myParameters);
    }

    @NotNull List<TypeParameterPresentation> typeParameters() {
      return myParameters;
    }

    @Override
    public boolean getDeprecated() {
      return false;
    }
  }

  /// A type parameter with its bounds, such as `T extends Number`.
  @ApiStatus.Internal
  public static final class TypeParameterPresentation implements ParameterHtmlPresentation {
    private final @NotNull PsiTypeParameter myTypeParameter;
    private final @NotNull String myNameAndType;

    private TypeParameterPresentation(@NotNull PsiTypeParameter typeParameter, @NotNull JavaDocInfoGenerator typeGenerator) {
      myTypeParameter = typeParameter;
      StringBuilder buffer = new StringBuilder();
      buffer.append(QuickDocHighlightingHelper.getStyledFragment(
        StringUtil.escapeXmlEntities(StringUtil.notNullize(typeParameter.getName())),
        typeGenerator.getHighlightingManager().getTypeParameterNameAttributes()));
      buffer.append(' ').append(QuickDocHighlightingHelper.getStyledFragment("extends", JavaHighlightingColors.KEYWORD)).append(' ');
      PsiClassType[] superTypes = typeParameter.getSuperTypes();
      for (int i = 0; i < superTypes.length; i++) {
        if (i > 0) buffer.append(QuickDocHighlightingHelper.getStyledFragment(" &amp; ", JavaHighlightingColors.OPERATION_SIGN));
        typeGenerator.generateType(buffer, superTypes[i], typeParameter, false, true);
      }
      myNameAndType = buffer.toString();
    }

    @Override
    public @NotNull String getNameAndType() {
      return myNameAndType;
    }

    @Override
    public @Nullable String getDefaultValue() {
      return null;
    }

    @Override
    public @Nullable TextRange getActualArgumentCodeRange() {
      return null;
    }
  }
}
