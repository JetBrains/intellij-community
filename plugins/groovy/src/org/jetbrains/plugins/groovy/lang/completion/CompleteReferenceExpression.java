// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.lang.completion;

import com.intellij.codeInsight.completion.BaseCompletionParameters;
import com.intellij.codeInsight.completion.JavaClassNameCompletionContributor;
import com.intellij.codeInsight.completion.PrefixMatcher;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementBuilder;
import com.intellij.openapi.project.Project;
import com.intellij.psi.CommonClassNames;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiArrayType;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiIntersectionType;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.PsiPackage;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeParameter;
import com.intellij.psi.PsiTypes;
import com.intellij.psi.PsiVariable;
import com.intellij.psi.ResolveState;
import com.intellij.psi.impl.source.resolve.FileContextUtil;
import com.intellij.psi.scope.PsiScopeProcessor;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.util.InheritanceUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.util.Consumer;
import icons.JetgroovyIcons;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.plugins.groovy.GroovyLanguage;
import org.jetbrains.plugins.groovy.lang.lexer.GroovyTokenTypes;
import org.jetbrains.plugins.groovy.lang.psi.GrReferenceElement;
import org.jetbrains.plugins.groovy.lang.psi.GroovyFile;
import org.jetbrains.plugins.groovy.lang.psi.GroovyRecursiveElementVisitor;
import org.jetbrains.plugins.groovy.lang.psi.api.GroovyResolveResult;
import org.jetbrains.plugins.groovy.lang.psi.api.SpreadState;
import org.jetbrains.plugins.groovy.lang.psi.api.auxiliary.modifiers.annotation.GrAnnotation;
import org.jetbrains.plugins.groovy.lang.psi.api.auxiliary.modifiers.annotation.GrAnnotationNameValuePair;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrField;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrVariable;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrAssignmentExpression;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrExpression;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrReferenceExpression;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.GrTypeDefinition;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.members.GrMethod;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.members.GrReflectedMethod;
import org.jetbrains.plugins.groovy.lang.psi.impl.GrTraitType;
import org.jetbrains.plugins.groovy.lang.psi.impl.GroovyFileBaseImpl;
import org.jetbrains.plugins.groovy.lang.psi.impl.GroovyPsiManager;
import org.jetbrains.plugins.groovy.lang.psi.impl.GroovyResolveResultImpl;
import org.jetbrains.plugins.groovy.lang.psi.impl.PsiImplUtil;
import org.jetbrains.plugins.groovy.lang.psi.impl.statements.expressions.GrReferenceExpressionImpl;
import org.jetbrains.plugins.groovy.lang.psi.impl.statements.expressions.TypesUtil;
import org.jetbrains.plugins.groovy.lang.psi.impl.synthetic.GrBindingVariable;
import org.jetbrains.plugins.groovy.lang.psi.typeEnhancers.ClosureParameterEnhancer;
import org.jetbrains.plugins.groovy.lang.psi.util.GroovyPropertyUtils;
import org.jetbrains.plugins.groovy.lang.psi.util.PsiUtil;
import org.jetbrains.plugins.groovy.lang.resolve.ClosureMissingMethodContributor;
import org.jetbrains.plugins.groovy.lang.resolve.ResolveUtil;
import org.jetbrains.plugins.groovy.lang.resolve.processors.ResolverProcessorImpl;

import javax.swing.Icon;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.jetbrains.plugins.groovy.ext.newify.NewifyMemberContributor.NewifiedConstructor;
import static org.jetbrains.plugins.groovy.lang.resolve.ReferencesKt.resolvePackageFqn;
import static org.jetbrains.plugins.groovy.lang.resolve.ResolveUtilKt.ignoreImports;
import static org.jetbrains.plugins.groovy.lang.resolve.ResolveUtilKt.initialState;
import static org.jetbrains.plugins.groovy.lang.resolve.processors.ClassHint.RESOLVE_CONTEXT;

