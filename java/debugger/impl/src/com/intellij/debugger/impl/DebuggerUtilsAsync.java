// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.debugger.impl;

import com.intellij.debugger.engine.DebuggerManagerThreadImpl;
import com.intellij.debugger.engine.DebuggerUtils;
import com.intellij.debugger.engine.SuspendContextImpl;
import com.intellij.debugger.engine.events.DebuggerCommandImpl;
import com.intellij.debugger.engine.events.SuspendContextCommandImpl;
import com.intellij.diagnostic.ThreadDumper;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.psi.CommonClassNames;
import com.intellij.util.ThrowableRunnable;
import com.jetbrains.jdi.ArrayReferenceImpl;
import com.jetbrains.jdi.ClassTypeImpl;
import com.jetbrains.jdi.EventRequestManagerImpl;
import com.jetbrains.jdi.EventSetImpl;
import com.jetbrains.jdi.InterfaceTypeImpl;
import com.jetbrains.jdi.LocationImpl;
import com.jetbrains.jdi.MethodImpl;
import com.jetbrains.jdi.ObjectReferenceImpl;
import com.jetbrains.jdi.ReferenceTypeImpl;
import com.jetbrains.jdi.StringReferenceImpl;
import com.jetbrains.jdi.ThreadReferenceImpl;
import com.jetbrains.jdi.VirtualMachineImpl;
import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.ArrayReference;
import com.sun.jdi.ArrayType;
import com.sun.jdi.ClassNotLoadedException;
import com.sun.jdi.ClassType;
import com.sun.jdi.Field;
import com.sun.jdi.InterfaceType;
import com.sun.jdi.Location;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.PrimitiveType;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.StackFrame;
import com.sun.jdi.StringReference;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Type;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.VoidType;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.request.EventRequest;
import com.sun.jdi.request.EventRequestManager;
import one.util.streamex.StreamEx;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;
import java.util.stream.Stream;

import static java.util.concurrent.CompletableFuture.allOf;
import static java.util.concurrent.CompletableFuture.completedFuture;

public final class DebuggerUtilsAsync {
  private static final Logger LOG = Logger.getInstance(DebuggerUtilsAsync.class);

  public static boolean isAsyncEnabled() {
    return Registry.is("debugger.async.jdi");
  }

  // Debugger manager thread
  public static CompletableFuture<String> getStringValue(StringReference value) {
    return rescheduleIfNeeded(getStringValueJdiFuture(value));
  }

  static CompletableFuture<String> getStringValueJdiFuture(StringReference value) {
    if (value instanceof StringReferenceImpl stringReference && isAsyncEnabled()) {
      return stringReference.valueAsync();
    }
    return completedFuture(value.value());
  }

  public static CompletableFuture<List<Method>> allMethods(ReferenceType type) {
    if (type instanceof ReferenceTypeImpl referenceType && isAsyncEnabled()) {
      return reschedule(referenceType.allMethodsAsync());
    }
    return completedFuture(type.allMethods());
  }

  public static CompletableFuture<List<Field>> allFields(ReferenceType type) {
    if (type instanceof ReferenceTypeImpl referenceType && isAsyncEnabled()) {
      return reschedule(referenceType.allFieldsAsync());
    }
    return completedFuture(type.allFields());
  }

  public static CompletableFuture<List<Field>> fields(ReferenceType type) {
    if (type instanceof ReferenceTypeImpl referenceType && isAsyncEnabled()) {
      return reschedule(referenceType.fieldsAsync());
    }
    return completedFuture(type.fields());
  }

  public static CompletableFuture<? extends Type> type(@Nullable Value value) {
    if (value == null) {
      return completedFuture(null);
    }
    if (value instanceof ObjectReferenceImpl reference && isAsyncEnabled()) {
      return reschedule(reference.typeAsync());
    }
    return completedFuture(value.type());
  }

  public static CompletableFuture<Value> getStaticValue(ReferenceType type, Field field) {
    if (type instanceof ReferenceTypeImpl typeImpl && isAsyncEnabled()) {
      return reschedule(typeImpl.getValueAsync(field));
    }
    return completedFuture(type.getValue(field));
  }

