// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.lang.documentation;

import com.intellij.codeInsight.javadoc.JavaDocInfoGeneratorFactory;
import com.intellij.ide.highlighter.JavaHighlightingColors;
import com.intellij.lang.documentation.QuickDocHighlightingHelper;
import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.PsiType;
import com.intellij.psi.search.PsiElementProcessor;
import com.intellij.psi.util.MethodSignature;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.util.ArrayUtilRt;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.plugins.groovy.GroovyBundle;
import org.jetbrains.plugins.groovy.highlighter.GroovySyntaxHighlighter;
import org.jetbrains.plugins.groovy.lang.psi.api.auxiliary.modifiers.GrModifier;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrReferenceExpression;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.params.GrParameter;
import org.jetbrains.plugins.groovy.lang.psi.util.PsiUtil;
import org.jetbrains.plugins.groovy.transformations.impl.namedVariant.NamedParamData;
import org.jetbrains.plugins.groovy.transformations.impl.namedVariant.NamedParamsUtil;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class GroovyPresentationUtil {
  private static final int CONSTRAINTS_NUMBER = 2;

  public static void appendParameterPresentation(
    GrParameter parameter,
    PsiSubstitutor substitutor,
    TypePresentation typePresentation,
    StringBuilder builder,
    boolean doHighlighting
  ) {
    if (presentNamedParameters(builder, parameter, doHighlighting)) return;

    for (PsiAnnotation annotation : parameter.getModifierList().getAnnotations()) {
      appendStyledSpan(doHighlighting, builder, GroovySyntaxHighlighter.ANNOTATION, annotation.getText());
      builder.append(' ');
    }

    PsiType type = parameter.getTypeGroovy();
    type = substitutor.substitute(type);

    if (typePresentation == TypePresentation.LINK) {
      if (type != null) {
        StringBuilder typeBuilder = new StringBuilder();
        JavaDocInfoGeneratorFactory.create(parameter.getProject(), null).generateType(typeBuilder, type, parameter);
        if (doHighlighting) {
          builder.append(typeBuilder);
        }
        else {
          builder.append(StringUtil.removeHtmlTags(typeBuilder.toString(), true));
        }
      }
      else {
        appendStyledSpan(doHighlighting, builder, GroovySyntaxHighlighter.KEYWORD, GrModifier.DEF);
      }
      builder.append(' ');
      appendStyledSpan(doHighlighting, builder, GroovySyntaxHighlighter.PARAMETER, parameter.getName());
      return;
    }

    if (type != null) {
      if (typePresentation == TypePresentation.PRESENTABLE) {
        builder.append(type.getPresentableText()).append(' ').append(parameter.getName());
      }
      else if (typePresentation == TypePresentation.CANONICAL) {
        builder.append(type.getCanonicalText()).append(' ').append(parameter.getName());
      }
    }
    else {
      builder.append(parameter.getName());
      final Set<String> structural = new LinkedHashSet<>();
      for (GrReferenceExpression expression : findParameterReferences(parameter)) {
        if (!(expression.getParent() instanceof GrReferenceExpression ref)) continue;
        if (structural.size() >= CONSTRAINTS_NUMBER) { //handle too many constraints
          structural.add("...");
          break;
        }

        StringBuilder builder1 = new StringBuilder();
        builder1.append(ref.getReferenceName());
        PsiType[] argTypes = PsiUtil.getArgumentTypes(ref, true);
        if (argTypes != null) {
          builder1.append("(").append(GroovyBundle.message("parameter.hint.number.of.arguments", argTypes.length)).append(')');
        }

        structural.add(builder1.toString());
      }

      if (!structural.isEmpty()) {
        builder.append(".");
        String[] array = ArrayUtilRt.toStringArray(structural);
        if (array.length > 1) builder.append("[");
        for (int i = 0; i < array.length; i++) {
          if (i > 0) builder.append(", ");
          builder.append(array[i]);
        }
        if (array.length > 1) builder.append("]");
      }
    }
  }

  private static List<GrReferenceExpression> findParameterReferences(GrParameter parameter) {
    String name = parameter.getName();
    List<GrReferenceExpression> result = new ArrayList<>();
    PsiTreeUtil.processElements(parameter.getDeclarationScope(), GrReferenceExpression.class, new PsiElementProcessor<>() {
      @Override
      public boolean execute(@NotNull GrReferenceExpression ref) {
        if (ref.getQualifierExpression() == null && name.equals(ref.getReferenceName()) && ref.resolve() == parameter) {
          result.add(ref);
        }
        return true;
      }
    });
    return result;
  }

  public static String getSignaturePresentation(MethodSignature signature) {
    StringBuilder builder = new StringBuilder();
    builder.append(signature.getName()).append('(');
    PsiType[] types = signature.getParameterTypes();
    for (PsiType type : types) {
      builder.append(type.getPresentableText()).append(", ");
    }
    if (types.length > 0) builder.delete(builder.length() - 2, builder.length());
    builder.append(")");
    return builder.toString();
  }

  private static @NotNull StringBuilder appendStyledSpan(
    boolean doHighlighting,
    @NotNull StringBuilder buffer,
    @NotNull TextAttributesKey attributesKey,
    @Nullable String value
  ) {
    if (doHighlighting) {
      QuickDocHighlightingHelper.appendStyledFragment(buffer, value, attributesKey);
    }
    else {
      buffer.append(value);
    }
    return buffer;
  }

  private static boolean presentNamedParameters(@NotNull StringBuilder buffer, @NotNull GrParameter parameter, boolean doHighlighting) {
    List<NamedParamData> pairs = NamedParamsUtil.collectNamedParams(parameter);
    for (int i = 0; i < pairs.size(); i++) {
      NamedParamData namedParam = pairs.get(i);
      appendStyledSpan(doHighlighting, buffer, GroovySyntaxHighlighter.PARAMETER, namedParam.getName());
      appendStyledSpan(doHighlighting, buffer, JavaHighlightingColors.OPERATION_SIGN, ": ");
      appendStyledSpan(doHighlighting, buffer, GroovySyntaxHighlighter.CLASS_REFERENCE, namedParam.getType().getPresentableText());
      if (i != pairs.size() - 1) {
        appendStyledSpan(doHighlighting, buffer, JavaHighlightingColors.COMMA, ", ");
      }
    }
    return !pairs.isEmpty();
  }
}