public final class CompleteReferenceExpression {
  private final PrefixMatcher myMatcher;
  private final Consumer<LookupElement> myConsumer;
  private final GrReferenceExpressionImpl myRefExpr;
  private final BaseCompletionParameters myParameters;
  private final CompleteReferenceProcessor myProcessor;
  private final @Nullable PropertyConsumer myPropertyConsumer;

  private CompleteReferenceExpression(@NotNull PrefixMatcher matcher,
                                      @NotNull Consumer<LookupElement> consumer,
                                      @NotNull GrReferenceExpressionImpl refExpr,
                                      @NotNull BaseCompletionParameters parameters) {
    this(matcher, consumer, null, refExpr, parameters);
  }

  /**
   * @param propertyConsumer gets the properties for ModCompletion; when it is {@code null}, they come to {@code consumer}
   *                         as lookup elements
   */
  private CompleteReferenceExpression(@NotNull PrefixMatcher matcher,
                                      @NotNull Consumer<LookupElement> consumer,
                                      @Nullable PropertyConsumer propertyConsumer,
                                      @NotNull GrReferenceExpressionImpl refExpr,
                                      @NotNull BaseCompletionParameters parameters) {
    myMatcher = matcher;
    myConsumer = consumer;
    myPropertyConsumer = propertyConsumer;
    myParameters = parameters;
    myRefExpr = refExpr;

    myProcessor = new CompleteReferenceProcessor();

  }

  public static void processVariants(@NotNull PrefixMatcher matcher,
                                     @NotNull Consumer<LookupElement> consumer,
                                     @NotNull GrReferenceExpressionImpl refExpr,
                                     @NotNull BaseCompletionParameters parameters) {
    new CompleteReferenceExpression(matcher, consumer, refExpr, parameters).processVariantsImpl();
  }

  public static void processSpecificPlace(@NotNull PrefixMatcher matcher, @NotNull GrReferenceExpressionImpl refExpr, @NotNull BaseCompletionParameters parameters, Consumer<PsiScopeProcessor> placeSupplier, @NotNull Consumer<LookupElement> consumer) {
    new CompleteReferenceExpression(matcher, consumer, refExpr, parameters).processSpecificVariants(placeSupplier);
  }

  /**
   * Collects the variants of {@code refExpr} for ModCompletion and returns the resolve results without creating lookup elements.
   * The properties of accessors and Groovy fields are no resolve results, so they come to {@code propertyConsumer}.
   * Like {@link #consumeCandidates()}, returns the results with an inapplicable static context when no other result matches.
   * The attribute names of an annotation are not among the results, see {@link #findAnnotationWhoseAttributeIsCompleted}.
   */
  @ApiStatus.Internal
  public static GroovyResolveResult @NotNull [] collectCandidates(@NotNull PrefixMatcher matcher,
                                                                 @NotNull GrReferenceExpressionImpl refExpr,
                                                                 @NotNull BaseCompletionParameters parameters,
                                                                 @NotNull PropertyConsumer propertyConsumer) {
    CompleteReferenceExpression completion = new CompleteReferenceExpression(matcher, element -> {}, propertyConsumer, refExpr, parameters);
    completion.getVariantsImpl();
    return completion.collectedCandidates();
  }

  /**
   * Collects the variants of an unqualified {@code refExpr} from the star imports and the default imports of its file for ModCompletion,
   * like {@link #collectCandidates}. {@link #collectCandidates} skips these imports, and the classic completion processes them in a
   * separate step too, see {@link #processSpecificPlace}.
   */
  @ApiStatus.Internal
  public static GroovyResolveResult @NotNull [] collectComplexImportCandidates(@NotNull PrefixMatcher matcher,
                                                                              @NotNull GrReferenceExpressionImpl refExpr,
                                                                              @NotNull BaseCompletionParameters parameters,
                                                                              @NotNull PropertyConsumer propertyConsumer) {
    if (refExpr.getQualifierExpression() != null || !(refExpr.getContainingFile() instanceof GroovyFileBaseImpl file)) {
      return GroovyResolveResult.EMPTY_ARRAY;
    }
    CompleteReferenceExpression completion = new CompleteReferenceExpression(matcher, element -> {}, propertyConsumer, refExpr, parameters);
    file.processComplexImports(completion.myProcessor, initialState(true), refExpr);
    return completion.collectedCandidates();
  }

