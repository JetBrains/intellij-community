// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.documentation;

import com.intellij.lang.documentation.DocumentationProvider;
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors;
import com.intellij.openapi.editor.Editor;
import com.intellij.python.sdk.backend.PythonInterpreterDetails;
import com.intellij.python.sdk.backend.PythonInterpreter;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.text.HtmlBuilder;
import com.intellij.openapi.util.text.HtmlChunk;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileSystemItem;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.PsiReference;
import com.intellij.psi.ResolveResult;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.QualifiedName;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.PyTokenTypes;
import com.jetbrains.python.PythonDialectsTokenSetProvider;
import com.jetbrains.python.PythonRuntimeService;
import com.jetbrains.python.ast.PyAstSingleStarParameter;
import com.jetbrains.python.ast.PyAstSlashParameter;
import com.jetbrains.python.codeInsight.controlflow.ScopeOwner;
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil;
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider;
import com.jetbrains.python.documentation.docstrings.DocStringUtil;
import com.jetbrains.python.highlighting.PyHighlighter;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyArgumentList;
import com.jetbrains.python.psi.PyAssignmentStatement;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyDecoratable;
import com.jetbrains.python.psi.PyDecorator;
import com.jetbrains.python.psi.PyDecoratorList;
import com.jetbrains.python.psi.PyDocStringOwner;
import com.jetbrains.python.psi.PyElementGenerator;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyKeywordArgument;
import com.jetbrains.python.psi.PyNamedParameter;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.PySubscriptionExpression;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.PyTypeAliasStatement;
import com.jetbrains.python.psi.PyTypeParameter;
import com.jetbrains.python.psi.PyTypeParameterListOwner;
import com.jetbrains.python.psi.PyTypedElement;
import com.jetbrains.python.psi.PyUtil;
import com.jetbrains.python.psi.impl.ParamHelper;
import com.jetbrains.python.psi.impl.PyBuiltinCache;
import com.jetbrains.python.psi.impl.PyClassImpl;
import com.jetbrains.python.psi.resolve.PyResolveContext;
import com.jetbrains.python.psi.resolve.QualifiedNameFinder;
import com.jetbrains.python.psi.types.PyCallableParameter;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyInferredVarianceJudgment;
import com.jetbrains.python.psi.types.PyTupleType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.PyTypeRendererFeature;
import com.jetbrains.python.psi.types.PyTypeVarType;
import com.jetbrains.python.psi.types.PyTypeVisitor;
import com.jetbrains.python.psi.types.PyVariance;
import com.jetbrains.python.psi.types.TypeEvalContext;
import one.util.streamex.StreamEx;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import static com.jetbrains.python.documentation.PyDocSignaturesHighlighterKt.functionNameTextAttribute;
import static com.jetbrains.python.documentation.PyDocSignaturesHighlighterKt.highlightExpressionText;
import static com.jetbrains.python.documentation.PyDocSignaturesHighlighterKt.paramNameTextAttribute;
import static com.jetbrains.python.documentation.PyDocSignaturesHighlighterKt.styledReference;
import static com.jetbrains.python.documentation.PyDocSignaturesHighlighterKt.styledSpan;
import static com.jetbrains.python.documentation.PyTypeRenderer.findReferenceOrTypeParameter;
import static com.jetbrains.python.psi.PyUtil.as;
import static com.jetbrains.python.psi.types.PyInferredVarianceJudgment.isEffectivelyInvariant;

/**
 * Provides quick docs for classes, methods, and functions.
 * Generates documentation stub
 */
public class PythonDocumentationProvider implements DocumentationProvider {
  public static final String DOCUMENTATION_CONFIGURABLE_ID = "com.jetbrains.python.documentation.PythonDocumentationConfigurable";

  private static final int RETURN_TYPE_WRAPPING_THRESHOLD = 80;
  private static final int TYPE_LINE_WIDTH = 80;

  // provides ctrl+hover info
  @Override
  public @Nullable @Nls String getQuickNavigateInfo(PsiElement element, @NotNull PsiElement originalElement) {
    final PsiElement referenceElement = originalElement.getParent(); // identifier -> expression
    for (PythonDocumentationQuickInfoProvider point : PythonDocumentationQuickInfoProvider.EP_NAME.getExtensions()) {
      final String info = point.getQuickInfo(referenceElement);
      if (info != null) {
        return info;
      }
    }

    final TypeEvalContext context = TypeEvalContext.userInitiated(referenceElement.getProject(), referenceElement.getContainingFile());

    if (element instanceof PyFunction function) {
      final HtmlBuilder result = new HtmlBuilder();

      final PyClass cls = function.getContainingClass();
      if (cls != null) {
        final String clsName = cls.getName();
        if (clsName != null) {
          result.append(styledSpan(PyPsiBundle.message("QDOC.class"), PyHighlighter.PY_KEYWORD));
          result.nbsp();
          result.append(styledSpan(clsName, PyHighlighter.PY_CLASS_DEFINITION));
          result.br();
          // It would be nice to have class import info here, but we don't know the ctrl+hovered reference and context
        }
      }

      return result
        .append(describeDecorators(function, HtmlChunk.text(", ")))
        .append(describeFunction(function, context, true))
        .toString();
    }
    else if (element instanceof PyClass cls) {
      final HtmlBuilder result = new HtmlBuilder();
      return result
        .append(describeDecorators(cls, HtmlChunk.text(", ")))
        .append(describeClass(cls, context))
        .toString();
    }
    else if (element instanceof PsiDirectory directory) {
      return PyPsiBundle.message("QDOC.directory.name", directory.getName());
    }
    else if (element instanceof PsiFile file) {
      return PyPsiBundle.message("QDOC.file.name", file.getName());
    }
    else if (element instanceof PyExpression) {
      return describeExpression((PyExpression)element, referenceElement, context);
    }
    else if (element instanceof PyTypeParameter typeParameter) {
      return PyPsiBundle.message("QDOC.type.parameter.name", describeTypeParameter(typeParameter, originalElement, context));
    }
    else if (element instanceof PyTypeAliasStatement typeAliasStatement) {
      return describeTypeAlias(typeAliasStatement, context, true).toString();
    }
    return null;
  }