  public static CompletableFuture<Value> getValue(ObjectReference ref, Field field) {
    if (ref instanceof ObjectReferenceImpl reference && isAsyncEnabled()) {
      return reschedule(reference.getValueAsync(field));
    }
    return completedFuture(ref.getValue(field));
  }

  public static CompletableFuture<Map<Field, Value>> getValues(ObjectReference ref, List<Field> fields) {
    if (ref instanceof ObjectReferenceImpl reference && isAsyncEnabled()) {
      return reschedule(reference.getValuesAsync(fields));
    }
    return completedFuture(ref.getValues(fields));
  }

  public static CompletableFuture<Map<Field, Value>> getValues(ReferenceType type, List<Field> fields) {
    if (type instanceof ReferenceTypeImpl referenceType && isAsyncEnabled()) {
      return reschedule(referenceType.getValuesAsync(fields));
    }
    return completedFuture(type.getValues(fields));
  }

  public static CompletableFuture<List<Value>> getValues(ArrayReference ref, int index, int length) {
    if (ref instanceof ArrayReferenceImpl reference && isAsyncEnabled()) {
      return reschedule(reference.getValuesAsync(index, length));
    }
    return completedFuture(ref.getValues(index, length));
  }

  public static CompletableFuture<List<ThreadReference>> allThreads(VirtualMachine vm) {
    if (vm instanceof VirtualMachineImpl machine && isAsyncEnabled()) {
      return reschedule(machine.allThreadsAsync());
    }
    return completedFuture(vm.allThreads());
  }

  public static CompletableFuture<Boolean> isVirtual(ThreadReference thread) {
    if (thread instanceof ThreadReferenceImpl threadReference && isAsyncEnabled()) {
      return rescheduleIfNeeded(threadReference.isVirtualAsync());
    }
    return toCompletableFuture(thread::isVirtual);
  }

  public static CompletableFuture<Integer> length(ArrayReference ref) {
    if (ref instanceof ArrayReferenceImpl reference && isAsyncEnabled()) {
      return reschedule(reference.lengthAsync());
    }
    return completedFuture(ref.length());
  }

  public static CompletableFuture<String> sourceName(ReferenceType type) {
    if (type instanceof ReferenceTypeImpl referenceType && isAsyncEnabled()) {
      return reschedule(referenceType.sourceNameAsync());
    }
    return toCompletableFuture(() -> type.sourceName());
  }

  public static CompletableFuture<List<String>> availableStrata(ReferenceType type) {
    if (type instanceof ReferenceTypeImpl referenceType && isAsyncEnabled()) {
      return reschedule(referenceType.availableStrataAsync());
    }
    return toCompletableFuture(() -> type.availableStrata());
  }

  public static CompletableFuture<List<Location>> locationsOfLine(@NotNull ReferenceType type, int lineNumber) {
    return locationsOfLine(type, type.virtualMachine().getDefaultStratum(), null, lineNumber);
  }

  /**
   * Drop-in replacement for the standard jdi version, but "parallel" inside, so a lot faster when type has lots of methods
   */
  public static List<Location> locationsOfLineSync(@NotNull ReferenceType type, int lineNumber)
    throws AbsentInformationException {
    return locationsOfLineSync(type, type.virtualMachine().getDefaultStratum(), null, lineNumber);
  }

  public static CompletableFuture<List<Location>> locationsOfLine(ReferenceType type, String stratum, String sourceName, int lineNumber) {
    if (type instanceof ReferenceTypeImpl referenceType && isAsyncEnabled()) {
      return reschedule(referenceType.locationsOfLineAsync(stratum, sourceName, lineNumber));
    }
    return toCompletableFuture(() -> type.locationsOfLine(stratum, sourceName, lineNumber));
  }

