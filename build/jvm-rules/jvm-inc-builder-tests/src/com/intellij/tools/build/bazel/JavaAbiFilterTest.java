package com.intellij.tools.build.bazel;

import com.intellij.tools.build.bazel.impl.BazelIncBuildTest;
import com.intellij.tools.build.bazel.jvmIncBuilder.DataPaths;
import com.intellij.tools.build.bazel.jvmIncBuilder.impl.JavaAbiClassFilter;
import com.intellij.tools.build.bazel.jvmIncBuilder.impl.JavaAbiFilter;
import com.intellij.tools.build.bazel.jvmIncBuilder.instrumentation.FailSafeClassReader;
import org.jetbrains.jps.dependency.diff.DiffCapable;
import org.jetbrains.jps.dependency.diff.Difference;
import org.jetbrains.jps.dependency.java.JvmClass;
import org.jetbrains.jps.dependency.java.JvmClassNodeBuilder;
import org.jetbrains.jps.dependency.java.Proto;
import org.jetbrains.org.objectweb.asm.ClassReader;
import org.jetbrains.org.objectweb.asm.ClassVisitor;
import org.jetbrains.org.objectweb.asm.Opcodes;
import org.junit.Test;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.jetbrains.jps.util.Iterators.count;
import static org.jetbrains.jps.util.Iterators.find;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;


public class JavaAbiFilterTest extends BazelIncBuildTest {
  @Test
  public void testJavaAbiFiltering() throws Exception {
    performTest(0, "worker/javaAbiFiltering").assertSuccessful();
  }

  @Override
  protected void validateOutputArtifacts(BuildOutput output) throws IOException {
    super.validateOutputArtifacts(output);

    Path outJar = output.outputJar();
    Path abiJar = outJar.resolveSibling(DataPaths.truncateExtension(getFileName(outJar)) + DataPaths.ABI_JAR_SUFFIX);

    if (!Files.exists(abiJar)) {
      fail("ABI output artifact not found: " + abiJar);
    }

    Map<String, byte[]> outputClasses = readClasses(outJar);
    Map<String, byte[]> abiOutputClasses = readClasses(abiJar);
    Set<JvmClass> outputNodes = toNodes(outputClasses);

    // the abi jar the worker produced follows the mode the worker ships with
    validateAbiFiltering(JavaAbiFilter.FILTERING_MODE, outputNodes, toNodes(abiOutputClasses));

    // both filtering modes, applied in-process to the same compiled classes
    for (JavaAbiClassFilter.Mode mode : JavaAbiClassFilter.Mode.values()) {
      Map<String, byte[]> abiClasses;
      if (mode == JavaAbiFilter.FILTERING_MODE) {
        abiClasses = abiOutputClasses;
      }
      else {
        abiClasses = new HashMap<>();
        for (Map.Entry<String, byte[]> entry : outputClasses.entrySet()) {
          byte[] content = JavaAbiClassFilter.filter(mode, entry.getValue());
          if (content != null) {
            abiClasses.put(entry.getKey(), content);
          }
        }
        validateAbiFiltering(mode, outputNodes, toNodes(abiClasses));
      }
      assertNestMembersPruned(mode, outputClasses, abiClasses);
      assertPrivateClassesAreRequired(mode, abiClasses);
      assertEnumConstantBodiesAreRequired(mode, outputClasses, abiClasses);
    }
  }

  /**
   * The consumer uses only non-private surfaces of PublicClass, but javac must complete the
   * private classes behind them: the supertype of Bridge, the private encloser of the inherited
   * member type Q.PublicNested, and the return type of leak().
   */
  private static final String CONSUMER_SOURCE = """
    package ppp;

    public class Consumer {
      Object bridge() { return new PublicClass.Bridge(); }
      PublicClass.Q.PublicNested inherited() { return null; }
      Object leaked() { return PublicClass.leak(); }
    }
    """;

  private static final List<String> PRIVATE_LEAK_TARGETS = List.of(
    "ppp/PublicClass$PrivateBase.class", "ppp/PublicClass$PrivateHolder.class", "ppp/PublicClass$PrivateReturn.class");