  static @NotNull HtmlChunk describeFunction(@NotNull PyFunction function,
                                             @NotNull TypeEvalContext context,
                                             boolean forTooltip) {
    return HtmlChunk.raw(describeFunctionWithTypes(function, context, forTooltip));
  }

  static @NotNull HtmlChunk describeTarget(@NotNull PyTargetExpression target,
                                           @Nullable PsiElement originalElement,
                                           @NotNull TypeEvalContext context) {
    final HtmlBuilder result = new HtmlBuilder();
    result.append(styledSpan(StringUtil.notNullize(target.getName()), DefaultLanguageHighlighterColors.IDENTIFIER));
    result.append(styledSpan(": ", PyHighlighter.PY_OPERATION_SIGN));
    PyType type = context.getType(target);
    result.append(styledSpan(layoutTypeWithLinks(type, target, target, context, result.toString(), 0), PyHighlighter.PY_ANNOTATION));

    // Can return not physical elements such as foo()[0] for assignments like x, _ = foo()
    final PyExpression value = target.findAssignedValue();
    if (value != null) {
      result.append(styledSpan(" = ", PyHighlighter.PY_OPERATION_SIGN));
      final String initializerText = value.getText();
      final int index = value.getText().indexOf("\n");
      if (index < 0) {
        result.append(highlightExpressionText(initializerText, value));
      }
      else {
        result.append(highlightExpressionText(initializerText.substring(0, index), value));
        result.append(styledSpan("...", PyHighlighter.PY_DOT));
      }
      if (type instanceof PyClassType classType && PyTypingTypeProvider.TYPE_VAR.equals(classType.getClassQName())) {
        Ref<PyType> typeRef = PyTypingTypeProvider.getType(value, context);
        if (typeRef != null && typeRef.get() instanceof PyTypeVarType valueType) {
          PyTypedElement refExpr = findReferenceOrTypeParameter(originalElement);
          if (refExpr != null) {
            if (isEffectivelyInvariant(refExpr, context)) {
              if (valueType.getVariance() != PyVariance.INVARIANT) {
                String varianceStr = PyVariance.INVARIANT.name().toLowerCase(Locale.ROOT); //NON-NLS
                result.append(styledSpan(" # treated as " + varianceStr, PyHighlighter.PY_LINE_COMMENT)); //NON-NLS
              }
            }
            else if (valueType.getVariance() == PyVariance.INFER_VARIANCE) {
              PyVariance inferredVariance = PyInferredVarianceJudgment.getDeclaredOrInferredVariance(refExpr, context);
              if (inferredVariance != null) {
                String varianceStr = inferredVariance.name().toLowerCase(Locale.ROOT); //NON-NLS
                result.append(styledSpan(" # inferred as " + varianceStr, PyHighlighter.PY_LINE_COMMENT)); //NON-NLS
              }
            }
          }
        }
      }
    }
    return result.toFragment();
  }

  static @NotNull HtmlChunk describeParameter(@NotNull PyNamedParameter parameter, @NotNull TypeEvalContext context) {
    final HtmlBuilder result = new HtmlBuilder();
    result.append(styledSpan(StringUtil.notNullize(parameter.getName()), paramNameTextAttribute(parameter.isSelf())));
    result.append(styledSpan(": ", PyHighlighter.PY_OPERATION_SIGN));
    result.append(styledSpan(layoutTypeWithLinks(context.getType(parameter), parameter, parameter, context, result.toString(), 0),
                             PyHighlighter.PY_ANNOTATION));
    return result.toFragment();
  }

  static @NotNull HtmlChunk describeTypeParameterList(@NotNull PyTypeParameterListOwner typeParameterListOwner,
                                                      boolean showVariance,
                                                      @NotNull TypeEvalContext context) {
    return new PyTypeRenderer.RichDocumentation(context, typeParameterListOwner).describeTypeParameterList(typeParameterListOwner,
                                                                                                           showVariance,
                                                                                                           PythonDocumentationProvider::formatTypeWithLinks,
                                                                                                           context);
  }