  /**
   * Gets the properties that ModCompletion offers in place of their accessors or fields, see {@link #collectCandidates}.
   */
  @ApiStatus.Internal
  public interface PropertyConsumer {
    /**
     * A property of a getter or a setter, or a method of an event listener.
     *
     * @param type the type of the property after the substitution, {@code null} for a listener method
     */
    void consumeProperty(@NotNull GrPropertyForCompletion property, @Nullable PsiType type);

    /** A Groovy field that is a property and has no accessors of its own. */
    void consumeFieldProperty(@NotNull GrField field, @NotNull GroovyResolveResult resolveResult);
  }

  private GroovyResolveResult @NotNull [] collectedCandidates() {
    GroovyResolveResult[] candidates = myProcessor.getCandidates();
    if (!myProcessor.isEmpty()) return candidates;
    for (GroovyResolveResult candidate : candidates) {
      if (!(candidate.getElement() instanceof PsiNamedElement named)) continue;
      String importedName = GroovyCompletionUtil.getImportedLookupString(candidate);
      String name = importedName != null ? importedName : named.getName();
      if (name != null && myMatcher.prefixMatches(name)) {
        return candidates;
      }
    }
    return myProcessor.getInapplicableResults().toArray(GroovyResolveResult.EMPTY_ARRAY);
  }

  private void processSpecificVariants(Consumer<PsiScopeProcessor> supplier) {
    supplier.consume(myProcessor);
    consumeCandidates();
  }

  private void processVariantsImpl() {
    processRefInAnnotationImpl();

    getVariantsImpl();
    consumeCandidates();
  }

  private void consumeCandidates() {
    final GroovyResolveResult[] candidates = myProcessor.getCandidates();
    List<LookupElement> results =
      GroovyCompletionUtil.getCompletionVariants(candidates,
                                                 JavaClassNameCompletionContributor.AFTER_NEW.accepts(myRefExpr), myMatcher, myRefExpr);

    if (myProcessor.isEmpty() && results.isEmpty()) {
      results = GroovyCompletionUtil.getCompletionVariants(myProcessor.getInapplicableResults(),
                                                           JavaClassNameCompletionContributor.AFTER_NEW.accepts(myRefExpr), myMatcher,
                                                           myRefExpr);
    }
    for (LookupElement o : results) {
      myConsumer.consume(o);
    }
  }

  public static void processRefInAnnotation(@NotNull GrReferenceExpression refExpr,
                                            @NotNull PrefixMatcher matcher,
                                            @NotNull Consumer<LookupElement> consumer,
                                            @NotNull BaseCompletionParameters parameters) {
    new CompleteReferenceExpression(matcher, consumer, (GrReferenceExpressionImpl)refExpr, parameters).processRefInAnnotationImpl();
  }

  private void processRefInAnnotationImpl() {
    GrAnnotation annotation = findAnnotationWhoseAttributeIsCompleted(myRefExpr);
    if (annotation != null) {
      new AnnotationAttributeCompletionResultProcessor(annotation).process(myConsumer, myMatcher);
    }
  }

  /**
   * The annotation whose attribute name {@code refExpr} may be: a value without a name, like {@code @Anno(va)}.
   */
  @ApiStatus.Internal
  public static @Nullable GrAnnotation findAnnotationWhoseAttributeIsCompleted(@NotNull GrReferenceExpression refExpr) {
    if (!(refExpr.getParent() instanceof GrAnnotationNameValuePair pair) || pair.getNameIdentifierGroovy() != null) return null;
    PsiElement parent = pair.getParent();
    if (!(parent instanceof GrAnnotation)) {
      parent = parent.getParent();
    }
    return parent instanceof GrAnnotation annotation ? annotation : null;
  }