  /**
   * Drop-in replacement for the standard jdi version, but "parallel" inside, so a lot faster when type has lots of methods
   */
  public static List<Location> locationsOfLineSync(ReferenceType type, String stratum, String sourceName, int lineNumber)
    throws AbsentInformationException {
    if (type instanceof ReferenceTypeImpl referenceType && isAsyncEnabled()) {
      try {
        return referenceType.locationsOfLineAsync(stratum, sourceName, lineNumber).get();
      }
      catch (Exception e) {
        if (e.getCause() instanceof AbsentInformationException) {
          throw (AbsentInformationException)e.getCause();
        }
        LOG.warn(e);
      }
    }
    return type.locationsOfLine(stratum, sourceName, lineNumber);
  }

  public static List<Location> allLineLocationsSync(ReferenceType type) throws AbsentInformationException {
    return allLineLocationsSync(type, type.virtualMachine().getDefaultStratum(), null);
  }

  /**
   * Drop-in replacement for the standard jdi version, but "parallel" inside, so a lot faster when type has lots of methods
   */
  public static List<Location> allLineLocationsSync(ReferenceType type, String stratum, String sourceName)
    throws AbsentInformationException {
    if (type instanceof ReferenceTypeImpl referenceType && isAsyncEnabled()) {
      try {
        return referenceType.allLineLocationsAsync(stratum, sourceName).get();
      }
      catch (Exception e) {
        if (e.getCause() instanceof AbsentInformationException) {
          throw (AbsentInformationException)e.getCause();
        }
        LOG.warn(e);
      }
    }
    return type.allLineLocations(stratum, sourceName);
  }

  public static CompletableFuture<List<Location>> allLineLocations(Method method) {
    if (method instanceof MethodImpl method1 && isAsyncEnabled()) {
      return reschedule(method1.allLineLocationsAsync());
    }
    return toCompletableFuture(() -> method.allLineLocations());
  }

  public static CompletableFuture<Boolean> instanceOf(@Nullable Type subType, @NotNull String superType) {
    return instanceOf(subType, superType, true);
  }

  private static CompletableFuture<Boolean> instanceOf(@Nullable Type subType, @NotNull String superType, boolean reschedule) {
    if (!isAsyncEnabled()) {
      return completedFuture(DebuggerUtils.instanceOf(subType, superType));
    }

    if (subType == null || subType instanceof VoidType) {
      return completedFuture(false);
    }

    if (subType instanceof PrimitiveType) {
      return completedFuture(superType.equals(subType.name()));
    }

    if (CommonClassNames.JAVA_LANG_OBJECT.equals(superType)) {
      return completedFuture(true);
    }

    CompletableFuture<Boolean> res = new CompletableFuture<>();
    instanceOfObject(subType, superType, res).thenRun(() -> res.complete(false));
    if (!reschedule) {
      return res;
    }
    return reschedule(res);
  }

  private static CompletableFuture<Void> instanceOfObject(@Nullable Type subType,
                                                          @NotNull String superType,
                                                          CompletableFuture<Boolean> res) {
    if (subType == null || res.isDone()) {
      return completedFuture(null);
    }

    if (typeEquals(subType, superType)) {
      res.complete(true);
      return completedFuture(null); // early return
    }

    if (subType instanceof ClassType classType) {
      return allOf(
        superclass(classType).thenCompose(s -> instanceOfObject(s, superType, res)),
        interfaces(classType).thenCompose(
          interfaces -> allOf(interfaces.stream().map(i -> instanceOfObject(i, superType, res)).toArray(CompletableFuture[]::new))));
    }

    if (subType instanceof InterfaceType interfaceType) {
      return allOf(
        superinterfaces(interfaceType).thenCompose(
          interfaces -> allOf(interfaces.stream().map(i -> instanceOfObject(i, superType, res)).toArray(CompletableFuture[]::new))));
    }

    if (subType instanceof ArrayType type && superType.endsWith("[]")) {
      try {
        String superTypeItem = superType.substring(0, superType.length() - 2);
        Type subTypeItem = type.componentType();
        return instanceOf(subTypeItem, superTypeItem, false).thenAccept(r -> {
          if (r) res.complete(true);
        });
      }
      catch (ClassNotLoadedException e) {
        //LOG.info(e);
      }
    }

    return completedFuture(null);
  }