  static @NotNull HtmlChunk describeTypeParameter(@NotNull PyTypeParameter typeParameter,
                                                  @Nullable PsiElement originalElement,
                                                  @NotNull TypeEvalContext context) {
    // Without an original element, the declaration itself is the element, as when the caret is on it.
    PsiElement element = originalElement != null ? originalElement : typeParameter;
    return new PyTypeRenderer.RichDocumentation(context, element).describeTypeParameter(typeParameter, element,
                                                                                         true, true,
                                                                                         PythonDocumentationProvider::formatTypeWithLinks,
                                                                                         context);
  }

  static @NotNull HtmlChunk describeTypeAlias(@NotNull PyTypeAliasStatement typeAliasStatement,
                                              @NotNull TypeEvalContext context,
                                              boolean forTooltip) {
    HtmlBuilder result = new HtmlBuilder();
    result.append(styledSpan("type ", PyHighlighter.PY_KEYWORD)); //NON-NLS
    result.append(styledSpan(StringUtil.notNullize(typeAliasStatement.getName()), DefaultLanguageHighlighterColors.IDENTIFIER));
    result.append(describeTypeParameterList(typeAliasStatement, true, context));
    PyExpression typeExpression = typeAliasStatement.getTypeExpression();
    if (typeExpression != null) {
      result.append(styledSpan(" = ", PyHighlighter.PY_OPERATION_SIGN));
      PyType aliasedType = Ref.deref(PyTypingTypeProvider.getType(typeExpression, context));
      HtmlChunk renderedType = forTooltip
                               ? formatTypeWithLinks(aliasedType, typeExpression, typeAliasStatement, context)
                               : layoutTypeWithLinks(aliasedType, typeExpression, typeAliasStatement, context, result.toString(), 0);
      result.append(styledSpan(renderedType, PyHighlighter.PY_ANNOTATION));
    }
    return result.toFragment();
  }

  private static @NlsSafe @NotNull String describeFunctionWithTypes(@NotNull PyFunction function,
                                                                    @NotNull TypeEvalContext context,
                                                                    boolean forTooltip) {
    final StringBuilder result = new StringBuilder();
    int firstParamOffset = 0;
    // TODO wrapping of long signatures

    if (function.isAsync()) {
      result.append(styledSpan("async ", PyHighlighter.PY_KEYWORD)); //NON-NLS
      firstParamOffset += "async ".length();
    }
    result.append(styledSpan("def ", PyHighlighter.PY_KEYWORD)); //NON-NLS
    firstParamOffset += "def ".length();

    final String funcName = StringUtil.notNullize(function.getName(), PyNames.UNNAMED_ELEMENT);

    firstParamOffset += funcName.length();
    result.append(styledSpan(funcName, functionNameTextAttribute(function, funcName)));

    var typeParameterListDescription = describeTypeParameterList(function, false, context);
    result.append(typeParameterListDescription);
    firstParamOffset += StringUtil.stripHtml(typeParameterListDescription.toString(), false).length();

    result.append(styledSpan("(", PyHighlighter.PY_PARENTHS));
    firstParamOffset++;

    boolean first = true;
    boolean firstIsSelf = false;
    final List<PyCallableParameter> parameters = function.getParameters(context);
    PyElementGenerator elementGenerator = PyElementGenerator.getInstance(function.getProject());
    for (PyCallableParameter parameter : parameters) {
      boolean isSelf = parameter.isSelf();
      if (!first) {
        result.append(styledSpan(",", PyHighlighter.PY_COMMA));
        if (forTooltip || firstIsSelf && parameters.size() == 2) {
          result.append(" ");
        }
        else {
          result.append("\n");
          // alignment
          StringUtil.repeatSymbol(result, ' ', firstParamOffset);
        }
      }
      else {
        firstIsSelf = isSelf;
      }

      String paramName = parameter.getName();
      PyType paramType = parameter.getType(context);
      final PyNamedParameter named = as(parameter.getParameter(), PyNamedParameter.class);
      boolean showType = true;
      if (parameter.isPositionalContainer()) {
        paramName = "*" + StringUtil.notNullize(paramName, "args"); //NON-NLS
        final PyTupleType tupleType = as(paramType, PyTupleType.class);
        if (tupleType != null) {
          paramType = tupleType.getIteratedItemType();
        }
      }
      else if (parameter.isKeywordContainer()) {
        paramName = "**" + StringUtil.notNullize(paramName, "kwargs"); //NON-NLS
        final PyClassType genericType = as(paramType, PyClassType.class);
        if (genericType != null && genericType.isParameterized() &&
            genericType.getPyClass() == PyBuiltinCache.getInstance(function).getClass("dict")) {
          final List<PyType> typeParams = genericType.getTypeArguments();
          paramType = typeParams.size() == 2 ? typeParams.get(1) : null;
        }
      }
      else if (parameter.isPositionOnlySeparator()) {
        paramName = PyAstSlashParameter.TEXT;
        showType = false;
      }
      else if (parameter.isKeywordOnlySeparator()) {
        paramName = PyAstSingleStarParameter.TEXT;
        showType = false;
      }
      else {
        paramName = StringUtil.notNullize(paramName, PyNames.UNNAMED_ELEMENT);
        // Don't show a type for "self" unless it's explicitly annotated
        showType = !isSelf || (named != null && new PyTypingTypeProvider().getParameterType(named, function, context) != null);
      }

      result.append(styledSpan(paramName, paramNameTextAttribute(isSelf)));
      if (showType) {
        result.append(styledSpan(": ", PyHighlighter.PY_OPERATION_SIGN));
        HtmlChunk renderedType = forTooltip
                                 ? formatTypeWithLinks(paramType, named, function, context)
                                 : layoutTypeWithLinks(paramType, named, function, context, result.toString(), firstParamOffset);
        result.append(styledSpan(renderedType, PyHighlighter.PY_ANNOTATION));
      }

      final String signature = ParamHelper.getDefaultValuePartInSignature(parameter.getDefaultValueText(), showType);
      if (signature != null) {
        @SuppressWarnings("RegExpRepeatedSpace") final String delimiter = showType ? " = " : "=";
        final String[] parts = signature.split(delimiter);
        if (parts.length == 2) {
          result.append(styledSpan(delimiter, PyHighlighter.PY_OPERATION_SIGN));
          PyExpression defaultValue = parameter.getDefaultValue() != null ?
                                      parameter.getDefaultValue() :
                                      elementGenerator.createExpressionFromText(LanguageLevel.forElement(function),
                                                                                parameter.getDefaultValueText());
          result.append(highlightExpressionText(parts[1], defaultValue));
        }
      }
      first = false;
    }

    result.append(styledSpan(")", PyHighlighter.PY_PARENTHS));

    if (!forTooltip && PyTypeLayout.lastLineWidth(result.toString()) > RETURN_TYPE_WRAPPING_THRESHOLD) {
      result.append("\n ");
    }
    final PyType returnType = context.getReturnType(function);
    result.append(HtmlChunk.text(" -> "));
    HtmlChunk renderedReturnType = forTooltip
                                   ? formatTypeWithLinks(returnType, function, function, context)
                                   : layoutTypeWithLinks(returnType, function, function, context, result.toString(), 0);
    result.append(styledSpan(renderedReturnType, PyHighlighter.PY_ANNOTATION));
    return result.toString();
  }