  private void processIfJavaLangClass(@Nullable PsiType type) {
    if (!(type instanceof PsiClassType classType)) return;

    final PsiClass psiClass = classType.resolve();
    if (psiClass == null || !CommonClassNames.JAVA_LANG_CLASS.equals(psiClass.getQualifiedName())) return;

    final PsiType[] params = classType.getParameters();
    if (params.length != 1) return;

    getVariantsFromQualifierType(params[0], myRefExpr.getProject());
  }

  private void getVariantsImpl() {
    GrExpression qualifier = myRefExpr.getQualifierExpression();
    if (qualifier == null) {
      ResolveUtil.treeWalkUp(myRefExpr, myRefExpr, myProcessor, ignoreImports(initialState(true)));

      ClosureMissingMethodContributor.processMethodsFromClosures(myRefExpr, myProcessor);

      getBindings();
    }
    else {
      if (myRefExpr.getDotTokenType() != GroovyTokenTypes.mSPREAD_DOT) {
        if (qualifier instanceof GrReferenceExpression expression && (
          "class".equals(expression.getReferenceName()) ||
          PsiUtil.isThisReference(qualifier) && !PsiUtil.isInstanceThisRef(qualifier)
          || expression.resolve() instanceof PsiClass
        )) {
          processIfJavaLangClass(qualifier.getType());
        }
        getVariantsFromQualifier(qualifier);
      }
      else {
        getVariantsFromQualifierForSpreadOperator(qualifier);
      }
    }
    ResolveUtil.processCategoryMembers(myRefExpr, myProcessor, ResolveState.initial());
  }

  private void getBindings() {
    final PsiClass containingClass = PsiTreeUtil.getParentOfType(myRefExpr, PsiClass.class);
    if (containingClass != null) return;

    final PsiFile file = FileContextUtil.getContextFile(myRefExpr);
    if (file instanceof GroovyFile groovyFile) {
      groovyFile.accept(new GroovyRecursiveElementVisitor() {
        @Override
        public void visitAssignmentExpression(@NotNull GrAssignmentExpression expression) {
          super.visitAssignmentExpression(expression);

          final GrExpression value = expression.getLValue();
          if (value instanceof GrReferenceExpression referenceExpression && !referenceExpression.isQualified()) {
            final PsiElement resolved = referenceExpression.resolve();
            if (resolved instanceof GrBindingVariable) {
              myProcessor.execute(resolved, ResolveState.initial());
            }
            else if (resolved == null) {
              myProcessor.execute(new GrBindingVariable(groovyFile, referenceExpression.getReferenceName()),
                                ResolveState.initial());
            }
          }
        }

        @Override
        public void visitTypeDefinition(@NotNull GrTypeDefinition typeDefinition) {
          //don't go into classes
        }
      });
    }
  }

  private void getVariantsFromQualifierForSpreadOperator(@NotNull GrExpression qualifier) {
    final PsiType spreadType = ClosureParameterEnhancer.findTypeForIteration(qualifier, myRefExpr);
    if (spreadType != null) {
      getVariantsFromQualifierType(spreadType, myRefExpr.getProject());
    }
  }

  public static @NotNull LookupElementBuilder createPropertyLookupElement(@NotNull String name, @Nullable PsiType type) {
    LookupElementBuilder res = LookupElementBuilder.create(name).withIcon(JetgroovyIcons.Groovy.Property);
    if (type != null) {
      res = res.withTypeText(type.getPresentableText());
    }
    return res;
  }

