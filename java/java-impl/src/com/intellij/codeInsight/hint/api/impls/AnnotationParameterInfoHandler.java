// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hint.api.impls;

import com.intellij.codeInsight.hint.api.JavaParameterInfo;
import com.intellij.codeInsight.hint.api.ReadOnlyJavaParameterInfoHandler;
import com.intellij.codeInsight.javadoc.JavaDocInfoGenerator;
import com.intellij.codeInsight.javadoc.JavaDocInfoGeneratorFactory;
import com.intellij.ide.highlighter.JavaHighlightingColors;
import com.intellij.lang.documentation.QuickDocHighlightingHelper;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.lang.parameterInfo.ParameterInfoContext;
import com.intellij.lang.parameterInfo.ParameterInfoHandlerWithColoredSyntax;
import com.intellij.lang.parameterInfo.ParameterInfoUIContext;
import com.intellij.lang.parameterInfo.ParameterInfoUtils;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiAnnotationMemberValue;
import com.intellij.psi.PsiAnnotationMethod;
import com.intellij.psi.PsiAnnotationParameterList;
import com.intellij.psi.PsiArrayInitializerMemberValue;
import com.intellij.psi.PsiArrayType;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiNameValuePair;
import com.intellij.psi.PsiReference;
import com.intellij.psi.PsiType;
import com.intellij.psi.util.PsiTypesUtil;
import com.intellij.psi.util.TypeConversionUtil;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.text.CharArrayUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Shows the attributes of an annotation as one signature. The written attributes come first, in the written order.
 *
 * @author Maxim.Mossienko
 */