  private static @Nullable @Nls String describeExpression(@NotNull PyExpression expression,
                                                          @NotNull PsiElement originalElement,
                                                          @NotNull TypeEvalContext context) {
    final String name = expression.getName();
    if (name != null) {
      final HtmlBuilder result = new HtmlBuilder();
      if (expression instanceof PyNamedParameter) {
        final PyFunction function = PsiTreeUtil.getParentOfType(expression, PyFunction.class);
        if (function != null) {
          final String functionName = function.getName();
          if (function.getContainingClass() == null) {
            result.append(PyPsiBundle.message("QDOC.parameter.of.function.name", name, functionName));
          }
          else {
            result.append(PyPsiBundle.message("QDOC.parameter.of.method.name", name, functionName));
          }
        }
        else {
          result.append(PyPsiBundle.message("QDOC.parameter.name", name));
        }
      }
      else {
        result.append(PyPsiBundle.message("QDOC.variable.name", name));
      }

      if (originalElement instanceof PyTypedElement typedElement) {
        final PyType type = context.getType(typedElement);
        final HtmlChunk formattedType = formatTypeWithLinks(type, typedElement, typedElement, context);
        result.br().appendRaw(PyPsiBundle.message("QDOC.inferred.type.name", formattedType));
      }
      return result.toString();
    }
    return null;
  }

  /**
   * Render a type in a human-readable format.
   * <p>
   * The format is our own compact representation of types, intended to be used in inspection warnings,
   * documentation, and other user-facing messages. It's not PEP-484 compatible.
   * In particular callables are rendered as {@code (p1: T1, p2: T2, ...) -> R}, not as {@code Callable[[T1, T2, ...], R]}.
   * The type of a function also shows the function name: {@code def f(p1: T1) -> R}.
   * A substitution can rebuild a function type as a plain callable type. That type shows no name, as in most bound methods.
   * A parameter with a default value shows {@code = ...}: {@code (p1: T1 = ...) -> R}.
   * To render a type as a valid expression for a type annotation use {@link #getTypeHint(PyType, TypeEvalContext)}.
   *
   * @param type    the type to render
   * @param context TypeEvalContext instance to infer extra types with
   * @return string representation of the type
   * @see #getTypeHint(PyType, TypeEvalContext)
   */
  public static @NotNull @NlsSafe String getTypeName(@Nullable PyType type, @NotNull TypeEvalContext context) {
    return PyTypeVisitor.visit(type, new PyTypeRenderer.Documentation(context, EnumSet.noneOf(PyTypeRendererFeature.class))).toString();
  }

  /**
   * Render a type in a human-readable format, enabling additional rendering features of {@link PyTypeRenderer}.
   *
   * @param type     the type to render
   * @param context  TypeEvalContext instance to infer extra types with
   * @param features additional rendering features to enable
   * @return string representation of the type
   * @see PyTypeRendererFeature
   */
  @ApiStatus.Experimental
  public static @NotNull @NlsSafe String getTypeName(@Nullable PyType type,
                                                     @NotNull TypeEvalContext context,
                                                     PyTypeRendererFeature @NotNull ... features) {
    EnumSet<PyTypeRendererFeature> featureSet = features.length == 0 ? EnumSet.noneOf(PyTypeRendererFeature.class) : EnumSet.copyOf(Arrays.asList(features));
    return PyTypeVisitor.visit(type, new PyTypeRenderer.Documentation(context, featureSet)).toString();
  }