  /**
   * Shows WHY named private classes stay in the ABI. A consumer that uses only non-private
   * surfaces still makes javac complete the private classes behind them. The consumer compiles
   * against the full ABI, and does not compile when the private class files are removed.
   */
  private static void assertPrivateClassesAreRequired(JavaAbiClassFilter.Mode mode, Map<String, byte[]> abiClasses) throws IOException {
    assertTrue("[" + mode + "] the private class files must be in the ABI", abiClasses.keySet().containsAll(PRIVATE_LEAK_TARGETS));

    String fullAbiErrors = compileConsumer(CONSUMER_SOURCE, abiClasses);
    assertNull("[" + mode + "] the consumer must compile against the full ABI, but got:\n" + fullAbiErrors, fullAbiErrors);

    Map<String, byte[]> withoutPrivate = new HashMap<>(abiClasses);
    for (String target : PRIVATE_LEAK_TARGETS) {
      withoutPrivate.remove(target);
    }
    String errors = compileConsumer(CONSUMER_SOURCE, withoutPrivate);
    assertNotNull("[" + mode + "] the consumer must not compile when the ABI drops the private class files", errors);
    assertTrue("[" + mode + "] the compilation errors must name a private class:\n" + errors, errors.contains("Private"));
  }

  /**
   * Valid uses of the enums with constant bodies. Kind is abstract, so javac reads its permitted
   * subclasses, the constant bodies, in the check that a switch over Shape is exhaustive.
   */
  private static final String ENUM_CONSUMER_SOURCE = """
    package ppp;

    class Consumer {
      int switchByType(Shape shape) {
        return switch (shape) {
          case Kind kind -> kind.code();
          case Dot dot -> 0;
        };
      }

      int switchByConstant(Shape shape) {
        return switch (shape) {
          case Kind.A -> 1;
          case Kind.B -> 2;
          case Dot dot -> 0;
        };
      }

      int switchByEnum(Kind kind, PublicClass.SampleEnum sample) {
        int code = switch (kind) {
          case A -> 1;
          case B -> 2;
        };
        return switch (sample) {
          case PLAIN -> code;
          case BODY -> -code;
        };
      }

      Object cast(Shape shape, PublicClass.SampleEnum sample) {
        return shape instanceof Kind kind? (Comparable<Kind>)kind : (java.io.Serializable)sample;
      }
    }
    """;

  /**
   * Each member is an invalid use of an enum with constant bodies. Such an enum class is sealed,
   * so a cast between it and an unrelated interface is an error. javac reads the constant bodies
   * in the check of the cast.
   */
  private static final List<String> INVALID_ENUM_USES = List.of(
    "Object cast(Kind kind) { return (Runnable)kind; }",
    "Object cast(PublicClass.SampleEnum sample) { return (Runnable)sample; }",
    "boolean test(Kind kind) { return kind instanceof Runnable; }",
    "boolean test(Runnable runnable) { return runnable instanceof Kind; }",
    "int incompleteSwitch(Shape shape) { return switch (shape) { case Kind kind -> 1; }; }",
    "int incompleteSwitch(Shape shape) { return switch (shape) { case Kind.A -> 1; case Dot dot -> 0; }; }",
    "class Extended extends Kind {}"
  );

  private static final List<String> ENUM_CONSTANT_BODIES = List.of(
    "ppp/Kind$1.class", "ppp/Kind$2.class", "ppp/PublicClass$SampleEnum$1.class");

