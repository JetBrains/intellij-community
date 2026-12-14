// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.debugger.engine;

import com.intellij.debugger.JavaDebuggerBundle;
import com.intellij.debugger.SourcePosition;
import com.intellij.debugger.impl.DebuggerUtilsEx;
import com.intellij.debugger.impl.DebuggerUtilsImpl;
import com.intellij.debugger.jdi.StackFrameProxyImpl;
import com.intellij.debugger.jdi.VirtualMachineProxyImpl;
import com.intellij.debugger.memory.utils.StackFrameItem;
import com.intellij.debugger.settings.DebuggerSettings;
import com.intellij.execution.configurations.JavaParameters;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.ui.ColoredTextContainer;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.xdebugger.frame.XCompositeNode;
import com.intellij.xdebugger.frame.XStackFrame;
import com.intellij.xdebugger.frame.XValueChildrenList;
import com.intellij.xdebugger.impl.XDebugSessionImpl;
import com.intellij.xdebugger.impl.frame.XStackFrameWithSeparatorAbove;
import com.sun.jdi.Location;
import com.sun.jdi.VirtualMachine;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class AsyncStacksUtils {
  private static final Key<Boolean> ASYNC_STACKS_ENABLED = Key.create("ASYNC_STACKS_ENABLED");

  @ApiStatus.Internal
  public static Boolean isAsyncStacksEnabled(XDebugSessionImpl session) {
    return ASYNC_STACKS_ENABLED.get(session.getSessionData(), true);
  }

  @ApiStatus.Internal
  public static void setAsyncStacksEnabled(XDebugSessionImpl session, Boolean state) {
    ASYNC_STACKS_ENABLED.set(session.getSessionData(), state);
  }

  public static boolean isAgentEnabled() {
    return getEnabledAgent() != null;
  }

  private static @Nullable DebuggerAgentProvider getEnabledAgent() {
    var provider = DebuggerAgentProvider.getInstance();
    return provider != null && DebuggerSettings.getInstance().INSTRUMENTING_AGENT ? provider : null;
  }

  public static boolean isAgentAvailable() {
    return DebuggerAgentProvider.getInstance() != null;
  }

  public static boolean isSuspendHelperEnabled() {
    return isAgentEnabled() && Registry.is("debugger.run.suspend.helper");
  }

  /**
   * Returns async stack trace captured by the debugger-agent for the thread corresponding to the given frame or null.
   *
   * If `debugger.async.stack.trace.for.all.threads` is true, returns captured async stack trace for any thread;
   * otherwise only returns captured async stack trace for the current thread and null for other threads.
   */
  public static @Nullable List<@Nullable StackFrameItem> getAgentRelatedStack(@NotNull StackFrameProxyImpl frame, @NotNull SuspendContextImpl suspendContext) {
    var provider = getEnabledAgent();
    return provider == null ? null : provider.getRelatedStack(frame, suspendContext);
  }

  /**
   * Parses stack trace captured by the debugger-agent. Result list can contain null elements corresponding to separator frames.
   */
  @ApiStatus.Internal
  public static @Nullable List<@Nullable StackFrameItem> parseAgentAsyncStackTrace(String value, VirtualMachineProxyImpl vm) {
    try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(value.getBytes(StandardCharsets.ISO_8859_1)))) {
      return parseAgentAsyncStackTrace(dis, vm);
    }
    catch (IOException e) {
      DebuggerUtilsImpl.logError(e);
      return null;
    }
  }

  /**
   * Parses stack trace captured by the debugger-agent. Result list can contain null elements corresponding to separator frames.
   */
  @ApiStatus.Internal
  public static @Nullable List<@Nullable StackFrameItem> parseAgentAsyncStackTrace(DataInputStream dis, VirtualMachineProxyImpl vm) {
    try {
      List<StackFrameItem> res = new ArrayList<>();
      while (dis.available() > 0) {
        StackFrameItem item = null;
        if (dis.readBoolean()) {
          String className = dis.readUTF();
          String methodName = dis.readUTF();
          int line = dis.readInt();
          if ("< Unknown".equals(className) && "Stack > ".equals(methodName)) {
            item = new ThrottledStackFrameItem(vm.getVirtualMachine());
          }
          else {
            Location location = DebuggerUtilsEx.findOrCreateLocation(vm.getVirtualMachine(), className, methodName, line);
            item = new StackFrameItem(location, null);
          }
        }
        res.add(item);
      }
      return res;
    }
    catch (Exception e) {
      DebuggerUtilsImpl.logError(e);
      return null;
    }
  }

  public static void setupAgent(DebugProcessImpl process) {
    var provider = getEnabledAgent();
    if (provider != null) {
      provider.setupAsyncStackAgent(process);
    }
  }

  public static int getMaxStackLength() {
    return Registry.intValue("debugger.async.stacks.max.depth", 500);
  }

  public static void addDebuggerAgent(JavaParameters parameters, @Nullable Project project, boolean checkJdkVersion) {
    addDebuggerAgent(parameters, project, checkJdkVersion, null);
  }

  public static void addDebuggerAgent(JavaParameters parameters,
                                      @Nullable Project project,
                                      boolean checkJdkVersion,
                                      @Nullable Disposable disposable) {
    addDebuggerAgent(parameters, project, checkJdkVersion, disposable, false);
  }

  public static void addDebuggerAgent(JavaParameters parameters,
                                      @Nullable Project project,
                                      boolean checkJdkVersion,
                                      @Nullable Disposable disposable,
                                      boolean matchWithExecutionTarget) {
    var provider = getEnabledAgent();
    if (provider != null) {
      provider.addDebuggerAgent(parameters, project, checkJdkVersion, disposable, matchWithExecutionTarget);
    }
  }

  private static class ThrottledStackFrameItem extends StackFrameItem {
    ThrottledStackFrameItem(VirtualMachine vm) {
      super(createSyntheticLocation(vm), Collections.emptyList());
    }

    private static Location createSyntheticLocation(VirtualMachine vm) {
      return DebuggerUtilsEx.findOrCreateLocation(vm, "", "", -1);
    }

    @Override
    public XStackFrame createFrame(@NotNull DebugProcessImpl debugProcess, @Nullable SourcePosition sourcePosition) {
      return new ThrottledFrame();
    }
  }

  private static class ThrottledFrame extends XStackFrame implements XStackFrameWithSeparatorAbove {
    private boolean myWithSeparator;

    @Override
    public void customizePresentation(@NotNull ColoredTextContainer component) {
      component.setIcon(AllIcons.Empty);
      component.append(JavaDebuggerBundle.message("async.stack.throttled.frame.label"), SimpleTextAttributes.GRAY_ITALIC_ATTRIBUTES);
    }

    @Override
    public void computeChildren(@NotNull XCompositeNode node) {
      node.setMessage(JavaDebuggerBundle.message("async.stack.throttled.frame.info"), null,
                      SimpleTextAttributes.REGULAR_ATTRIBUTES, StackFrameItem.CAPTURE_SETTINGS_OPENER);
      node.addChildren(XValueChildrenList.EMPTY, true);
    }

    @Override
    public String getCaptionAboveOf() {
      return StackFrameItem.getAsyncStacktraceMessage();
    }

    @Override
    public boolean hasSeparatorAbove() {
      return myWithSeparator;
    }

    @Override
    public void setWithSeparator(boolean withSeparator) {
      myWithSeparator = withSeparator;
    }
  }
}