  /**
   * Render a type as HTML with the same highlighting as {@link #getTypeNameWithLinks}, but without links.
   * The lines of a long type are broken to fit in {@link #TYPE_LINE_WIDTH} columns.
   * The lines are separated by {@code \n} and indented with spaces.
   *
   * @param type    the type to render
   * @param context TypeEvalContext instance to infer extra types with
   * @param anchor  element the type belongs to, used to resolve class names to their declarations
   * @return HTML representation of the type, on one or more lines
   */
  @ApiStatus.Internal
  public static @NotNull @NlsSafe String getMultilineHighlightedTypeName(@Nullable PyType type,
                                                                         @NotNull TypeEvalContext context,
                                                                         @NotNull PsiElement anchor) {
    HtmlChunk renderedType = Objects.requireNonNull(PyTypeVisitor.visit(type, new PyTypeRenderer.HighlightedDocumentation(context, anchor)));
    return PyTypeLayout.layout(renderedType, TYPE_LINE_WIDTH, 0, 0, true);
  }

  /**
   * Render a type in PEP-484 compliant format, in other words, as a valid expression intended to be used inside type annotations.
   * <p>
   * The format is described in the <a href="https://typing.python.org/en/latest/spec/annotations.html">typing specification</a>.
   *
   * @param type    the type to render
   * @param context TypeEvalContext instance to infer extra types with
   * @return PEP-484 compatible representation of the type
   */
  public static @NotNull String getTypeHint(@Nullable PyType type, @NotNull TypeEvalContext context) {
    return PyTypeVisitor.visit(type, new PyTypeRenderer.TypeHint(context, EnumSet.noneOf(PyTypeRendererFeature.class))).toString();
  }

  /**
   * Render a type in PEP 484 compliant format, similarly to {@link #getTypeHint}, but with all names expanded to fully qualified.
   * <p>
   * For instance, this method will return {@code collections.defaultdict[str, main.MyClass]} instead of just
   * {@code defaultdict[str, MyClass]}.
   *
   * @param type    the type to render
   * @param context TypeEvalContext instance to infer extra types with
   * @return PEP-484 compatible representation of the type with fully qualified names
   */
  @ApiStatus.Experimental
  public static @NotNull String getFullyQualifiedTypeHint(@Nullable PyType type, @NotNull TypeEvalContext context) {
    return PyTypeVisitor.visit(type, new PyTypeRenderer.TypeHint(context, EnumSet.of(PyTypeRendererFeature.USE_FQN))).toString();
  }

  /**
   * Render a type in a human-readable format, with additional verbose features of {@link PyTypeRenderer},
   * such as displaying TypeVar bounds inline in the {@code T <: MyClass} format.
   *
   * @param type    the type to render
   * @param context TypeEvalContext instance to infer extra types with
   * @return string representation of the type
   */
  public static @NotNull String getVerboseTypeName(@Nullable PyType type, @NotNull TypeEvalContext context) {
    return getTypeName(type, context, PyTypeRendererFeature.TYPE_VAR_BOUNDS);
  }

  /**
   * Render a type as HTML the same way as {@link #getTypeName(PyType, TypeEvalContext)}, but with class names
   * turned into highlighted links that are clickable from an editor tooltip (e.g. an inspection hover).
   * <p>
   * The resulting markup matches Quick Documentation styling (builtins are highlighted, etc.), but the links use
   * the {@code #element/<fqn>} format navigable from tooltips rather than the {@code psi_element://} protocol.
   *
   * @param type     the type to render
   * @param context  TypeEvalContext instance to infer extra types with
   * @param anchor   element the type belongs to, used to resolve class names to their declarations
   * @param features additional rendering features to enable
   * @return HTML representation of the type with navigable, highlighted class links
   */
  public static @NotNull @NlsSafe String getTypeNameWithLinks(@Nullable PyType type,
                                                              @NotNull TypeEvalContext context,
                                                              @NotNull PsiElement anchor,
                                                              PyTypeRendererFeature @NotNull ... features) {
    EnumSet<PyTypeRendererFeature> featureSet = features.length == 0 ? EnumSet.noneOf(PyTypeRendererFeature.class) : EnumSet.copyOf(Arrays.asList(features));
    return PyTypeVisitor.visit(type, new PyTypeRenderer.TooltipDocumentation(context, anchor, featureSet)).toString();
  }

  /**
   * Same as {@link #getTypeNameWithLinks(PyType, TypeEvalContext, PsiElement, PyTypeRendererFeature...)} with the verbose
   * features enabled (see {@link #getVerboseTypeName(PyType, TypeEvalContext)}).
   */
  public static @NotNull @NlsSafe String getVerboseTypeNameWithLinks(@Nullable PyType type,
                                                                     @NotNull TypeEvalContext context,
                                                                     @NotNull PsiElement anchor) {
    return getTypeNameWithLinks(type, context, anchor, PyTypeRendererFeature.TYPE_VAR_BOUNDS);
  }

