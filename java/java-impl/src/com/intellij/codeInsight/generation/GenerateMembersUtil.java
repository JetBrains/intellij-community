// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.generation;

import com.intellij.application.options.CodeStyle;
import com.intellij.codeInsight.AnnotationTargetUtil;
import com.intellij.codeInsight.ExceptionUtil;
import com.intellij.codeInsight.NullableNotNullManager;
import com.intellij.codeInsight.daemon.impl.quickfix.CreateFromUsageUtils;
import com.intellij.codeInsight.intention.AddAnnotationPsiFix;
import com.intellij.codeInspection.ex.GlobalInspectionContextBase;
import com.intellij.lang.ASTNode;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.ModNavigator;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Comparing;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.CommonClassNames;
import com.intellij.psi.GenericsUtil;
import com.intellij.psi.JVMElementFactories;
import com.intellij.psi.JVMElementFactory;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.JavaRecursiveElementVisitor;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiArrayType;
import com.intellij.psi.PsiCapturedWildcardType;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassInitializer;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.PsiCodeBlock;
import com.intellij.psi.PsiCompiledElement;
import com.intellij.psi.PsiDocCommentOwner;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementFactory;
import com.intellij.psi.PsiEllipsisType;
import com.intellij.psi.PsiEnumConstant;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiImplicitClass;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiJavaToken;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiModifierList;
import com.intellij.psi.PsiModifierListOwner;
import com.intellij.psi.PsiNameValuePair;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiParameterList;
import com.intellij.psi.PsiParserFacade;
import com.intellij.psi.PsiReferenceList;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeElement;
import com.intellij.psi.PsiTypeParameter;
import com.intellij.psi.PsiTypeParameterList;
import com.intellij.psi.PsiTypeParameterListOwner;
import com.intellij.psi.PsiTypes;
import com.intellij.psi.PsiWhiteSpace;
import com.intellij.psi.PsiWildcardType;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.psi.codeStyle.JavaCodeStyleManager;
import com.intellij.psi.codeStyle.JavaCodeStyleSettings;
import com.intellij.psi.codeStyle.NameUtil;
import com.intellij.psi.codeStyle.VariableKind;
import com.intellij.psi.impl.light.LightElement;
import com.intellij.psi.impl.light.LightMethod;
import com.intellij.psi.impl.light.LightTypeElement;
import com.intellij.psi.impl.source.codeStyle.JavaCodeStyleManagerImpl;
import com.intellij.psi.impl.source.tree.PsiWhiteSpaceImpl;
import com.intellij.psi.javadoc.PsiDocComment;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.util.JavaPsiRecordUtil;
import com.intellij.psi.util.MethodSignatureUtil;
import com.intellij.psi.util.PropertyUtilBase;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.psi.util.TypeConversionUtil;
import com.intellij.refactoring.util.ModifierListUtil;
import com.intellij.util.ArrayUtil;
import com.intellij.util.CommonJavaRefactoringUtil;
import com.intellij.util.Function;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.ObjectUtils;
import com.intellij.util.VisibilityUtil;
import com.intellij.util.text.CharArrayUtil;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.text.UniqueNameGenerator;
import com.siyeh.ig.psiutils.CommentTracker;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.java.generate.GenerationUtil;
import org.jetbrains.java.generate.exception.GenerateCodeException;
import org.jetbrains.java.generate.template.TemplateResource;
import org.jetbrains.java.generate.template.TemplatesManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class GenerateMembersUtil {
  private static final Logger LOG = Logger.getInstance(GenerateMembersUtil.class);

  private GenerateMembersUtil() {
  }

  public static @NotNull <T extends GenerationInfo> List<T> insertMembersAtOffset(@NotNull PsiFile file,
                                                                                  int offset,
                                                                                  @NotNull List<T> memberPrototypes) throws IncorrectOperationException {
    return insertMembersAtOffset(file, offset, memberPrototypes, leaf -> findClassAtOffset(file, leaf));
  }

  public static @NotNull <T extends GenerationInfo> List<T> insertMembersAtOffset(@NotNull PsiClass psiClass,
                                                                                  int offset,
                                                                                  @NotNull List<T> memberPrototypes) throws IncorrectOperationException {
    return insertMembersAtOffset(psiClass.getContainingFile(), offset, memberPrototypes, leaf -> psiClass);
  }

  private static @NotNull <T extends GenerationInfo> List<T> insertMembersAtOffset(@NotNull PsiFile file,
                                                                                   int offset,
                                                                                   @NotNull List<T> memberPrototypes,
                                                                                   @NotNull Function<? super PsiElement, ? extends PsiClass> aClassFunction) throws IncorrectOperationException {
    if (memberPrototypes.isEmpty()) return memberPrototypes;
    final PsiElement leaf = file.findElementAt(offset);
    PsiElement anchor;
    PsiClass aClass;
    if (leaf != null){
      aClass = aClassFunction.fun(leaf);
      if (aClass == null) return Collections.emptyList();
      anchor = memberPrototypes.get(0).findInsertionAnchor(aClass, leaf);
    }
    else if (file instanceof PsiJavaFile javaFile &&
             javaFile.getClasses().length == 1 &&
             javaFile.getClasses()[0] instanceof PsiImplicitClass implicitClass) {
      anchor = null;
      aClass = implicitClass;
    }
    else {
      return Collections.emptyList();
    }

    if (anchor instanceof PsiWhiteSpace) {
      final ASTNode spaceNode = anchor.getNode();
      anchor = anchor.getNextSibling();

      assert spaceNode != null;
      if (spaceNode.getStartOffset() <= offset && spaceNode.getStartOffset() + spaceNode.getTextLength() >= offset) {
        String whiteSpace = spaceNode.getText().substring(0, offset - spaceNode.getStartOffset());
        if (!StringUtil.containsLineBreak(whiteSpace)) {
          // There is a possible case that the caret is located at the end of the line that already contains expression, say, we
          // want to override particular method while caret is located after the field.
          // Example - consider that we want to override toString() method at the class below:
          //     class Test {
          //         int i;<caret>
          //     }
          // We want to add line feed then in order to avoid situation like below:
          //     class Test {
          //         int i;@Override String toString() {
          //             super.toString();
          //         }
          //     }
          whiteSpace += "\n";
        }
        final PsiParserFacade parserFacade = PsiParserFacade.getInstance(file.getProject());
        final ASTNode singleNewLineWhitespace = parserFacade.createWhiteSpaceFromText(whiteSpace).getNode();
        if (singleNewLineWhitespace != null) {
          spaceNode.getTreeParent().replaceChild(spaceNode, singleNewLineWhitespace); // See http://jetbrains.net/jira/browse/IDEADEV-12837
        }
      }
    }

    // Q: shouldn't it be somewhere in PSI?
    PsiElement element = anchor;
    while (true) {
      if (element == null) break;
      if (element instanceof PsiField || element instanceof PsiMethod || element instanceof PsiClassInitializer) break;
      element = element.getNextSibling();
    }
    if (element instanceof PsiField field) {
      PsiTypeElement typeElement = field.getTypeElement();
      if (typeElement != null && !field.equals(typeElement.getParent())) {
        field.normalizeDeclaration();
        anchor = field;
      }
    }

    return insertMembersBeforeAnchor(aClass, anchor, memberPrototypes);
  }

  public static @NotNull <T extends GenerationInfo> List<T> insertMembersBeforeAnchor(@NotNull PsiClass aClass, @Nullable PsiElement anchor, @NotNull List<T> memberPrototypes) throws IncorrectOperationException {
    boolean before = true;
    for (T memberPrototype : memberPrototypes) {
      memberPrototype.insert(aClass, anchor, before);
      before = false;
      anchor = memberPrototype.getPsiMember();
    }
    return memberPrototypes;
  }

  /**
   * @see GenerationInfo#positionCaret(Editor, boolean)
   */
  public static void positionCaret(@NotNull Editor editor, @NotNull PsiElement firstMember, boolean toEditMethodBody) {
    LOG.assertTrue(firstMember.isValid());
    Project project = firstMember.getProject();

    if (toEditMethodBody) {
      PsiMethod method = (PsiMethod)firstMember;
      PsiCodeBlock body = method.getBody();
      if (body != null) {
        PositionInfo info = getPositionInfo(body);
        int start = info.start();
        int end = info.end();
        boolean adjustLineIndent = info.adjustLineIndent();

        editor.getCaretModel().moveToOffset(Math.min(start, end));
        editor.getScrollingModel().scrollToCaret(ScrollType.RELATIVE);
        if (start < end) {
          //Not an empty body
          editor.getSelectionModel().setSelection(start, end);
        } else if (adjustLineIndent) {
          Document document = editor.getDocument();
          RangeMarker marker = document.createRangeMarker(start, start);
          PsiDocumentManager.getInstance(project).doPostponedOperationsAndUnblockDocument(document);
          if (marker.isValid()) {
            CodeStyleManager.getInstance(project).adjustLineIndent(document, marker.getStartOffset());
          }
        }
        return;
      }
    }

    int offset = getOffsetInMethod(firstMember);

    editor.getCaretModel().moveToOffset(offset);
    editor.getScrollingModel().scrollToCaret(ScrollType.RELATIVE);
    editor.getSelectionModel().removeSelection();
  }

  public static void positionCaret(@NotNull ModNavigator navigator, @NotNull PsiElement firstMember, boolean toEditMethodBody) {
    LOG.assertTrue(firstMember.isValid());
    Project project = firstMember.getProject();

    if (toEditMethodBody) {
      PsiMethod method = (PsiMethod)firstMember;
      PsiCodeBlock body = method.getBody();
      if (body != null) {
        PositionInfo info = getPositionInfo(body);

        navigator.moveCaretTo(Math.min(info.start(), info.end()));
        if (info.start() < info.end()) {
          //Not an empty body
          navigator.select(TextRange.create(info.start(), info.end()));
        } else if (info.adjustLineIndent()) {
          Document document = firstMember.getContainingFile().getViewProvider().getDocument();
          RangeMarker marker = document.createRangeMarker(info.start(), info.start());
          PsiDocumentManager.getInstance(project).doPostponedOperationsAndUnblockDocument(document);
          if (marker.isValid()) {
            int offset = CodeStyleManager.getInstance(project).adjustLineIndent(document, marker.getStartOffset());
            navigator.moveCaretTo(offset);
          }
        }
        return;
      }
    }

    int offset = getOffsetInMethod(firstMember);
    navigator.moveCaretTo(offset);
  }

  /**
   * Runs the code cleanup on the inserted members in the writable copy of a {@link ModCommandAction},
   * like {@link GenerateMembersHandlerBase} does on the physical file, and puts the caret into the first member.
   *
   * @see GlobalInspectionContextBase#cleanupElementsInCopy(PsiElement...)
   */
  public static void cleanupAndPositionCaret(@NotNull List<? extends GenerationInfo> inserted,
                                             @NotNull ModPsiUpdater updater,
                                             boolean toEditMethodBody) {
    List<PsiMember> members = ContainerUtil.mapNotNull(inserted, GenerationInfo::getPsiMember);
    if (members.isEmpty()) return;
    SmartPsiElementPointer<PsiMember> first = SmartPointerManager.createPointer(members.getFirst());
    GlobalInspectionContextBase.cleanupElementsInCopy(members.toArray(PsiElement.EMPTY_ARRAY));
    PsiMember firstMember = first.getElement();
    if (firstMember != null) {
      positionCaret(updater, firstMember, toEditMethodBody);
    }
  }

  private static @NotNull PositionInfo getPositionInfo(PsiCodeBlock body) {
    PsiElement firstBodyElement = body.getFirstBodyElement();
    PsiElement l = firstBodyElement;
    while (l instanceof PsiWhiteSpace) l = l.getNextSibling();
    if (l == null) l = body;
    PsiElement lastBodyElement = body.getLastBodyElement();
    PsiElement r = lastBodyElement;
    while (r instanceof PsiWhiteSpace) r = r.getPrevSibling();
    if (r == null) r = body;

    int start = l.getTextRange().getStartOffset();
    int end = r.getTextRange().getEndOffset();

    boolean adjustLineIndent = false;

    // body is whitespace
    if (start > end &&
        firstBodyElement == lastBodyElement &&
        firstBodyElement instanceof PsiWhiteSpaceImpl
    ) {
      CharSequence chars = ((PsiWhiteSpaceImpl)firstBodyElement).getChars();
      if (chars.length() > 1 && chars.charAt(0) == '\n' && chars.charAt(1) == '\n') {
        start = end = firstBodyElement.getTextRange().getStartOffset() + 1;
        adjustLineIndent = true;
      }
    }
    return new PositionInfo(start, end, adjustLineIndent);
  }

  private record PositionInfo(int start, int end, boolean adjustLineIndent) {
  }

  private static int getOffsetInMethod(@NotNull PsiElement member) {
    if (member instanceof PsiMethod method) {
      PsiCodeBlock body = method.getBody();
      if (body == null) {
        return method.getTextRange().getStartOffset();
      }
      PsiJavaToken lBrace = body.getLBrace();
      assert lBrace != null : member.getText();
      return lBrace.getTextRange().getEndOffset();
    }
    return member.getTextRange().getStartOffset();
  }

  public static PsiElement insert(@NotNull PsiClass aClass, @NotNull PsiMember member, @Nullable PsiElement anchor, boolean before) throws IncorrectOperationException {
    if (member instanceof PsiMethod) {
      if (!aClass.isInterface()) {
        final PsiParameter[] parameters = ((PsiMethod)member).getParameterList().getParameters();
        final boolean generateFinals = JavaCodeStyleSettings.getInstance(aClass.getContainingFile()).GENERATE_FINAL_PARAMETERS;
        for (final PsiParameter parameter : parameters) {
          PsiUtil.setModifierProperty(parameter, PsiModifier.FINAL, generateFinals);
        }
      }
    }

    if (anchor != null) {
      return before ? aClass.addBefore(member, anchor) : aClass.addAfter(member, anchor);
    }
    else {
      return aClass.add(member);
    }
  }

  private static @Nullable PsiClass findClassAtOffset(@NotNull PsiFile file, PsiElement leaf) {
    PsiElement element = leaf;
    while (element != null && !(element instanceof PsiFile)) {
      if (element instanceof PsiClass psiClass && !(element instanceof PsiTypeParameter)) {
        if (psiClass.isEnum()) {
          PsiElement lastChild = null;
          for (PsiElement child = psiClass.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof PsiJavaToken && ";".equals(child.getText())) {
              lastChild = child;
              break;
            }
            else if (child instanceof PsiJavaToken && ",".equals(child.getText()) || child instanceof PsiEnumConstant) {
              lastChild = child;
            }
          }
          if (lastChild != null) {
            int adjustedOffset = lastChild.getTextRange().getEndOffset();
            if (leaf.getTextRange().getEndOffset() <= adjustedOffset) return findClassAtOffset(file, file.findElementAt(adjustedOffset));
          }
        }
        return psiClass;
      }
      element = element.getParent();
    }
    return null;
  }

  public static @NotNull PsiMethod substituteGenericMethod(@NotNull PsiMethod method, @NotNull PsiSubstitutor substitutor) {
    return substituteGenericMethod(method, substitutor, null);
  }

  public static @NotNull PsiMethod substituteGenericMethod(@NotNull PsiMethod sourceMethod,
                                                           @NotNull PsiSubstitutor substitutor,
                                                           @Nullable PsiElement target) {
    final Project project = sourceMethod.getProject();
    final JVMElementFactory factory = getFactory(sourceMethod.getProject(), target);
    final JavaCodeStyleManager codeStyleManager = JavaCodeStyleManager.getInstance(project);

    try {
      PsiMethod resultMethod = createMethod(factory, sourceMethod, target);
      copyModifiers(sourceMethod.getModifierList(), resultMethod.getModifierList());
      PsiSubstitutor collisionResolvedSubstitutor =
        substituteTypeParameters(factory, target, sourceMethod.getTypeParameterList(), resultMethod.getTypeParameterList(), substitutor, sourceMethod);
      substituteReturnType(PsiManager.getInstance(project), resultMethod, sourceMethod.getReturnType(), collisionResolvedSubstitutor);
      PsiTypeElement typeElement = resultMethod.getReturnTypeElement();
      if (typeElement != null && typeElement.getText().startsWith("@")) {
        // If return type is annotated, substituteReturnType will add the annotation into type element,
        // so the method should be reparsed to move it to the modifier list
        resultMethod = factory.createMethodFromText(resultMethod.getText(), target);
      }
      substituteParameters(factory, codeStyleManager, sourceMethod.getParameterList(), resultMethod.getParameterList(), collisionResolvedSubstitutor, target);
      copyDocComment(sourceMethod, resultMethod, factory);
      GlobalSearchScope scope = sourceMethod.getResolveScope();
      List<PsiClassType> thrownTypes = ExceptionUtil.collectSubstituted(collisionResolvedSubstitutor, sourceMethod.getThrowsList().getReferencedTypes(), scope);
      if (target instanceof PsiClass) {
        for (PsiMethod psiMethod : ((PsiClass)target).findMethodsBySignature(sourceMethod, true)) {
          if (psiMethod != null && psiMethod != sourceMethod && !MethodSignatureUtil.isSuperMethod(psiMethod, sourceMethod)) {
            PsiClass aSuper = psiMethod.getContainingClass();
            if (aSuper != null && aSuper != target) {
              PsiSubstitutor superClassSubstitutor = TypeConversionUtil.getSuperClassSubstitutor(aSuper, (PsiClass)target, PsiSubstitutor.EMPTY);
              ExceptionUtil.retainExceptions(thrownTypes, ExceptionUtil.collectSubstituted(superClassSubstitutor, psiMethod.getThrowsList().getReferencedTypes(), scope));
            }
          }
        }
      }
      substituteThrows(factory, resultMethod.getThrowsList(), collisionResolvedSubstitutor, sourceMethod, thrownTypes);
      sortModifiers(resultMethod, sourceMethod);
      return resultMethod;
    }
    catch (IncorrectOperationException e) {
      LOG.error(e);
      return sourceMethod;
    }
  }

  /**
   * Sorts the modifiers of the source method based on the order of the modifiers in the target method.
   *
   * @param targetMethod The target method whose modifier order will be used.
   * @param sourceMethod The source method whose modifiers will be sorted.
   */
  public static void sortModifiers(@NotNull PsiMethod targetMethod, @Nullable PsiMethod sourceMethod) {
    if (targetMethod instanceof LightMethod ||
        !targetMethod.isWritable() ||
        targetMethod.getLanguage() != JavaLanguage.INSTANCE) {
      return;
    }
    PsiModifierList newList = targetMethod.getModifierList();
    Map<@NotNull String, @NotNull PsiAnnotation> oldAnnotations = new HashMap<>();
    if (sourceMethod != null) {
      PsiModifierList oldList = sourceMethod.getModifierList();
      for (@NotNull PsiElement child : oldList.getChildren()) {
        if (child instanceof PsiAnnotation psiAnnotation) {
          String annotationQualifiedName = psiAnnotation.getQualifiedName();
          if (annotationQualifiedName != null) {
            oldAnnotations.put(annotationQualifiedName, psiAnnotation);
          }
        }
      }
    }
    Comparator<PsiAnnotation> comparator = Comparator.comparingInt(a -> {
      String q = a.getQualifiedName();
      if (q == null) return -1;
      PsiAnnotation old = oldAnnotations.get(q);
      //Probably, it is better to have it at the bottom if it is new.
      //For example, it preserves the current behavior for @Override
      if (old == null) return Integer.MAX_VALUE;
      return old.getTextRange().getStartOffset();
    });
    PsiModifierList newList2 = ModifierListUtil.createSortedModifierList(newList, comparator, false);
    if (newList2 != null) {
      new CommentTracker().replace(newList, newList2);
    }
  }

  private static void copyModifiers(@NotNull PsiModifierList sourceModifierList,
                                    @NotNull PsiModifierList targetModifierList) {
    VisibilityUtil.setVisibility(targetModifierList, VisibilityUtil.getVisibilityModifier(sourceModifierList));
  }

  private static @NotNull PsiSubstitutor substituteTypeParameters(@NotNull JVMElementFactory factory,
                                                                  @Nullable PsiElement target,
                                                                  @Nullable PsiTypeParameterList sourceTypeParameterList,
                                                                  @Nullable PsiTypeParameterList targetTypeParameterList,
                                                                  @NotNull PsiSubstitutor substitutor,
                                                                  @NotNull PsiMethod sourceMethod) {
    if (sourceTypeParameterList == null || targetTypeParameterList == null || PsiUtil.isRawSubstitutor(sourceMethod, substitutor)) {
      return substitutor;
    }

    final Map<PsiTypeParameter, PsiType> substitutionMap = new HashMap<>(substitutor.getSubstitutionMap());
    for (PsiTypeParameter typeParam : sourceTypeParameterList.getTypeParameters()) {
      final PsiTypeParameter substitutedTypeParam = substituteTypeParameter(factory, typeParam, substitutor, sourceMethod);

      final PsiTypeParameter resolvedTypeParam = resolveTypeParametersCollision(factory, sourceTypeParameterList, target,
                                                                                substitutedTypeParam, substitutor);
      targetTypeParameterList.add(resolvedTypeParam);
      if (substitutedTypeParam != resolvedTypeParam) {
        substitutionMap.put(typeParam, factory.createType(resolvedTypeParam));
      }
    }
    return substitutionMap.isEmpty() ? substitutor : factory.createSubstitutor(substitutionMap);
  }

  private static @NotNull PsiTypeParameter resolveTypeParametersCollision(@NotNull JVMElementFactory factory,
                                                                          @NotNull PsiTypeParameterList sourceTypeParameterList,
                                                                          @Nullable PsiElement target,
                                                                          @NotNull PsiTypeParameter typeParam,
                                                                          @NotNull PsiSubstitutor substitutor) {
    String typeParamName = typeParam.getName();
    for (PsiType type : substitutor.getSubstitutionMap().values()) {
      if (type != null && Objects.equals(type.getCanonicalText(), typeParamName)) {
        final String newName = suggestUniqueTypeParameterName(typeParamName, sourceTypeParameterList, PsiTreeUtil.getParentOfType(target, PsiClass.class, false));
        return factory.createTypeParameter(newName, typeParam.getSuperTypes());
      }
    }
    return factory.createTypeParameter(typeParamName, typeParam.getSuperTypes());
  }

  private static @NotNull String suggestUniqueTypeParameterName(@NotNull String baseName, @NotNull PsiTypeParameterList typeParameterList, @Nullable PsiClass targetClass) {
    int i = 0;
    while (true) {
      final String newName = baseName + ++i;
      if (checkUniqueTypeParameterName(newName, typeParameterList) && (targetClass == null || checkUniqueTypeParameterName(newName, targetClass.getTypeParameterList()))) {
        return newName;
      }
    }
  }


  private static boolean checkUniqueTypeParameterName(@NotNull String baseName, @Nullable PsiTypeParameterList typeParameterList) {
    if (typeParameterList == null) return true;

    for (PsiTypeParameter typeParameter : typeParameterList.getTypeParameters()) {
      if (Objects.equals(typeParameter.getName(), baseName)) {
        return false;
      }
    }
    return true;
  }


  private static @NotNull PsiTypeParameter substituteTypeParameter(@NotNull JVMElementFactory factory,
                                                                   @NotNull PsiTypeParameter typeParameter,
                                                                   @NotNull PsiSubstitutor substitutor,
                                                                   @NotNull PsiMethod sourceMethod) {
    if (typeParameter instanceof LightElement || typeParameter instanceof PsiCompiledElement) {
      List<PsiClassType> substitutedSupers = ContainerUtil.map(typeParameter.getSuperTypes(), t -> ObjectUtils.notNull(toClassType(substitutor.substitute(t)), t));
      return factory.createTypeParameter(Objects.requireNonNull(typeParameter.getName()), substitutedSupers.toArray(PsiClassType.EMPTY_ARRAY));
    }

    PsiTypeParameter copy = (PsiTypeParameter)typeParameter.copy();
    LOG.assertTrue(copy != null, typeParameter);
    final Map<PsiElement, PsiElement> replacementMap = new HashMap<>();
    copy.accept(new JavaRecursiveElementVisitor() {
      @Override
      public void visitReferenceElement(@NotNull PsiJavaCodeReferenceElement reference) {
        super.visitReferenceElement(reference);
        final PsiElement resolve = reference.resolve();
        if (resolve instanceof PsiTypeParameter) {
          final PsiType type = factory.createType((PsiTypeParameter)resolve);
          replacementMap.put(reference, factory.createReferenceElementByType((PsiClassType)substituteType(substitutor, type, sourceMethod, null)));
        }
      }
    });
    return (PsiTypeParameter)CommonJavaRefactoringUtil.replaceElementsWithMap(copy, replacementMap);
  }

  private static PsiClassType toClassType(PsiType type) {
    if (type instanceof PsiClassType) {
      return (PsiClassType)type;
    }
    if (type instanceof PsiCapturedWildcardType) {
      return toClassType(((PsiCapturedWildcardType)type).getUpperBound());
    }
    if (type instanceof PsiWildcardType) {
      return toClassType(((PsiWildcardType)type).getBound());
    }
    return null;
  }

  private static void substituteParameters(@NotNull JVMElementFactory factory,
                                           @NotNull JavaCodeStyleManager codeStyleManager,
                                           @NotNull PsiParameterList sourceParameterList,
                                           @NotNull PsiParameterList targetParameterList,
                                           @NotNull PsiSubstitutor substitutor, PsiElement target) {
    final PsiParameter[] parameters = sourceParameterList.getParameters();
    final PsiParameter[] newParameters = overriddenParameters(parameters, factory, codeStyleManager, substitutor, target);
    for (int i = 0; i < newParameters.length; i++) {
      final PsiParameter newParameter = newParameters[i];
      copyOrReplaceModifierList(parameters[i], target, newParameter);
      targetParameterList.add(newParameter);
    }
  }

  public static PsiParameter @NotNull [] overriddenParameters(PsiParameter @NotNull [] parameters,
                                                              @NotNull JVMElementFactory factory,
                                                              @NotNull JavaCodeStyleManager codeStyleManager,
                                                              @NotNull PsiSubstitutor substitutor,
                                                              @Nullable PsiElement target) {
    PsiParameter[] result = new PsiParameter[parameters.length];
    UniqueNameGenerator generator = new UniqueNameGenerator();

    for (int i = 0; i < parameters.length; i++) {
      PsiParameter parameter = parameters[i];
      final PsiType parameterType = parameter.getType();
      PsiElement declarationScope = parameter.getDeclarationScope();
      PsiType substituted = declarationScope instanceof PsiTypeParameterListOwner ? substituteType(substitutor, parameterType, (PsiTypeParameterListOwner)declarationScope, parameter.getModifierList())
                                                                                  : parameterType;
      String paramName = parameter.getName();
      boolean isBaseNameGenerated = true;
      final boolean isSubstituted = substituted.equals(parameterType);
      if (!isSubstituted && isBaseNameGenerated(codeStyleManager, TypeConversionUtil.erasure(parameterType), paramName)) {
        isBaseNameGenerated = false;
      }

      if (isBaseNameGenerated && !isSubstituted && isBaseNameGenerated(codeStyleManager, parameterType, paramName) ||
          !factory.isValidParameterName(paramName)) {
        String[] names = codeStyleManager.suggestVariableName(VariableKind.PARAMETER, null, null, substituted).names;
        if (names.length > 0) {
          paramName = generator.generateUniqueName(names[0]);
        }
        else {
          paramName = generator.generateUniqueName("p");
        }
      }
      else if (!generator.value(paramName)) {
        paramName = generator.generateUniqueName(paramName);
      }
      generator.addExistingName(paramName);
      PsiType expressionType = GenericsUtil.getVariableTypeByExpressionType(substituted);
      if (expressionType instanceof PsiArrayType && substituted instanceof PsiEllipsisType) {
        expressionType = new PsiEllipsisType(((PsiArrayType)expressionType).getComponentType())
          .annotate(expressionType.getAnnotationProvider());
      }
      result[i] = factory.createParameter(paramName, expressionType, target);
    }
    return result;
  }

  private static void substituteThrows(@NotNull JVMElementFactory factory,
                                       @NotNull PsiReferenceList targetThrowsList,
                                       @NotNull PsiSubstitutor substitutor,
                                       @NotNull PsiMethod sourceMethod,
                                       @NotNull List<? extends PsiClassType> thrownTypes) {
    for (PsiClassType thrownType : thrownTypes) {
      targetThrowsList.add(factory.createReferenceElementByType((PsiClassType)substituteType(substitutor, thrownType, sourceMethod, null)));
    }
  }

  private static void copyDocComment(@NotNull PsiMethod source, @NotNull PsiMethod target, @NotNull JVMElementFactory factory) {
    final PsiElement navigationElement = source.getNavigationElement();
    if (navigationElement instanceof PsiDocCommentOwner) {
      final PsiDocComment docComment = ((PsiDocCommentOwner)navigationElement).getDocComment();
      if (docComment != null && !(docComment instanceof PsiCompiledElement)) {
        target.addAfter(factory.createDocCommentFromText(docComment.getText()), null);
      }
    }
    final PsiParameter[] sourceParameters = source.getParameterList().getParameters();
    final PsiParameterList targetParameterList = target.getParameterList();
    CommonJavaRefactoringUtil.fixJavadocsForParams(target, Set.of(targetParameterList.getParameters()), pair -> {
      final int parameterIndex = targetParameterList.getParameterIndex(pair.first);
      if (parameterIndex >= 0 && parameterIndex < sourceParameters.length) {
        return Comparing.strEqual(pair.second, sourceParameters[parameterIndex].getName());
      }
      return false;
    });
  }

  private static @NotNull PsiMethod createMethod(@NotNull JVMElementFactory factory,
                                                 @NotNull PsiMethod method, PsiElement target) {
    if (method.isConstructor()) {
      return factory.createConstructor(method.getName(), target);
    }
    return factory.createMethod(method.getName(), PsiTypes.voidType(), target);
  }

  private static void substituteReturnType(@NotNull PsiManager manager,
                                           @NotNull PsiMethod method,
                                           @Nullable PsiType returnType,
                                           @NotNull PsiSubstitutor substitutor) {
    final PsiTypeElement returnTypeElement = method.getReturnTypeElement();
    if (returnTypeElement == null || returnType == null) {
      return;
    }
    final PsiType substitutedReturnType = substituteType(substitutor, returnType, method, method.getModifierList());

    returnTypeElement.replace(new LightTypeElement(manager, substitutedReturnType instanceof PsiWildcardType ? TypeConversionUtil.erasure(substitutedReturnType) : substitutedReturnType));
  }

  private static @NotNull JVMElementFactory getFactory(@NotNull Project p, @Nullable PsiElement target) {
    return target == null ? JavaPsiFacade.getElementFactory(p) : JVMElementFactories.requireFactory(target.getLanguage(), p);
  }

  private static boolean isBaseNameGenerated(@NotNull JavaCodeStyleManager csManager, @NotNull PsiType parameterType, @NotNull String paramName) {
    if (Arrays.asList(csManager.suggestVariableName(VariableKind.PARAMETER, null, null, parameterType).names).contains(paramName)) {
      return true;
    }
    final String typeName = JavaCodeStyleManagerImpl.getTypeName(parameterType);
    return typeName != null &&
           NameUtil.getSuggestionsByName(typeName, "", "", false, false, parameterType instanceof PsiArrayType).contains(paramName);
  }

  private static PsiType substituteType(final PsiSubstitutor substitutor, final PsiType type, @NotNull PsiTypeParameterListOwner owner, PsiModifierList modifierList) {
    PsiType substitutedType = PsiUtil.isRawSubstitutor(owner, substitutor)
                    ? TypeConversionUtil.erasure(type)
                    : GenericsUtil.eliminateWildcards(substitutor.substitute(type), false, true);
    return substitutedType != null ? AnnotationTargetUtil.keepStrictlyTypeUseAnnotations(modifierList, substitutedType) : null;
  }

  public static boolean isChildInRange(PsiElement child, PsiElement first, PsiElement last) {
    if (child.equals(first)) return true;
    while (true) {
      if (child.equals(first)) return false; // before first
      if (child.equals(last)) return true;
      child = child.getNextSibling();
      if (child == null) return false;
    }
  }

  /**
   * May add @Override, body according to the override template and align throws list according to the super method
   */
  public static void setupGeneratedMethod(PsiMethod method) {
    PsiClass containingClass = method.getContainingClass();
    PsiClass base = containingClass == null ? null : containingClass.getSuperClass();
    PsiMethod overridden = base == null ? null : base.findMethodBySignature(method, true);

    boolean emptyTemplate = true;
    PsiCodeBlock body = method.getBody();
    if (body != null) {
      PsiJavaToken lBrace = body.getLBrace();
      int left = lBrace != null ? lBrace.getStartOffsetInParent() + 1 : 0;
      PsiJavaToken rBrace = body.getRBrace();
      int right = rBrace != null ? rBrace.getStartOffsetInParent() : body.getTextLength();
      emptyTemplate = StringUtil.isEmptyOrSpaces(body.getText().substring(left, right));
    }

    if (overridden == null) {
      if (emptyTemplate) {
        CreateFromUsageUtils.setupMethodBody(method);
      }
      return;
    }

    PsiSubstitutor classSubstitutor = TypeConversionUtil.getSuperClassSubstitutor(base, containingClass, PsiSubstitutor.EMPTY);
    PsiElementFactory factory = JavaPsiFacade.getElementFactory(method.getProject());
    String throwsList =
      Arrays.stream(overridden.getThrowsList().getReferencedTypes())
        .map(classSubstitutor::substitute)
        .filter(Objects::nonNull)
        .map(type -> type.getCanonicalText())
        .collect(Collectors.joining(", "));
    if (throwsList.isEmpty()) {
      method.getThrowsList().delete();
    }
    else {
      method.getThrowsList().replace(factory.createMethodFromText("void m() throws " + throwsList + ";", method).getThrowsList());
    }

    if (emptyTemplate) {
      OverrideImplementUtil.setupMethodBody(method, overridden, containingClass);
    }
    OverrideImplementUtil.annotateOnOverrideImplement(method, base, overridden);
  }

  public static void copyOrReplaceModifierList(@NotNull PsiModifierListOwner sourceParam, @Nullable PsiElement targetClass, @NotNull PsiModifierListOwner targetParam) {
    PsiModifierList sourceModifierList = sourceParam.getModifierList();
    PsiModifierList targetModifierList = targetParam.getModifierList();

    if (sourceModifierList != null && targetModifierList != null) {
      for (@PsiModifier.ModifierConstant String m : PsiModifier.MODIFIERS) {
        targetModifierList.setModifierProperty(m, sourceParam.hasModifierProperty(m));
      }

      OverrideImplementsAnnotationsHandler.repeatAnnotationsFromSource(sourceParam, targetClass, targetParam);
    }
  }

  public static void copyAnnotations(@NotNull PsiModifierList source, @NotNull PsiModifierList target, String... skipAnnotations) {
    for (PsiAnnotation annotation : source.getAnnotations()) {
      PsiJavaCodeReferenceElement ref = annotation.getNameReferenceElement();
      if (ref == null) continue;
      PsiClass oldClass = ObjectUtils.tryCast(ref.resolve(), PsiClass.class);
      if (oldClass == null) continue;
      String qualifiedName = oldClass.getQualifiedName();
      if (qualifiedName == null || ArrayUtil.contains(qualifiedName, skipAnnotations) || target.hasAnnotation(qualifiedName)) {
        continue;
      }
      PsiClass newClass = JavaPsiFacade.getInstance(target.getProject()).findClass(qualifiedName, target.getResolveScope());
      if (newClass == null || !oldClass.getManager().areElementsEquivalent(oldClass, newClass)) continue;
      AddAnnotationPsiFix.addPhysicalAnnotationIfAbsent(qualifiedName, annotation.getParameterList().getAttributes(), target);
    }
  }

  public static void copyAnnotations(@NotNull PsiModifierListOwner source, @NotNull PsiModifierListOwner target, String... skipAnnotations) {
    PsiModifierList targetModifierList = target.getModifierList();
    PsiModifierList sourceModifierList = source.getModifierList();
    if (targetModifierList == null || sourceModifierList == null) return;
    copyAnnotations(sourceModifierList, targetModifierList, skipAnnotations);
  }

  //java bean getters/setters
  public static PsiMethod generateSimpleGetterPrototype(@NotNull PsiField field) {
    return generatePrototype(field, PropertyUtilBase.generateGetterPrototype(field));
  }

  public static PsiMethod generateSimpleSetterPrototype(@NotNull PsiField field) {
    return generatePrototype(field, PropertyUtilBase.generateSetterPrototype(field));
  }

  public static PsiMethod generateSimpleSetterPrototype(PsiField field, PsiClass targetClass) {
    return generatePrototype(field, PropertyUtilBase.generateSetterPrototype(field, targetClass));
  }

  //custom getters/setters
  public static @NotNull String suggestGetterName(PsiField field) {
    return generateGetterPrototype(field).getName();
  }

  public static @NotNull String suggestGetterName(String name, PsiType type, Project project) {
    if (type instanceof PsiEllipsisType) {
      type = ((PsiEllipsisType)type).toArrayType();
    }
    return suggestGetterName(JavaPsiFacade.getElementFactory(project).createField(name, type));
  }

  public static @NotNull String suggestSetterName(PsiField field) {
    return generateSetterPrototype(field).getName();
  }

  public static @NotNull String suggestSetterName(String name, PsiType type, Project project) {
    if (type instanceof PsiEllipsisType) {
      type = ((PsiEllipsisType)type).toArrayType();
    }
    return suggestSetterName(JavaPsiFacade.getElementFactory(project).createField(name, type));
  }

  public static @NotNull PsiMethod generateGetterPrototype(@NotNull PsiField field) {
    return generateGetterPrototype(field, true);
  }

  public static @NotNull PsiMethod generateSetterPrototype(@NotNull PsiField field) {
    return generateSetterPrototype(field, true);
  }

  public static @NotNull PsiMethod generateSetterPrototype(@NotNull PsiField field, PsiClass aClass) {
    return generatePrototype(field, aClass, true, GetterSetterGenerationOptions.empty(), SetterTemplatesManager.getInstance());
  }

  static @NotNull PsiMethod generateGetterPrototype(@NotNull PsiField field, boolean ignoreInvalidTemplate) {
    return generateGetterPrototype(field, ignoreInvalidTemplate, GetterSetterGenerationOptions.empty());
  }

  static @NotNull PsiMethod generateSetterPrototype(@NotNull PsiField field, boolean ignoreInvalidTemplate) {
    return generateSetterPrototype(field, ignoreInvalidTemplate, GetterSetterGenerationOptions.empty());
  }

  static @NotNull PsiMethod generateGetterPrototype(@NotNull PsiField field, boolean ignoreInvalidTemplate, @NotNull GetterSetterGenerationOptions options) {
    return generatePrototype(field, field.getContainingClass(), ignoreInvalidTemplate, options, GetterTemplatesManager.getInstance());
  }

  static @NotNull PsiMethod generateSetterPrototype(@NotNull PsiField field, boolean ignoreInvalidTemplate, @NotNull GetterSetterGenerationOptions options) {
    return generatePrototype(field, field.getContainingClass(), ignoreInvalidTemplate, options, SetterTemplatesManager.getInstance());
  }

  private static @NotNull PsiMethod generatePrototype(@NotNull PsiField field,
                                                      PsiClass psiClass,
                                                      boolean ignoreInvalidTemplate,
                                                      @NotNull GetterSetterGenerationOptions options,
                                                      @NotNull TemplatesManager templatesManager) {
    boolean isGetter = templatesManager instanceof GetterTemplatesManager;
    PsiMethod draft = generatePrototypeDraft(field, psiClass, ignoreInvalidTemplate, options, templatesManager, null);
    return finishPrototype(field, draft, isGetter, options);
  }

  /**
   * The first step of a getter or a setter prototype: the method that the template gives.
   * It has the name and the parameter types of the prototype. {@link #finishPrototype} does the rest.
   *
   * @param visibility the visibility modifier that the method gets, or null to keep the modifiers of the template
   */
  private static @NotNull PsiMethod generatePrototypeDraft(@NotNull PsiField field,
                                                           PsiClass psiClass,
                                                           boolean ignoreInvalidTemplate,
                                                           @NotNull GetterSetterGenerationOptions options,
                                                           @NotNull TemplatesManager templatesManager,
                                                           @PsiModifier.ModifierConstant @Nullable String visibility) {
    Project project = field.getProject();
    PsiElementFactory factory = JavaPsiFacade.getElementFactory(project);
    boolean isGetter = templatesManager instanceof GetterTemplatesManager;
    String templateName = isGetter ? options.getterTemplate() : options.setterTemplate();
    TemplateResource chosenTemplate = templateName == null ? null : templatesManager.findTemplateByName(templateName);
    String template = (chosenTemplate == null ? templatesManager.getDefaultTemplate() : chosenTemplate).getTemplate();
    Function<String, String> calculateTemplateText =
      currentTemplate ->
        GenerationUtil.velocityGenerateCode(psiClass, Collections.singletonList(field), new HashMap<>(), currentTemplate, 0, false);
    String methodText;
    try {
      methodText = calculateTemplateText.fun(template);
    }
    catch (GenerateCodeException e) {
      if (ignoreInvalidTemplate) {
        LOG.info(e);
        methodText = calculateTemplateText.fun(templatesManager.getDefaultTemplates().get(0).getTemplate());
      }
      else {
        throw e;
      }
    }

    PsiMethod result;
    try {
      result = factory.createMethodFromText(visibility == null ? methodText : withVisibility(methodText, visibility), psiClass);
    }
    catch (IncorrectOperationException e) {
      if (ignoreInvalidTemplate) {
        LOG.info(e);
        result = isGetter ? PropertyUtilBase.generateGetterPrototype(field) : PropertyUtilBase.generateSetterPrototype(field);
      }
      else {
        throw new GenerateCodeException(e);
      }
    }
    if (visibility != null && !visibility.equals(VisibilityUtil.getVisibilityModifier(result.getModifierList()))) {
      VisibilityUtil.setVisibility(result.getModifierList(), visibility);
    }
    return result;
  }

  private static final Pattern VISIBILITY_MODIFIER = Pattern.compile("\\b(public|protected|private)\\b");

  /**
   * Puts the visibility modifier into the text of a method, because a change of the parsed method costs more.
   *
   * @return the given text if the modifier cannot go before it: the visibility has no keyword, the text does not start
   * with a modifier or a type, or the text has a visibility modifier already. The caller then changes the parsed method.
   * A text with a Unicode escape stays too: the lexer reads the escape as its character, and the search for a modifier does not.
   */
  private static @NotNull String withVisibility(@NotNull String methodText, @PsiModifier.ModifierConstant @NotNull String visibility) {
    if (PsiModifier.PACKAGE_LOCAL.equals(visibility) || methodText.contains("\\u")) return methodText;
    int start = CharArrayUtil.shiftForward(methodText, 0, " \t\n");
    if (start == methodText.length() || !Character.isJavaIdentifierStart(methodText.charAt(start))) return methodText;
    if (VISIBILITY_MODIFIER.matcher(methodText).find()) return methodText;
    return visibility + " " + methodText;
  }

  /**
   * The second step of a getter or a setter prototype: the format, the type and the nullability annotations of the field,
   * {@code @Override}, the visibility and the order of the modifiers.
   * The step keeps the name of {@code result} and the erasure of its parameter types.
   */
  private static @NotNull PsiMethod finishPrototype(@NotNull PsiField field,
                                                    @NotNull PsiMethod result,
                                                    boolean isGetter,
                                                    @NotNull GetterSetterGenerationOptions options) {
    Project project = field.getProject();
    result = (PsiMethod)CodeStyleManager.getInstance(project).reformat(result);

    PsiModifierListOwner annotationTarget = annotationTarget(result, isGetter);
    PsiTypeElement fieldTypeElement = annotationTarget == null ? null : createFieldTypeElement(field, annotationTarget, options);
    if (fieldTypeElement != null) {
      fieldTypeElement = (PsiTypeElement)CodeStyleManager.getInstance(project).reformat(fieldTypeElement);
      Objects.requireNonNull(typeElementOf(annotationTarget)).replace(fieldTypeElement);
      NullableNotNullManager.getInstance(project).copyNullableOrNotNullAnnotation(field, annotationTarget);
    }

    PsiMethod method = generatePrototype(field, result);
    PsiModifierList modifierList = method.getModifierList();
    PsiModifierList newList = ModifierListUtil.createSortedModifierList(modifierList, null, true);
    if (newList != null) {
      new CommentTracker().replace(modifierList, newList);
    }
    return method;
  }

  /** The element that gets the type and the nullability annotations of the field: a getter, or the only parameter of a setter. */
  private static @Nullable PsiModifierListOwner annotationTarget(@NotNull PsiMethod prototype, boolean isGetter) {
    if (isGetter) return prototype;
    PsiParameter[] parameters = prototype.getParameterList().getParameters();
    return parameters.length == 1 ? parameters[0] : null;
  }

  private static @Nullable PsiTypeElement typeElementOf(@NotNull PsiModifierListOwner annotationTarget) {
    return annotationTarget instanceof PsiParameter parameter ? parameter.getTypeElement()
                                                               : ((PsiMethod)annotationTarget).getReturnTypeElement();
  }

  /**
   * @return the type element with the type text of the field that {@link #finishPrototype} puts in place of the type element
   * of the target, or null if the target keeps its type element: it has none, or its type is not the type of the field
   */
  private static @Nullable PsiTypeElement createFieldTypeElement(@NotNull PsiField field,
                                                                 @NotNull PsiModifierListOwner annotationTarget,
                                                                 @NotNull GetterSetterGenerationOptions options) {
    PsiTypeElement typeElement = typeElementOf(annotationTarget);
    if (typeElement == null) return null;
    PsiType targetType = annotationTarget instanceof PsiParameter parameter ? parameter.getType() : typeElement.getType();
    PsiType fieldType = field.getType();
    if (!targetType.getCanonicalText(false).equals(fieldType.getCanonicalText(false))) return null;
    PsiElementFactory factory = JavaPsiFacade.getElementFactory(field.getProject());
    String type = options.copyAllAnnotations() ? fieldType.getCanonicalText(true) : getTypeWithNullableAnnotations(factory, field);
    return factory.createTypeElementFromText(type, annotationTarget);
  }

  /**
   * A getter or a setter prototype of a field in two steps, for a caller that needs only the signature of most prototypes.
   * The draft is the method that the template gives, with the visibility modifier of the prototype.
   * It has the name of the prototype.
   * {@link #finish()} gives the same method as {@link #generateGetterPrototype} or {@link #generateSetterPrototype}
   * with {@link GetterSetterGenerationOptions#empty()}. A draft has no other options: a caller with options uses these methods.
   * It can put the type text of the field in place of the return type of a getter and of the parameter type of a setter.
   * The text of the field type has no array brackets that follow the field name, so the type can be another one.
   * For a field with such brackets, the draft is the prototype already. A reader of the draft thus sees the types of the prototype.
   */
  @ApiStatus.Internal
  public static final class PrototypeDraft {
    private final @NotNull PsiField myField;
    private final @NotNull PsiMethod myDraft;
    private final boolean myGetter;
    private final boolean myFinished;

    private PrototypeDraft(@NotNull PsiField field, @NotNull PsiMethod draft, boolean getter, boolean finished) {
      myField = field;
      myDraft = draft;
      myGetter = getter;
      myFinished = finished;
    }

    public @NotNull PsiMethod getDraft() {
      return myDraft;
    }

    /** The visibility modifier that the prototype has. */
    public @PsiModifier.ModifierConstant @NotNull String getVisibility() {
      return suggestVisibility(myField, false);
    }

    /** The return type that the prototype has. */
    public @Nullable PsiType getReturnType() {
      PsiType draftType = myDraft.getReturnType();
      if (myFinished) return draftType;
      PsiTypeElement fieldTypeElement = myGetter ? createFieldTypeElement(myField, myDraft, GetterSetterGenerationOptions.empty()) : null;
      PsiTypeElement draftTypeElement = myDraft.getReturnTypeElement();
      if (fieldTypeElement == null || draftType == null || draftTypeElement == null) return draftType;
      // `finish()` replaces only the type element. The array brackets that follow the parameter list stay.
      PsiType type = fieldTypeElement.getType();
      int brackets = draftType.getArrayDimensions() - draftTypeElement.getType().getArrayDimensions();
      for (int i = 0; i < brackets; i++) {
        type = type.createArrayType();
      }
      return type;
    }

    /**
     * @return false if the prototype has another erasure of a parameter type than the draft: {@link #finish()} gives the signature then.
     * {@link #finish()} replaces only the type element of the parameter, and the array brackets that follow the parameter name
     * stay. Thus the types of the two type elements tell if the parameter type changes, not the type of the parameter.
     */
    public boolean hasSignatureOfPrototype() {
      if (myFinished) return true;
      PsiModifierListOwner annotationTarget = myGetter ? null : annotationTarget(myDraft, false);
      if (!(annotationTarget instanceof PsiParameter parameter)) return true;
      PsiTypeElement fieldTypeElement = createFieldTypeElement(myField, parameter, GetterSetterGenerationOptions.empty());
      if (fieldTypeElement == null) return true;
      PsiTypeElement draftTypeElement = Objects.requireNonNull(parameter.getTypeElement());
      return TypeConversionUtil.erasure(fieldTypeElement.getType()).equals(TypeConversionUtil.erasure(draftTypeElement.getType()));
    }

    /** Must be called once at most: the draft becomes the prototype. */
    public @NotNull PsiMethod finish() {
      return myFinished ? myDraft : finishPrototype(myField, myDraft, myGetter, GetterSetterGenerationOptions.empty());
    }
  }

  /**
   * @return the draft of the getter or of the setter of the field, with the template of the settings
   * @throws GenerateCodeException if the template is not valid and {@code ignoreInvalidTemplate} is false
   */
  static @NotNull PrototypeDraft generatePrototypeDraft(@NotNull PsiField field, boolean getter, boolean ignoreInvalidTemplate) {
    TemplatesManager templatesManager = getter ? GetterTemplatesManager.getInstance() : SetterTemplatesManager.getInstance();
    // A reader of the draft, such as a filter of completion items, can ask for the visibility of the method.
    PsiMethod draft = generatePrototypeDraft(field, field.getContainingClass(), ignoreInvalidTemplate,
                                             GetterSetterGenerationOptions.empty(), templatesManager, suggestVisibility(field, false));
    boolean finished = hasBracketsAfterName(field);
    return new PrototypeDraft(field, finished ? finishPrototype(field, draft, getter, GetterSetterGenerationOptions.empty()) : draft,
                              getter, finished);
  }

  /** {@code String values[]}: the type of the field has more array dimensions than the type of its type element. */
  private static boolean hasBracketsAfterName(@NotNull PsiField field) {
    PsiTypeElement typeElement = field.getTypeElement();
    return typeElement != null && typeElement.getType().getArrayDimensions() != field.getType().getArrayDimensions();
  }

  /**
   * Let's keep only nullable annotations, otherwise it can bother users who use frameworks, especially Hibernate
   */
  private static @NotNull String getTypeWithNullableAnnotations(@NotNull PsiElementFactory factory, @NotNull PsiField field) {
    PsiTypeElement typeElement = field.getTypeElement();
    PsiType psiType = field.getType();
    if(typeElement == null) return psiType.getCanonicalText(false);
    List<PsiElement> stack = new ArrayList<>();
    stack.add(typeElement);
    StringBuilder builder = new StringBuilder();
    while (!stack.isEmpty()) {
      PsiElement current = stack.removeLast();
      if (current instanceof PsiAnnotation annotation) {
        if (!NullableNotNullManager.isNullabilityAnnotation(annotation)) {
          continue;
        }
      }
      PsiElement[] children = current.getChildren();
      if(children.length > 0) {
        for (int i = children.length-1; i >= 0; i--) {
          stack.add(children[i]);
        }
        continue;
      }
      builder.append(current.getText());
    }
    PsiAnnotation[] annotations = field.getAnnotations();
    for (int i = annotations.length - 1; i >= 0; i--) {
      PsiAnnotation annotation = annotations[i];
      if (AnnotationTargetUtil.isTypeAnnotation(annotation) &&
          AnnotationTargetUtil.findAnnotationTarget(annotation, PsiAnnotation.TargetType.FIELD) == null &&
          NullableNotNullManager.isNullabilityAnnotation(annotation)) {
        builder.insert(0, annotation.getText() + " ");
      }
    }
    return builder.toString();
  }

  private static @NotNull PsiMethod generatePrototype(@NotNull PsiField field, @NotNull PsiMethod result) {
    return setVisibility(field, annotateOnOverrideImplement(field.getContainingClass(), result));
  }

  @Contract("_, null -> null; _, !null -> !null")
  public static PsiMethod setVisibility(PsiMember member, PsiMethod prototype) {
    if (prototype == null) return null;

    VisibilityUtil.setVisibility(prototype.getModifierList(), suggestVisibility(member, prototype.isConstructor()));

    return prototype;
  }

  /** The visibility modifier that {@link #setVisibility} gives to the prototype of a member. */
  private static @PsiModifier.ModifierConstant @NotNull String suggestVisibility(@NotNull PsiMember member, boolean constructor) {
    PsiFile file = member.getContainingFile();
    JavaCodeStyleSettings javaSettings =
      file != null
      ? JavaCodeStyleSettings.getInstance(file)
      : CodeStyle.getProjectOrDefaultSettings(member.getProject()).getCustomSettings(JavaCodeStyleSettings.class);
    String visibility = javaSettings.VISIBILITY;

    final PsiClass containingClass = member.getContainingClass();
    if (VisibilityUtil.ESCALATE_VISIBILITY.equals(visibility)) {
      PsiClass aClass = member instanceof PsiClass ? (PsiClass)member : containingClass;
      return PsiUtil.getSuitableModifierForMember(aClass, constructor);
    }
    return (containingClass != null && containingClass.isRecord()) ? PsiModifier.PUBLIC : visibility;
  }

  @Contract("_, null -> null; _, !null -> !null")
  public static PsiMethod annotateOnOverrideImplement(@Nullable PsiClass targetClass, @Nullable PsiMethod generated) {
    if (generated == null || targetClass == null) return generated;

    if (JavaCodeStyleSettings.getInstance(targetClass.getContainingFile()).INSERT_OVERRIDE_ANNOTATION) {
      PsiMethod superMethod = targetClass.findMethodBySignature(generated, true);
      if (superMethod != null && superMethod.getContainingClass() != targetClass && PsiUtil.isAccessible(superMethod, targetClass, null)) {
        OverrideImplementUtil.annotateOnOverrideImplement(generated, targetClass, superMethod, true);
      }
      if (JavaPsiRecordUtil.getRecordComponentForAccessor(generated) != null) {
        AddAnnotationPsiFix
          .addPhysicalAnnotationIfAbsent(CommonClassNames.JAVA_LANG_OVERRIDE, PsiNameValuePair.EMPTY_ARRAY, generated.getModifierList());
      }
    }
    return generated;
  }
}