  public static CompletableFuture<Void> deleteEventRequest(EventRequestManager eventRequestManager, EventRequest request) {
    if (isAsyncEnabled() && eventRequestManager instanceof EventRequestManagerImpl manager) {
      return manager.deleteEventRequestAsync(request);
    }
    else {
      try {
        eventRequestManager.deleteEventRequest(request);
      }
      catch (ArrayIndexOutOfBoundsException e) {
        LOG.error("Exception in EventRequestManager.deleteEventRequest", e, ThreadDumper.dumpThreadsToString());
      }
    }
    return completedFuture(null);
  }

  // Copied from DebuggerUtils
  private static boolean typeEquals(@NotNull Type type, @NotNull String typeName) {
    int genericPos = typeName.indexOf('<');
    if (genericPos > -1) {
      typeName = typeName.substring(0, genericPos);
    }
    return type.name().replace('$', '.').equals(typeName.replace('$', '.'));
  }

  public static CompletableFuture<Type> findAnyBaseType(@NotNull Type subType,
                                                        Function<? super Type, ? extends CompletableFuture<Boolean>> checker) {
    CompletableFuture<Type> res = new CompletableFuture<>();
    findAnyBaseType(subType, checker, res).thenRun(() -> res.complete(null));
    return reschedule(res);
  }

  private static CompletableFuture<Void> findAnyBaseType(@Nullable Type type,
                                                         Function<? super Type, ? extends CompletableFuture<Boolean>> checker,
                                                         CompletableFuture<Type> res) {
    if (type == null || res.isDone()) {
      return completedFuture(null);
    }

    // check self
    CompletableFuture<Void> self = checker.apply(type).thenAccept(r -> {
      if (r) {
        res.complete(type);
      }
    });

    // check base types
    if (type instanceof ClassType classType) {
      return allOf(
        self,
        superclass(classType).thenCompose(s -> findAnyBaseType(s, checker, res)),
        interfaces(classType).thenCompose(
          interfaces -> allOf(interfaces.stream().map(i -> findAnyBaseType(i, checker, res)).toArray(CompletableFuture[]::new))));
    }

    if (type instanceof InterfaceType interfaceType) {
      return allOf(
        self,
        superinterfaces(interfaceType).thenCompose(
          interfaces -> allOf(interfaces.stream().map(i -> findAnyBaseType(i, checker, res)).toArray(CompletableFuture[]::new))));
    }

    return self;
  }

  public static CompletableFuture<Method> method(Location location) {
    if (location instanceof LocationImpl location1 && isAsyncEnabled()) {
      return reschedule(DebuggerUtilsEx.getMethodAsync(location1));
    }
    return toCompletableFuture(() -> DebuggerUtilsEx.getMethod(location));
  }

  public static CompletableFuture<Boolean> isObsolete(Method method) {
    if (method instanceof MethodImpl method1 && isAsyncEnabled()) {
      return reschedule(method1.isObsoleteAsync());
    }
    return toCompletableFuture(() -> method.isObsolete());
  }

  public static CompletableFuture<StackFrame> frame(ThreadReference thread, int index) {
    if (thread instanceof ThreadReferenceImpl reference && isAsyncEnabled()) {
      return reschedule(reference.frameAsync(index));
    }
    return toCompletableFuture(() -> thread.frame(index));
  }

  public static CompletableFuture<List<StackFrame>> frames(ThreadReference thread, int start, int length) {
    if (thread instanceof ThreadReferenceImpl reference && isAsyncEnabled()) {
      return reschedule(reference.framesAsync(start, length));
    }
    return toCompletableFuture(() -> thread.frames(start, length));
  }

  public static CompletableFuture<Integer> frameCount(ThreadReference thread) {
    if (thread instanceof ThreadReferenceImpl reference && isAsyncEnabled()) {
      return reschedule(reference.frameCountAsync());
    }
    return toCompletableFuture(() -> thread.frameCount());
  }

  public static CompletableFuture<String> nameAsync(ThreadReference thread) {
    if (thread instanceof ThreadReferenceImpl threadReferenceImpl && isAsyncEnabled()) {
      return reschedule(threadReferenceImpl.nameAsync());
    }
    return toCompletableFuture(() -> thread.name());
  }