  /**
   * @param type      type which description will be calculated.
   *                  Description is the same as {@link PythonDocumentationProvider#getTypeName(PyType, TypeEvalContext)} gives but
   *                  types are converted to links.
   * @param typeOwner element that has the given type, can be {@code null} for synthetic parameters
   * @param context   type evaluation context
   * @param anchor    anchor element
   */
  private static @NotNull HtmlChunk formatTypeWithLinks(@Nullable PyType type,
                                                        @Nullable PyTypedElement typeOwner,
                                                        @NotNull PsiElement anchor,
                                                        @NotNull TypeEvalContext context) {
    if (typeOwner instanceof PyTargetExpression) {
      if (typeOwner.getParent() instanceof PyAssignmentStatement assignment &&
          PyTypingTypeProvider.isExplicitTypeAlias(assignment, context)) {
        return styledSpan("TypeAlias", PyHighlighter.PY_ANNOTATION);
      }
    }
    return Objects.requireNonNull(PyTypeVisitor.visit(type, new PyTypeRenderer.RichDocumentation(context, anchor)));
  }

  /**
   * Same as {@link #formatTypeWithLinks}, but breaks the lines of a long type to fit in {@link #TYPE_LINE_WIDTH} columns.
   * The output is for a {@code <pre>} element.
   *
   * @param precedingHtml the HTML before the type, which gives the column where the type starts
   * @param indent        the column where the next lines of the type start, before their nesting level
   */
  private static @NotNull HtmlChunk layoutTypeWithLinks(@Nullable PyType type,
                                                        @Nullable PyTypedElement typeOwner,
                                                        @NotNull PsiElement anchor,
                                                        @NotNull TypeEvalContext context,
                                                        @NotNull String precedingHtml,
                                                        int indent) {
    HtmlChunk renderedType = formatTypeWithLinks(type, typeOwner, anchor, context);
    int startColumn = PyTypeLayout.lastLineWidth(precedingHtml);
    return HtmlChunk.raw(PyTypeLayout.layout(renderedType, TYPE_LINE_WIDTH, startColumn, indent, true));
  }

  static @NotNull HtmlChunk describeDecorators(@NotNull PyDecoratable decoratable,
                                               @NotNull HtmlChunk separator) {
    final HtmlBuilder result = new HtmlBuilder();
    final PyDecoratorList decoratorList = decoratable.getDecoratorList();
    if (decoratorList != null) {
      boolean first = true;

      for (PyDecorator decorator : decoratorList.getDecorators()) {
        if (!first) {
          result.append(separator);
        }
        result.appendRaw(describeDecorator(decorator).toString());
        first = false;
      }
    }
    if (!result.isEmpty()) {
      result.br();
    }
    return result.toFragment();
  }

  static @NotNull List<@Nls String> describeDecoratorLines(@NotNull PyDecoratable decoratable) {
    final PyDecoratorList decoratorList = decoratable.getDecoratorList();
    if (decoratorList == null) {
      return List.of();
    }
    return ContainerUtil.map(decoratorList.getDecorators(), decorator -> describeDecorator(decorator).toString());
  }

  static @NotNull HtmlChunk describeClass(@NotNull PyClass cls,
                                          @NotNull TypeEvalContext context) {
    final HtmlBuilder result = new HtmlBuilder();
    final @NlsSafe String name = StringUtil.notNullize(cls.getName(), PyNames.UNNAMED_ELEMENT);
    result.append(styledSpan("class ", PyHighlighter.PY_KEYWORD)); //NON-NLS
    result.append(styledSpan(name, PyHighlighter.PY_CLASS_DEFINITION));

    result.append(describeTypeParameterList(cls, true, context));

    final PyExpression[] superClasses = cls.getSuperClassExpressions();
    if (superClasses.length > 0) {
      result.append(styledSpan("(", PyHighlighter.PY_PARENTHS));
      boolean isNotFirst = false;

      for (PyExpression superClass : superClasses) {
        if (isNotFirst) {
          result.append(styledSpan(", ", PyHighlighter.PY_COMMA));
        }
        else {
          isNotFirst = true;
        }
        result.append(describeSuperClass(superClass, context));
      }
      result.append(styledSpan(")", PyHighlighter.PY_PARENTHS));
    }

    return result.toFragment();
  }