  public static @Nullable LookupElementBuilder createPropertyLookupElement(@NotNull PsiMethod accessor,
                                                                           @Nullable PsiSubstitutor substitutor,
                                                                           @Nullable PrefixMatcher matcher) {
    AccessorProperty property = findAccessorProperty(accessor, substitutor, matcher);
    return property == null ? null : createPropertyLookupElement(property.property(), property.type());
  }

  private static @NotNull LookupElementBuilder createPropertyLookupElement(@NotNull GrPropertyForCompletion property,
                                                                           @Nullable PsiType type) {
    LookupElementBuilder builder = LookupElementBuilder.create(property, property.getName()).withIcon(JetgroovyIcons.Groovy.Property);
    return type == null ? builder : builder.withTypeText(type.getPresentableText());
  }

  private record AccessorProperty(@NotNull GrPropertyForCompletion property, @Nullable PsiType type) {
  }

  private static @Nullable AccessorProperty findAccessorProperty(@NotNull PsiMethod accessor,
                                                                 @Nullable PsiSubstitutor substitutor,
                                                                 @Nullable PrefixMatcher matcher) {
    String propName;
    PsiType propType;
    final boolean getter = GroovyPropertyUtils.isSimplePropertyGetter(accessor, null);
    if (getter) {
      propName = GroovyPropertyUtils.getPropertyNameByGetter(accessor);
    }
    else if (GroovyPropertyUtils.isSimplePropertySetter(accessor, null)) {
      propName = GroovyPropertyUtils.getPropertyNameBySetter(accessor);
    }
    else {
      return null;
    }
    assert propName != null;
    if (!PsiUtil.isValidReferenceName(propName)) {
      propName = "'" + propName + "'";
    }

    if (matcher != null && !matcher.prefixMatches(propName)) {
      return null;
    }

    if (getter) {
      propType = PsiUtil.getSmartReturnType(accessor);
    } else {
      propType = accessor.getParameterList().getParameters()[0].getType();
    }

    final PsiType substituted = substitutor != null ? substitutor.substitute(propType) : propType;
    return new AccessorProperty(generatePropertyElement(propName, accessor, propType), substituted);
  }

  private static @NotNull GrPropertyForCompletion generatePropertyElement(@NotNull String name,
                                                                          @NotNull PsiMethod method,
                                                                          @Nullable PsiType type) {
    PsiType nonNullType = type == null ? TypesUtil.getJavaLangObject(method) : type;
    return new GrPropertyForCompletion(method, name, nonNullType);
  }

  private void getVariantsFromQualifier(@NotNull GrExpression qualifier) {
    Project project = qualifier.getProject();
    final PsiType qualifierType = TypesUtil.boxPrimitiveType(qualifier.getType(), qualifier.getManager(), qualifier.getResolveScope());
    final ResolveState state = ResolveState.initial();
    if (qualifierType == null || PsiTypes.voidType().equals(qualifierType)) {
      if (qualifier instanceof GrReferenceExpression expression) {
        PsiPackage aPackage = resolvePackageFqn((GrReferenceElement<?>)qualifier);
        if (aPackage != null) {
          aPackage.processDeclarations(myProcessor, state, null, myRefExpr);
          return;
        }
        PsiElement resolved = expression.resolve();
        if (resolved instanceof PsiVariable) {
          resolved.processDeclarations(myProcessor, state, null, myRefExpr);
          return;
        }
      }
      getVariantsFromQualifierType(TypesUtil.getJavaLangObject(qualifier), project);
    }
    else if (qualifierType instanceof PsiIntersectionType intersectionType) {
      for (PsiType conjunct : intersectionType.getConjuncts()) {
        getVariantsFromQualifierType(conjunct, project);
      }
    }
    else if (qualifierType instanceof GrTraitType type) {
      // Process trait type conjuncts in reversed order because last applied trait matters.
      PsiType[] conjuncts = type.getConjuncts();
      for (int i = conjuncts.length - 1; i >= 0; i--) {
        getVariantsFromQualifierType(conjuncts[i], project);
      }
    }
    else {
      getVariantsFromQualifierType(qualifierType, project);
      if (qualifier instanceof GrReferenceExpression expression && !PsiUtil.isSuperReference(qualifier) && !PsiUtil.isInstanceThisRef(qualifier)) {
        PsiElement resolved = expression.resolve();
        if (resolved instanceof PsiClass) { //omitted .class
          GlobalSearchScope scope = myRefExpr.getResolveScope();
          PsiClass javaLangClass = PsiUtil.getJavaLangClass(resolved, scope);
          if (javaLangClass != null) {
            PsiSubstitutor substitutor = PsiSubstitutor.EMPTY;
            PsiTypeParameter[] typeParameters = javaLangClass.getTypeParameters();
            if (typeParameters.length == 1) {
              substitutor = substitutor.put(typeParameters[0], qualifierType);
            }
            PsiType javaLangClassType = JavaPsiFacade.getElementFactory(myRefExpr.getProject()).createType(javaLangClass, substitutor);
            ResolveUtil.processAllDeclarations(javaLangClassType, myProcessor, state, myRefExpr);
          }
        }
      }
    }
  }