  // Reader thread
  public static CompletableFuture<List<Method>> methods(ReferenceType type) {
    if (type instanceof ReferenceTypeImpl referenceType && isAsyncEnabled()) {
      return referenceType.methodsAsync();
    }
    return completedFuture(type.methods());
  }

  public static CompletableFuture<List<InterfaceType>> superinterfaces(InterfaceType iface) {
    if (iface instanceof InterfaceTypeImpl type && isAsyncEnabled()) {
      return type.superinterfacesAsync();
    }
    return completedFuture(iface.superinterfaces());
  }

  public static CompletableFuture<ClassType> superclass(ClassType cls) {
    if (cls instanceof ClassTypeImpl type && isAsyncEnabled()) {
      return type.superclassAsync();
    }
    return completedFuture(cls.superclass());
  }

  public static CompletableFuture<List<InterfaceType>> interfaces(ClassType cls) {
    if (cls instanceof ClassTypeImpl type && isAsyncEnabled()) {
      return type.interfacesAsync();
    }
    return completedFuture(cls.interfaces());
  }

  public static CompletableFuture<Stream<? extends ReferenceType>> supertypes(ReferenceType type) {
    if (!isAsyncEnabled()) {
      return toCompletableFuture(() -> DebuggerUtilsImpl.supertypes(type));
    }
    if (type instanceof InterfaceType interfaceType) {
      return superinterfaces(interfaceType).thenApply(Collection::stream);
    }
    else if (type instanceof ClassType classType) {
      return superclass(classType).thenCombine(interfaces(classType), (superclass, interfaces) ->
        StreamEx.<ReferenceType>ofNullable(superclass).prepend(interfaces));
    }
    return completedFuture(StreamEx.empty());
  }

  public static CompletableFuture<byte[]> bytecodes(Method method) {
    if (method instanceof MethodImpl method1 && isAsyncEnabled()) {
      return method1.bytecodesAsync();
    }
    return toCompletableFuture(() -> method.bytecodes());
  }

  public static CompletableFuture<byte[]> constantPool(ReferenceType type) {
    if (type instanceof ReferenceTypeImpl referenceType && isAsyncEnabled()) {
      return referenceType.constantPoolAsync();
    }
    return toCompletableFuture(() -> type.constantPool());
  }

  public static CompletableFuture<Void> setEnabled(EventRequest request, boolean value) {
    EventRequestManager eventRequestManager = request.virtualMachine().eventRequestManager();
    if (eventRequestManager instanceof EventRequestManagerImpl manager && isAsyncEnabled()) {
      return manager.setEnabledAsync(request, value);
    }
    return toCompletableFuture(() -> request.setEnabled(value));
  }

  public static CompletableFuture<Void> suspend(VirtualMachine vm) {
    if (vm instanceof VirtualMachineImpl machine && isAsyncEnabled()) {
      return reschedule(machine.suspendAsync());
    }
    return toCompletableFuture(() -> vm.suspend());
  }

  public static CompletableFuture<Void> resume(VirtualMachine vm) {
    if (vm instanceof VirtualMachineImpl machine && isAsyncEnabled()) {
      return machine.resumeAsync();
    }
    return toCompletableFuture(() -> vm.resume());
  }

  public static CompletableFuture<Void> resume(ThreadReference thread) {
    LOG.assertTrue(thread.suspendCount() > 0, "Suspend count must be greater zero before resume, " + thread);
    if (thread instanceof ThreadReferenceImpl reference && isAsyncEnabled()) {
      return reference.resumeAsync();
    }
    return toCompletableFuture(() -> thread.resume());
  }

  public static CompletableFuture<Void> resume(EventSet eventSet) {
    if (eventSet instanceof EventSetImpl events && isAsyncEnabled()) {
      return events.resumeAsync();
    }
    return toCompletableFuture(() -> eventSet.resume());
  }