  private static @NotNull HtmlChunk describeSuperClass(@NotNull PyExpression expression, @NotNull TypeEvalContext context) {
    final @NlsSafe String expressionText = expression.getText();
    if (expression instanceof PyReferenceExpression referenceExpression) {
      if (!referenceExpression.isQualified()) {
        final PyResolveContext resolveContext = PyResolveContext.defaultContext(context);
        for (ResolveResult result : referenceExpression.getReference(resolveContext).multiResolve(false)) {
          if (result.getElement() instanceof PyClass pyClass && pyClass.getQualifiedName() != null) {
            return styledReference(PyDocumentationLink.toClass(pyClass, expressionText), pyClass);
          }
        }
      }
    }
    else if (expression instanceof PySubscriptionExpression) {
      final PyExpression operand = ((PySubscriptionExpression)expression).getOperand();
      final PyExpression indexExpression = ((PySubscriptionExpression)expression).getIndexExpression();

      if (indexExpression != null) {
        return new HtmlBuilder()
          .append(describeSuperClass(operand, context))
          .append(styledSpan("[", PyHighlighter.PY_BRACKETS))
          .append(describeSuperClass(indexExpression, context))
          .append(styledSpan("]", PyHighlighter.PY_BRACKETS))
          .toFragment();
      }
    }
    else if (expression instanceof PyKeywordArgument) {
      final String keyword = ((PyKeywordArgument)expression).getKeyword();
      final PyExpression valueExpression = ((PyKeywordArgument)expression).getValueExpression();

      if (PyNames.METACLASS.equals(keyword) && valueExpression != null) {
        return new HtmlBuilder()
          .append(styledSpan(PyNames.METACLASS, PyHighlighter.PY_KEYWORD_ARGUMENT))
          .append(styledSpan("=", PyHighlighter.PY_OPERATION_SIGN))
          .append(describeSuperClass(valueExpression, context))
          .toFragment();
      }
    }
    else if (PyClassImpl.isSixWithMetaclassCall(expression)) {
      final PyCallExpression callExpression = (PyCallExpression)expression;
      final PyExpression callee = callExpression.getCallee();

      if (callee != null) {
        return new HtmlBuilder()
          .append(styledSpan(callee.getText(), DefaultLanguageHighlighterColors.IDENTIFIER))
          .append(styledSpan("(", PyHighlighter.PY_PARENTHS))
          .append(StreamEx
                    .of(callExpression.getArguments())
                    .map(argument -> describeSuperClass(argument, context))
                    .collect(HtmlChunk.toFragment(styledSpan(", ", PyHighlighter.PY_COMMA))))
          .append(styledSpan(")", PyHighlighter.PY_PARENTHS))
          .toFragment();
      }
    }
    return HtmlChunk.text(expressionText);
  }

  private static @NotNull HtmlChunk describeDecorator(@NotNull PyDecorator decorator) {
    final HtmlBuilder result = new HtmlBuilder();
    result.append(styledSpan("@" + PyUtil.getReadableRepr(decorator.getCallee(), false), PyHighlighter.PY_DECORATOR));

    final PyArgumentList argumentList = decorator.getArgumentList();
    if (argumentList != null) {
      result.append(styledSpan("(", PyHighlighter.PY_PARENTHS));
      final PyExpression[] argumentsExpressions = argumentList.getArguments();

      final HtmlChunk styledArgumentsList =
        StreamEx
          .of(argumentsExpressions)
          .map(argExpression -> {
            if (!(argExpression instanceof PyKeywordArgument keywordArg)) {
              return highlightExpressionText(argExpression.getText(), argExpression);
            }
            final String argName = argExpression.getName();
            if (argName == null) return null;
            final PyExpression argValueExpression = keywordArg.getValueExpression();
            if (argValueExpression == null) return null;
            return new HtmlBuilder().append(styledSpan(argName, PyHighlighter.PY_KEYWORD_ARGUMENT))
              .append(styledSpan("=", PyHighlighter.PY_OPERATION_SIGN))
              .append(highlightExpressionText(argValueExpression.getText(), argValueExpression))
              .toFragment();
          })
          .nonNull()
          .collect(HtmlChunk.toFragment(styledSpan(", ", PyHighlighter.PY_COMMA)));

      result.append(styledArgumentsList);
      result.append(styledSpan(")", PyHighlighter.PY_PARENTHS));
    }
    return result.toFragment();
  }

  // provides ctrl+Q doc
  @Override
  public @Nls String generateDoc(@NotNull PsiElement element, @Nullable PsiElement originalElement) {
    if (isInPydevConsole(element, originalElement)) {
      return PythonRuntimeService.getInstance().createPydevDoc(element, originalElement);
    }
    return new PyDocumentationBuilder(element, originalElement).build();
  }

  @Override
  public @Nullable DocumentationParts getDocumentationParts(@NotNull PsiElement element, @Nullable PsiElement originalElement) {
    if (isInPydevConsole(element, originalElement)) {
      return DocumentationProvider.super.getDocumentationParts(element, originalElement);
    }
    return new PyDocumentationBuilder(element, originalElement).buildParts();
  }

  private static boolean isInPydevConsole(@NotNull PsiElement element, @Nullable PsiElement originalElement) {
    final PythonRuntimeService runtimeService = PythonRuntimeService.getInstance();
    return runtimeService.isInPydevConsole(element) || originalElement != null && runtimeService.isInPydevConsole(originalElement);
  }

  @Override
  public PsiElement getDocumentationElementForLink(PsiManager psiManager, @NotNull String link, @NotNull PsiElement context) {
    return PyDocumentationLink.elementForLink(link,
                                              context,
                                              TypeEvalContext.userInitiated(context.getProject(), context.getContainingFile()));
  }

  @Override
  public List<String> getUrlFor(PsiElement element, PsiElement originalElement) {
    final String url = getOnlyUrlFor(element, originalElement);
    return url == null ? null : Collections.singletonList(url);
  }

