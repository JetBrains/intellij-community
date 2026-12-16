// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.refactoring.memberPullUp;

import com.intellij.psi.JavaDirectoryService;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.refactoring.listeners.JavaRefactoringListenerManager;
import com.intellij.refactoring.listeners.MoveMemberListener;
import com.intellij.refactoring.memberPullUp.PullUpConflictsUtil;
import com.intellij.refactoring.memberPullUp.PullUpProcessor;
import com.intellij.refactoring.util.DocCommentPolicy;
import com.intellij.refactoring.util.classMembers.MemberInfo;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.MultiMap;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.groovy.GroovyProjectDescriptors;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.GrReferenceList;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.GrTypeDefinition;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.members.GrMember;
import org.jetbrains.plugins.groovy.util.TestUtils;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.jetbrains.plugins.groovy.LightGroovyFixtures.lightGroovyFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Created by Max Medvedev on 8/17/13
 */
@TestApplication
public class GrPullUpTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(GroovyProjectDescriptors.GROOVY_2_1);
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightGroovyFixture(projectFixture, TestUtils.getAbsoluteTestDataPath() + "refactoring/pullUp");

  @Test
  public void testQualifiedThis() {
    doTest(new MemberDescriptor("Inner", PsiClass.class));
  }

  @Test
  public void testQualifiedSuper() {
    doTest(new MemberDescriptor("Inner", PsiClass.class));
  }

  @Test
  public void testQualifiedReference() { // IDEADEV-25008
    doTest(new MemberDescriptor("getX", PsiMethod.class),
           new MemberDescriptor("setX", PsiMethod.class),
           new MemberDescriptor("x", PsiField.class));
  }

  @Test
  public void testPullUpInheritedStaticClasses() {
    doTest(new MemberDescriptor("C", PsiClass.class),
           new MemberDescriptor("D", PsiClass.class));
  }

  @Test
  public void testPullUpPrivateInnerClassWithPrivateConstructor() {
    doTest(new MemberDescriptor("C", PsiClass.class));
  }

  @Test
  public void testPullUpAndMakeAbstract() {
    doTest(new MemberDescriptor("a", PsiMethod.class),
           new MemberDescriptor("b", PsiMethod.class, true));
  }

  public void _testTryCatchFieldInitializer() {
    doTest(new MemberDescriptor("field", PsiField.class));
  }

  @Test
  public void testIfFieldInitializationWithNonMovedField() {
    doTest(new MemberDescriptor("f", PsiField.class));
  }

  public void _testIfFieldMovedInitialization() {
    doTest(new MemberDescriptor("f", PsiField.class));
  }

  public void _testMultipleConstructorsFieldInitialization() {
    doTest(new MemberDescriptor("f", PsiField.class));
  }

  public void _testMultipleConstructorsFieldInitializationNoGood() {
    doTest(new MemberDescriptor("f", PsiField.class));
  }

  public void _testRemoveOverride() {
    doTest(new MemberDescriptor("get", PsiMethod.class));
  }

  @Test
  public void testTypeParamErasure() {
    doTest(new MemberDescriptor("f", PsiField.class));
  }

  @Test
  public void testTypeParamSubst() {
    doTest(new MemberDescriptor("f", PsiField.class));
  }

  @Test
  public void testTypeArgument() {
    doTest(new MemberDescriptor("f", PsiField.class));
  }

  @Test
  public void testGenericsInAbstractMethod() {
    doTest(new MemberDescriptor("method", PsiMethod.class, true));
  }

  public void _testReplaceDuplicatesInInheritors() {
    doTest(new MemberDescriptor("foo", PsiMethod.class, false));
  }

  /** The concrete {@code Parent} gets {@code I}, and {@code Child.method}, which implements {@code I.method}, stays: a conflict. */
  @Test
  public void testGenericsInImplements() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByFile(myFixture.getTestName(false) + ".groovy");
      PsiElement elementAt = myFixture.getFile().findElementAt(myFixture.getEditor().getCaretModel().getOffset());
      PsiClass sourceClass = PsiTreeUtil.getParentOfType(elementAt, PsiClass.class);
      assertNotNull(sourceClass);
      PsiClass targetClass = sourceClass.getSuperClass();
      assertNotNull(targetClass);
      MemberInfo[] infos = findMembers(sourceClass, new MemberDescriptor("I", PsiClass.class));
      PsiDirectory targetDirectory = targetClass.getContainingFile().getContainingDirectory();

      MultiMap<PsiElement, String> conflicts = PullUpConflictsUtil.checkConflicts(
        infos, sourceClass, targetClass, JavaDirectoryService.getInstance().getPackage(targetDirectory), targetDirectory,
        method -> PullUpProcessor.checkedInterfacesContain(Arrays.asList(infos), method));

      assertEquals(List.of("Concrete class <b><code>Parent</code></b> will inherit a new abstract method"), List.copyOf(conflicts.values()));
    });
  }

  @Test
  public void testUpdateStaticRefs() {
    doTest(false, new MemberDescriptor("foo", PsiMethod.class));
  }

  @Test
  public void testRemoveOverrideFromPulledMethod() {
    doTest(false, new MemberDescriptor("foo", PsiMethod.class));
  }

  @Test
  public void testPreserveOverrideInPulledMethod() {
    doTest(false, new MemberDescriptor("foo", PsiMethod.class));
  }

  @Test
  public void testMergeInterfaces() {
    doTest(false, new MemberDescriptor("I", PsiClass.class));
  }

  @Test
  public void testPullUpToTrait() {
    doTest(false, new MemberDescriptor("doSmthUseful", PsiMethod.class));
  }

  @Test
  public void testPullUpToTraitAbstract() {
    doTest(false, new MemberDescriptor("doSmthUseful", PsiMethod.class, true));
  }

  @Test
  public void testTypeParamsConflictingNames() {
    doTest(false, new MemberDescriptor("foo", PsiMethod.class));
  }

  @Test
  public void testEscalateVisibility() {
    doTest(false, new MemberDescriptor("foo", PsiMethod.class));
  }

  @Test
  public void testPreserveOverride() {
    doTest(false, new MemberDescriptor("foo", PsiMethod.class));
  }

  @Test
  public void testImplementsList1() {
    doTest(false, new MemberDescriptor("I1", PsiClass.class));
  }

  @Test
  public void testImplementsList2() {
    doTest(false, new MemberDescriptor("I2", PsiClass.class));
  }

  @Test
  public void testImplementsList3() {
    doTest(false, new MemberDescriptor("I1", PsiClass.class), new MemberDescriptor("I2", PsiClass.class));
  }

  @Test
  public void testDocCommentInMethod() {
    doTest(false, new MemberDescriptor("foo", PsiMethod.class));
  }

  @Test
  public void testSupers() {
    doTest(false, new MemberDescriptor("bar", PsiMethod.class));
  }

  @Test
  public void testJavaToGroovy() {
    doMixedTest("JavaToGroovy.java", "JavaToGroovy.groovy", "foo");
  }

  @Test
  public void testGroovyFieldToJava() {
    doMixedTest("GroovyFieldToJava.groovy", "GroovyFieldToJava.java", "f");
  }

  /** The Groovy method {@code int count() { 42 }} returns its last expression. The Java method must get {@code return 42;}. */
  @Test
  public void testGroovyMethodToJava() {
    doMixedTest("GroovyMethodToJava.groovy", "GroovyMethodToJava.java", "count");
  }

  /** The Groovy method {@code def greet(String name) { "Hi $name" }} must become a Java method with {@code Object} and a concatenation. */
  @Test
  public void testGroovyDefMethodToJava() {
    doMixedTest("GroovyDefMethodToJava.groovy", "GroovyDefMethodToJava.java", "greet");
  }

  @Test
  public void testJavaFieldToGroovy() {
    doMixedTest("JavaFieldToGroovy.java", "JavaFieldToGroovy.groovy", "f");
  }

  /**
   * Pulls the methods and fields from the class at the caret of {@code sourceFileName} to its super class in {@code targetFileName}.
   * The files have the other language each. The expected files are the names with the suffix {@code _after} before the extension.
   */
  private void doMixedTest(String sourceFileName, String targetFileName, String... memberNames) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByFiles(sourceFileName, targetFileName);
      PsiElement elementAt = myFixture.getFile().findElementAt(myFixture.getEditor().getCaretModel().getOffset());
      PsiClass sourceClass = PsiTreeUtil.getParentOfType(elementAt, PsiClass.class);
      assertNotNull(sourceClass);
      PsiClass targetClass = sourceClass.getSuperClass();
      assertNotNull(targetClass);
      assertTrue(targetClass.isWritable());

      MemberInfo[] infos = new MemberInfo[memberNames.length];
      for (int i = 0; i < memberNames.length; i++) {
        PsiMethod[] methods = sourceClass.findMethodsByName(memberNames[i], false);
        PsiField field = sourceClass.findFieldByName(memberNames[i], false);
        if (field != null) {
          infos[i] = new MemberInfo(field);
          continue;
        }
        assertEquals(1, methods.length);
        infos[i] = new MemberInfo(methods[0]);
      }
      pullUp(sourceClass, targetClass, infos);
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

      myFixture.checkResultByFile(sourceFileName, getAfterFileName(sourceFileName), false);
      myFixture.checkResultByFile(targetFileName, getAfterFileName(targetFileName), false);
    });
  }

  /**
   * Before: the Java class {@code A implements B} has {@code static void foo()}, and the Groovy class {@code C} calls {@code A.foo()}.
   * After: {@code foo} is in the interface {@code B}, and {@code C} calls {@code B.foo()}.
   */
  @Test
  public void testStaticMemberUsedInGroovy() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiClass sourceClass = configureStaticMemberUsedInGroovy();
      PsiClass targetClass = sourceClass.getInterfaces()[0];
      MemberInfo[] infos = {new MemberInfo(sourceClass.findMethodsByName("foo", false)[0])};
      pullUp(sourceClass, targetClass, infos);
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

      checkStaticMemberUsedInGroovy(myFixture);
    });
  }

  /**
   * Before: the Groovy class {@code A implements B} has {@code static void foo()}, and the Java class {@code C} calls {@code A.foo()}.
   * After: {@code foo} is in the Java interface {@code B}, and {@code C} calls {@code B.foo()}.
   */
  @Test
  public void testStaticMemberOfGroovyUsedInJava() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiClass sourceClass = configureStaticMemberOfGroovyUsedInJava();
      PsiClass targetClass = sourceClass.getInterfaces()[0];
      MemberInfo[] infos = {new MemberInfo(sourceClass.findMethodsByName("foo", false)[0])};
      pullUp(sourceClass, targetClass, infos);
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

      myFixture.checkResultByFile("StaticGroovyUsedInJava.groovy", "StaticGroovyUsedInJava_after.groovy", false);
      myFixture.checkResultByFile("StaticGroovyUsedInJavaTarget.java", "StaticGroovyUsedInJavaTarget_after.java", false);
      myFixture.checkResultByFile("StaticGroovyUsedInJavaUser.java", "StaticGroovyUsedInJavaUser_after.java", false);
    });
  }

  private PsiClass configureStaticMemberOfGroovyUsedInJava() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFiles("StaticGroovyUsedInJava.groovy", "StaticGroovyUsedInJavaTarget.java", "StaticGroovyUsedInJavaUser.java");
    PsiElement elementAt = myFixture.getFile().findElementAt(myFixture.getEditor().getCaretModel().getOffset());
    PsiClass sourceClass = PsiTreeUtil.getParentOfType(elementAt, PsiClass.class);
    assertNotNull(sourceClass);
    return sourceClass;
  }

  private PsiClass configureStaticMemberUsedInGroovy() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFiles("StaticUsedInGroovy.java", "StaticUsedInGroovyTarget.java", "StaticUsedInGroovyUser.groovy");
    PsiElement elementAt = myFixture.getFile().findElementAt(myFixture.getEditor().getCaretModel().getOffset());
    PsiClass sourceClass = PsiTreeUtil.getParentOfType(elementAt, PsiClass.class);
    assertNotNull(sourceClass);
    return sourceClass;
  }

  private static void checkStaticMemberUsedInGroovy(LightJavaCodeInsightTestFixture myFixture) {
    myFixture.checkResultByFile("StaticUsedInGroovy.java", "StaticUsedInGroovy_after.java", false);
    myFixture.checkResultByFile("StaticUsedInGroovyTarget.java", "StaticUsedInGroovyTarget_after.java", false);
    myFixture.checkResultByFile("StaticUsedInGroovyUser.groovy", "StaticUsedInGroovyUser_after.groovy", false);
  }

  private static String getAfterFileName(String fileName) {
    int dot = fileName.lastIndexOf('.');
    return fileName.substring(0, dot) + "_after" + fileName.substring(dot);
  }

  /** Pulls {@code infos} from {@code sourceClass} up to {@code targetClass}. The twin on the ModPlan engine overrides it. */
  protected void pullUp(PsiClass sourceClass, PsiClass targetClass, MemberInfo[] infos) {
    new PullUpProcessor(sourceClass, targetClass, infos, new DocCommentPolicy(DocCommentPolicy.ASIS)).run();
  }

  /** Checks the class that {@code memberMoved} names. The legacy processor names the source class itself. */
  protected void assertSourceOfMovedMember(PsiClass expectedSource, PsiClass actualSource) {
    assertEquals(expectedSource, actualSource);
  }

  private void doTest(MemberDescriptor... membersToFind) {
    doTest(true, membersToFind);
  }

  private void doTest(boolean checkMembersMovedCount, MemberDescriptor... membersToFind) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByFile(myFixture.getTestName(false) + ".groovy");
      PsiElement elementAt = myFixture.getFile().findElementAt(myFixture.getEditor().getCaretModel().getOffset());
      final PsiClass sourceClass = PsiTreeUtil.getParentOfType(elementAt, PsiClass.class);
      assertNotNull(sourceClass);

      PsiClass targetClass = sourceClass.getSuperClass();
      assertNotNull(targetClass);
      if (!targetClass.isWritable()) {
        final PsiClass[] interfaces = sourceClass.getInterfaces();
        assertEquals(2, interfaces.length);
        assertTrue(interfaces[0].isWritable());
        targetClass = interfaces[0];
      }
      MemberInfo[] infos = findMembers(sourceClass, membersToFind);

      final int[] countMoved = {0};
      final PsiClass expectedSource = sourceClass;
      final MoveMemberListener listener = new MoveMemberListener() {
        @Override
        public void memberMoved(@NotNull PsiClass aClass, @NotNull PsiMember member) {
          assertSourceOfMovedMember(expectedSource, aClass);
          countMoved[0]++;
        }
      };
      JavaRefactoringListenerManager.getInstance(myFixture.getProject()).addMoveMembersListener(listener);
      try {
        pullUp(sourceClass, targetClass, infos);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
      }
      finally {
        JavaRefactoringListenerManager.getInstance(myFixture.getProject()).removeMoveMembersListener(listener);
      }
      if (checkMembersMovedCount) {
        assertEquals(countMoved[0], membersToFind.length);
      }
      myFixture.checkResultByFile(myFixture.getTestName(false) + "_after.groovy");
    });
  }

  public static class MemberDescriptor {
    private final String myName;
    private final Class<? extends PsiMember> myClass;
    private final boolean myAbstract;

    public MemberDescriptor(String name, Class<? extends PsiMember> aClass, boolean isAbstract) {
      myName = name;
      myClass = aClass;
      myAbstract = isAbstract;
    }

    public MemberDescriptor(String name, Class<? extends PsiMember> aClass) {
      this(name, aClass, false);
    }
  }

  public static MemberInfo[] findMembers(PsiClass sourceClass, MemberDescriptor... membersToFind) {
    MemberInfo[] infos = new MemberInfo[membersToFind.length];
    for (int i = 0; i < membersToFind.length; i++) {
      final Class<? extends PsiMember> clazz = membersToFind[i].myClass;
      final String name = membersToFind[i].myName;
      PsiMember member = null;
      boolean overrides = false;
      GrReferenceList refList = null;
      if (PsiClass.class.isAssignableFrom(clazz)) {
        member = sourceClass.findInnerClassByName(name, false);
        if (member == null) {
          final PsiClass[] supers = sourceClass.getSupers();
          for (PsiClass superTypeClass : supers) {
            if (superTypeClass.getName().equals(name)) {
              member = superTypeClass;
              overrides = true;
              refList = superTypeClass.isInterface()
                        ? ((GrTypeDefinition)sourceClass).getImplementsClause()
                        : ((GrTypeDefinition)sourceClass).getExtendsClause();
              break;
            }
          }
        }
      }
      else if (PsiMethod.class.isAssignableFrom(clazz)) {
        final PsiMethod[] methods = sourceClass.findMethodsByName(name, false);
        assertEquals(1, methods.length);
        member = methods[0];
      }
      else if (PsiField.class.isAssignableFrom(clazz)) {
        member = sourceClass.findFieldByName(name, false);
      }

      assertNotNull(member);
      assertInstanceOf(GrMember.class, member);
      infos[i] = new MemberInfo(member, overrides, refList);
      infos[i].setToAbstract(membersToFind[i].myAbstract);
    }
    return infos;
  }
}