  /**
   * Shows WHY an enum constant body stays in the ABI. An enum class with a constant body is sealed,
   * and the bodies are its permitted subclasses. javac must give the same result against the ABI
   * as against the output. A valid consumer does not compile when the ABI drops the class files
   * of the bodies.
   */
  private static void assertEnumConstantBodiesAreRequired(
    JavaAbiClassFilter.Mode mode, Map<String, byte[]> outputClasses, Map<String, byte[]> abiClasses
  ) throws IOException {
    assertTrue("[" + mode + "] the enum constant bodies must be in the ABI", abiClasses.keySet().containsAll(ENUM_CONSTANT_BODIES));

    String outputErrors = compileConsumer(ENUM_CONSUMER_SOURCE, outputClasses);
    assertNull("the consumer must compile against the output, but got:\n" + outputErrors, outputErrors);
    String abiErrors = compileConsumer(ENUM_CONSUMER_SOURCE, abiClasses);
    assertNull("[" + mode + "] the consumer must compile against the ABI, but got:\n" + abiErrors, abiErrors);

    for (String use : INVALID_ENUM_USES) {
      String source = "package ppp;\n\nclass Consumer {\n  " + use + "\n}\n";
      String expectedErrors = compileConsumer(source, outputClasses);
      assertNotNull("javac must reject the invalid use against the output: " + use, expectedErrors);
      String actualErrors = compileConsumer(source, abiClasses);
      assertEquals("[" + mode + "] the ABI must give the same errors as the output: " + use, expectedErrors, actualErrors);
    }

    Map<String, byte[]> withoutBodies = new HashMap<>(abiClasses);
    for (String body : ENUM_CONSTANT_BODIES) {
      withoutBodies.remove(body);
    }
    String errors = compileConsumer(ENUM_CONSUMER_SOURCE, withoutBodies);
    assertNotNull("[" + mode + "] the consumer must not compile when the ABI drops the enum constant bodies", errors);
  }