  private void getVariantsFromQualifierType(@NotNull PsiType qualifierType,
                                            @NotNull Project project) {
    final ResolveState state = ResolveState.initial();
    if (qualifierType instanceof PsiClassType classType) {
      PsiClassType.ClassResolveResult result = classType.resolveGenerics();
      PsiClass qualifierClass = result.getElement();
      if (qualifierClass != null) {
        qualifierClass.processDeclarations(myProcessor, state.put(PsiSubstitutor.KEY, result.getSubstitutor()), null, myRefExpr);
      }
    }
    else if (qualifierType instanceof PsiArrayType arrayType) {
      final GrTypeDefinition arrayClass =
        GroovyPsiManager.getInstance(project).getArrayClass(arrayType.getComponentType());
      if (arrayClass != null) {
        if (!arrayClass.processDeclarations(myProcessor, state, null, myRefExpr)) return;
      }
    }
    else if (qualifierType instanceof PsiIntersectionType type) {
      for (PsiType conjunct : type.getConjuncts()) {
        getVariantsFromQualifierType(conjunct, project);
      }
      return;
    }
    ResolveUtil.processNonCodeMembers(qualifierType, myProcessor, myRefExpr, state);
  }

  private @NotNull Set<String> addAllRestrictedProperties() {
    if (myRefExpr.getQualifier() != null) {
      return Collections.emptySet();
    }

    Set<String> propertyNames = new HashSet<>();
    for (GrTypeDefinition containingClass = PsiTreeUtil.getParentOfType(myRefExpr, GrTypeDefinition.class);
         containingClass != null;
         containingClass = PsiTreeUtil.getParentOfType(containingClass, GrTypeDefinition.class)) {
      for (PsiField field : containingClass.getFields()) {
        propertyNames.add(field.getName());
      }
    }
    return propertyNames;
  }

  private boolean isMap() {
    final PsiType qType = PsiImplUtil.getQualifierType(myRefExpr);
    return InheritanceUtil.isInheritor(qType, CommonClassNames.JAVA_UTIL_MAP);
  }

  private class CompleteReferenceProcessor extends ResolverProcessorImpl {

    private final Consumer<LookupElement> myConsumer;

    private final boolean mySkipPackages;
    private final PsiClass myEventListener;
    private final boolean myMethodPointerOperator;
    private final boolean myFieldPointerOperator;
    private final boolean myIsMap;

    private final Collection<String> myPreferredFieldNames; //Reference is inside classes with such fields so don't suggest properties with such names.
    private final Set<String> myPropertyNames = new HashSet<>();
    private final Set<String> myLocalVars = new HashSet<>();
    private final Set<GrMethod> myProcessedMethodWithOptionalParams = new HashSet<>();

    private List<GroovyResolveResult> myInapplicable;

    private boolean myIsEmpty = true;

