// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.build.classmerger;

import org.jetbrains.org.objectweb.asm.ClassReader;
import org.jetbrains.org.objectweb.asm.ClassWriter;
import org.jetbrains.org.objectweb.asm.Handle;
import org.jetbrains.org.objectweb.asm.Opcodes;
import org.jetbrains.org.objectweb.asm.Type;
import org.jetbrains.org.objectweb.asm.tree.AbstractInsnNode;
import org.jetbrains.org.objectweb.asm.tree.AnnotationNode;
import org.jetbrains.org.objectweb.asm.tree.ClassNode;
import org.jetbrains.org.objectweb.asm.tree.FieldInsnNode;
import org.jetbrains.org.objectweb.asm.tree.FieldNode;
import org.jetbrains.org.objectweb.asm.tree.FrameNode;
import org.jetbrains.org.objectweb.asm.tree.IincInsnNode;
import org.jetbrains.org.objectweb.asm.tree.InsnNode;
import org.jetbrains.org.objectweb.asm.tree.IntInsnNode;
import org.jetbrains.org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.jetbrains.org.objectweb.asm.tree.JumpInsnNode;
import org.jetbrains.org.objectweb.asm.tree.LabelNode;
import org.jetbrains.org.objectweb.asm.tree.LdcInsnNode;
import org.jetbrains.org.objectweb.asm.tree.LineNumberNode;
import org.jetbrains.org.objectweb.asm.tree.LocalVariableNode;
import org.jetbrains.org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.jetbrains.org.objectweb.asm.tree.MethodInsnNode;
import org.jetbrains.org.objectweb.asm.tree.MethodNode;
import org.jetbrains.org.objectweb.asm.tree.TableSwitchInsnNode;
import org.jetbrains.org.objectweb.asm.tree.TryCatchBlockNode;
import org.jetbrains.org.objectweb.asm.tree.TypeInsnNode;
import org.jetbrains.org.objectweb.asm.tree.VarInsnNode;
import org.jetbrains.org.objectweb.asm.tree.analysis.Analyzer;
import org.jetbrains.org.objectweb.asm.tree.analysis.AnalyzerException;
import org.jetbrains.org.objectweb.asm.tree.analysis.BasicValue;
import org.jetbrains.org.objectweb.asm.tree.analysis.SimpleVerifier;
import org.jetbrains.org.objectweb.asm.util.CheckClassAdapter;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Per-JAR deterministic Kotlin Horizontal Class Merger for JVM bytecode (Java 25 / Kotlin 2.x).
 *
 * <p>Groups generated synthetic/anonymous Kotlin classes strictly by their enclosing outer class (no PGO profile file
 * needed, zero cold-bleed across unrelated classes in the same package):
 * <ol>
 *   <li>{@code ContinuationImpl} state machines</li>
 *   <li>{@code SuspendLambda} coroutine lambdas (partitioned by interface set and {@code create}/{@code invoke} signatures)</li>
 *   <li>{@code FunctionReferenceImpl} / {@code AdaptedFunctionReference}</li>
 *   <li>{@code $$inlined$} {@code Flow}, {@code FlowCollector}, and {@code Comparator}</li>
 *   <li>{@code $WhenMappings} (per-package with thread-safe lazy getters that preserve lazy enum initialization)</li>
 * </ol>
 *
 * <p>Preserves coroutine stack traces via {@code BaseContinuationImpl.getStackTraceElement()} backed by original
 * {@code @DebugMetadata}, widens accessed {@code private} members of same-JAR nest hosts to package-private, uses an
 * exact {@link ClassHierarchyResolver} for {@code COMPUTE_FRAMES}, and strips merged class names from
 * {@code *-classes.txt} preload lists.
 */
public final class KotlinHorizontalClassMerger {
  private static final int BATCH_SIZE = 64;
  private static final long FIXED_ZIP_TIME_MS = 0L;

  private static final String CONT_IMPL = "kotlin/coroutines/jvm/internal/ContinuationImpl";
  private static final String SUSP_LAMBDA = "kotlin/coroutines/jvm/internal/SuspendLambda";
  private static final String DEBUG_METADATA_DESC = "Lkotlin/coroutines/jvm/internal/DebugMetadata;";
  private static final String FN_REF_IMPL = "kotlin/jvm/internal/FunctionReferenceImpl";
  private static final String ADAPTED_FN_REF = "kotlin/jvm/internal/AdaptedFunctionReference";
  private static final String FLOW_IFACE = "kotlinx/coroutines/flow/Flow";
  private static final String FLOW_COLLECTOR = "kotlinx/coroutines/flow/FlowCollector";
  private static final String COMPARATOR = "java/util/Comparator";

  enum Kind {
    CONT_IMPL,
    SUSP_LAMBDA,
    FN_REF,
    INLINED_FLOW,
    INLINED_COLLECTOR,
    INLINED_COMPARATOR,
    WHEN_MAPPINGS
  }

  private record DebugMeta(String className, String methodName, String fileName, int[] lines) {}

  static final class SlotAlloc {
    final Map<String, String> fieldToSlot = new LinkedHashMap<>();
    final Map<String, String> origFieldDesc = new LinkedHashMap<>();
    final Map<String, String> slotDesc = new LinkedHashMap<>();
    final Map<String, Integer> typeCounters = new HashMap<>();

    String alloc(String origName, String desc) {
      origFieldDesc.put(origName, desc);
      if ("label".equals(origName) && "I".equals(desc)) {
        fieldToSlot.put(origName, "label");
        slotDesc.put("label", "I");
        return "label";
      }
      if ("result".equals(origName) && "Ljava/lang/Object;".equals(desc)) {
        fieldToSlot.put(origName, "result");
        slotDesc.put("result", "Ljava/lang/Object;");
        return "result";
      }
      String slotType;
      String prefix;
      if (desc.startsWith("L") || desc.startsWith("[")) {
        slotType = "Ljava/lang/Object;";
        prefix = "L$";
      }
      else {
        slotType = desc;
        prefix = desc + "$";
      }
      int idx = typeCounters.getOrDefault(prefix, 0);
      typeCounters.put(prefix, idx + 1);
      String slotName = prefix + idx;
      fieldToSlot.put(origName, slotName);
      slotDesc.put(slotName, slotType);
      return slotName;
    }
  }

  static final class MergeTarget {
    final String origName;
    final ClassNode cn;
    final Kind kind;
    final String pkg;
    final String groupKey;
    final DebugMeta debugMeta;
    String mergedOwner;
    int id;
    final SlotAlloc slots = new SlotAlloc();
    final Map<String, String> ctorToFactory = new HashMap<>();
    String instanceFieldName;
    String instanceGetterName;

    MergeTarget(ClassNode cn, Kind kind, String pkg, String groupKey, DebugMeta debugMeta) {
      this.origName = cn.name;
      this.cn = cn;
      this.kind = kind;
      this.pkg = pkg;
      this.groupKey = groupKey;
      this.debugMeta = debugMeta;
    }
  }

  public static final class Stats {
    public int inputClasses;
    public int outputClasses;
    public long inputBytes;
    public long outputBytes;
    public int mergedCont;
    public int mergedSusp;
    public int mergedFnRef;
    public int mergedInlined;
    public int mergedWhen;
    public int createdMergedClasses;
    public int skippedUnsafe;
    public int strippedClassListEntries;
    public long elapsedMs;
  }

  public static void main(String[] args) throws Exception {
    if (args.length < 2) {
      System.err.println(
        "Usage: KotlinHorizontalClassMerger <input.jar> <output.jar> [--classpath-file <file>] [--verify]"
      );
      System.exit(1);
    }
    Path inputJar = Path.of(args[0]);
    Path outputJar = Path.of(args[1]);
    List<Path> classpathJars = new ArrayList<>();
    boolean verify = false;
    for (int i = 2; i < args.length; i++) {
      String arg = args[i];
      if ("--verify".equals(arg)) {
        verify = true;
      }
      else if (arg.startsWith("--classpath-file=")) {
        readClasspathFile(Path.of(arg.substring("--classpath-file=".length())), classpathJars);
      }
      else if ("--classpath-file".equals(arg) && i + 1 < args.length) {
        readClasspathFile(Path.of(args[++i]), classpathJars);
      }
      else {
        throw new IllegalArgumentException("Unknown argument: " + arg);
      }
    }
    processJar(inputJar, outputJar, classpathJars, verify);
  }

  private static void readClasspathFile(Path cpFile, List<Path> classpathJars) throws IOException {
    for (String line : Files.readAllLines(cpFile, StandardCharsets.UTF_8)) {
      String trimmed = line.trim();
      if (!trimmed.isEmpty()) {
        classpathJars.add(Path.of(trimmed));
      }
    }
  }

  public static Stats processJar(Path inputJar, Path outputJar, List<Path> classpathJars, boolean verify) throws Exception {
    long t0 = System.currentTimeMillis();
    Stats st = new Stats();

    Map<String, ClassNode> classes = new TreeMap<>();
    Map<String, byte[]> rawClasses = new HashMap<>();
    Map<String, byte[]> resources = new TreeMap<>();

    boolean hasMultiReleaseOrSigned = false;
    try (ZipFile zf = new ZipFile(inputJar.toFile())) {
      Enumeration<? extends ZipEntry> en = zf.entries();
      while (en.hasMoreElements()) {
        ZipEntry ze = en.nextElement();
        if (ze.isDirectory()) continue;
        String name = ze.getName();
        if (name.startsWith("META-INF/versions/") ||
            (name.startsWith("META-INF/") && (name.endsWith(".SF") || name.endsWith(".RSA") || name.endsWith(".DSA") || name.endsWith(".EC")))) {
          hasMultiReleaseOrSigned = true;
          break;
        }
        byte[] data = zf.getInputStream(ze).readAllBytes();
        if (name.endsWith(".class")) {
          st.inputClasses++;
          st.inputBytes += data.length;
          ClassReader cr = new ClassReader(data);
          ClassNode cn = new ClassNode();
          cr.accept(cn, ClassReader.EXPAND_FRAMES);
          classes.put(cn.name, cn);
          rawClasses.put(cn.name, data);
        }
        else {
          resources.put(name, data);
        }
      }
    }
    if (hasMultiReleaseOrSigned) {
      Path parent = outputJar.getParent();
      if (parent != null) Files.createDirectories(parent);
      Files.copy(inputJar, outputJar, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
      st.outputClasses = st.inputClasses;
      st.outputBytes = Files.size(outputJar);
      st.elapsedMs = System.currentTimeMillis() - t0;
      return st;
    }

    Set<String> hasSubclasses = new HashSet<>();
    Map<String, Set<String>> subclassMethodsBySuper = new HashMap<>();
    for (ClassNode cn : classes.values()) {
      if (cn.superName != null) {
        hasSubclasses.add(cn.superName);
        Set<String> subMethods = subclassMethodsBySuper.computeIfAbsent(cn.superName, k -> new HashSet<>());
        for (MethodNode mn : cn.methods) {
          subMethods.add(mn.name + mn.desc);
        }
      }
    }

    Set<String> referencedAsClassLiteral = new HashSet<>();
    for (ClassNode cn : classes.values()) {
      for (MethodNode mn : cn.methods) {
        if (mn.tryCatchBlocks != null) {
          for (TryCatchBlockNode tcb : mn.tryCatchBlocks) {
            if (tcb.type != null) referencedAsClassLiteral.add(tcb.type);
          }
        }
        for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
          if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof Type t) {
            recordTypeRef(t, referencedAsClassLiteral);
          }
          else if (insn instanceof InvokeDynamicInsnNode indy) {
            for (Object bsmArg : indy.bsmArgs) {
              if (bsmArg instanceof Handle h) {
                referencedAsClassLiteral.add(h.getOwner());
              }
              else if (bsmArg instanceof Type t) {
                recordTypeRef(t, referencedAsClassLiteral);
              }
            }
          }
        }
      }
    }

