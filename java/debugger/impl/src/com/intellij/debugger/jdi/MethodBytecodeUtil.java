// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.debugger.jdi;

import com.intellij.debugger.BytecodeInspector;
import com.intellij.debugger.engine.DebuggerUtils;
import com.intellij.debugger.engine.JVMNameUtil;
import com.intellij.debugger.impl.DebuggerUtilsEx;
import com.intellij.openapi.util.io.BufferExposingByteArrayOutputStream;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ThrowableConsumer;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.containers.MultiMap;
import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.ClassType;
import com.sun.jdi.InterfaceType;
import com.sun.jdi.Location;
import com.sun.jdi.Method;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.VirtualMachine;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.org.objectweb.asm.Attribute;
import org.jetbrains.org.objectweb.asm.ClassReader;
import org.jetbrains.org.objectweb.asm.ClassVisitor;
import org.jetbrains.org.objectweb.asm.ClassWriter;
import org.jetbrains.org.objectweb.asm.Label;
import org.jetbrains.org.objectweb.asm.MethodVisitor;
import org.jetbrains.org.objectweb.asm.Opcodes;
import org.jetbrains.org.objectweb.asm.Type;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class MethodBytecodeUtil {
  private MethodBytecodeUtil() { }

  public interface InstructionOffsetReader {
    void readBytecodeInstructionOffset(int offset);
  }

  /**
   * Allows to use ASM {@link MethodVisitor} with JDI method bytecode.
   * Visitor could implement {@link InstructionOffsetReader} to additionally consume bytecode instruction offsets.
   */
  public static void visit(Method method, MethodVisitor methodVisitor, boolean withLineNumbers) {
    assert method.virtualMachine().canGetBytecodes();
    visit(method, method.bytecodes(), methodVisitor, withLineNumbers);
  }

  /**
   * @see #visit(Method, MethodVisitor, boolean)
   */
  public static void visit(Method method, long maxOffset, MethodVisitor methodVisitor, boolean withLineNumbers) {
    if (maxOffset > 0) {
      // need to keep the size, otherwise labels array will not be initialized correctly
      assert method.virtualMachine().canGetBytecodes();
      byte[] originalBytecodes = method.bytecodes();
      byte[] bytecodes = originalBytecodes;
      if (maxOffset < originalBytecodes.length) {
        bytecodes = new byte[originalBytecodes.length];
        System.arraycopy(originalBytecodes, 0, bytecodes, 0, (int)maxOffset);
      }
      visit(method, bytecodes, methodVisitor, withLineNumbers);
    }
  }

  private static void visit(Method method, byte[] bytecodes, MethodVisitor methodVisitor, boolean withLineNumbers) {
    ReferenceType type = method.declaringType();

    assert type.virtualMachine().canGetConstantPool();
    BufferExposingByteArrayOutputStream bytes = new BufferExposingByteArrayOutputStream();
    try (DataOutputStream dos = new DataOutputStream(bytes)) {
      writeClassHeader(dos, type.constantPoolCount(), type.constantPool());
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
    ClassReader reader = new ClassReader(bytes.getInternalBuffer(), 0, bytes.size());

    ClassWriter writer = new ClassWriter(reader, 0);
    String superName = null;
    String[] interfaces = null;
    if (type instanceof ClassType classType) {
      ClassType superClass = classType.superclass();
      superName = superClass != null ? superClass.name() : null;
      interfaces = classType.interfaces().stream().map(ReferenceType::name).toArray(String[]::new);
    }
    else if (type instanceof InterfaceType interfaceType) {
      interfaces = interfaceType.superinterfaces().stream().map(ReferenceType::name).toArray(String[]::new);
    }
    writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, type.name(), type.signature(), superName, interfaces);
    Attribute bootstrapMethods = createBootstrapMethods(reader, writer);
    if (bootstrapMethods != null) {
      writer.visitAttribute(bootstrapMethods);
    }
    MethodVisitor mv = writer.visitMethod(Opcodes.ACC_PUBLIC, method.name(), method.signature(), method.signature(), null);
    mv.visitAttribute(createCode(writer, method, bytecodes, withLineNumbers));

    InstructionOffsetReader insnOffsReader = methodVisitor instanceof InstructionOffsetReader offsetReader
                                             ? offsetReader
                                             : null;

    new ClassReader(writer.toByteArray()) {
      @Override
      protected void readBytecodeInstructionOffset(int bytecodeOffset) {
        if (insnOffsReader != null) {
          insnOffsReader.readBytecodeInstructionOffset(bytecodeOffset);
        }
      }
    }.accept(new ClassVisitor(Opcodes.API_VERSION) {
      @Override
      public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
        assert name.equals(method.name());
        return methodVisitor;
      }
    }, 0);
  }

  private static void writeClassHeader(DataOutputStream dos, int constantPoolCount, byte[] constantPool) throws IOException {
    dos.writeInt(0xCAFEBABE);
    dos.writeInt(Opcodes.V1_8);
    dos.writeShort(constantPoolCount + 1);
    dos.write(constantPool);
    byte[] utfStr = "BootstrapMethods".getBytes(StandardCharsets.UTF_8);
    dos.writeByte(1);  // name string for the fake "BootstrapMethods" attribute
    dos.writeShort(utfStr.length);
    dos.write(utfStr);
    dos.writeShort(0);  // access_flags
    dos.writeShort(0);  // this_class
    dos.writeShort(0);  // super_class
    dos.writeShort(0);  // interfaces_count
    dos.writeShort(0);  // fields_count
    dos.writeShort(0);  // methods_count
    dos.writeShort(1);  // attributes_count
    dos.writeShort(constantPoolCount);  // fake "BootstrapMethods" attribute
    dos.writeInt(0);
  }

  private static @Nullable Attribute createBootstrapMethods(ClassReader classReader, ClassWriter classWriter) {
    Set<Short> bootstrapMethods = new HashSet<>();
    // scan class pool for indy calls
    for (int i = 1; i < classReader.getItemCount(); i++) {
      int index = classReader.getItem(i);
      int tag = classReader.readByte(index - 1);
      switch (tag) {
        case 5, 6 ->  // Symbol.CONSTANT_LONG_TAG, Symbol.CONSTANT_DOUBLE_TAG
          //noinspection AssignmentToForLoopParameter
          ++i;
        case 17, 18 ->  // Symbol.CONSTANT_DYNAMIC_TAG, Symbol.CONSTANT_INVOKE_DYNAMIC_TAG
          bootstrapMethods.add(classReader.readShort(index));
      }
    }

    if (!bootstrapMethods.isEmpty()) {
      int dummyRef = classWriter.newHandle(Opcodes.H_INVOKESTATIC, "DummyOwner", "DummyMethod", "", false); // dummy for now
      return createAttribute("BootstrapMethods", dos -> {
        dos.writeShort(bootstrapMethods.size());
        for (int i = 0; i < bootstrapMethods.size(); i++) {
          dos.writeShort(dummyRef); // bootstrap_method_ref
          dos.writeShort(0); // num_bootstrap_arguments
        }
      });
    }

    return null;
  }

  private static Attribute createCode(ClassWriter cw, Method method, byte[] bytecodes, boolean withLineNumbers) {
    return createAttribute("Code", dos -> {
      dos.writeShort(0); // max_stack
      dos.writeShort(0); // max_locals
      dos.writeInt(bytecodes.length);  // code_length
      dos.write(bytecodes); // code
      dos.writeShort(0); // exception_table_length
      List<Location> locations = withLineNumbers ? DebuggerUtilsEx.allLineLocations(method) : null;
      if (!ContainerUtil.isEmpty(locations)) {
        dos.writeShort(1); // attributes_count
        dos.writeShort(cw.newUTF8("LineNumberTable"));
        dos.writeInt(2 * locations.size() + 2);
        dos.writeShort(locations.size());
        for (Location l : locations) {
          dos.writeShort((short)l.codeIndex());
          dos.writeShort(l.lineNumber());
        }
      }
      else {
        dos.writeShort(0); // attributes_count
      }
    });
  }

  private static Attribute createAttribute(String name, ThrowableConsumer<? super DataOutputStream, ? extends IOException> generator) {
    BufferExposingByteArrayOutputStream bytes = new BufferExposingByteArrayOutputStream();
    int start, end;

    try (DataOutputStream dos = new DataOutputStream(bytes)) {
      writeClassHeader(dos, 0, ArrayUtil.EMPTY_BYTE_ARRAY);
      start = dos.size();
      generator.consume(dos);
      end = dos.size();
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }

    ClassReader reader = new ClassReader(bytes.getInternalBuffer(), 0, bytes.size());
    return new Attribute(name) {
      public Attribute read() {
        return read(reader, start, end - start, null, 0, null);
      }
    }.read();
  }

  private static final Type OBJECT_TYPE = Type.getObjectType("java/lang/Object");

  public static Type getVarInstructionType(int opcode) {
    return switch (opcode) {
      case Opcodes.LLOAD, Opcodes.LSTORE -> Type.LONG_TYPE;
      case Opcodes.DLOAD, Opcodes.DSTORE -> Type.DOUBLE_TYPE;
      case Opcodes.FLOAD, Opcodes.FSTORE -> Type.FLOAT_TYPE;
      case Opcodes.ILOAD, Opcodes.ISTORE -> Type.INT_TYPE;
      default -> OBJECT_TYPE;
    };
  }

  public static @Nullable Method getLambdaMethod(ReferenceType clsType, @NotNull ClassesByNameProvider classesByName) {
    if (DebuggerUtilsEx.isLambdaClassName(clsType.name())) {
      List<Method> applicableMethods = ContainerUtil.filter(clsType.methods(), m -> m.isPublic() && !m.isBridge());
      if (applicableMethods.size() == 1) {
        return getTargetMethod(applicableMethods.getFirst(), classesByName);
      }
    }
    return null;
  }

  public static @Nullable Method getBridgeTargetMethod(Method method, @NotNull ClassesByNameProvider classesByName) {
    return method.isBridge() ? getTargetMethod(method, classesByName) : null;
  }

  private static Method getTargetMethod(Method method, @NotNull ClassesByNameProvider classesByName) {
    List<MethodCall> calls = getMethodCalls(method);
    if (calls.isEmpty()) {
      return null;
    }

    List<MethodCall> targetCalls = ContainerUtil.filter(
      calls, call -> !JVMNameUtil.isBoxingOrUnboxingMethod(call.owner(), call.name(), call.descriptor()));
    if (targetCalls.isEmpty()) {
      targetCalls = calls;
    }

    MethodCall targetCall = targetCalls.getFirst();
    if (targetCalls.size() > 1) {
      String lambdaBaseClassName = DebuggerUtilsEx.getLambdaBaseClassName(method.declaringType().name());
      for (MethodCall call : targetCalls) {
        if (call.owner().equals(lambdaBaseClassName)) {
          targetCall = call;
          break;
        }
      }
    }
    return resolveMethod(method, targetCall, classesByName);
  }

  private static @Nullable Method resolveMethod(Method caller,
                                                MethodCall call,
                                                @NotNull ClassesByNameProvider classesByName) {
    ReferenceType declaringType = caller.declaringType();
    ReferenceType targetType = declaringType.name().equals(call.owner())
                               ? declaringType
                               : ContainerUtil.getFirstItem(classesByName.get(call.owner()));
    if (targetType == null) {
      return null;
    }
    return DebuggerUtils.findMethod(targetType, call.name(), call.descriptor());
  }

  private static @NotNull List<MethodCall> getMethodCalls(Method method) {
    List<MethodCall> result = new ArrayList<>();
    visit(method, new MethodVisitor(Opcodes.API_VERSION) {
      @Override
      public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
        if (!"java/lang/AbstractMethodError".equals(owner)) {
          result.add(new MethodCall(Type.getObjectType(owner).getClassName(), name, descriptor));
        }
      }
    }, false);
    return result;
  }

  private record MethodCall(@NotNull String owner, @NotNull String name, @NotNull String descriptor) { }

  public static List<Location> removeSameLineLocations(@NotNull List<Location> locations) {
    if (locations.size() < 2) {
      return locations;
    }
    MultiMap<Method, Location> byMethod = new MultiMap<>();
    for (Location location : locations) {
      byMethod.putValue(location.method(), location);
    }
    BytecodeInspector inspector = BytecodeInspector.getInstance(locations.getFirst().virtualMachine());
    List<Location> res = new ArrayList<>();
    for (Map.Entry<Method, Collection<Location>> entry : byMethod.entrySet()) {
      List<Location> filtered = inspector != null
                                ? inspector.removeSameLineLocations(entry.getKey(), (List<Location>)entry.getValue())
                                : removeMethodSameLineLocations(entry.getKey(), (List<Location>)entry.getValue());
      res.addAll(filtered);
    }
    return res;
  }

  public static List<Location> removeMethodSameLineLocations(@NotNull Method method, @NotNull List<Location> locations) {
    int locationsSize = locations.size();
    if (locationsSize < 2) {
      return locations;
    }

    VirtualMachine vm = method.declaringType().virtualMachine();
    if (!vm.canGetConstantPool() || !vm.canGetBytecodes()) {
      return locations;
    }

    int lineNumber = locations.getFirst().lineNumber();
    List<Boolean> mask = new ArrayList<>(locationsSize);
    visit(method, new MethodVisitor(Opcodes.API_VERSION) {
      boolean myNewBlock = true;

      @Override
      public void visitLineNumber(int line, Label start) {
        if (lineNumber == line) {
          mask.add(myNewBlock);
          myNewBlock = false;
        }
      }

      @Override
      public void visitInsn(int opcode) {
        if ((opcode >= Opcodes.IRETURN && opcode <= Opcodes.RETURN) || opcode == Opcodes.ATHROW) {
          myNewBlock = true;
        }
      }

      @Override
      public void visitJumpInsn(int opcode, Label label) {
        myNewBlock = true;
      }
    }, true);

    if (mask.size() == locationsSize) {
      List<Location> sorted = new ArrayList<>(locations);
      sorted.sort(Comparator.comparing(Location::codeIndex));
      List<Location> res = new ArrayList<>(locationsSize);
      int pos = 0;
      for (Location location : sorted) {
        if (mask.get(pos++)) {
          res.add(location);
        }
      }
      return res;
    }

    return locations;
  }

  private static abstract class BytecodeVisitor extends MethodVisitor implements MethodBytecodeUtil.InstructionOffsetReader {
    protected int bytecodeOffset = -1;

    BytecodeVisitor() {
      super(Opcodes.API_VERSION);
    }

    @Override
    public void readBytecodeInstructionOffset(int offset) {
      bytecodeOffset = offset;
    }
  }

  public static @NotNull Location getMethodEntryLocation(@NotNull Method method) {
    // We assume that all VMs start code indexes from zero.
    return new LocationCodeIndexOnly(method, 0);
  }

  public static @NotNull Collection<Location> getMethodExitLocations(@NotNull Method method) {
    var locations = new ArrayList<Location>();
    visit(method, new BytecodeVisitor() {
      @Override
      public void visitInsn(int opcode) {
        if (Opcodes.IRETURN <= opcode && opcode <= Opcodes.RETURN) {
          assert bytecodeOffset >= 0;
          var location = new LocationCodeIndexOnly(method, bytecodeOffset);
          locations.add(location);
        }
      }
    }, false);

    return locations;
  }

  /**
   * Optimized {@link Location} which should be used only to create breakpoint
   * at known valid code index.
   * <p/>
   * The key difference with {@link com.jetbrains.jdi.ConcreteMethodImpl#locationOfCodeIndex(long)}
   * is an absence of index validity checks, which normally would require to load line number information.
   */
  public static class LocationCodeIndexOnly implements Location {
    private final Method method;
    private final long codeIndex;

    LocationCodeIndexOnly(Method method, long codeIndex) {
      assert !method.isNative() && !method.isAbstract();
      assert codeIndex >= 0;

      this.method = method;
      this.codeIndex = codeIndex;
    }

    @Override
    public VirtualMachine virtualMachine() {
      return method.virtualMachine();
    }

    @Override
    public ReferenceType declaringType() {
      return method.declaringType();
    }

    @Override
    public Method method() {
      return method;
    }

    @Override
    public long codeIndex() {
      return codeIndex;
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) return true;
      if (other == null || getClass() != other.getClass()) return false;
      LocationCodeIndexOnly that = (LocationCodeIndexOnly)other;
      return this.codeIndex == that.codeIndex &&
             this.method.equals(that.method);
    }

    @Override
    public int hashCode() {
      return Objects.hash(method, codeIndex);
    }

    @Override
    public int compareTo(@NotNull Location that) {
      // Same as in LocationImpl
      int res = this.method().compareTo(that.method());
      if (res != 0) {
        return res;
      }
      return Long.compare(codeIndex(), that.codeIndex());
    }

    // region Absent information about source code
    @Override
    public int lineNumber() {
      return -1;
    }

    @Override
    public int lineNumber(String stratum) {
      return -1;
    }

    @Override
    public String sourceName() throws AbsentInformationException {
      throw new AbsentInformationException();
    }

    @Override
    public String sourceName(String stratum) throws AbsentInformationException {
      throw new AbsentInformationException();
    }

    @Override
    public String sourcePath() throws AbsentInformationException {
      throw new AbsentInformationException();
    }

    @Override
    public String sourcePath(String stratum) throws AbsentInformationException {
      throw new AbsentInformationException();
    }

    @Override
    public String toString() {
      return "LocationCodeIndexOnly{" +
             "method=" + method +
             ", codeIndex=" + codeIndex +
             '}';
    }
    // endregion
  }
}