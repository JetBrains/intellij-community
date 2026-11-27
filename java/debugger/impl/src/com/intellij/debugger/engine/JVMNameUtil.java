// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.debugger.engine;

import com.intellij.debugger.DebuggerManager;
import com.intellij.debugger.JavaDebuggerBundle;
import com.intellij.debugger.SourcePosition;
import com.intellij.debugger.engine.evaluation.EvaluateException;
import com.intellij.debugger.engine.evaluation.EvaluateExceptionUtil;
import com.intellij.debugger.source.DebuggerSourceFileResolver;
import com.intellij.lang.jvm.types.JvmPrimitiveTypeKind;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.JavaRecursiveElementVisitor;
import com.intellij.psi.PsiAnonymousClass;
import com.intellij.psi.PsiArrayType;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassOwner;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiImplicitClass;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiPrimitiveType;
import com.intellij.psi.PsiType;
import com.intellij.psi.compiled.ClassFileDecompilers;
import com.intellij.psi.impl.compiled.ClsElementImpl;
import com.intellij.psi.util.ClassUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.psi.util.TypeConversionUtil;
import com.sun.jdi.ReferenceType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class JVMNameUtil {
  private static final Logger LOG = Logger.getInstance(JVMNameUtil.class);

  public static final String CONSTRUCTOR_NAME = "<init>";

  public static @Nullable String getPrimitiveSignature(String typeName) {
    JvmPrimitiveTypeKind kind = JvmPrimitiveTypeKind.getKindByName(typeName);
    return kind != null ? kind.getBinaryName() : null;
  }

  public static boolean isBoxingOrUnboxingMethod(@NotNull String owner, @NotNull String name, @NotNull String signature) {
    JvmPrimitiveTypeKind kind = JvmPrimitiveTypeKind.getKindByFqn(owner);
    if (kind == null || kind == JvmPrimitiveTypeKind.VOID) {
      return false;
    }

    String primitiveDescriptor = kind.getBinaryName();
    if (name.equals(kind.getName() + "Value")) {
      return signature.equals("()" + primitiveDescriptor);
    }
    else if (name.equals("valueOf")) {
      String wrapperDescriptor = "L" + owner.replace('.', '/') + ";";
      return signature.equals("(" + primitiveDescriptor + ")" + wrapperDescriptor);
    }
    else {
      return false;
    }
  }

  private static void appendJVMSignature(JVMNameBuffer buffer, PsiType type) {
    if (type == null) {
      return;
    }
    final PsiType psiType = TypeConversionUtil.erasure(type);
    if (psiType instanceof PsiArrayType arrayType) {
      buffer.append(new JVMRawText("["));
      appendJVMSignature(buffer, arrayType.getComponentType());
    }
    else if (psiType instanceof PsiClassType) {
      final JVMName jvmName = getJVMQualifiedName(psiType);
      appendJvmClassQualifiedName(buffer, jvmName);
    }
    else if (psiType instanceof PsiPrimitiveType) {
      buffer.append(getPrimitiveSignature(psiType.getCanonicalText()));
    }
    else {
      LOG.error("unknown type " + type.getCanonicalText());
    }
  }

  private static void appendJvmClassQualifiedName(JVMNameBuffer buffer, final JVMName jvmName) {
    buffer.append("L");
    if (jvmName instanceof JVMRawText text) {
      buffer.append(text.getName().replace('.', '/'));
    }
    else {
      buffer.append(new JVMName() {
        @Override
        public String getName(DebugProcessImpl process) throws EvaluateException {
          return jvmName.getName(process).replace('.', '/');
        }

        @Override
        public String getDisplayName(DebugProcessImpl debugProcess) {
          return jvmName.getDisplayName(debugProcess);
        }
      });
    }
    buffer.append(";");
  }

  private static class JVMNameBuffer {
    private final List<JVMName> myList = new ArrayList<>();

    public void append(@NotNull JVMName evaluator) {
      myList.add(evaluator);
    }

    public void append(char name) {
      append(Character.toString(name));
    }

    public void append(String text) {
      myList.add(getJVMRawText(text));
    }

    public JVMName toName() {
      final List<JVMName> optimised = new ArrayList<>();
      for (JVMName evaluator : myList) {
        if (evaluator instanceof JVMRawText rawText && !optimised.isEmpty() &&
            optimised.getLast() instanceof JVMRawText nameEvaluator) {
          nameEvaluator.setName(nameEvaluator.getName() + rawText.getName());
        }
        else {
          optimised.add(evaluator);
        }
      }

      if (optimised.size() == 1) return optimised.getFirst();
      if (optimised.isEmpty()) return new JVMRawText("");

      return new JVMName() {
        String myName = null;

        @Override
        public String getName(DebugProcessImpl process) throws EvaluateException {
          if (myName == null) {
            String name = "";
            for (JVMName nameEvaluator : optimised) {
              name += nameEvaluator.getName(process);
            }
            myName = name;
          }
          return myName;
        }

        @Override
        public String getDisplayName(DebugProcessImpl debugProcess) {
          if (myName == null) {
            String displayName = "";
            for (JVMName nameEvaluator : optimised) {
              displayName += nameEvaluator.getDisplayName(debugProcess);
            }
            return displayName;
          }
          return myName;
        }
      };
    }
  }

  private static class JVMRawText implements JVMName {
    private String myText;

    JVMRawText(String text) {
      myText = text;
    }

    @Override
    public String getName(DebugProcessImpl process) {
      return myText;
    }

    @Override
    public String getDisplayName(DebugProcessImpl debugProcess) {
      return myText;
    }

    public String getName() {
      return myText;
    }

    public void setName(String name) {
      myText = name;
    }

    @Override
    public String toString() {
      return myText;
    }
  }

  private static class JVMClassAt implements JVMName {
    private final SourcePosition mySourcePosition;

    JVMClassAt(SourcePosition sourcePosition) {
      mySourcePosition = sourcePosition;
    }

    @Override
    public String getName(DebugProcessImpl process) throws EvaluateException {
      List<ReferenceType> allClasses = process.getPositionManager().getAllClasses(mySourcePosition);
      // If there are more than one available, try to match by name
      if (allClasses.size() > 1) {
        String name = ReadAction.compute(() -> getClassVMName(getClassAt(mySourcePosition)));
        if (name != null) {
          for (ReferenceType aClass : allClasses) {
          if (Objects.equals(aClass.name(), name)) {
              return name;
            }
          }
        }
        else { // most probably local class - prefer a class with a longer name :)
          String matchingTypeName = allClasses.stream()
            .map(ReferenceType::name)
            .max(Comparator.comparing(String::length))
            .orElse(null);
          if (matchingTypeName != null) {
            return matchingTypeName;
          }
        }
      }
      if (!allClasses.isEmpty()) {
        return allClasses.getFirst().name();
      }

      throw EvaluateExceptionUtil.createEvaluateException(JavaDebuggerBundle.message("error.class.not.loaded", getDisplayName(process)));
    }

    @Override
    public String getDisplayName(final DebugProcessImpl debugProcess) {
      return getSourcePositionClassDisplayName(debugProcess, mySourcePosition);
    }
  }

  public static @NotNull JVMName getJVMRawText(String qualifiedName) {
    return new JVMRawText(qualifiedName);
  }

  public static JVMName getJVMQualifiedName(PsiType psiType) {
    if (psiType instanceof PsiArrayType arrayType) {
      JVMName jvmName = getJVMQualifiedName(arrayType.getComponentType());
      JVMNameBuffer buffer = new JVMNameBuffer();
      buffer.append(jvmName);
      buffer.append("[]");
      return buffer.toName();
    }

    PsiClass psiClass = PsiUtil.resolveClassInType(psiType);
    if (psiClass == null) {
      return getJVMRawText(psiType.getCanonicalText());
    }
    else {
      return getJVMQualifiedName(psiClass);
    }
  }

  public static @NotNull JVMName getJVMQualifiedName(@NotNull PsiClass psiClass) {
    final String name = getClassVMName(psiClass);
    if (name != null) {
      return getJVMRawText(name);
    }
    else {
      return new JVMClassAt(SourcePosition.createFromElement(psiClass));
    }
  }

  public static @Nullable JVMName getContextClassJVMQualifiedName(@Nullable SourcePosition pos) {
    final PsiClass psiClass = getClassAt(pos);
    if (psiClass == null) {
      return null;
    }
    final String name = getNonAnonymousClassName(psiClass);
    if (name != null) {
      return getJVMRawText(name);
    }
    return new JVMClassAt(pos);
  }

  public static @Nullable String getNonAnonymousClassName(@NotNull PsiClass aClass) {
    if (PsiUtil.isLocalOrAnonymousClass(aClass)) {
      return null;
    }
    if (aClass instanceof PsiImplicitClass a) {
      return ClassUtil.getJVMClassName(a);
    }
    String name = aClass.getName();
    if (name == null) {
      return null;
    }
    PsiClass parentClass = PsiTreeUtil.getParentOfType(aClass, PsiClass.class, true);
    if (parentClass != null) {
      final String parentName = getNonAnonymousClassName(parentClass);
      if (parentName == null) {
        return null;
      }
      return parentName + "$" + name;
    }
    return DebuggerManager.getInstance(aClass.getProject()).getVMClassQualifiedName(aClass);
  }

  public static @NotNull JVMName getJVMConstructorSignature(@Nullable PsiMethod method, @Nullable PsiClass declaringClass) {
    return getJVMSignature(method, true, declaringClass);
  }

  public static @NotNull JVMName getJVMSignature(@NotNull PsiMethod method) {
    return getJVMSignature(method, method.isConstructor(), method.getContainingClass());
  }

  /**
   * Returns the name of the method in the class file.
   * The decompiled text can rename a method, for example {@code $$byte} for {@code byte}.
   * A method of a local or anonymous class in the decompiled text has no {@link ClsElementImpl#COMPILED_ELEMENT},
   * so this method takes its name from {@link ClassFileDecompilers.Light#ORIGINAL_METHOD_NAMES_KEY}.
   */
  public static @NotNull String getJVMMethodName(@NotNull PsiMethod method) {
    if (method.isConstructor()) {
      return CONSTRUCTOR_NAME;
    }
    if (method.getUserData(ClsElementImpl.COMPILED_ELEMENT) instanceof PsiMethod compiled) {
      return compiled.getName();
    }
    String name = method.getName();
    PsiFile file = method.getContainingFile();
    VirtualFile classFile = file != null ? file.getOriginalFile().getVirtualFile() : null;
    Map<String, Map<String, String>> originalNames =
      classFile != null ? classFile.getUserData(ClassFileDecompilers.Light.ORIGINAL_METHOD_NAMES_KEY) : null;
    if (originalNames != null) {
      String className = getClassVMName(method.getContainingClass());
      Map<String, String> classNames = className != null ? originalNames.get(className.replace('.', '/')) : null;
      String originalName = classNames != null ? classNames.get(name) : null;
      if (originalName != null) {
        return originalName;
      }
    }
    return name;
  }

  private static @NotNull JVMName getJVMSignature(@Nullable PsiMethod method, boolean constructor, @Nullable PsiClass declaringClass) {
    JVMNameBuffer signature = new JVMNameBuffer();
    signature.append("(");

    if (constructor) {
      if (declaringClass != null) {
        final PsiClass outerClass = declaringClass.getContainingClass();
        if (outerClass != null) {
          // declaring class is an inner class
          if (!declaringClass.hasModifierProperty(PsiModifier.STATIC)) {
            appendJvmClassQualifiedName(signature, getJVMQualifiedName(outerClass));
          }
        }
      }
    }
    if (method != null) {
      for (PsiParameter psiParameter : method.getParameterList().getParameters()) {
        appendJVMSignature(signature, psiParameter.getType());
      }
    }
    signature.append(")");
    if (!constructor && method != null) {
      appendJVMSignature(signature, method.getReturnType());
    }
    else {
      signature.append(new JVMRawText("V"));
    }
    return signature.toName();
  }

  public static @Nullable PsiClass getClassAt(@Nullable SourcePosition position) {
    if (position == null) {
      return null;
    }
    final PsiElement element = position.getElementAt();
    return element != null && element.isValid() ? PsiTreeUtil.getParentOfType(element, PsiClass.class, false) : null;
  }

  public static @Nullable String getSourcePositionClassDisplayName(DebugProcessImpl debugProcess, @Nullable SourcePosition position) {
    if (position == null) {
      return null;
    }

    Pair<String, Boolean> res = ReadAction.compute(() -> {
      final PsiFile positionFile = position.getFile();
      if (DebuggerSourceFileResolver.isTemplateSourceFile(positionFile)) {
        return Pair.create(positionFile.getName(), false);
      }

      final PsiClass psiClass = getClassAt(position);

      if (psiClass != null) {
        final String qName = psiClass.getQualifiedName();
        if (qName != null) {
          return Pair.create(qName, false);
        }
      }

      if (psiClass == null) {
        if (positionFile instanceof PsiClassOwner) {
          return Pair.create(positionFile.getName(), true);
        }

        return Pair.create(JavaDebuggerBundle.message("string.file.line.position", positionFile.getName(), position.getLine()), true);
      }
      return Pair.create(calcClassDisplayName(psiClass), true);
    });

    if (res.second && debugProcess != null && debugProcess.isAttached()) {
      List<ReferenceType> allClasses = debugProcess.getPositionManager().getAllClasses(position);
      if (!allClasses.isEmpty()) {
        return allClasses.getFirst().name();
      }
    }
    return res.first;
  }

  static String calcClassDisplayName(final PsiClass aClass) {
    final String qName = aClass.getQualifiedName();
    if (qName != null) {
      return qName;
    }
    final PsiClass parent = PsiTreeUtil.getParentOfType(aClass, PsiClass.class, true);
    if (parent == null) {
      return null;
    }

    final String name = aClass.getName();
    if (name != null) {
      return calcClassDisplayName(parent) + "$" + name;
    }

    final Ref<Integer> classIndex = new Ref<>(0);
    try {
      parent.accept(new JavaRecursiveElementVisitor() {
        @Override
        public void visitAnonymousClass(@NotNull PsiAnonymousClass cls) {
          classIndex.set(classIndex.get() + 1);
          if (aClass.equals(cls)) {
            throw new ProcessCanceledException();
          }
        }
      });
    }
    catch (ProcessCanceledException ignored) {
    }
    return calcClassDisplayName(parent) + "$" + classIndex.get();
  }

  public static @Nullable String getSourcePositionPackageDisplayName(DebugProcessImpl debugProcess, @Nullable SourcePosition position) {
    if (position == null) {
      return null;
    }

    String res = ReadAction.compute(() -> {
      final PsiFile positionFile = position.getFile();
      if (DebuggerSourceFileResolver.isTemplateSourceFile(positionFile)) {
        final PsiDirectory dir = positionFile.getContainingDirectory();
        return dir != null ? dir.getVirtualFile().getPresentableUrl() : null;
      }

      final PsiClass psiClass = getClassAt(position);

      if (psiClass != null) {
        PsiClass toplevel = PsiUtil.getTopLevelClass(psiClass);
        if (toplevel != null) {
          String qName = toplevel.getQualifiedName();
          if (qName != null) {
            int i = qName.lastIndexOf('.');
            return i > 0 ? qName.substring(0, i) : "";
          }
        }
      }

      if (positionFile instanceof PsiClassOwner owner) {
        String name = owner.getPackageName();
        if (!StringUtil.isEmpty(name)) {
          return name;
        }
      }
      return null;
    });

    if (res == null && debugProcess != null && debugProcess.isAttached()) {
      List<ReferenceType> allClasses = debugProcess.getPositionManager().getAllClasses(position);
      if (!allClasses.isEmpty()) {
        final String className = allClasses.getFirst().name();
        int dotIndex = className.lastIndexOf('.');
        if (dotIndex >= 0) {
          return className.substring(0, dotIndex);
        }
      }
    }
    return "";
  }

  public static PsiClass getTopLevelParentClass(PsiClass psiClass) {
    return PsiTreeUtil.getTopmostParentOfType(psiClass, PsiClass.class);
  }

  public static @Nullable String getClassVMName(@Nullable PsiClass containingClass) {
    if (containingClass == null) return null;
    if (PsiUtil.isLocalOrAnonymousClass(containingClass)) {
      return ClassUtil.getBinaryClassName(containingClass);
    }
    // need to use getNonAnonymousClassName to have name mappers involved, see DebuggerManagerImpl#getVMClassQualifiedName
    return getNonAnonymousClassName(containingClass);
  }
}