    Map<String, MergeTarget> targets = new LinkedHashMap<>();
    for (ClassNode cn : classes.values()) {
      if ((cn.access & Opcodes.ACC_FINAL) == 0) continue;
      if (cn.name.contains("$$Merged$")) continue;
      if (hasSubclasses.contains(cn.name)) continue;
      if (referencedAsClassLiteral.contains(cn.name) && !cn.name.endsWith("$WhenMappings")) {
        continue;
      }

      boolean isPublic = (cn.access & Opcodes.ACC_PUBLIC) != 0;
      String pkg = packageOf(cn.name);
      String outer = outerOf(cn.name);

      Kind kind = null;
      String groupKey = null;

      if (cn.name.endsWith("$WhenMappings") && isValidWhenMappings(cn)) {
        kind = Kind.WHEN_MAPPINGS;
        groupKey = pkg + "|WHEN";
      }
      else if (!isPublic && CONT_IMPL.equals(cn.superName) && cn.interfaces.isEmpty() && isValidContImpl(cn)) {
        kind = Kind.CONT_IMPL;
        groupKey = outer + "|CONT";
      }
      else if (!isPublic && SUSP_LAMBDA.equals(cn.superName) && isValidSuspendLambda(cn)) {
        List<String> ifaces = new ArrayList<>(cn.interfaces);
        Collections.sort(ifaces);
        kind = Kind.SUSP_LAMBDA;
        groupKey = outer + "|SUSP|" + String.join(",", ifaces) + "|" + suspendCreateSig(cn);
      }
      else if (!isPublic && (FN_REF_IMPL.equals(cn.superName) || ADAPTED_FN_REF.equals(cn.superName)) && isValidFnRef(cn)) {
        List<String> ifaces = new ArrayList<>(cn.interfaces);
        Collections.sort(ifaces);
        kind = Kind.FN_REF;
        groupKey = outer + "|FNREF|" + cn.superName + "|" + String.join(",", ifaces);
      }
      else if ("java/lang/Object".equals(cn.superName) && cn.name.contains("$$inlined$")) {
        if (cn.interfaces.size() == 1 && FLOW_IFACE.equals(cn.interfaces.get(0)) && isValidSimpleIface(cn, "collect")) {
          kind = Kind.INLINED_FLOW;
          groupKey = outer + "|INL_FLOW";
        }
        else if (cn.interfaces.size() == 1 && FLOW_COLLECTOR.equals(cn.interfaces.get(0)) && isValidSimpleIface(cn, "emit")) {
          kind = Kind.INLINED_COLLECTOR;
          groupKey = outer + "|INL_COLL";
        }
        else if (cn.interfaces.size() == 1 && COMPARATOR.equals(cn.interfaces.get(0)) && isValidSimpleIface(cn, "compare")) {
          kind = Kind.INLINED_COMPARATOR;
          groupKey = outer + "|INL_COMP";
        }
      }

      if (kind != null) {
        DebugMeta dm = (kind == Kind.CONT_IMPL || kind == Kind.SUSP_LAMBDA) ? extractDebugMeta(cn) : null;
        targets.put(cn.name, new MergeTarget(cn, kind, pkg, groupKey, dm));
      }
    }

    // Fixed-point validation and batch pruning: whenever a target is dropped (unsafe or singleton group),
    // it becomes a surviving class whose own descriptors and references must be re-validated against remaining targets.
    List<List<MergeTarget>> activeBatches;
    while (true) {
      Set<String> unsafeTargets = validateCallSites(classes, targets, subclassMethodsBySuper);
      if (!unsafeTargets.isEmpty()) {
        for (String u : unsafeTargets) {
          targets.remove(u);
          st.skippedUnsafe++;
        }
        continue;
      }

      Map<String, List<MergeTarget>> groups = new LinkedHashMap<>();
      for (MergeTarget t : targets.values()) {
        groups.computeIfAbsent(t.groupKey, k -> new ArrayList<>()).add(t);
      }

      List<List<MergeTarget>> batches = new ArrayList<>();
      Set<String> actuallyMerged = new HashSet<>();
      for (List<MergeTarget> grp : groups.values()) {
        if (grp.size() < 2) continue;
        for (int i = 0; i < grp.size(); i += BATCH_SIZE) {
          List<MergeTarget> batch = grp.subList(i, Math.min(i + BATCH_SIZE, grp.size()));
          if (batch.size() < 2) continue;
          batches.add(batch);
          for (MergeTarget mt : batch) {
            actuallyMerged.add(mt.origName);
          }
        }
      }

      if (actuallyMerged.size() == targets.size()) {
        activeBatches = batches;
        break;
      }
      targets.keySet().retainAll(actuallyMerged);
    }

    Map<String, Integer> pkgBatchCounter = new HashMap<>();
    List<ClassNode> generatedMergedClasses = new ArrayList<>();

    for (List<MergeTarget> batch : activeBatches) {
      MergeTarget first = batch.get(0);
      String prefix = first.pkg.isEmpty() ? "" : first.pkg + "/";
      int bNum = pkgBatchCounter.getOrDefault(first.pkg, 0);
      pkgBatchCounter.put(first.pkg, bNum + 1);
      String mergedName = prefix + "$$Merged$" + first.kind.name() + "$" + bNum;

      for (int idx = 0; idx < batch.size(); idx++) {
        MergeTarget mt = batch.get(idx);
        mt.mergedOwner = mergedName;
        mt.id = idx;
        for (FieldNode fn : mt.cn.fields) {
          if ((fn.access & Opcodes.ACC_STATIC) != 0) {
            if (mt.kind == Kind.FN_REF && "INSTANCE".equals(fn.name)) {
              mt.instanceFieldName = fn.name;
              mt.instanceGetterName = "getInstance$" + mt.id;
            }
          }
          else if (mt.kind != Kind.WHEN_MAPPINGS) {
            mt.slots.alloc(fn.name, fn.desc);
          }
        }
        int ctorIdx = 0;
        for (MethodNode mn : mt.cn.methods) {
          if ("<init>".equals(mn.name)) {
            String factoryName = "new$" + mt.id + (ctorIdx == 0 ? "" : "_" + ctorIdx);
            ctorIdx++;
            mt.ctorToFactory.put(mn.desc, factoryName);
          }
        }
        switch (mt.kind) {
          case CONT_IMPL -> st.mergedCont++;
          case SUSP_LAMBDA -> st.mergedSusp++;
          case FN_REF -> st.mergedFnRef++;
          case INLINED_FLOW, INLINED_COLLECTOR, INLINED_COMPARATOR -> st.mergedInlined++;
          case WHEN_MAPPINGS -> st.mergedWhen++;
        }
      }
    }