  public static CompletableFuture<List<ReferenceType>> allCLasses(VirtualMachine virtualMachine) {
    if (virtualMachine instanceof VirtualMachineImpl machine && isAsyncEnabled()) {
      return machine.allClassesAsync();
    }
    return toCompletableFuture(() -> virtualMachine.allClasses());
  }

  public static CompletableFuture<Void> disableCollection(Value value) {
    if (value instanceof ObjectReference objectReference) {
      if (value instanceof ObjectReferenceImpl objectReferenceImpl && isAsyncEnabled()) {
        return objectReferenceImpl.disableCollectionAsync();
      }
      return toCompletableFuture(() -> objectReference.disableCollection());
    }
    return completedFuture(null);
  }

  static CompletableFuture<Boolean> isCollectedJdiFuture(ObjectReference reference) {
    if (reference instanceof ObjectReferenceImpl objectReferenceImpl && isAsyncEnabled()) {
      return objectReferenceImpl.isCollectedAsync();
    }
    return toCompletableFuture(() -> reference.isCollected());
  }

  private static <T> CompletableFuture<T> rescheduleIfNeeded(CompletableFuture<T> future) {
    if (future.isDone()) return future;
    return reschedule(future);
  }

  /**
   * Schedule future completion in a separate command with the same priority and suspend context (if available)
   * as in the command being processed at the moment
   */
  public static <T> CompletableFuture<T> reschedule(CompletableFuture<T> future) {
    DebuggerManagerThreadImpl thread = DebuggerManagerThreadImpl.getCurrentThread();
    LOG.assertTrue(thread != null);
    DebuggerCommandImpl event = DebuggerManagerThreadImpl.getCurrentCommand();
    LOG.assertTrue(event != null);
    PrioritizedTask.Priority priority = event.getPriority();
    SuspendContextImpl suspendContext =
      event instanceof SuspendContextCommandImpl command ? command.getSuspendContext() : null;

    CompletableFuture<T> res = new DebuggerCompletableFuture<>();
    future.whenComplete((r, ex) -> {
      if (DebuggerManagerThreadImpl.isManagerThread()) {
        completeFuture(r, ex, res);
      }
      else if (suspendContext != null) {
        thread.schedule(new SuspendContextCommandImpl(suspendContext) {
          @Override
          public Priority getPriority() {
            return priority;
          }

          @Override
          public void contextAction(@NotNull SuspendContextImpl suspendContext) {
            completeFuture(r, ex, res);
          }

          @Override
          protected void commandCancelled() {
            res.cancel(false);
          }
        });
      }
      else {
        thread.schedule(new DebuggerCommandImpl(priority) {
          @Override
          protected void action() {
            completeFuture(r, ex, res);
          }

          @Override
          protected void commandCancelled() {
            res.cancel(false);
          }
        });
      }
    });
    return res;
  }

  public static Throwable unwrap(@Nullable Throwable throwable) {
    while (throwable instanceof CompletionException || throwable instanceof ExecutionException) {
      Throwable cause = throwable.getCause();
      if (cause == throwable) break;
      throwable = cause;
    }
    return throwable;
  }

  public static <T> T logError(@NotNull Throwable throwable) {
    Throwable e = unwrap(throwable);
    if (!(e instanceof CancellationException)) {
      DebuggerUtilsImpl.logError(e.getMessage(), e, true); // wrap to keep the exact catch position
    }
    return null;
  }

  public static <T, E extends Exception> CompletableFuture<T> toCompletableFuture(ThrowableComputable<? extends T, E> provider) {
    try {
      return completedFuture(provider.compute());
    }
    catch (Exception e) {
      return CompletableFuture.failedFuture(e);
    }
  }

  public static <E extends Exception> CompletableFuture<Void> toCompletableFuture(ThrowableRunnable<E> provider) {
    try {
      provider.run();
      return completedFuture(null);
    }
    catch (Exception e) {
      return CompletableFuture.failedFuture(e);
    }
  }

  public static <T> void completeFuture(T res, Throwable ex, CompletableFuture<T> future) {
    if (ex != null) {
      future.completeExceptionally(ex);
    }
    else {
      future.complete(res);
    }
  }
}