  @Override
  public @Nullable PsiElement getCustomDocumentationElement(@NotNull Editor editor,
                                                            @NotNull PsiFile file,
                                                            @Nullable PsiElement contextElement,
                                                            int targetOffset) {
    if (contextElement != null) {
      final IElementType elementType = contextElement.getNode().getElementType();
      if (PythonDialectsTokenSetProvider.getInstance().getKeywordTokens().contains(elementType)) {
        return contextElement;
      }
      final PsiElement parent = contextElement.getParent();
      if (parent instanceof PyArgumentList && (PyTokenTypes.LPAR == elementType || PyTokenTypes.RPAR == elementType)) {
        final PyCallExpression expression = PsiTreeUtil.getParentOfType(contextElement, PyCallExpression.class);
        if (expression != null) {
          final PyExpression callee = expression.getCallee();
          if (callee != null) {
            final PsiReference reference = callee.getReference();
            if (reference != null) {
              return reference.resolve();
            }
          }
        }
      }
      final PyExpression expression = PsiTreeUtil.getParentOfType(contextElement, PyExpression.class);
      if (expression != null && DocStringUtil.isDocStringExpression(expression)) {
        final PyDocStringOwner docstringOwner = PsiTreeUtil.getParentOfType(contextElement, PyDocStringOwner.class);
        if (docstringOwner != null) return docstringOwner;
      }
    }
    return null;
  }

  public static @Nullable QualifiedName getFullQualifiedName(final @Nullable PsiElement element) {
    final String name =
      (element instanceof PsiNamedElement) ? ((PsiNamedElement)element).getName() : element != null ? element.getText() : null;
    if (name != null) {
      final ScopeOwner owner = ScopeUtil.getScopeOwner(element);
      final PyBuiltinCache builtinCache = PyBuiltinCache.getInstance(element);
      if (owner instanceof PyClass) {
        final QualifiedName importQName = QualifiedNameFinder.findCanonicalImportPath(element, element);
        if (importQName != null) {
          return QualifiedName.fromDottedString(importQName + "." + owner.getName() + "." + name);
        }
      }
      else if (PyUtil.isInitOrNewMethod(owner)) {
        final QualifiedName importQName = QualifiedNameFinder.findCanonicalImportPath(owner, element);
        final PyClass containingClass = ((PyFunction)owner).getContainingClass();
        if (importQName != null && containingClass != null) {
          return QualifiedName.fromDottedString(importQName + "." + containingClass.getName() + "." + name);
        }
      }
      else if (owner instanceof PyFile) {
        if (builtinCache.isBuiltin(element)) {
          return QualifiedName.fromDottedString(name);
        }
        else {
          final VirtualFile virtualFile = ((PyFile)owner).getVirtualFile();
          if (virtualFile != null) {
            final QualifiedName fileQName = QualifiedNameFinder.findCanonicalImportPath(element, element);
            if (fileQName != null) {
              return QualifiedName.fromDottedString(fileQName + "." + name);
            }
          }
        }
      }
      else {
        if (element instanceof PyFile) {
          return QualifiedNameFinder.findCanonicalImportPath(element, element);
        }
      }
    }
    return null;
  }

  protected static @Nullable PsiFileSystemItem getFile(PsiElement element) {
    PsiFileSystemItem file = element instanceof PsiFileSystemItem ? (PsiFileSystemItem)element : element.getContainingFile();
    return (PsiFileSystemItem)PyUtil.turnInitIntoDir(file);
  }

  public static @Nullable PsiNamedElement getNamedElement(@Nullable PsiElement element) {
    PsiNamedElement namedElement = (element instanceof PsiNamedElement) ? (PsiNamedElement)element : null;
    final PyClass containingClass = PyUtil.turnConstructorIntoClass(as(namedElement, PyFunction.class));
    if (containingClass != null) {
      namedElement = containingClass;
    }
    else {
      namedElement = (PsiNamedElement)PyUtil.turnInitIntoDir(namedElement);
    }
    return namedElement;
  }

  public static @Nullable String getOnlyUrlFor(PsiElement element, PsiElement originalElement) {
    PsiFileSystemItem file = getFile(element);
    if (file == null) return null;
    final PythonInterpreter interpreter = PyBuiltinCache.findInterpreterForFile(file);
    if (interpreter == null) {
      return null;
    }
    final QualifiedName qName = QualifiedNameFinder.findCanonicalImportPath(element, originalElement);
    if (qName == null) {
      return null;
    }
    final PythonDocumentationMap map = PythonDocumentationMap.getInstance();
    final String pyVersion = pyVersion(PythonInterpreterDetails.getInstance(interpreter.getProject()).version(interpreter));
    PsiNamedElement namedElement = getNamedElement(element);
    final String url = map.urlFor(qName, namedElement, pyVersion);
    if (url != null) {
      return url;
    }
    for (PythonDocumentationLinkProvider provider : PythonDocumentationLinkProvider.EP_NAME.getExtensionList()) {
      final String providerUrl = provider.getExternalDocumentationUrl(element, originalElement);
      if (providerUrl != null) {
        return providerUrl;
      }
    }
    return null;
  }

  public static @Nullable String pyVersion(@Nullable String versionString) {
    final String prefix = "Python ";
    if (versionString != null && versionString.startsWith(prefix)) {
      final String version = versionString.substring(prefix.length());
      int dot = version.indexOf('.');
      if (dot > 0) {
        dot = version.indexOf('.', dot + 1);
        if (dot > 0) {
          return version.substring(0, dot);
        }
        return version;
      }
    }
    return null;
  }
}