    // Widen private members of surviving same-JAR classes accessed by merged targets (Java 11+ NestHost compatibility).
    Map<String, Set<String>> privateMethodsToWiden = new HashMap<>();
    Map<String, Set<String>> privateFieldsToWiden = new HashMap<>();
    for (MergeTarget mt : targets.values()) {
      for (MethodNode mn : mt.cn.methods) {
        for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
          if (insn instanceof MethodInsnNode mi) {
            ClassNode ownerCn = classes.get(mi.owner);
            if (ownerCn != null && !targets.containsKey(mi.owner) && !"<init>".equals(mi.name)) {
              MethodNode targetM = findMethod(ownerCn, mi.name, mi.desc);
              if (targetM != null && (targetM.access & Opcodes.ACC_PRIVATE) != 0) {
                privateMethodsToWiden.computeIfAbsent(mi.owner, k -> new HashSet<>()).add(mi.name + mi.desc);
              }
            }
          }
          else if (insn instanceof FieldInsnNode fi) {
            ClassNode ownerCn = classes.get(fi.owner);
            if (ownerCn != null && !targets.containsKey(fi.owner)) {
              FieldNode targetF = findField(ownerCn, fi.name, fi.desc);
              if (targetF != null && (targetF.access & Opcodes.ACC_PRIVATE) != 0) {
                privateFieldsToWiden.computeIfAbsent(fi.owner, k -> new HashSet<>()).add(fi.name + ":" + fi.desc);
              }
            }
          }
        }
      }
    }

    for (var entry : privateMethodsToWiden.entrySet()) {
      ClassNode ownerCn = classes.get(entry.getKey());
      for (MethodNode mn : ownerCn.methods) {
        if (entry.getValue().contains(mn.name + mn.desc)) {
          mn.access &= ~Opcodes.ACC_PRIVATE;
        }
      }
    }
    for (var entry : privateFieldsToWiden.entrySet()) {
      ClassNode ownerCn = classes.get(entry.getKey());
      for (FieldNode fn : ownerCn.fields) {
        if (entry.getValue().contains(fn.name + ":" + fn.desc)) {
          fn.access &= ~Opcodes.ACC_PRIVATE;
        }
      }
    }
    // Note: INVOKESPECIAL inside the owner class itself remains legal after widening and preserves exact non-virtual
    // dispatch; only merged targets (now outside the owner's nest) rewrite their INVOKESPECIAL calls to INVOKEVIRTUAL.

    for (List<MergeTarget> batch : activeBatches) {
      ClassNode mergedCn = buildMergedClass(batch, targets, privateMethodsToWiden);
      generatedMergedClasses.add(mergedCn);
      st.createdMergedClasses++;
    }

    Set<String> modifiedSurviving = new HashSet<>();
    for (ClassNode cn : classes.values()) {
      if (targets.containsKey(cn.name)) continue;
      boolean changed = privateMethodsToWiden.containsKey(cn.name) || privateFieldsToWiden.containsKey(cn.name);
      if (cn.nestMembers != null && cn.nestMembers.removeIf(targets::containsKey)) {
        changed = true;
      }
      if (cn.innerClasses != null && cn.innerClasses.removeIf(ic -> targets.containsKey(ic.name))) {
        changed = true;
      }
      for (MethodNode mn : cn.methods) {
        if (rewriteMethodReferences(mn, null, targets, privateMethodsToWiden)) {
          changed = true;
        }
      }
      if (changed) {
        modifiedSurviving.add(cn.name);
      }
    }

    Set<String> mergedDotNames = new HashSet<>(targets.size());
    for (String internalName : targets.keySet()) {
      mergedDotNames.add(internalName.replace('/', '.'));
    }

    Path parent = outputJar.getParent();
    if (parent != null) Files.createDirectories(parent);

    Map<String, byte[]> finalEntries = new TreeMap<>();
    for (var entry : resources.entrySet()) {
      String name = entry.getKey();
      byte[] data = entry.getValue();
      if (!mergedDotNames.isEmpty() && name.endsWith("-classes.txt")) {
        data = filterClassListResource(data, mergedDotNames, st);
      }
      finalEntries.put(name, data);
    }

    try (ClassHierarchyResolver hierarchy = new ClassHierarchyResolver(classes, generatedMergedClasses, classpathJars)) {
      for (var entry : classes.entrySet()) {
        String name = entry.getKey();
        if (targets.containsKey(name)) continue;
        byte[] outBytes = modifiedSurviving.contains(name)
                          ? emitClass(entry.getValue(), hierarchy, verify)
                          : rawClasses.get(name);
        finalEntries.put(name + ".class", outBytes);
        st.outputClasses++;
        st.outputBytes += outBytes.length;
      }

      for (ClassNode merged : generatedMergedClasses) {
        byte[] outBytes = emitClass(merged, hierarchy, verify);
        finalEntries.put(merged.name + ".class", outBytes);
        st.outputClasses++;
        st.outputBytes += outBytes.length;
      }
    }

    try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(outputJar)))) {
      zos.setLevel(Deflater.NO_COMPRESSION);
      byte[] manifest = finalEntries.remove("META-INF/MANIFEST.MF");
      if (manifest != null) {
        writeStored(zos, "META-INF/MANIFEST.MF", manifest);
      }
      for (var entry : finalEntries.entrySet()) {
        writeStored(zos, entry.getKey(), entry.getValue());
      }
    }

    st.elapsedMs = System.currentTimeMillis() - t0;
    return st;
  }

  private static byte[] filterClassListResource(byte[] data, Set<String> mergedDotNames, Stats st) {
    String text = new String(data, StandardCharsets.UTF_8);
    StringBuilder out = new StringBuilder(text.length());
    for (String line : text.split("\n", -1)) {
      String trimmed = line.trim();
      if (trimmed.isEmpty()) continue;
      if (mergedDotNames.contains(trimmed)) {
        st.strippedClassListEntries++;
        continue;
      }
      out.append(trimmed).append('\n');
    }
    return out.toString().getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] emitClass(ClassNode cn, ClassHierarchyResolver hierarchy, boolean verify) {
    ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES) {
      @Override
      protected String getCommonSuperClass(String type1, String type2) {
        return hierarchy.getCommonSuperClass(type1, type2);
      }
    };
    cn.accept(cw);
    byte[] bytes = cw.toByteArray();
    if (verify) {
      verifyClassBytes(bytes, hierarchy);
    }
    return bytes;
  }

  private static void verifyClassBytes(byte[] bytes, ClassHierarchyResolver hierarchy) {
    ClassNode parsed = new ClassNode();
    new ClassReader(bytes).accept(new CheckClassAdapter(parsed, true), 0);
    Type currentType = Type.getObjectType(parsed.name);
    Type superType = parsed.superName == null ? null : Type.getObjectType(parsed.superName);
    List<Type> ifaceTypes = new ArrayList<>();
    if (parsed.interfaces != null) {
      for (String iface : parsed.interfaces) ifaceTypes.add(Type.getObjectType(iface));
    }
    boolean isInterface = (parsed.access & Opcodes.ACC_INTERFACE) != 0;
    SimpleVerifier verifier = new SimpleVerifier(Opcodes.ASM9, currentType, superType, ifaceTypes, isInterface) {
      @Override
      protected boolean isInterface(Type type) {
        return type.getSort() == Type.OBJECT && hierarchy.isInterface(type.getInternalName());
      }

      @Override
      protected Type getSuperClass(Type type) {
        if (type.getSort() != Type.OBJECT) return Type.getObjectType("java/lang/Object");
        String sup = hierarchy.getSuperName(type.getInternalName());
        return sup == null ? null : Type.getObjectType(sup);
      }

      @Override
      protected boolean isAssignableFrom(Type type1, Type type2) {
        if (type1.equals(type2)) return true;
        if (type1.getSort() == Type.OBJECT && "java/lang/Object".equals(type1.getInternalName())) return true;
        if (type1.getSort() == Type.OBJECT && type2.getSort() == Type.OBJECT) {
          return hierarchy.isAssignableFrom(type1.getInternalName(), type2.getInternalName());
        }
        return super.isAssignableFrom(type1, type2);
      }
    };
    Analyzer<BasicValue> analyzer = new Analyzer<>(verifier);
    for (MethodNode mn : parsed.methods) {
      try {
        analyzer.analyze(parsed.name, mn);
      }
      catch (AnalyzerException e) {
        throw new IllegalStateException("ASM verification failed for " + parsed.name + "." + mn.name + mn.desc, e);
      }
    }
  }

  private static void writeStored(ZipOutputStream zos, String name, byte[] data) throws IOException {
    ZipEntry ze = new ZipEntry(name);
    ze.setTime(FIXED_ZIP_TIME_MS);
    ze.setMethod(ZipEntry.STORED);
    ze.setSize(data.length);
    ze.setCompressedSize(data.length);
    CRC32 crc = new CRC32();
    crc.update(data);
    ze.setCrc(crc.getValue());
    zos.putNextEntry(ze);
    zos.write(data);
    zos.closeEntry();
  }

  // ==================== DEBUG METADATA ====================

  private static DebugMeta extractDebugMeta(ClassNode cn) {
    String className = cn.name.replace('/', '.');
    String methodName = "invokeSuspend";
    String fileName = cn.sourceFile;
    int[] lines = new int[0];
    boolean found = false;

    if (cn.visibleAnnotations != null) {
      for (AnnotationNode an : cn.visibleAnnotations) {
        if (!DEBUG_METADATA_DESC.equals(an.desc) || an.values == null) continue;
        found = true;
        for (int i = 0; i + 1 < an.values.size(); i += 2) {
          String key = (String) an.values.get(i);
          Object val = an.values.get(i + 1);
          switch (key) {
            case "c" -> {
              if (val instanceof String s && !s.isEmpty()) className = s;
            }
            case "m" -> {
              if (val instanceof String s && !s.isEmpty()) methodName = s;
            }
            case "f" -> {
              if (val instanceof String s && !s.isEmpty()) fileName = s;
            }
            case "l" -> {
              if (val instanceof List<?> list) {
                lines = new int[list.size()];
                for (int j = 0; j < list.size(); j++) {
                  Object elem = list.get(j);
                  lines[j] = (elem instanceof Number num) ? num.intValue() : -1;
                }
              }
            }
            default -> {}
          }
        }
        break;
      }
    }
    if (!found) return null;
    return new DebugMeta(className, methodName != null ? methodName : "invokeSuspend", fileName, lines);
  }

  private static String descriptiveHelperName(String baseName, MergeTarget mt) {
    String hint = (mt.debugMeta != null && mt.debugMeta.methodName != null)
                  ? mt.debugMeta.methodName
                  : simpleNameAfterOuter(mt.origName);
    String sanitized = sanitizeIdentifier(hint);
    if (sanitized.isEmpty() || sanitized.equals(baseName)) {
      return baseName + "$" + mt.id;
    }
    return baseName + "$" + sanitized + "$" + mt.id;
  }

  private static String simpleNameAfterOuter(String internalName) {
    int slash = internalName.lastIndexOf('/');
    String simple = slash < 0 ? internalName : internalName.substring(slash + 1);
    int dollar = simple.indexOf('$');
    return dollar < 0 ? simple : simple.substring(dollar + 1);
  }

  private static String sanitizeIdentifier(String raw) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < raw.length() && sb.length() < 32; i++) {
      char c = raw.charAt(i);
      if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_') {
        sb.append(c);
      }
    }
    return sb.toString();
  }

  // ==================== VALIDATION ====================

  private static boolean isAnonymousInternalName(String internalName) {
    int lastDollar = internalName.lastIndexOf('$');
    if (lastDollar < 0 || lastDollar == internalName.length() - 1) return false;
    for (int i = lastDollar + 1; i < internalName.length(); i++) {
      char c = internalName.charAt(i);
      if (c < '0' || c > '9') return false;
    }
    return true;
  }

  private static boolean isValidWhenMappings(ClassNode cn) {
    if (!"java/lang/Object".equals(cn.superName) || !cn.interfaces.isEmpty()) return false;
    if (cn.fields.isEmpty()) return false;
    for (FieldNode fn : cn.fields) {
      if ((fn.access & Opcodes.ACC_STATIC) == 0 || !"[I".equals(fn.desc)) return false;
    }
    for (MethodNode mn : cn.methods) {
      if (!"<clinit>".equals(mn.name)) return false;
    }
    return true;
  }

  private static boolean isValidContImpl(ClassNode cn) {
    if (cn.fields.stream().anyMatch(f -> (f.access & Opcodes.ACC_STATIC) != 0)) return false;
    boolean hasInvokeSuspend = false;
    for (MethodNode mn : cn.methods) {
      if ("<init>".equals(mn.name)) continue;
      if ("invokeSuspend".equals(mn.name) && "(Ljava/lang/Object;)Ljava/lang/Object;".equals(mn.desc)) {
        hasInvokeSuspend = true;
        continue;
      }
      return false;
    }
    return hasInvokeSuspend;
  }

  private static boolean isValidSuspendLambda(ClassNode cn) {
    if (cn.fields.stream().anyMatch(f -> (f.access & Opcodes.ACC_STATIC) != 0)) return false;
    if (cn.interfaces.isEmpty()) return false;
    boolean hasInvokeSuspend = false;
    for (MethodNode mn : cn.methods) {
      if ("<init>".equals(mn.name)) continue;
      if ("invokeSuspend".equals(mn.name) && "(Ljava/lang/Object;)Ljava/lang/Object;".equals(mn.desc)) {
        hasInvokeSuspend = true;
        continue;
      }
      if ("create".equals(mn.name) || "invoke".equals(mn.name)) continue;
      return false;
    }
    return hasInvokeSuspend;
  }

  private static String suspendCreateSig(ClassNode cn) {
    List<String> sigs = new ArrayList<>();
    for (MethodNode mn : cn.methods) {
      if ("create".equals(mn.name) || ("invoke".equals(mn.name) && isErasedObjectInvoke(mn.desc))) {
        sigs.add(mn.name + mn.desc);
      }
    }
    Collections.sort(sigs);
    return String.join(";", sigs);
  }

  private static boolean isErasedObjectInvoke(String desc) {
    Type mt = Type.getMethodType(desc);
    if (!"Ljava/lang/Object;".equals(mt.getReturnType().getDescriptor())) return false;
    for (Type arg : mt.getArgumentTypes()) {
      if (!"Ljava/lang/Object;".equals(arg.getDescriptor())) return false;
    }
    return true;
  }

  private static boolean isValidFnRef(ClassNode cn) {
    if (cn.interfaces.isEmpty()) return false;
    int staticFields = 0;
    for (FieldNode fn : cn.fields) {
      if ((fn.access & Opcodes.ACC_STATIC) != 0) {
        if ("INSTANCE".equals(fn.name) && ("L" + cn.name + ";").equals(fn.desc)) {
          staticFields++;
        }
        else {
          return false;
        }
      }
    }
    if (staticFields > 1) return false;
    boolean hasErasedInvoke = false;
    for (MethodNode mn : cn.methods) {
      if ("<init>".equals(mn.name) || "<clinit>".equals(mn.name)) continue;
      if ("invoke".equals(mn.name)) {
        if (isErasedObjectInvoke(mn.desc)) hasErasedInvoke = true;
        continue;
      }
      return false;
    }
    return hasErasedInvoke;
  }

  private static boolean isValidSimpleIface(ClassNode cn, String methodName) {
    if (cn.fields.stream().anyMatch(f -> (f.access & Opcodes.ACC_STATIC) != 0)) return false;
    boolean hasTarget = false;
    for (MethodNode mn : cn.methods) {
      if ("<init>".equals(mn.name)) continue;
      if (methodName.equals(mn.name)) {
        hasTarget = true;
        continue;
      }
      return false;
    }
    return hasTarget;
  }

  private static void recordTypeRef(Type t, Set<String> out) {
    if (t.getSort() == Type.OBJECT) {
      out.add(t.getInternalName());
    }
    else if (t.getSort() == Type.ARRAY && t.getElementType().getSort() == Type.OBJECT) {
      out.add(t.getElementType().getInternalName());
    }
  }

  private static Set<String> validateCallSites(
    Map<String, ClassNode> classes,
    Map<String, MergeTarget> targets,
    Map<String, Set<String>> subclassMethodsBySuper
  ) {
    Set<String> unsafe = new HashSet<>();
    for (ClassNode cn : classes.values()) {
      String callerPkg = packageOf(cn.name);
      boolean callerIsTarget = targets.containsKey(cn.name);
      if (!callerIsTarget) {
        if (cn.nestHostClass != null && targets.containsKey(cn.nestHostClass)) {
          unsafe.add(cn.nestHostClass);
        }
        for (FieldNode fn : cn.fields) {
          String t = extractInternalName(fn.desc);
          if (t != null && targets.containsKey(t)) unsafe.add(t);
        }
        for (MethodNode mn : cn.methods) {
          Type mt = Type.getMethodType(mn.desc);
          String rt = extractInternalName(mt.getReturnType().getDescriptor());
          if (rt != null && targets.containsKey(rt)) unsafe.add(rt);
          for (Type a : mt.getArgumentTypes()) {
            String at = extractInternalName(a.getDescriptor());
            if (at != null && targets.containsKey(at)) unsafe.add(at);
          }
        }
      }
      for (MethodNode mn : cn.methods) {
        for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
          if (insn instanceof TypeInsnNode ti && targets.containsKey(ti.desc)) {
            MergeTarget mt = targets.get(ti.desc);
            if (!callerPkg.equals(mt.pkg) || ti.getOpcode() == Opcodes.ANEWARRAY) {
              unsafe.add(ti.desc);
            }
            if (ti.getOpcode() == Opcodes.INSTANCEOF && mt.kind != Kind.CONT_IMPL) {
              unsafe.add(ti.desc);
            }
            if (ti.getOpcode() == Opcodes.NEW && findMatchingNewDup(mn, ti) == null) {
              unsafe.add(ti.desc);
            }
          }
          else if (insn instanceof org.jetbrains.org.objectweb.asm.tree.MultiANewArrayInsnNode mani) {
            Type t = Type.getType(mani.desc);
            if (t.getElementType().getSort() == Type.OBJECT && targets.containsKey(t.getElementType().getInternalName())) {
              unsafe.add(t.getElementType().getInternalName());
            }
          }
          else if (insn instanceof MethodInsnNode mi && targets.containsKey(mi.owner)) {
            MergeTarget mt = targets.get(mi.owner);
            if (!callerPkg.equals(mt.pkg)) {
              unsafe.add(mi.owner);
            }
            if (!cn.name.equals(mi.owner) && "invoke".equals(mi.name) && !isErasedObjectInvoke(mi.desc)) {
              unsafe.add(mi.owner);
            }
          }
          else if (insn instanceof FieldInsnNode fi && targets.containsKey(fi.owner)) {
            MergeTarget mt = targets.get(fi.owner);
            if (!callerPkg.equals(mt.pkg)) {
              unsafe.add(fi.owner);
            }
          }
          else if (callerIsTarget) {
            // Validate NestHost widening safety for private member accesses from a target into surviving classes.
            if (insn instanceof MethodInsnNode mi) {
              ClassNode ownerCn = classes.get(mi.owner);
              if (ownerCn != null && !targets.containsKey(mi.owner)) {
                MethodNode targetM = findMethod(ownerCn, mi.name, mi.desc);
                if (targetM != null && (targetM.access & Opcodes.ACC_PRIVATE) != 0) {
                  boolean ownerIsInterface = (ownerCn.access & Opcodes.ACC_INTERFACE) != 0;
                  boolean isCtor = "<init>".equals(mi.name);
                  boolean isStatic = (targetM.access & Opcodes.ACC_STATIC) != 0;
                  boolean shadowedBySubclass = !isStatic &&
                    subclassMethodsBySuper.getOrDefault(ownerCn.name, Set.of()).contains(mi.name + mi.desc);
                  if (ownerIsInterface || isCtor || shadowedBySubclass) {
                    unsafe.add(cn.name);
                  }
                }
              }
            }
            else if (insn instanceof FieldInsnNode fi) {
              ClassNode ownerCn = classes.get(fi.owner);
              if (ownerCn != null && !targets.containsKey(fi.owner)) {
                FieldNode targetF = findField(ownerCn, fi.name, fi.desc);
                if (targetF != null && (targetF.access & Opcodes.ACC_PRIVATE) != 0
                    && (ownerCn.access & Opcodes.ACC_INTERFACE) != 0) {
                  unsafe.add(cn.name);
                }
              }
            }
            else if (insn instanceof InvokeDynamicInsnNode indy) {
              for (Object bsmArg : indy.bsmArgs) {
                if (bsmArg instanceof Handle h && targetsPrivateMember(classes, targets, h)) {
                  unsafe.add(cn.name);
                }
              }
            }
            else if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof Handle h
                     && targetsPrivateMember(classes, targets, h)) {
              unsafe.add(cn.name);
            }
          }
        }
      }
    }
    for (MergeTarget mt : targets.values()) {
      if (mt.kind == Kind.WHEN_MAPPINGS) continue;
      boolean hasNoArgCtor = false;
      for (MethodNode mn : mt.cn.methods) {
        if ("<init>".equals(mn.name)) {
          if ("()V".equals(mn.desc)) hasNoArgCtor = true;
          if (!isSimpleCtor(mt, mn)) {
            unsafe.add(mt.origName);
          }
        }
      }
      if (mt.kind == Kind.FN_REF
          && mt.cn.fields.stream().anyMatch(f -> (f.access & Opcodes.ACC_STATIC) != 0 && "INSTANCE".equals(f.name))
          && !hasNoArgCtor) {
        unsafe.add(mt.origName);
      }
    }
    return unsafe;
  }

  private static boolean targetsPrivateMember(Map<String, ClassNode> classes, Map<String, MergeTarget> targets, Handle h) {
    ClassNode ownerCn = classes.get(h.getOwner());
    if (ownerCn == null || targets.containsKey(h.getOwner())) return false;
    MethodNode m = findMethod(ownerCn, h.getName(), h.getDesc());
    if (m != null && (m.access & Opcodes.ACC_PRIVATE) != 0) return true;
    FieldNode f = findField(ownerCn, h.getName(), h.getDesc());
    return f != null && (f.access & Opcodes.ACC_PRIVATE) != 0;
  }

  private static boolean isSimpleCtor(MergeTarget mt, MethodNode ctor) {
    if (!ctor.tryCatchBlocks.isEmpty()) return false;
    int superCalls = 0;
    String superDesc = null;
    for (AbstractInsnNode n = ctor.instructions.getFirst(); n != null; n = n.getNext()) {
      if (n instanceof JumpInsnNode || n instanceof TableSwitchInsnNode || n instanceof LookupSwitchInsnNode) {
        return false;
      }
      if (n instanceof MethodInsnNode mi && mi.getOpcode() == Opcodes.INVOKESPECIAL && "<init>".equals(mi.name)) {
        if (mi.owner.equals(mt.cn.superName)) {
          superCalls++;
          superDesc = mi.desc;
        }
        else if (mi.owner.equals(mt.origName)) {
          return false;
        }
      }
    }
    if (superCalls != 1) return false;
    return switch (mt.kind) {
      case CONT_IMPL -> "(Lkotlin/coroutines/Continuation;)V".equals(superDesc);
      case SUSP_LAMBDA -> "(ILkotlin/coroutines/Continuation;)V".equals(superDesc);
      case FN_REF -> "(ILjava/lang/Class;Ljava/lang/String;Ljava/lang/String;I)V".equals(superDesc)
                     || "(ILjava/lang/Object;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;I)V".equals(superDesc);
      case INLINED_FLOW, INLINED_COLLECTOR, INLINED_COMPARATOR -> "()V".equals(superDesc);
      default -> false;
    };
  }

  private static MethodInsnNode findMatchingNewDup(MethodNode mn, TypeInsnNode newInsn) {
    AbstractInsnNode next = newInsn.getNext();
    if (next == null || next.getOpcode() != Opcodes.DUP) return null;
    int nesting = 0;
    for (AbstractInsnNode cur = next.getNext(); cur != null; cur = cur.getNext()) {
      if (cur instanceof TypeInsnNode ti && ti.getOpcode() == Opcodes.NEW && ti.desc.equals(newInsn.desc)) {
        nesting++;
      }
      else if (cur instanceof MethodInsnNode mi && mi.getOpcode() == Opcodes.INVOKESPECIAL
               && mi.owner.equals(newInsn.desc) && "<init>".equals(mi.name)) {
        if (nesting == 0) return mi;
        nesting--;
      }
    }
    return null;
  }

  // ==================== BUILDING MERGED CLASS ====================

  private static ClassNode buildMergedClass(
    List<MergeTarget> batch,
    Map<String, MergeTarget> allTargets,
    Map<String, Set<String>> privateMethodsToWiden
  ) {
    MergeTarget first = batch.get(0);
    if (first.kind == Kind.WHEN_MAPPINGS) {
      return buildMergedWhenMappings(batch);
    }

    ClassNode merged = new ClassNode();
    merged.version = maxClassVersion(batch);
    merged.access = Opcodes.ACC_FINAL | Opcodes.ACC_SUPER;
    merged.name = first.mergedOwner;
    merged.superName = first.cn.superName;
    merged.interfaces = new ArrayList<>(first.cn.interfaces);
    merged.sourceFile = first.cn.sourceFile;

    Map<String, String> allSlots = new LinkedHashMap<>();
    allSlots.put("$id", "I");
    for (MergeTarget mt : batch) {
      allSlots.putAll(mt.slots.slotDesc);
    }

    for (var e : allSlots.entrySet()) {
      int acc = "$id".equals(e.getKey()) ? (Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC) : Opcodes.ACC_SYNTHETIC;
      merged.fields.add(new FieldNode(acc, e.getKey(), e.getValue(), null, null));
    }

    if (first.kind == Kind.CONT_IMPL) {
      emitInstanceCheckHelper(merged);
    }

    addBaseConstructors(merged, first.kind);

    Map<String, List<Map.Entry<Integer, String>>> dispatchTables = new LinkedHashMap<>();

    for (MergeTarget mt : batch) {
      for (MethodNode mn : mt.cn.methods) {
        if ("<clinit>".equals(mn.name)) continue;

        if ("<init>".equals(mn.name)) {
          String factoryName = mt.ctorToFactory.get(mn.desc);
          MethodNode factory = buildFactoryFromCtor(merged.name, mt, mn, factoryName, allTargets, privateMethodsToWiden);
          merged.methods.add(factory);
          continue;
        }

        boolean isDispatched = shouldDispatch(mt.kind, mn);
        String helperName = isDispatched
                            ? descriptiveHelperName(mn.name, mt)
                            : mn.name + "$typed$" + mt.id;

        MethodNode helper = cloneMethod(mn, Opcodes.ACC_PRIVATE, helperName);
        rewriteMethodReferences(helper, mt, allTargets, privateMethodsToWiden);
        for (AbstractInsnNode insn = helper.instructions.getFirst(); insn != null; insn = insn.getNext()) {
          if (insn instanceof MethodInsnNode mi && mi.owner.equals(merged.name)
              && "invoke".equals(mi.name) && !isErasedObjectInvoke(mi.desc)) {
            mi.name = "invoke$typed$" + mt.id;
            mi.setOpcode(Opcodes.INVOKESPECIAL);
          }
        }
        merged.methods.add(helper);

        if (isDispatched) {
          String key = mn.name + "|" + mn.desc;
          dispatchTables.computeIfAbsent(key, k -> new ArrayList<>()).add(Map.entry(mt.id, helperName));
        }
      }

      if (mt.instanceGetterName != null) {
        String cacheField = "INST$" + mt.id;
        merged.fields.add(new FieldNode(
          Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_VOLATILE | Opcodes.ACC_SYNTHETIC,
          cacheField, "L" + merged.name + ";", null, null
        ));
        String factory0 = mt.ctorToFactory.get("()V");
        MethodNode getter = new MethodNode(
          Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC,
          mt.instanceGetterName, "()L" + merged.name + ";", null, null
        );
        LabelNode ready = new LabelNode();
        getter.instructions.add(new FieldInsnNode(Opcodes.GETSTATIC, merged.name, cacheField, "L" + merged.name + ";"));
        getter.instructions.add(new InsnNode(Opcodes.DUP));
        getter.instructions.add(new JumpInsnNode(Opcodes.IFNONNULL, ready));
        getter.instructions.add(new InsnNode(Opcodes.POP));
        getter.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, merged.name, factory0, "()L" + merged.name + ";", false));
        getter.instructions.add(new InsnNode(Opcodes.DUP));
        getter.instructions.add(new FieldInsnNode(Opcodes.PUTSTATIC, merged.name, cacheField, "L" + merged.name + ";"));
        getter.instructions.add(ready);
        getter.instructions.add(new InsnNode(Opcodes.ARETURN));
        merged.methods.add(getter);
      }
    }

    for (var e : dispatchTables.entrySet()) {
      String[] parts = e.getKey().split("\\|", 2);
      merged.methods.add(buildDispatcher(merged.name, parts[0], parts[1], e.getValue(), batch.size()));
    }

    if ((first.kind == Kind.CONT_IMPL || first.kind == Kind.SUSP_LAMBDA) && allSlots.containsKey("label")) {
      emitStackTraceMetadata(merged, batch);
    }

    return merged;
  }

  private static void emitInstanceCheckHelper(ClassNode merged) {
    MethodNode isM = new MethodNode(Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, "$is", "(Ljava/lang/Object;I)Z", null, null);
    LabelNode falseLbl = new LabelNode();
    isM.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
    isM.instructions.add(new TypeInsnNode(Opcodes.INSTANCEOF, merged.name));
    isM.instructions.add(new JumpInsnNode(Opcodes.IFEQ, falseLbl));
    isM.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
    isM.instructions.add(new TypeInsnNode(Opcodes.CHECKCAST, merged.name));
    isM.instructions.add(new FieldInsnNode(Opcodes.GETFIELD, merged.name, "$id", "I"));
    isM.instructions.add(new VarInsnNode(Opcodes.ILOAD, 1));
    isM.instructions.add(new JumpInsnNode(Opcodes.IF_ICMPNE, falseLbl));
    isM.instructions.add(new InsnNode(Opcodes.ICONST_1));
    isM.instructions.add(new InsnNode(Opcodes.IRETURN));
    isM.instructions.add(falseLbl);
    isM.instructions.add(new InsnNode(Opcodes.ICONST_0));
    isM.instructions.add(new InsnNode(Opcodes.IRETURN));
    merged.methods.add(isM);
  }

  /**
   * Emits compact per-target debug metadata arrays and overrides {@code BaseContinuationImpl.getStackTraceElement()}
   * so coroutine exception stack traces report original class, method, file, and line numbers.
   */
  private static void emitStackTraceMetadata(ClassNode merged, List<MergeTarget> batch) {
    boolean anyMeta = false;
    for (MergeTarget mt : batch) {
      if (mt.debugMeta != null) {
        anyMeta = true;
        break;
      }
    }
    if (!anyMeta) return;

    int n = batch.size();
    int tableAcc = Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC;
    merged.fields.add(new FieldNode(tableAcc, "$dbgC", "[Ljava/lang/String;", null, null));
    merged.fields.add(new FieldNode(tableAcc, "$dbgM", "[Ljava/lang/String;", null, null));
    merged.fields.add(new FieldNode(tableAcc, "$dbgF", "[Ljava/lang/String;", null, null));
    merged.fields.add(new FieldNode(tableAcc, "$dbgL", "[[I", null, null));

    MethodNode clinit = new MethodNode(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
    // $dbgC
    clinit.instructions.add(pushInt(n));
    clinit.instructions.add(new TypeInsnNode(Opcodes.ANEWARRAY, "java/lang/String"));
    for (int i = 0; i < n; i++) {
      DebugMeta dm = batch.get(i).debugMeta;
      if (dm != null && dm.className != null) {
        clinit.instructions.add(new InsnNode(Opcodes.DUP));
        clinit.instructions.add(pushInt(i));
        clinit.instructions.add(new LdcInsnNode(dm.className));
        clinit.instructions.add(new InsnNode(Opcodes.AASTORE));
      }
    }
    clinit.instructions.add(new FieldInsnNode(Opcodes.PUTSTATIC, merged.name, "$dbgC", "[Ljava/lang/String;"));

    // $dbgM
    clinit.instructions.add(pushInt(n));
    clinit.instructions.add(new TypeInsnNode(Opcodes.ANEWARRAY, "java/lang/String"));
    for (int i = 0; i < n; i++) {
      DebugMeta dm = batch.get(i).debugMeta;
      if (dm != null && dm.methodName != null) {
        clinit.instructions.add(new InsnNode(Opcodes.DUP));
        clinit.instructions.add(pushInt(i));
        clinit.instructions.add(new LdcInsnNode(dm.methodName));
        clinit.instructions.add(new InsnNode(Opcodes.AASTORE));
      }
    }
    clinit.instructions.add(new FieldInsnNode(Opcodes.PUTSTATIC, merged.name, "$dbgM", "[Ljava/lang/String;"));

    // $dbgF
    clinit.instructions.add(pushInt(n));
    clinit.instructions.add(new TypeInsnNode(Opcodes.ANEWARRAY, "java/lang/String"));
    for (int i = 0; i < n; i++) {
      DebugMeta dm = batch.get(i).debugMeta;
      if (dm != null && dm.fileName != null) {
        clinit.instructions.add(new InsnNode(Opcodes.DUP));
        clinit.instructions.add(pushInt(i));
        clinit.instructions.add(new LdcInsnNode(dm.fileName));
        clinit.instructions.add(new InsnNode(Opcodes.AASTORE));
      }
    }
    clinit.instructions.add(new FieldInsnNode(Opcodes.PUTSTATIC, merged.name, "$dbgF", "[Ljava/lang/String;"));

    // $dbgL
    clinit.instructions.add(pushInt(n));
    clinit.instructions.add(new TypeInsnNode(Opcodes.ANEWARRAY, "[I"));
    for (int i = 0; i < n; i++) {
      DebugMeta dm = batch.get(i).debugMeta;
      if (dm != null && dm.lines != null && dm.lines.length > 0) {
        clinit.instructions.add(new InsnNode(Opcodes.DUP));
        clinit.instructions.add(pushInt(i));
        clinit.instructions.add(pushInt(dm.lines.length));
        clinit.instructions.add(new IntInsnNode(Opcodes.NEWARRAY, Opcodes.T_INT));
        for (int j = 0; j < dm.lines.length; j++) {
          clinit.instructions.add(new InsnNode(Opcodes.DUP));
          clinit.instructions.add(pushInt(j));
          clinit.instructions.add(pushInt(dm.lines[j]));
          clinit.instructions.add(new InsnNode(Opcodes.IASTORE));
        }
        clinit.instructions.add(new InsnNode(Opcodes.AASTORE));
      }
    }
    clinit.instructions.add(new FieldInsnNode(Opcodes.PUTSTATIC, merged.name, "$dbgL", "[[I"));
    clinit.instructions.add(new InsnNode(Opcodes.RETURN));
    merged.methods.add(clinit);

    // public StackTraceElement getStackTraceElement()
    MethodNode ste = new MethodNode(Opcodes.ACC_PUBLIC, "getStackTraceElement", "()Ljava/lang/StackTraceElement;", null, null);
    LabelNode fallback = new LabelNode();
    LabelNode noLine = new LabelNode();
    LabelNode buildSte = new LabelNode();

    // int id = this.$id; (local 1)
    ste.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
    ste.instructions.add(new FieldInsnNode(Opcodes.GETFIELD, merged.name, "$id", "I"));
    ste.instructions.add(new VarInsnNode(Opcodes.ISTORE, 1));

    // String cls = $dbgC[id]; (local 2)
    ste.instructions.add(new FieldInsnNode(Opcodes.GETSTATIC, merged.name, "$dbgC", "[Ljava/lang/String;"));
    ste.instructions.add(new VarInsnNode(Opcodes.ILOAD, 1));
    ste.instructions.add(new InsnNode(Opcodes.AALOAD));
    ste.instructions.add(new VarInsnNode(Opcodes.ASTORE, 2));
    ste.instructions.add(new VarInsnNode(Opcodes.ALOAD, 2));
    ste.instructions.add(new JumpInsnNode(Opcodes.IFNULL, fallback));

    // int[] lines = $dbgL[id]; (local 3)
    ste.instructions.add(new FieldInsnNode(Opcodes.GETSTATIC, merged.name, "$dbgL", "[[I"));
    ste.instructions.add(new VarInsnNode(Opcodes.ILOAD, 1));
    ste.instructions.add(new InsnNode(Opcodes.AALOAD));
    ste.instructions.add(new VarInsnNode(Opcodes.ASTORE, 3));

    // int idx = (this.label & 0x7FFFFFFF) - 1; (local 4)
    ste.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
    ste.instructions.add(new FieldInsnNode(Opcodes.GETFIELD, merged.name, "label", "I"));
    ste.instructions.add(new LdcInsnNode(Integer.MAX_VALUE));
    ste.instructions.add(new InsnNode(Opcodes.IAND));
    ste.instructions.add(new InsnNode(Opcodes.ICONST_1));
    ste.instructions.add(new InsnNode(Opcodes.ISUB));
    ste.instructions.add(new VarInsnNode(Opcodes.ISTORE, 4));

    // int line = (lines != null && idx >= 0 && idx < lines.length) ? lines[idx] : -1; (local 5)
    ste.instructions.add(new VarInsnNode(Opcodes.ALOAD, 3));
    ste.instructions.add(new JumpInsnNode(Opcodes.IFNULL, noLine));
    ste.instructions.add(new VarInsnNode(Opcodes.ILOAD, 4));
    ste.instructions.add(new JumpInsnNode(Opcodes.IFLT, noLine));
    ste.instructions.add(new VarInsnNode(Opcodes.ILOAD, 4));
    ste.instructions.add(new VarInsnNode(Opcodes.ALOAD, 3));
    ste.instructions.add(new InsnNode(Opcodes.ARRAYLENGTH));
    ste.instructions.add(new JumpInsnNode(Opcodes.IF_ICMPGE, noLine));
    ste.instructions.add(new VarInsnNode(Opcodes.ALOAD, 3));
    ste.instructions.add(new VarInsnNode(Opcodes.ILOAD, 4));
    ste.instructions.add(new InsnNode(Opcodes.IALOAD));
    ste.instructions.add(new VarInsnNode(Opcodes.ISTORE, 5));
    ste.instructions.add(new JumpInsnNode(Opcodes.GOTO, buildSte));

    ste.instructions.add(noLine);
    ste.instructions.add(new InsnNode(Opcodes.ICONST_M1));
    ste.instructions.add(new VarInsnNode(Opcodes.ISTORE, 5));

    ste.instructions.add(buildSte);
    ste.instructions.add(new TypeInsnNode(Opcodes.NEW, "java/lang/StackTraceElement"));
    ste.instructions.add(new InsnNode(Opcodes.DUP));
    ste.instructions.add(new VarInsnNode(Opcodes.ALOAD, 2));
    ste.instructions.add(new FieldInsnNode(Opcodes.GETSTATIC, merged.name, "$dbgM", "[Ljava/lang/String;"));
    ste.instructions.add(new VarInsnNode(Opcodes.ILOAD, 1));
    ste.instructions.add(new InsnNode(Opcodes.AALOAD));
    ste.instructions.add(new FieldInsnNode(Opcodes.GETSTATIC, merged.name, "$dbgF", "[Ljava/lang/String;"));
    ste.instructions.add(new VarInsnNode(Opcodes.ILOAD, 1));
    ste.instructions.add(new InsnNode(Opcodes.AALOAD));
    ste.instructions.add(new VarInsnNode(Opcodes.ILOAD, 5));
    ste.instructions.add(new MethodInsnNode(
      Opcodes.INVOKESPECIAL, "java/lang/StackTraceElement", "<init>",
      "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)V", false
    ));
    ste.instructions.add(new InsnNode(Opcodes.ARETURN));

    ste.instructions.add(fallback);
    ste.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
    ste.instructions.add(new MethodInsnNode(
      Opcodes.INVOKESPECIAL, merged.superName, "getStackTraceElement", "()Ljava/lang/StackTraceElement;", false
    ));
    ste.instructions.add(new InsnNode(Opcodes.ARETURN));
    merged.methods.add(ste);
  }

  private static int maxClassVersion(List<MergeTarget> batch) {
    int max = batch.get(0).cn.version;
    for (MergeTarget mt : batch) {
      if (mt.cn.version > max) max = mt.cn.version;
    }
    return max;
  }

  private static ClassNode buildMergedWhenMappings(List<MergeTarget> batch) {
    MergeTarget first = batch.get(0);
    ClassNode merged = new ClassNode();
    merged.version = maxClassVersion(batch);
    merged.access = Opcodes.ACC_FINAL | Opcodes.ACC_SUPER;
    merged.name = first.mergedOwner;
    merged.superName = "java/lang/Object";

    for (MergeTarget mt : batch) {
      for (FieldNode fn : mt.cn.fields) {
        String newField = "m$" + mt.id + "$" + fn.name;
        merged.fields.add(new FieldNode(
          Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_VOLATILE,
          newField, "[I", null, null
        ));
      }
      String guardField = "m$" + mt.id + "$" + mt.cn.fields.get(mt.cn.fields.size() - 1).name;
      MethodNode clinit = findMethod(mt.cn, "<clinit>", "()V");
      MethodNode initM = cloneMethod(
        clinit,
        Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNCHRONIZED,
        "init$" + mt.id
      );
      for (AbstractInsnNode insn = initM.instructions.getFirst(); insn != null; insn = insn.getNext()) {
        if (insn instanceof FieldInsnNode fi && fi.owner.equals(mt.origName)) {
          fi.owner = merged.name;
          fi.name = "m$" + mt.id + "$" + fi.name;
        }
      }
      // Double-checked guard at the start of synchronized init$id so concurrent callers initialize once.
      LabelNode proceed = new LabelNode();
      AbstractInsnNode head = initM.instructions.getFirst();
      initM.instructions.insertBefore(head, new FieldInsnNode(Opcodes.GETSTATIC, merged.name, guardField, "[I"));
      initM.instructions.insertBefore(head, new JumpInsnNode(Opcodes.IFNULL, proceed));
      initM.instructions.insertBefore(head, new InsnNode(Opcodes.RETURN));
      initM.instructions.insertBefore(head, proceed);
      merged.methods.add(initM);

      for (FieldNode fn : mt.cn.fields) {
        String newField = "m$" + mt.id + "$" + fn.name;
        String getterName = "get$" + mt.id + "$" + fn.name;
        MethodNode g = new MethodNode(Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, getterName, "()[I", null, null);
        LabelNode ok = new LabelNode();
        g.instructions.add(new FieldInsnNode(Opcodes.GETSTATIC, merged.name, newField, "[I"));
        g.instructions.add(new InsnNode(Opcodes.DUP));
        g.instructions.add(new JumpInsnNode(Opcodes.IFNONNULL, ok));
        g.instructions.add(new InsnNode(Opcodes.POP));
        g.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, merged.name, "init$" + mt.id, "()V", false));
        g.instructions.add(new FieldInsnNode(Opcodes.GETSTATIC, merged.name, newField, "[I"));
        g.instructions.add(ok);
        g.instructions.add(new InsnNode(Opcodes.ARETURN));
        merged.methods.add(g);
      }
    }
    return merged;
  }

  private static void addBaseConstructors(ClassNode merged, Kind kind) {
    switch (kind) {
      case CONT_IMPL -> {
        MethodNode c = new MethodNode(Opcodes.ACC_PRIVATE, "<init>", "(ILkotlin/coroutines/Continuation;)V", null, null);
        c.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        c.instructions.add(new VarInsnNode(Opcodes.ALOAD, 2));
        c.instructions.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, CONT_IMPL, "<init>", "(Lkotlin/coroutines/Continuation;)V", false));
        c.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        c.instructions.add(new VarInsnNode(Opcodes.ILOAD, 1));
        c.instructions.add(new FieldInsnNode(Opcodes.PUTFIELD, merged.name, "$id", "I"));
        c.instructions.add(new InsnNode(Opcodes.RETURN));
        merged.methods.add(c);
      }
      case SUSP_LAMBDA -> {
        MethodNode c = new MethodNode(Opcodes.ACC_PRIVATE, "<init>", "(IILkotlin/coroutines/Continuation;)V", null, null);
        c.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        c.instructions.add(new VarInsnNode(Opcodes.ILOAD, 2));
        c.instructions.add(new VarInsnNode(Opcodes.ALOAD, 3));
        c.instructions.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, SUSP_LAMBDA, "<init>", "(ILkotlin/coroutines/Continuation;)V", false));
        c.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        c.instructions.add(new VarInsnNode(Opcodes.ILOAD, 1));
        c.instructions.add(new FieldInsnNode(Opcodes.PUTFIELD, merged.name, "$id", "I"));
        c.instructions.add(new InsnNode(Opcodes.RETURN));
        merged.methods.add(c);
      }
      case FN_REF -> {
        String sup = merged.superName;
        MethodNode c1 = new MethodNode(
          Opcodes.ACC_PRIVATE, "<init>", "(IILjava/lang/Class;Ljava/lang/String;Ljava/lang/String;I)V", null, null
        );
        c1.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        c1.instructions.add(new VarInsnNode(Opcodes.ILOAD, 2));
        c1.instructions.add(new VarInsnNode(Opcodes.ALOAD, 3));
        c1.instructions.add(new VarInsnNode(Opcodes.ALOAD, 4));
        c1.instructions.add(new VarInsnNode(Opcodes.ALOAD, 5));
        c1.instructions.add(new VarInsnNode(Opcodes.ILOAD, 6));
        c1.instructions.add(new MethodInsnNode(
          Opcodes.INVOKESPECIAL, sup, "<init>", "(ILjava/lang/Class;Ljava/lang/String;Ljava/lang/String;I)V", false
        ));
        c1.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        c1.instructions.add(new VarInsnNode(Opcodes.ILOAD, 1));
        c1.instructions.add(new FieldInsnNode(Opcodes.PUTFIELD, merged.name, "$id", "I"));
        c1.instructions.add(new InsnNode(Opcodes.RETURN));
        merged.methods.add(c1);

        MethodNode c2 = new MethodNode(
          Opcodes.ACC_PRIVATE, "<init>", "(IILjava/lang/Object;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;I)V", null, null
        );
        c2.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        c2.instructions.add(new VarInsnNode(Opcodes.ILOAD, 2));
        c2.instructions.add(new VarInsnNode(Opcodes.ALOAD, 3));
        c2.instructions.add(new VarInsnNode(Opcodes.ALOAD, 4));
        c2.instructions.add(new VarInsnNode(Opcodes.ALOAD, 5));
        c2.instructions.add(new VarInsnNode(Opcodes.ALOAD, 6));
        c2.instructions.add(new VarInsnNode(Opcodes.ILOAD, 7));
        c2.instructions.add(new MethodInsnNode(
          Opcodes.INVOKESPECIAL, sup, "<init>", "(ILjava/lang/Object;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;I)V", false
        ));
        c2.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        c2.instructions.add(new VarInsnNode(Opcodes.ILOAD, 1));
        c2.instructions.add(new FieldInsnNode(Opcodes.PUTFIELD, merged.name, "$id", "I"));
        c2.instructions.add(new InsnNode(Opcodes.RETURN));
        merged.methods.add(c2);
      }
      case INLINED_FLOW, INLINED_COLLECTOR, INLINED_COMPARATOR -> {
        MethodNode c = new MethodNode(Opcodes.ACC_PRIVATE, "<init>", "(I)V", null, null);
        c.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        c.instructions.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false));
        c.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        c.instructions.add(new VarInsnNode(Opcodes.ILOAD, 1));
        c.instructions.add(new FieldInsnNode(Opcodes.PUTFIELD, merged.name, "$id", "I"));
        c.instructions.add(new InsnNode(Opcodes.RETURN));
        merged.methods.add(c);
      }
      default -> {}
    }
  }

  private static MethodNode buildFactoryFromCtor(
    String mergedName,
    MergeTarget mt,
    MethodNode origCtor,
    String factoryName,
    Map<String, MergeTarget> allTargets,
    Map<String, Set<String>> privateMethodsToWiden
  ) {
    Type[] argTypes = Type.getArgumentTypes(origCtor.desc);
    String factoryDesc = rewriteDesc(Type.getMethodDescriptor(Type.getObjectType(mergedName), argTypes), allTargets);
    MethodNode factory = new MethodNode(Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, factoryName, factoryDesc, null, null);

    int argSlots = 0;
    for (Type t : argTypes) argSlots += t.getSize();
    // Place `thisVar` strictly above every shifted constructor local (orig slots 1..maxLocals-1 shift to 0..maxLocals-2).
    int thisVar = Math.max(argSlots, origCtor.maxLocals);

    List<AbstractInsnNode> allInsns = new ArrayList<>();
    MethodInsnNode superCall = null;
    for (AbstractInsnNode cur = origCtor.instructions.getFirst(); cur != null; cur = cur.getNext()) {
      if (cur instanceof LineNumberNode || cur instanceof FrameNode) continue;
      allInsns.add(cur);
      if (superCall == null && cur instanceof MethodInsnNode mi && mi.getOpcode() == Opcodes.INVOKESPECIAL
          && mi.owner.equals(mt.cn.superName) && "<init>".equals(mi.name)) {
        superCall = mi;
      }
    }
    if (superCall == null) {
      throw new IllegalStateException("No super.<init> in " + mt.origName);
    }

    int superIdx = allInsns.indexOf(superCall);
    int lastPutfieldBeforeSuper = -1;
    for (int i = 0; i < superIdx; i++) {
      AbstractInsnNode insn = allInsns.get(i);
      if (insn instanceof FieldInsnNode fi && fi.getOpcode() == Opcodes.PUTFIELD && fi.owner.equals(mt.origName)) {
        lastPutfieldBeforeSuper = i;
      }
    }
    int superStartIdx = lastPutfieldBeforeSuper + 1;
    while (superStartIdx < superIdx && allInsns.get(superStartIdx) instanceof LabelNode) {
      superStartIdx++;
    }

    Map<LabelNode, LabelNode> labelMap = new HashMap<>();
    for (AbstractInsnNode n : allInsns) {
      if (n instanceof LabelNode ln) labelMap.put(ln, new LabelNode());
    }

    factory.instructions.add(new TypeInsnNode(Opcodes.NEW, mergedName));
    factory.instructions.add(new InsnNode(Opcodes.DUP));
    factory.instructions.add(pushInt(mt.id));

    boolean skippedReceiver = false;
    for (int i = superStartIdx; i < superIdx; i++) {
      AbstractInsnNode n = allInsns.get(i);
      if (!skippedReceiver && n instanceof VarInsnNode vi && vi.getOpcode() == Opcodes.ALOAD && vi.var == 0) {
        skippedReceiver = true;
        continue;
      }
      factory.instructions.add(cloneAndShiftVar(n, labelMap, thisVar));
    }
    String mergedCtorDesc = "(I" + superCall.desc.substring(1);
    factory.instructions.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, mergedName, "<init>", mergedCtorDesc, false));
    factory.instructions.add(new VarInsnNode(Opcodes.ASTORE, thisVar));

    for (int i = 0; i < superStartIdx; i++) {
      factory.instructions.add(cloneAndShiftVar(allInsns.get(i), labelMap, thisVar));
    }

    for (int i = superIdx + 1; i < allInsns.size(); i++) {
      AbstractInsnNode n = allInsns.get(i);
      if (n.getOpcode() == Opcodes.RETURN) {
        factory.instructions.add(new VarInsnNode(Opcodes.ALOAD, thisVar));
        factory.instructions.add(new InsnNode(Opcodes.ARETURN));
      }
      else {
        factory.instructions.add(cloneAndShiftVar(n, labelMap, thisVar));
      }
    }

    rewriteMethodReferences(factory, mt, allTargets, privateMethodsToWiden);
    return factory;
  }

  private static AbstractInsnNode cloneAndShiftVar(AbstractInsnNode n, Map<LabelNode, LabelNode> labelMap, int thisVar) {
    AbstractInsnNode c = n.clone(labelMap);
    if (c instanceof VarInsnNode vi) {
      vi.var = (vi.var == 0) ? thisVar : (vi.var - 1);
    }
    else if (c instanceof IincInsnNode ii) {
      ii.var = (ii.var == 0) ? thisVar : (ii.var - 1);
    }
    return c;
  }

  private static boolean shouldDispatch(Kind kind, MethodNode mn) {
    return switch (kind) {
      case CONT_IMPL -> "invokeSuspend".equals(mn.name);
      case SUSP_LAMBDA -> "invokeSuspend".equals(mn.name) || "create".equals(mn.name)
                          || ("invoke".equals(mn.name) && isErasedObjectInvoke(mn.desc));
      case FN_REF -> "invoke".equals(mn.name) && isErasedObjectInvoke(mn.desc);
      case INLINED_FLOW -> "collect".equals(mn.name);
      case INLINED_COLLECTOR -> "emit".equals(mn.name);
      case INLINED_COMPARATOR -> "compare".equals(mn.name);
      default -> false;
    };
  }

  private static MethodNode buildDispatcher(
    String mergedName,
    String mName,
    String mDesc,
    List<Map.Entry<Integer, String>> cases,
    int batchSize
  ) {
    MethodNode disp = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, mName, mDesc, null, null);
    Type mt = Type.getMethodType(mDesc);
    Type[] args = mt.getArgumentTypes();
    Type ret = mt.getReturnType();

    Map<Integer, String> idToHelper = new HashMap<>();
    for (var e : cases) {
      if (e.getKey() < 0 || e.getKey() >= batchSize) {
        throw new IllegalStateException("Dispatch id out of range: " + e.getKey() + " for " + mergedName + "." + mName);
      }
      idToHelper.put(e.getKey(), e.getValue());
    }

    LabelNode defaultLbl = new LabelNode();
    LabelNode[] caseLbls = new LabelNode[batchSize];
    for (int i = 0; i < batchSize; i++) {
      caseLbls[i] = idToHelper.containsKey(i) ? new LabelNode() : defaultLbl;
    }

    disp.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
    disp.instructions.add(new FieldInsnNode(Opcodes.GETFIELD, mergedName, "$id", "I"));
    disp.instructions.add(new TableSwitchInsnNode(0, batchSize - 1, defaultLbl, caseLbls));

    for (int i = 0; i < batchSize; i++) {
      String helper = idToHelper.get(i);
      if (helper == null) continue;
      disp.instructions.add(caseLbls[i]);
      disp.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
      int slot = 1;
      for (Type a : args) {
        disp.instructions.add(new VarInsnNode(a.getOpcode(Opcodes.ILOAD), slot));
        slot += a.getSize();
      }
      disp.instructions.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, mergedName, helper, mDesc, false));
      disp.instructions.add(new InsnNode(ret.getOpcode(Opcodes.IRETURN)));
    }

    disp.instructions.add(defaultLbl);
    disp.instructions.add(new TypeInsnNode(Opcodes.NEW, "java/lang/IllegalStateException"));
    disp.instructions.add(new InsnNode(Opcodes.DUP));
    disp.instructions.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/IllegalStateException", "<init>", "()V", false));
    disp.instructions.add(new InsnNode(Opcodes.ATHROW));
    return disp;
  }

  // ==================== REFERENCE REWRITING ====================

  private static boolean rewriteMethodReferences(
    MethodNode mn,
    MergeTarget selfTarget,
    Map<String, MergeTarget> allTargets,
    Map<String, Set<String>> privateMethodsToWiden
  ) {
    boolean changed = false;

    List<TypeInsnNode> news = new ArrayList<>();
    for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
      if (insn instanceof TypeInsnNode ti && ti.getOpcode() == Opcodes.NEW && allTargets.containsKey(ti.desc)) {
        news.add(ti);
      }
    }
    for (TypeInsnNode ti : news) {
      MergeTarget mt = allTargets.get(ti.desc);
      MethodInsnNode initCall = findMatchingNewDup(mn, ti);
      if (initCall == null) {
        throw new IllegalStateException("Unmatched NEW for " + ti.desc + " in " + mn.name);
      }
      String factoryName = mt.ctorToFactory.get(initCall.desc);
      if (factoryName == null) {
        throw new IllegalStateException("Missing factory for " + ti.desc + "." + initCall.desc + " in " + mn.name);
      }
      Type[] argTypes = Type.getArgumentTypes(initCall.desc);
      String factoryDesc = rewriteDesc(Type.getMethodDescriptor(Type.getObjectType(mt.mergedOwner), argTypes), allTargets);
      AbstractInsnNode dup = ti.getNext();
      if (dup == null || dup.getOpcode() != Opcodes.DUP) {
        throw new IllegalStateException("Expected DUP immediately after NEW " + ti.desc + " in " + mn.name);
      }
      mn.instructions.remove(ti);
      mn.instructions.remove(dup);
      mn.instructions.set(initCall, new MethodInsnNode(Opcodes.INVOKESTATIC, mt.mergedOwner, factoryName, factoryDesc, false));
      changed = true;
    }

    AbstractInsnNode cur = mn.instructions.getFirst();
    while (cur != null) {
      AbstractInsnNode next = cur.getNext();

      if (cur instanceof TypeInsnNode ti && allTargets.containsKey(ti.desc)) {
        MergeTarget mt = allTargets.get(ti.desc);
        if (ti.getOpcode() == Opcodes.INSTANCEOF) {
          if (mt.kind == Kind.CONT_IMPL) {
            mn.instructions.insertBefore(ti, pushInt(mt.id));
            mn.instructions.set(ti, new MethodInsnNode(Opcodes.INVOKESTATIC, mt.mergedOwner, "$is", "(Ljava/lang/Object;I)Z", false));
          }
          else {
            ti.desc = mt.mergedOwner;
          }
          changed = true;
        }
        else if (ti.getOpcode() == Opcodes.CHECKCAST) {
          ti.desc = mt.mergedOwner;
          changed = true;
        }
      }
      else if (cur instanceof FieldInsnNode fi && allTargets.containsKey(fi.owner)) {
        MergeTarget mt = allTargets.get(fi.owner);
        if (mt.kind == Kind.WHEN_MAPPINGS && fi.getOpcode() == Opcodes.GETSTATIC) {
          mn.instructions.set(fi, new MethodInsnNode(
            Opcodes.INVOKESTATIC, mt.mergedOwner, "get$" + mt.id + "$" + fi.name, "()[I", false
          ));
          changed = true;
        }
        else if (mt.kind == Kind.FN_REF && fi.getOpcode() == Opcodes.GETSTATIC && "INSTANCE".equals(fi.name)) {
          mn.instructions.set(fi, new MethodInsnNode(
            Opcodes.INVOKESTATIC, mt.mergedOwner, mt.instanceGetterName, "()L" + mt.mergedOwner + ";", false
          ));
          changed = true;
        }
        else {
          String slotName = mt.slots.fieldToSlot.get(fi.name);
          if (slotName == null) {
            fi.owner = mt.mergedOwner;
          }
          else {
            String slotDesc = mt.slots.slotDesc.get(slotName);
            String origDesc = fi.desc;
            fi.owner = mt.mergedOwner;
            fi.name = slotName;
            fi.desc = slotDesc;
            if (fi.getOpcode() == Opcodes.GETFIELD && !slotDesc.equals(origDesc)) {
              String castType = origDesc.startsWith("[") ? origDesc : origDesc.substring(1, origDesc.length() - 1);
              if (allTargets.containsKey(castType)) {
                castType = allTargets.get(castType).mergedOwner;
              }
              mn.instructions.insert(fi, new TypeInsnNode(Opcodes.CHECKCAST, castType));
            }
          }
          changed = true;
        }
      }
      else if (cur instanceof MethodInsnNode mi) {
        if (allTargets.containsKey(mi.owner)) {
          MergeTarget mt = allTargets.get(mi.owner);
          mi.owner = mt.mergedOwner;
          mi.desc = rewriteDesc(mi.desc, allTargets);
          changed = true;
        }
        else {
          if (mi.getOpcode() == Opcodes.INVOKESPECIAL && !"<init>".equals(mi.name)) {
            Set<String> widened = privateMethodsToWiden.get(mi.owner);
            if (widened != null && widened.contains(mi.name + mi.desc)) {
              mi.setOpcode(Opcodes.INVOKEVIRTUAL);
              changed = true;
            }
          }
          String newDesc = rewriteDesc(mi.desc, allTargets);
          if (!newDesc.equals(mi.desc)) {
            mi.desc = newDesc;
            changed = true;
          }
        }
      }
      else if (cur instanceof FrameNode fn) {
        if (changed || selfTarget != null) {
          mn.instructions.remove(fn);
        }
      }

      cur = next;
    }

    if (changed || selfTarget != null) {
      if (mn.localVariables != null) {
        for (LocalVariableNode lv : mn.localVariables) {
          String t = extractInternalName(lv.desc);
          if (t != null && allTargets.containsKey(t)) {
            lv.desc = "L" + allTargets.get(t).mergedOwner + ";";
            lv.signature = null;
          }
        }
      }
      List<AbstractInsnNode> frames = new ArrayList<>();
      for (AbstractInsnNode n = mn.instructions.getFirst(); n != null; n = n.getNext()) {
        if (n instanceof FrameNode) frames.add(n);
      }
      for (AbstractInsnNode f : frames) mn.instructions.remove(f);
    }

    return changed;
  }

  private static String rewriteDesc(String desc, Map<String, MergeTarget> allTargets) {
    Type mt = Type.getMethodType(desc);
    Type ret = rewriteType(mt.getReturnType(), allTargets);
    Type[] args = mt.getArgumentTypes();
    for (int i = 0; i < args.length; i++) args[i] = rewriteType(args[i], allTargets);
    return Type.getMethodDescriptor(ret, args);
  }

  private static Type rewriteType(Type t, Map<String, MergeTarget> allTargets) {
    if (t.getSort() == Type.OBJECT && allTargets.containsKey(t.getInternalName())) {
      return Type.getObjectType(allTargets.get(t.getInternalName()).mergedOwner);
    }
    if (t.getSort() == Type.ARRAY && t.getElementType().getSort() == Type.OBJECT) {
      String elem = t.getElementType().getInternalName();
      if (allTargets.containsKey(elem)) {
        String prefix = "[".repeat(t.getDimensions());
        return Type.getType(prefix + "L" + allTargets.get(elem).mergedOwner + ";");
      }
    }
    return t;
  }

  private static MethodNode cloneMethod(MethodNode src, int newAccess, String newName) {
    MethodNode dst = new MethodNode(newAccess, newName, src.desc, null, src.exceptions.toArray(new String[0]));
    src.accept(dst);
    dst.access = newAccess;
    dst.name = newName;
    dst.signature = null;
    return dst;
  }

  private static AbstractInsnNode pushInt(int v) {
    if (v >= -1 && v <= 5) return new InsnNode(Opcodes.ICONST_0 + v);
    if (v >= Byte.MIN_VALUE && v <= Byte.MAX_VALUE) return new IntInsnNode(Opcodes.BIPUSH, v);
    if (v >= Short.MIN_VALUE && v <= Short.MAX_VALUE) return new IntInsnNode(Opcodes.SIPUSH, v);
    return new LdcInsnNode(v);
  }

  private static String packageOf(String internalName) {
    int idx = internalName.lastIndexOf('/');
    return idx < 0 ? "" : internalName.substring(0, idx);
  }

  private static String outerOf(String internalName) {
    int idx = internalName.indexOf('$');
    return idx < 0 ? internalName : internalName.substring(0, idx);
  }

  private static String extractInternalName(String desc) {
    if (desc.startsWith("L") && desc.endsWith(";")) return desc.substring(1, desc.length() - 1);
    return null;
  }

  private static MethodNode findMethod(ClassNode cn, String name, String desc) {
    for (MethodNode m : cn.methods) {
      if (m.name.equals(name) && m.desc.equals(desc)) return m;
    }
    return null;
  }

  private static FieldNode findField(ClassNode cn, String name, String desc) {
    for (FieldNode f : cn.fields) {
      if (f.name.equals(name) && f.desc.equals(desc)) return f;
    }
    return null;
  }
}
