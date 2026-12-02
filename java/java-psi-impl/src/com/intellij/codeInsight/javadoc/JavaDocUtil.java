// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.javadoc;

import com.intellij.lang.ASTNode;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.JavaDocTokenType;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiAnonymousClass;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementFactory;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiJavaModule;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.PsiPackage;
import com.intellij.psi.PsiPackageStatement;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiParameterList;
import com.intellij.psi.PsiReferenceList;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeParameter;
import com.intellij.psi.codeStyle.JavaFileCodeStyleFacade;
import com.intellij.psi.impl.JavaOptionalServices;
import com.intellij.psi.impl.source.javadoc.PsiDocMethodOrFieldRef;
import com.intellij.psi.impl.source.tree.JavaDocElementType;
import com.intellij.psi.impl.source.tree.JavaElementType;
import com.intellij.psi.javadoc.PsiDocComment;
import com.intellij.psi.javadoc.PsiDocFragmentRef;
import com.intellij.psi.javadoc.PsiDocTagValue;
import com.intellij.psi.javadoc.PsiDocToken;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.templateLanguages.TemplateLanguageUtil;
import com.intellij.psi.util.MethodSignature;
import com.intellij.psi.util.MethodSignatureUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.psi.util.TypeConversionUtil;
import com.intellij.util.ArrayUtil;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.ObjectUtils;
import kotlin.Pair;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.StringTokenizer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class JavaDocUtil {
  private static final Logger LOG = Logger.getInstance(JavaDocUtil.class);

  private static final @NonNls Pattern ourTypePattern = Pattern.compile("[ ]+[^ ^\\[^\\]]");
  private static final String JAVA_LANG = "java.lang.";

  private JavaDocUtil() {
  }

  public static @Nullable PsiClass resolveClassInTagValue(@Nullable PsiDocTagValue value) {
    if (value == null) return null;
    PsiElement refHolder = value.getFirstChild();
    if (refHolder != null) {
      PsiElement refElement = refHolder.getFirstChild();
      if (refElement instanceof PsiJavaCodeReferenceElement) {
        PsiElement target = ((PsiJavaCodeReferenceElement)refElement).resolve();
        if (target instanceof PsiClass) {
          return (PsiClass)target;
        }
      }
    }

    return null;
  }

  /**
   * Extracts a reference to a source element from the beginning of the text.
   *
   * @return length of the extracted reference
   */
  public static int extractReference(String text) {
    int lparenthIndex = text.indexOf('(');
    int spaceIndex = text.indexOf(' ');
    if (spaceIndex < 0) {
      spaceIndex = text.length();
    }
    if (lparenthIndex < 0) {
      return spaceIndex;
    }
    else {
      if (spaceIndex < lparenthIndex) {
        return spaceIndex;
      }
      int rparenthIndex = text.indexOf(')', lparenthIndex);
      if (rparenthIndex < 0) {
        rparenthIndex = text.length() - 1;
      }
      return rparenthIndex + 1;
    }
  }

  public static @Nullable PsiElement findReferenceTarget(@NotNull PsiManager manager, @NotNull String refText, PsiElement context) {
    return findReferenceTarget(manager, refText, context, true);
  }

  public static @Nullable PsiElement findReferenceTarget(@NotNull PsiManager manager, @NotNull String refText, PsiElement context, boolean useNavigationElement) {
    LOG.assertTrue(context == null || context.isValid());
    if (context != null) {
      context = context.getNavigationElement();

      // package-info.java file is required to get the associated imports
      if (context instanceof PsiPackage) {
        PsiFile packageInfo = getContainingFile(context);
        if (packageInfo != null) {
          context = packageInfo;
        }
      }
    }

    final JavaPsiFacade facade = JavaPsiFacade.getInstance(manager.getProject());

    String refTextCorrected = refText;
    if (refText.contains("/")) {
      // Module link
      if (refText.endsWith("/")) {
        PsiJavaModule module = findModuleFromRef(manager, facade, StringUtil.trimEnd(refText, '/'));
        if (module != null) {
          return useNavigationElement ? module.getNavigationElement() : module;
        }
      }
      // Not a module link: remove the module part
      int slashIndex = refText.indexOf('/');
      if (slashIndex < refText.length() - 1) refTextCorrected = refText.substring(refText.indexOf('/') + 1);
    }

    int poundIndex = refTextCorrected.indexOf('#');
    if (poundIndex < 0) {
      PsiElement maybeClass = findClassOrPackage(manager, context, useNavigationElement, facade, refTextCorrected);
      if (maybeClass != null) return maybeClass;
    }

    int fragmentIndex = refTextCorrected.indexOf("##");
    String classRef = refTextCorrected.substring(0, Math.max(poundIndex, 0)).trim();
    PsiClass aClass = classRef.isEmpty()
                      ? PsiTreeUtil.getParentOfType(context, PsiClass.class, false)
                      : findClassFromRef(manager, facade, classRef, context);
    while (aClass != null) {
      PsiElement reference = fragmentIndex >= 0
                             ? findFragmentOwner(aClass, useNavigationElement, refTextCorrected, fragmentIndex, manager)
                             : findReference(aClass, context, useNavigationElement, refTextCorrected, poundIndex);
      if (reference != null) return reference;

      aClass = PsiTreeUtil.getParentOfType(aClass, PsiClass.class, true);
    }
    // No class found, maybe reference to a package
    if (fragmentIndex >= 0) {
      PsiPackage psiPackage = null;
      if (!classRef.isEmpty()) {
        psiPackage = facade.findPackage(classRef);
      }
      else if (context != null) {
        PsiFile file = context.getContainingFile();
        if (file instanceof PsiJavaFile && PsiPackage.PACKAGE_INFO_FILE.equals(file.getName())) {
          psiPackage = facade.findPackage(((PsiJavaFile)file).getPackageName());
        }
      }
      if (psiPackage != null) {
        return findFragmentOwner(psiPackage, useNavigationElement, refTextCorrected, fragmentIndex, manager);
      }
    }
    
    return null;

  }

  private static @Nullable PsiElement findClassOrPackage(@NotNull PsiManager manager,
                                                         PsiElement context,
                                                         boolean useNavigationElement,
                                                         JavaPsiFacade facade,
                                                         String refTextCorrected) {
    PsiClass aClass = findClassFromRef(manager, facade, refTextCorrected, context);
    if (aClass != null) {
      return useNavigationElement ? aClass.getNavigationElement() : aClass;
    }
    PsiPackage aPackage = facade.findPackage(refTextCorrected);
    if (aPackage != null) {
      return aPackage;
    }
    return null;
  }

  /// Find a field or method referenced by `refClass`
  ///
  /// @param poundIndex the index where `#` is in `refTextCorrected`.
  private static @Nullable PsiElement findReference(@NotNull PsiClass refClass,
                                                    PsiElement context,
                                                    boolean useNavigationElement,
                                                    String refTextCorrected,
                                                    int poundIndex) {
    PsiElement member = findReferencedMember(refClass, refTextCorrected.substring(poundIndex + 1), context);
    if (poundIndex >= 0 && member instanceof PsiClass && member != refClass) {
      // Psi subclasses class cannot be referred through `#` but the same class implicit constructor can
      return null;
    }
    return useNavigationElement && member != null ? member.getNavigationElement() : member;
  }

  private static @Nullable PsiElement findFragmentOwner(@NotNull PsiElement scope,
                                                        boolean useNavigationElement,
                                                        String refTextCorrected,
                                                        int fragmentIndex,
                                                        @NotNull PsiManager manager) {
    String fragmentName = refTextCorrected.substring(fragmentIndex + 2);
    Pair<PsiElement, JavaDocFragmentData> fragmentData =
      JavaDocFragmentAnchorCacheKt.resolveJavaDocFragment(manager.getProject(), scope, fragmentName);
    if (fragmentData == null) return null;
    PsiElement ref = PsiUtilCore.getElementAtOffset(fragmentData.getFirst().getContainingFile(), fragmentData.getSecond().getOffset());
    PsiDocComment docComment = PsiTreeUtil.getParentOfType(ref, PsiDocComment.class, false);
    if (docComment == null) return null;
    PsiElement owner = docComment.getOwner();
    if (owner == null) return null;
    return useNavigationElement ? owner.getNavigationElement() : owner;
  }

  private static PsiClass findClassFromRef(@NotNull PsiManager manager,
                                           @NotNull JavaPsiFacade facade,
                                           @NotNull String refText, PsiElement context) {
    PsiClass aClass = facade.getResolveHelper().resolveReferencedClass(refText, context);

    GlobalSearchScope projectScope = GlobalSearchScope.projectScope(manager.getProject());
    if (aClass == null) aClass = facade.findClass(refText, projectScope);
    if (aClass == null && refText.indexOf('.') == -1 && context != null) {
      // find short-named class in the same package (maybe in the different module)
      PsiFile file = context.getContainingFile();
      PsiDirectory directory = file == null ? null : file.getContainingDirectory();
      PsiPackage aPackage = directory == null ? null : JavaOptionalServices.getJavaDirectoryService().getPackage(directory);
      aClass = aPackage == null ? null : ArrayUtil.getFirstElement(aPackage.findClassByShortName(refText, projectScope));
    }
    return aClass;
  }

  private static PsiJavaModule findModuleFromRef(@NotNull PsiManager manager,
                                                 @NotNull JavaPsiFacade facade,
                                                 @NotNull String refText) {
    GlobalSearchScope projectScope = GlobalSearchScope.allScope(manager.getProject());
    return facade.findModules(refText, projectScope).stream().findFirst().orElse(null);
  }

  private static @Nullable PsiElement findReferencedMember(@NotNull PsiClass aClass, @NotNull String memberRefText, PsiElement context) {
    int parenthIndex = memberRefText.indexOf('(');
    if (parenthIndex < 0) {
      String name = memberRefText;
      PsiField field = aClass.findFieldByName(name, true);
      if (field != null) return field;
      PsiClass inner = aClass.findInnerClassByName(name, true);
      if (inner != null) return inner;
      PsiMethod[] methods = aClass.getAllMethods();
      for (PsiMethod method : methods) {
        if (method.getName().equals(name)) return method;
      }
      // Implicit constructor is not part of the methods
      if (memberRefText.equals(aClass.getName())) return aClass;

      return null;
    }
    else {
      String name = memberRefText.substring(0, parenthIndex).trim();
      int rparenIndex = memberRefText.lastIndexOf(')');
      if (rparenIndex == -1) return null;

      String parmsText = memberRefText.substring(parenthIndex + 1, rparenIndex).trim();
      StringTokenizer tokenizer = new StringTokenizer(parmsText.replaceAll("[*]", ""), ",");
      PsiType[] types = PsiType.createArray(tokenizer.countTokens());
      int i = 0;
      PsiElementFactory factory = JavaPsiFacade.getElementFactory(aClass.getProject());
      while (tokenizer.hasMoreTokens()) {
        String parmText = tokenizer.nextToken().trim();
        try {
          String typeText = parmText;

          if (!typeText.endsWith(">")) {
            // > very likely means end of generics and not a parameter name
            Matcher typeMatcher = ourTypePattern.matcher(parmText);
            if (typeMatcher.find()) {
              typeText = parmText.substring(0, typeMatcher.start());
            }
          }

          PsiType type = factory.createTypeFromText(typeText, context);
          types[i++] = type;
        }
        catch (IncorrectOperationException e) {
          LOG.info(e);
        }
      }

      MethodSignature methodSignature = MethodSignatureUtil.createMethodSignature(name, types, PsiTypeParameter.EMPTY_ARRAY,
                                                                                  PsiSubstitutor.EMPTY, name.equals(aClass.getName()));

      final PsiMethod[] allMethods;
      if (context != null) {
        allMethods = PsiDocMethodOrFieldRef.getAllMethods(aClass, context);
      }
      else {
        allMethods = aClass.findMethodsByName(name, true);
      }

      PsiMethod[] methods = PsiDocMethodOrFieldRef.findMethods(methodSignature, aClass, name, allMethods);

      if (methods.length == 0) {
        // Check for implicit constructor
        if (types.length == 0 && name.equals(aClass.getName())) {
          return aClass;
        }
        return null;
      }

      PsiMethod found = methods[0];

      int hashIndex = memberRefText.indexOf('#', rparenIndex);
      if (hashIndex != -1) {
        PsiParameter[] params = found.getParameterList().getParameters();
        int parameterNumber = Integer.parseInt(memberRefText.substring(hashIndex + 1));
        if (parameterNumber < params.length) return params[parameterNumber];
      }
      return found;
    }
  }

  public static @Nullable String getReferenceText(Project project, PsiElement element) {
    if (element instanceof PsiPackage) {
      return ((PsiPackage)element).getQualifiedName();
    }
    else if (element instanceof PsiPackageStatement) {
      return ((PsiPackageStatement)element).getPackageName();
    }
    else if (element instanceof PsiClass) {
      final String refText = ((PsiClass)element).getQualifiedName();
      if (refText != null) return refText;
      return ((PsiClass)element).getName();
    }
    else if (element instanceof PsiField) {
      PsiField field = (PsiField)element;
      String name = field.getName();
      PsiClass aClass = field.getContainingClass();
      if (aClass != null) {
        return getReferenceText(project, aClass) + "#" + name;
      }
      else {
        return "#" + name;
      }
    }
    else if (element instanceof PsiMethod) {
      PsiMethod method = (PsiMethod)element;
      String name = method.getName();
      StringBuilder buffer = new StringBuilder();
      PsiClass aClass = method.getContainingClass();
      if (aClass != null) {
        buffer.append(getReferenceText(project, aClass));
      }
      buffer.append("#");
      buffer.append(name);
      buffer.append("(");
      PsiParameter[] parms = method.getParameterList().getParameters();
      boolean spaceBeforeComma = JavaFileCodeStyleFacade.forContext(element.getContainingFile()).isSpaceBeforeComma();
      boolean spaceAfterComma = JavaFileCodeStyleFacade.forContext(element.getContainingFile()).isSpaceAfterComma();
      for (int i = 0; i < parms.length; i++) {
        PsiParameter parm = parms[i];
        String typeText = TypeConversionUtil.erasure(parm.getType()).getCanonicalText();
        buffer.append(typeText);
        if (i < parms.length - 1) {
          if (spaceBeforeComma) {
            buffer.append(" ");
          }
          buffer.append(",");
          if (spaceAfterComma) {
            buffer.append(" ");
          }
        }
      }
      buffer.append(")");
      return buffer.toString();
    }
    else if (element instanceof PsiParameter) {
      final PsiElement method = ((PsiParameter)element).getDeclarationScope();
      if (method instanceof PsiMethod) {
        return getReferenceText(project, method) +
               "#"+
               ((PsiParameterList)element.getParent()).getParameterIndex((PsiParameter)element);
      }
    }
    else if (element instanceof PsiJavaModule) {
      return ((PsiJavaModule)element).getName() + "/";
    }
    else if (element instanceof PsiNamedElement) {
      return ((PsiNamedElement)element).getName();
    }

    return null;
  }

  public static @NlsSafe String getShortestClassName(PsiClass aClass, PsiElement context) {
    @NonNls String shortName = aClass.getName();
    if(shortName == null){
      shortName = "null";
    }
    PsiClass containingClass = aClass.getContainingClass();
    while (containingClass != null && containingClass.isPhysical() && !PsiUtil.isLocalOrAnonymousClass(containingClass)) {
      shortName = containingClass.getName() + "." + shortName;
      containingClass = containingClass.getContainingClass();
    }

    String qName = aClass.getQualifiedName();
    if (qName == null) return shortName;

    final PsiManager manager = aClass.getManager();
    PsiClass resolvedClass = null;
    try {
      resolvedClass = JavaPsiFacade.getInstance(manager.getProject()).getResolveHelper().resolveReferencedClass(shortName, context);
    }
    catch (IndexNotReadyException e) {
      LOG.debug(e);
    }
    if (manager.areElementsEquivalent(aClass, resolvedClass)) {
      return shortName;
    }
    return JAVA_LANG.length() + shortName.length() == qName.length() ? StringUtil.trimStart(qName, JAVA_LANG) : qName;
  }

  public static String getLabelText(Project project, PsiManager manager, String refText, PsiElement context) {
    PsiElement refElement = null;
    try {
      refElement = findReferenceTarget(manager, refText, context, false);
    }
    catch (IndexNotReadyException e) {
      LOG.debug(e);
    }
    if (context instanceof PsiDocFragmentRef) {
      return refText;
    }
    if (refElement == null) {
      return refText.replaceFirst("^#", "").replaceAll("#", ".");
    }
    int poundIndex = refText.indexOf('#');
    if (poundIndex < 0) {
      if (refElement instanceof PsiClass) {
        return getShortestClassName((PsiClass)refElement, context);
      }
      else {
        return refText;
      }
    }
    else {
      PsiClass aClass = null;
      if (refElement instanceof PsiField) {
        aClass = ((PsiField)refElement).getContainingClass();
      }
      else if (refElement instanceof PsiMethod) {
        aClass = ((PsiMethod)refElement).getContainingClass();
      }
      else if (refElement instanceof PsiClass){
        return refText.replaceAll("#", ".");
      }
      if (aClass == null) return refText;
      String classRef = refText.substring(0, poundIndex).trim();
      String memberText = refText.substring(poundIndex + 1);
      String memberLabel = getMemberLabelText(project, manager, memberText, context);
      if (!classRef.isEmpty()) {
        PsiElement refClass = null;
        try {
          refClass = findReferenceTarget(manager, classRef, context);
        }
        catch (IndexNotReadyException e) {
          LOG.debug(e);
        }
        if (refClass instanceof PsiClass) {
          PsiElement scope = context;
          while (scope != null && !(scope instanceof PsiFile)) {
            if (scope.equals(refClass)) {
              return memberLabel;
            }
            scope = scope.getParent();
          }
        }
        return getLabelText(project, manager, classRef, context) + "." + memberLabel;
      }
      else {
        return memberLabel;
      }
    }
  }

  private static String getMemberLabelText(Project project, PsiManager manager, String memberText, PsiElement context) {
    int parenthIndex = memberText.indexOf('(');
    if (parenthIndex < 0) return memberText;
    if (!StringUtil.endsWithChar(memberText, ')')) return memberText;
    String parms = memberText.substring(parenthIndex + 1, memberText.length() - 1);
    StringBuilder buffer = new StringBuilder();
    JavaFileCodeStyleFacade facade = JavaFileCodeStyleFacade.forContext(getContainingFile(context));
    boolean spaceBeforeComma = facade.isSpaceBeforeComma();
    boolean spaceAfterComma = facade.isSpaceAfterComma();
    StringTokenizer tokenizer = new StringTokenizer(parms, ",");
    while (tokenizer.hasMoreTokens()) {
      String param = tokenizer.nextToken().trim();
      int index1 = param.indexOf('[');
      if (index1 < 0) index1 = param.length();
      int index2 = param.indexOf(' ');
      if (index2 < 0) index2 = param.length();
      int index = Math.min(index1, index2);
      String className = param.substring(0, index).trim();
      String shortClassName = getLabelText(project, manager, className, context);
      buffer.append(shortClassName);
      buffer.append(param.substring(className.length()));
      if (tokenizer.hasMoreElements()) {
        if (spaceBeforeComma) {
          buffer.append(" ");
        }
        buffer.append(",");
        if (spaceAfterComma) {
          buffer.append(" ");
        }
      }
    }
    return memberText.substring(0, parenthIndex + 1) + buffer + ")";
  }

  public static PsiClassType[] getImplementsList(PsiClass aClass) {
    if (aClass instanceof PsiAnonymousClass) {
      return new PsiClassType[]{((PsiAnonymousClass)aClass).getBaseClassType()};
    }

    PsiReferenceList list = aClass.getImplementsList();

    return list == null ? PsiClassType.EMPTY_ARRAY : list.getReferencedTypes();
  }

  public static PsiClassType[] getExtendsList(PsiClass aClass) {
    if (aClass instanceof PsiAnonymousClass) {
      return new PsiClassType[]{((PsiAnonymousClass)aClass).getBaseClassType()};
    }

    PsiReferenceList list = aClass.getExtendsList();

    return list == null ? PsiClassType.EMPTY_ARRAY : list.getReferencedTypes();
  }

  public static boolean isInsidePackageInfo(@Nullable PsiDocComment containingComment) {
    return containingComment != null && PsiPackage.PACKAGE_INFO_FILE.equals(containingComment.getContainingFile().getName());
  }

  public static boolean isDanglingDocComment(@NotNull PsiDocComment comment, boolean ignoreCopyright) {
    if (comment.getOwner() != null || TemplateLanguageUtil.isInsideTemplateFile(comment)) {
      return false;
    }
    if (isInsidePackageInfo(comment) &&
        PsiTreeUtil.skipWhitespacesAndCommentsForward(comment) instanceof PsiPackageStatement) {
      return false;
    }
    if (ignoreCopyright && comment.getPrevSibling() == null && comment.getParent() instanceof PsiFile) {
      return false;
    }
    return true;
  }

  /// Variant of [PsiElement#getContainingFile()] that returns a `package-info.java` file when a [PsiPackage] is passed
  private static @Nullable PsiFile getContainingFile(@NotNull PsiElement context) {
    if (context instanceof PsiPackage) {
      PsiElement newContext = findPackageDocumentation((PsiPackage)context);
      if (newContext != null) {
        return newContext.getContainingFile();
      }
      return null;
    }
    return context.getContainingFile();
  }

  /**
   * @return Whether the inspections should be run for the given comment
   * Markdown format is allowed for java < 23. However, due to old (sometimes generated) code starting with 3 slashes,
   * we should not run the inspections on dangling comments.
   */
  @Contract("null -> false")
  public static boolean shouldRunInspectionOnOldMarkdownComment(@Nullable PsiDocComment comment) {
    if (comment == null) return false;
    if (!comment.isMarkdownComment()) return true;
    PsiJavaFile file = ObjectUtils.tryCast(comment.getContainingFile(), PsiJavaFile.class);
    if (file == null) return false;

    if (file.getLanguageLevel().isAtLeast(LanguageLevel.JDK_23)) return true;
    return !isDanglingDocComment(comment, true);
  }

  public static boolean shouldRunInspectionOnOldMarkdownComment(@NotNull PsiElement element) {
    return shouldRunInspectionOnOldMarkdownComment(PsiTreeUtil.getParentOfType(element, PsiDocComment.class, false, PsiMember.class));
  }

  /// @param tagName The name, expected to be in lowercase
  /// @param strict  If `true`, the method expects the `tagName` to be the only text right before the `element`
  public static boolean isInHtmlTag(@NotNull PsiElement element, CharSequence tagName, boolean strict) {
    // Check tag before element
    PsiElement sibling = element.getPrevSibling();
    previousSiblingStrictBreak:
    while (sibling != null) {
      if (sibling instanceof PsiDocToken && sibling.getNode().getElementType() != JavaDocTokenType.DOC_COMMENT_LEADING_ASTERISKS) {
        String text = StringUtil.toLowerCase(sibling.getText());
        int pos = text.lastIndexOf(tagName + ">");
        if (pos > 0) {
          char startChar = text.charAt(pos - 1);
          if (startChar == '<') {
            if (!strict) return true;
            // previous tag is good, check for forward tag
            if (text.trim().endsWith(tagName + ">")) break previousSiblingStrictBreak;
          }
          if (startChar == '/') {
            // Found a closing tag
            return false;
          }
        }
        else if (strict && !text.trim().isEmpty()) {
          return false;
        }
      }
      sibling = sibling.getPrevSibling();
    }

    if (strict) {
      // Check closing tag after element
      sibling = element.getNextSibling();
      while (sibling != null) {
        if (sibling instanceof PsiDocToken && sibling.getNode().getElementType() != JavaDocTokenType.DOC_COMMENT_LEADING_ASTERISKS) {
          String text = StringUtil.toLowerCase(sibling.getText());
          int pos = text.indexOf(tagName + ">");
          if (pos > 0 && text.charAt(pos - 1) == '/' && text.trim().startsWith("</" + tagName + ">")) {
            return true;
          }
          else if (!text.trim().isEmpty()) {
            return false;
          }
        }
        sibling = sibling.getNextSibling();
      }
    }

    return false;
  }

  public static @Nullable PsiElement findPackageDocumentation(PsiPackage psiPackage) {
    GlobalSearchScope scope = GlobalSearchScope.everythingScope(psiPackage.getProject());
    for (PsiFile packageInfoFile : psiPackage.getPackageInfoFiles(scope)) {
      ASTNode node = packageInfoFile.getNode();
      if (node != null) {
        ASTNode docCommentNode = findPackageDocCommentNode(node);
        if (docCommentNode != null) {
          return docCommentNode.getPsi();
        }
      }
    }
    for (PsiDirectory directory : psiPackage.getDirectories(scope)) {
      PsiFile packageHtmlFile = directory.findFile("package.html");
      if (packageHtmlFile != null) {
        return packageHtmlFile;
      }
    }
    return null;
  }

  /// Finds doc comment immediately preceding package statement
  private static @Nullable ASTNode findPackageDocCommentNode(@NotNull ASTNode fileNode) {
    ASTNode node = fileNode.findChildByType(JavaElementType.PACKAGE_STATEMENT);
    if (node == null) node = fileNode.getLastChildNode();
    while (node != null && !JavaDocElementType.DOC_COMMENT_TOKENS.contains(node.getElementType())) {
      node = node.getTreePrev();
    }
    return node;
  }
}