    protected CompleteReferenceProcessor() {
      super(null, EnumSet.allOf(DeclarationKind.class), myRefExpr, PsiType.EMPTY_ARRAY);
      myConsumer = element -> {
        myIsEmpty = false;
        CompleteReferenceExpression.this.myConsumer.consume(element);
      };
      myPreferredFieldNames = addAllRestrictedProperties();
      mySkipPackages = shouldSkipPackages();
      myEventListener = JavaPsiFacade.getInstance(myRefExpr.getProject()).findClass("java.util.EventListener", myRefExpr.getResolveScope());
      myPropertyNames.addAll(myPreferredFieldNames);

      myFieldPointerOperator = myRefExpr.hasAt();
      myMethodPointerOperator = myRefExpr.getDotTokenType() == GroovyTokenTypes.mMEMBER_POINTER;
      myIsMap = isMap();
    }

    public boolean isEmpty() {
      return myIsEmpty;
    }

    private boolean shouldSkipPackages() {
      if (myRefExpr.getQualifierExpression() != null) {
        return false;
      }

      PsiElement parent = myRefExpr.getParent();
      return parent == null || parent.getLanguage().isKindOf(GroovyLanguage.INSTANCE); //don't skip in Play!
    }

    @Override
    public boolean execute(@NotNull PsiElement element, @NotNull ResolveState state) {
      if (element instanceof PsiMethod psiMethod && psiMethod.isConstructor() && !(element instanceof NewifiedConstructor)) {
        return true;
      }
      if (element instanceof PsiNamedElement namedElement) {

        boolean isAccessible = isAccessible(namedElement);
        final PsiElement resolveContext = state.get(RESOLVE_CONTEXT);
        final SpreadState spreadState = state.get(SpreadState.SPREAD_STATE);
        boolean isStaticsOK = isStaticsOK(namedElement, resolveContext, myParameters.getInvocationCount() <= 1);

        PsiSubstitutor substitutor = state.get(PsiSubstitutor.KEY);
        if (substitutor == null) substitutor = PsiSubstitutor.EMPTY;
        if (element instanceof PsiMethod method) {
          for (PsiTypeParameter typeParameter : method.getTypeParameters()) {
            substitutor = substitutor.put(typeParameter, null);
          }
        }

        processResult(new GroovyResolveResultImpl(namedElement, resolveContext, spreadState, substitutor, isAccessible, isStaticsOK));
      }
      return true;
    }

    private void processResult(GroovyResolveResult result) {
      if (!result.isStaticsOK()) {
        if (myInapplicable == null) myInapplicable = new ArrayList<>();
        myInapplicable.add(result);
        return;
      }
      if (!result.isAccessible() && myParameters.getInvocationCount() < 2) return;

      if (mySkipPackages && result.getElement() instanceof PsiPackage) return;

      PsiElement element = result.getElement();
      if (element instanceof PsiVariable psiVariable && !myMatcher.prefixMatches(psiVariable.getName())) {
        return;
      }

      if (element instanceof GrReflectedMethod reflectedMethod) {
        GrMethod base = reflectedMethod.getBaseMethod();
        if (!myProcessedMethodWithOptionalParams.add(base)) return;

        result = PsiImplUtil.reflectedToBase(result, base, reflectedMethod);
        element = base;
      }

      if (myFieldPointerOperator && !(element instanceof PsiVariable)) {
        return;
      }
      if (myMethodPointerOperator && !(element instanceof PsiMethod)) {
        return;
      }
      addCandidate(result);

      if (!myFieldPointerOperator && !myMethodPointerOperator) {
        if (element instanceof PsiMethod method) {
          processProperty(method, result);
        }
        else if (element instanceof GrField field) {
          if (field.isProperty()) {
            processPropertyFromField(field, result);
          }
        }
      }
      if (element instanceof GrVariable variable && !(element instanceof GrField)) {
        myLocalVars.add(variable.getName());
      }
    }