public final class AnnotationParameterInfoHandler
  extends ParameterInfoHandlerWithColoredSyntax<PsiAnnotationParameterList, AnnotationParameterInfoHandler.AttributesPresentation>
  implements ReadOnlyJavaParameterInfoHandler, DumbAware {

  @Override
  protected @NotNull String getParameterListSeparator() {
    return ",";
  }

  @Override
  protected @Nullable PsiAnnotationParameterList findParameterOwner(@NotNull PsiFile file, int offset) {
    final PsiAnnotation annotation = ParameterInfoUtils.findParentOfType(file, offset, PsiAnnotation.class);
    return annotation != null ? annotation.getParameterList() : null;
  }

  @Override
  protected @NotNull List<AttributesPresentation> buildSignaturePresentations(@NotNull PsiAnnotationParameterList parameterList) {
    if (!(parameterList.getParent() instanceof PsiAnnotation annotation)) return List.of();
    PsiClass aClass = annotation.resolveAnnotationType();
    if (aClass == null) return List.of();

    List<PsiAnnotationMethod> methods = ContainerUtil.filterIsInstance(aClass.getMethods(), PsiAnnotationMethod.class);
    if (methods.isEmpty()) return List.of();

    JavaDocInfoGenerator generator =
      JavaDocInfoGeneratorFactory.getBuilder(parameterList.getProject()).setDoHighlightSignatures(true).create();
    List<PsiAnnotationMethod> orderedMethods = AnnotationParameterInfoUtil.orderByAttributes(methods, parameterList.getAttributes());
    return List.of(new AttributesPresentation(ContainerUtil.map(orderedMethods, method -> new AttributePresentation(method, generator))));
  }

  @Override
  protected int getSignatureCurrentParameter(@NotNull AttributesPresentation signature,
                                             @NotNull PsiAnnotationParameterList parameterList,
                                             @NotNull ParameterInfoContext context) {
    CharSequence chars = context.getEditor().getDocument().getCharsSequence();
    int offset = CharArrayUtil.shiftForward(chars, context.getOffset(), " \t");
    if (offset < chars.length() && (chars.charAt(offset) == ',' || chars.charAt(offset) == ')')) {
      offset = CharArrayUtil.shiftBackward(chars, offset - 1, " \t");
    }
    PsiAnnotationMethod method = AnnotationParameterInfoUtil.findAnnotationMethod(context.getFile(), offset);
    if (method == null) return -1;
    return ContainerUtil.indexOf(signature.attributes(), attribute -> attribute.myMethod.equals(method));
  }

  @Override
  protected @NotNull Set<ParameterHtmlPresentation> getMismatchedParameters(@NotNull AttributesPresentation signature,
                                                                            @NotNull PsiAnnotationParameterList parameterList) {
    Set<ParameterHtmlPresentation> result = new HashSet<>();
    for (PsiNameValuePair pair : parameterList.getAttributes()) {
      PsiReference reference = pair.getReference();
      if (!(reference != null && reference.resolve() instanceof PsiAnnotationMethod method)) continue;
      AttributePresentation attribute = ContainerUtil.find(signature.attributes(), a -> a.myMethod.equals(method));
      PsiAnnotationMemberValue value = pair.getValue();
      if (attribute != null && value != null && !isValueAccepted(method.getReturnType(), value)) {
        result.add(attribute);
      }
    }
    return result;
  }

  private static boolean isValueAccepted(@Nullable PsiType type, @NotNull PsiAnnotationMemberValue value) {
    // Without the index, a class can stay unresolved, and an unresolved class is assignable to nothing.
    if (type == null || PsiTypesUtil.hasUnresolvedComponents(type)) return true;
    if (value instanceof PsiArrayInitializerMemberValue arrayValue) {
      return type instanceof PsiArrayType arrayType &&
             ContainerUtil.and(arrayValue.getInitializers(), initializer -> isValueAccepted(arrayType.getComponentType(), initializer));
    }
    // An array attribute also takes a single element.
    PsiType elementType = type instanceof PsiArrayType arrayType ? arrayType.getComponentType() : type;
    if (value instanceof PsiExpression expression) {
      PsiType valueType = expression.getType();
      if (valueType == null || PsiTypesUtil.hasUnresolvedComponents(valueType)) return true;
      return TypeConversionUtil.areTypesAssignmentCompatible(type, expression) ||
             TypeConversionUtil.areTypesAssignmentCompatible(elementType, expression);
    }
    if (value instanceof PsiAnnotation annotation && elementType instanceof PsiClassType classType) {
      String qualifiedName = annotation.getQualifiedName();
      PsiClass expectedClass = classType.resolve();
      return qualifiedName == null || expectedClass == null || qualifiedName.equals(expectedClass.getQualifiedName());
    }
    return true;
  }

  @Override
  public @Nullable JavaParameterInfo getParameterInfo(@NotNull PsiFile file, int offset) {
    final PsiAnnotation annotation = ParameterInfoUtils.findParentOfType(file, offset, PsiAnnotation.class);
    if (annotation == null) return null;

    PsiClass aClass = annotation.resolveAnnotationType();
    if (aClass == null) return null;

    PsiAnnotationParameterList attributeList = ParameterInfoUtils.findParentOfType(file, offset, PsiAnnotationParameterList.class);
    if (attributeList == null) return null;
    PsiNameValuePair[] attributes = attributeList.getAttributes();

    List<PsiAnnotationMethod> methodList = ContainerUtil.filterIsInstance(aClass.getMethods(), PsiAnnotationMethod.class);

    return AnnotationParameterInfoUtil.createLightJavaParameterInfo(file, offset, methodList, attributes);
  }

  /**
   * Shows the plain presentation of one annotation attribute.
   *
   * @deprecated The handler shows all attributes of an annotation as one colored signature.
   */
  @Deprecated
  public static String updateUIText(PsiAnnotationMethod p, ParameterInfoUIContext context) {
    @NonNls StringBuilder buffer = new StringBuilder();
    buffer.append(p.getReturnType().getPresentableText());
    buffer.append(" ");
    int highlightStartOffset = buffer.length();
    buffer.append(p.getName());
    int highlightEndOffset = buffer.length();
    buffer.append("()");

    if (p.getDefaultValue() != null) {
      buffer.append(" default ");
      buffer.append(p.getDefaultValue().getText());
    }

    return context.setupUIComponentPresentation(buffer.toString(), highlightStartOffset, highlightEndOffset, false, p.isDeprecated(),
                                                false, context.getDefaultParameterColor());
  }

  /// The attributes of an annotation, as one signature.
  @ApiStatus.Internal
  public static final class AttributesPresentation implements SignatureHtmlPresentation {
    private final @NotNull List<AttributePresentation> myAttributes;

    private AttributesPresentation(@NotNull List<AttributePresentation> attributes) {
      myAttributes = attributes;
    }

    @Override
    public @NotNull List<ParameterHtmlPresentation> getParameters() {
      return Collections.unmodifiableList(myAttributes);
    }

    @Override
    public boolean getDeprecated() {
      return false;
    }

    @NotNull List<AttributePresentation> attributes() {
      return myAttributes;
    }
  }

  /// An annotation attribute with its type and its default value, such as `int value = 0`.
  /// A deprecated attribute has a strikeout.
  @ApiStatus.Internal
  public static final class AttributePresentation implements ParameterHtmlPresentation {
    private final @NotNull PsiAnnotationMethod myMethod;
    private final @NotNull String myNameAndType;
    private final @Nullable String myDefaultValue;

    private AttributePresentation(@NotNull PsiAnnotationMethod method, @NotNull JavaDocInfoGenerator generator) {
      myMethod = method;
      StringBuilder buffer = new StringBuilder();
      PsiType type = method.getReturnType();
      if (type != null) {
        // Without the index, the type generator cannot resolve a class, and it drops the type arguments.
        if (DumbService.isDumb(method.getProject())) {
          buffer.append(StringUtil.escapeXmlEntities(type.getPresentableText()));
        }
        else {
          generator.generateType(buffer, type, method, false, true);
        }
        buffer.append(' ');
      }
      buffer.append(QuickDocHighlightingHelper.getStyledFragment(
        StringUtil.escapeXmlEntities(method.getName()), JavaHighlightingColors.ANNOTATION_ATTRIBUTE_NAME_ATTRIBUTES));
      myNameAndType = method.isDeprecated() ? "<strike>" + buffer + "</strike>" : buffer.toString();

      PsiAnnotationMemberValue defaultValue = method.getDefaultValue();
      myDefaultValue = defaultValue == null
                       ? null
                       : " " + QuickDocHighlightingHelper.getStyledFragment("=", JavaHighlightingColors.OPERATION_SIGN) + " " +
                         generator.getHighlightedByLexerAndEncodedAsHtmlCodeSnippet(method.getProject(), JavaLanguage.INSTANCE,
                                                                                    defaultValue.getText());
    }

    @Override
    public @NotNull String getNameAndType() {
      return myNameAndType;
    }

    @Override
    public @Nullable String getDefaultValue() {
      return myDefaultValue;
    }

    @Override
    public @Nullable TextRange getActualArgumentCodeRange() {
      return null;
    }
  }
}