  /** Returns null when the source compiles against the given classes, or the error text otherwise. */
  private static String compileConsumer(String sourceText, Map<String, byte[]> classpathClasses) throws IOException {
    Path dir = Files.createTempDirectory("abi-consumer");
    Path classpathJar = dir.resolve("abi.jar");
    try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(classpathJar))) {
      for (Map.Entry<String, byte[]> entry : classpathClasses.entrySet()) {
        zos.putNextEntry(new ZipEntry(entry.getKey()));
        zos.write(entry.getValue());
        zos.closeEntry();
      }
    }

    JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
    assertNotNull("the test needs a JDK with the system java compiler", javac);
    DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
    try (StandardJavaFileManager fileManager = javac.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
      fileManager.setLocation(StandardLocation.CLASS_PATH, List.of(classpathJar.toFile()));
      fileManager.setLocation(StandardLocation.CLASS_OUTPUT, List.of(dir.toFile()));
      JavaFileObject source = new SimpleJavaFileObject(URI.create("string:///ppp/Consumer.java"), JavaFileObject.Kind.SOURCE) {
        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
          return sourceText;
        }
      };
      try {
        if (javac.getTask(null, fileManager, diagnostics, null, null, List.of(source)).call()) {
          return null;
        }
      }
      catch (RuntimeException e) {
        return String.valueOf(e); // javac surfaces some completion failures as a crash instead of a diagnostic
      }
      return String.valueOf(diagnostics.getDiagnostics());
    }
  }

  private static void validateAbiFiltering(JavaAbiClassFilter.Mode mode, Set<JvmClass> outputNodes, Set<JvmClass> abiNodes) {
    Difference.Specifier<JvmClass, JvmClass.Diff> diff = Difference.deepDiff(outputNodes, abiNodes);
    assertEquals("[" + mode + "] The classes in ABI jar for this test are supposed to be either removed completely or changed compared to the original output", count(outputNodes), count(diff.changed()) + count(diff.removed()));
    assertClassFiltering(mode, outputNodes, abiNodes);

    for (Difference.Change<JvmClass, JvmClass.Diff> change : diff.changed()) {
      JvmClass node = change.getPast();
      JvmClass abiNode = change.getNow();
      if (mode == JavaAbiClassFilter.Mode.IJAR_COMPLIANT && isEnumConstantBody(node)) {
        // in IJAR_COMPLIANT mode an enum constant body keeps no member: no source can name a member of it
        assertABIFiltering("FIELDS", node.getFields(), abiNode.getFields(), (_, _) -> false);
        assertABIFiltering("METHODS", node.getMethods(), abiNode.getMethods(), (_, _) -> false);
        continue;
      }
      // in VERIFIABLE_BYTECODE mode a visible enum keeps every method (real or stubbed) and its
      // synthetic fields, so the loaded enum class stays functional - see EnumMethodContainer
      boolean enumKeptWhole = mode == JavaAbiClassFilter.Mode.VERIFIABLE_BYTECODE && isEnum(node.getFlags().getValue());
      assertABIFiltering("FIELDS", node.getFields(), abiNode.getFields(),
                         enumKeptWhole? (access, _) -> expectedAbiVisible(access) || isSynthetic(access) : (access, _) -> expectedAbiVisible(access));
      BiPredicate<Integer, String> methodRetained = mode == JavaAbiClassFilter.Mode.IJAR_COMPLIANT? JavaAbiFilterTest::expectedMethodRetained
        : enumKeptWhole? (_, _) -> true : (access, _) -> expectedAbiVisible(access);
      assertABIFiltering("METHODS", node.getMethods(), abiNode.getMethods(), methodRetained);
    }
  }

  private static boolean isEnum(int access) {
    return (access & Opcodes.ACC_ENUM) != 0;
  }

  /** JLS 8.9.1: the class body of an enum constant is an anonymous class. javac sets the enum flag on it. */
  private static boolean isEnumConstantBody(JvmClass cls) {
    return cls.isAnonymous() && isEnum(cls.getFlags().getValue());
  }

  private static boolean isSynthetic(int access) {
    return (access & Opcodes.ACC_SYNTHETIC) != 0;
  }

  /**
   * Reflects the IJAR_COMPLIANT method drop rules: private methods, synthetic non-bridge
   * methods, and the static initializer are dropped. VERIFIABLE_BYTECODE keeps the visibility
   * rule only.
   */
  private static boolean expectedMethodRetained(int access, String name) {
    if ("<clinit>".equals(name) || isSynthetic(access) && (access & Opcodes.ACC_BRIDGE) == 0) {
      return false;
    }
    return expectedAbiVisible(access);
  }

  /**
   * A NestMembers name must denote a class file that stays in the ABI:
   * both modes prune the members whose class files the filter drops.
   * The IJAR_COMPLIANT mode prunes more, like ijar: a name stays only when the kept part of the
   * class names the member for another reason. In this test data such a member is a direct
   * member class of the class, or a permitted subclass of it.
   */
  private static void assertNestMembersPruned(JavaAbiClassFilter.Mode mode, Map<String, byte[]> classes, Map<String, byte[]> abiClasses) {
    for (Map.Entry<String, byte[]> entry : abiClasses.entrySet()) {
      Set<String> expected = readNestMembers(classes.get(entry.getKey()));
      expected.removeIf(member -> !abiClasses.containsKey(member + ".class"));
      if (mode == JavaAbiClassFilter.Mode.IJAR_COMPLIANT) {
        expected.retainAll(readDirectMembersAndPermittedSubclasses(classes.get(entry.getKey())));
      }
      assertEquals("[" + mode + "] NestMembers of " + entry.getKey() + " must list exactly the members that this mode keeps", expected, readNestMembers(entry.getValue()));
    }
  }

  private static Set<String> readDirectMembersAndPermittedSubclasses(byte[] classBytes) {
    Set<String> names = new HashSet<>();
    ClassReader reader = new FailSafeClassReader(classBytes);
    String className = reader.getClassName();
    reader.accept(new ClassVisitor(Opcodes.API_VERSION) {
      @Override
      public void visitInnerClass(String name, String outerName, String innerName, int access) {
        if (className.equals(outerName)) {
          names.add(name);
        }
      }

      @Override
      public void visitPermittedSubclass(String permittedSubclass) {
        names.add(permittedSubclass);
      }
    }, ClassReader.SKIP_CODE | ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG);
    return names;
  }

  private static Set<String> readNestMembers(byte[] classBytes) {
    Set<String> members = new HashSet<>();
    new FailSafeClassReader(classBytes).accept(new ClassVisitor(Opcodes.API_VERSION) {
      @Override
      public void visitNestMember(String nestMember) {
        members.add(nestMember);
      }
    }, ClassReader.SKIP_CODE | ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG);
    return members;
  }

  /**
   * Reflects the class file drop rules in JavaAbiClassFilter.filter: both modes drop only local
   * and anonymous classes and every class nested inside them at any depth. A named class stays
   * regardless of its declared visibility. An enum constant body is the one anonymous class that
   * stays: it stays together with its enum class.
   * Adjust test expectations if this logic changes
   */
  private static boolean expectedClassRetained(JvmClass cls, Map<String, JvmClass> byName) {
    if (isEnumConstantBody(cls)) {
      return expectedClassRetained(byName.get(cls.getSuperFqName()), byName); // the enum class is the superclass of the body
    }
    for (JvmClass c = cls; c != null; c = c.isInnerClass()? byName.get(c.getOuterFqName()) : null) {
      if (c.isLocal() || c.isAnonymous()) {
        return false;
      }
    }
    return true;
  }

  private static void assertClassFiltering(JavaAbiClassFilter.Mode mode, Iterable<JvmClass> classes, Iterable<JvmClass> abiClasses) {
    Map<String, JvmClass> byName = new HashMap<>();
    for (JvmClass cls : classes) {
      byName.put(cls.getName(), cls);
    }
    int retainedCount = 0;
    for (JvmClass cls : classes) {
      if (expectedClassRetained(cls, byName)) {
        assertNotNull("[" + mode + "] CLASSES " + cls.getName() + " should be retained, but it was stripped", find(abiClasses, cls::isSame));
        retainedCount += 1;
      }
      else {
        assertNull("[" + mode + "] CLASSES " + cls.getName() + " should be stripped, but it was retained", find(abiClasses, cls::isSame));
      }
    }
    assertEquals(retainedCount, count(abiClasses));
  }

  /**
   * Reflects settings in JavaAbiClassFilter.isAbiVisible(access)
   * Adjust test expectations if this logic changes
   * @param access flags on an element
   */
  private static boolean expectedAbiVisible(int access) {
    // include into ABI: public, protected, package-local elements
    return (access & Opcodes.ACC_PRIVATE) == 0;
  }

  private static <T extends Proto & DiffCapable<T, ?>> void assertABIFiltering(String memberKind, Iterable<T> elements, Iterable<T> abiElements, BiPredicate<Integer, String> expectedRetained) {
    int retainedCount = 0;
    for (T elem : elements) {
      int access = elem.getFlags().getValue();
      if (expectedRetained.test(access, String.valueOf(elem.getName()))) {
        assertNotNull(memberKind + " " + elem.getName() + " should be retained, but it was stripped", find(abiElements, elem::isSame));
        retainedCount += 1;
      }
      else {
        assertNull(memberKind + " " + elem.getName() + " should be stripped, but it was retained", find(abiElements, elem::isSame));
      }
    }
    assertEquals(retainedCount, count(abiElements));
  }

  private static Map<String, byte[]> readClasses(Path jar) throws IOException {
    Map<String, byte[]> result = new LinkedHashMap<>();
    try (var zis = new ZipInputStream(new BufferedInputStream(Files.newInputStream(jar)))) {
      for (ZipEntry entry = zis.getNextEntry(); entry != null; entry = zis.getNextEntry()) {
        String path = entry.getName();
        if (path.endsWith(".class")) {
          result.put(path, zis.readAllBytes());
        }
      }
    }
    return result;
  }

  private static Set<JvmClass> toNodes(Map<String, byte[]> classes) {
    Set<JvmClass> result = new HashSet<>();
    for (Map.Entry<String, byte[]> entry : classes.entrySet()) {
      var node = JvmClassNodeBuilder.create(entry.getKey(), new FailSafeClassReader(entry.getValue()), false).getResult();

      assertTrue("JvmClass nodes only are expected in the output jar for this test. Got " + node.getClass().getName() + " instead", node instanceof JvmClass);

      result.add((JvmClass)node);
    }
    return result;
  }
}