    private void processPropertyFromField(@NotNull GrField field, @NotNull GroovyResolveResult resolveResult) {
      if (field.getGetters().length != 0 || field.getSetter() != null || !myPropertyNames.add(field.getName()) || myIsMap) return;
      if (myPropertyConsumer != null) {
        myIsEmpty = false;
        myPropertyConsumer.consumeFieldProperty(field, resolveResult);
        return;
      }

      for (LookupElement element : GroovyCompletionUtil.createLookupElements(resolveResult, false, myMatcher, null)) {
        Icon icon = getIconForField(field);
        if (element instanceof LookupElementBuilder lookupElementBuilder) {
          myConsumer.consume(lookupElementBuilder.withIcon(icon));
        } else if (element instanceof GroovyResolveResultLookupElementDecorator groovyResolveResultLookupElementDecorator) {
          myConsumer.consume(groovyResolveResultLookupElementDecorator.withIcon(icon));
        }
      }
    }

    private void processProperty(@NotNull PsiMethod method, @NotNull GroovyResolveResult resolveResult) {
      if (myIsMap) return;
      final AccessorProperty property = findAccessorProperty(method, resolveResult.getSubstitutor(), myMatcher);
      if (property != null) {
        if (myPropertyNames.add(property.property().getName())) {
          consumeProperty(property.property(), property.type());
        }
      }
      else if (myEventListener != null) {
        processListenerProperties(method);
      }
    }

    private void processListenerProperties(@NotNull PsiMethod method) {
      if (!method.getName().startsWith("add") || method.getParameterList().getParametersCount() != 1) return;

      final PsiParameter parameter = method.getParameterList().getParameters()[0];
      final PsiType type = parameter.getType();
      if (!(type instanceof PsiClassType classType)) return;

      final PsiClass listenerClass = classType.resolve();
      if (listenerClass == null) return;

      final PsiMethod[] listenerMethods = listenerClass.getMethods();
      if (!InheritanceUtil.isInheritorOrSelf(listenerClass, myEventListener, true)) return;

      for (PsiMethod listenerMethod : listenerMethods) {
        final String name = listenerMethod.getName();
        if (myPropertyNames.add(name)) {
          consumeProperty(generatePropertyElement(name, listenerMethod, null), null);
        }
      }
    }

    private void consumeProperty(@NotNull GrPropertyForCompletion property, @Nullable PsiType type) {
      if (myPropertyConsumer != null) {
        myIsEmpty = false;
        myPropertyConsumer.consumeProperty(property, type);
      }
      else {
        myConsumer.consume(createPropertyLookupElement(property, type));
      }
    }

    @Override
    public GroovyResolveResult @NotNull [] getCandidates() {
      if (!hasCandidates()) return GroovyResolveResult.EMPTY_ARRAY;
      final GroovyResolveResult[] results = ResolveUtil.filterSameSignatureCandidates(getCandidatesInternal());
      List<GroovyResolveResult> list = new ArrayList<>(results.length);
      myPropertyNames.removeAll(myPreferredFieldNames);

      Set<String> usedFields = new HashSet<>();
      for (GroovyResolveResult result : results) {
        final PsiElement element = result.getElement();
        if (element instanceof PsiField field) {
          final String name = field.getName();
          if (myPropertyNames.contains(name) ||
              myLocalVars.contains(name) ||
              usedFields.contains(name)) {
            continue;
          }
          else {
            usedFields.add(name);
          }
        }

        list.add(result);
      }
      return list.toArray(GroovyResolveResult.EMPTY_ARRAY);
    }

    private @NotNull List<GroovyResolveResult> getInapplicableResults() {
      if (myInapplicable == null) return Collections.emptyList();
      return myInapplicable;
    }
  }

  private static @NotNull Icon getIconForField(@NotNull GrField field) {
    Icon icon = field.getIcon(0);
    return icon == null ? JetgroovyIcons.Groovy.Property : icon;
  }
}
