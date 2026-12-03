// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.extensions.impl;

import com.intellij.diagnostic.ActivityCategory;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.components.ComponentManager;
import com.intellij.openapi.diagnostic.DefaultLogger;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.extensions.DefaultPluginDescriptor;
import com.intellij.openapi.extensions.ExtensionNotApplicableException;
import com.intellij.openapi.extensions.ExtensionPoint;
import com.intellij.openapi.extensions.ExtensionPointAdapter;
import com.intellij.openapi.extensions.ExtensionPointListener;
import com.intellij.openapi.extensions.ExtensionPointUtil;
import com.intellij.openapi.extensions.ExtensionsArea;
import com.intellij.openapi.extensions.LoadingOrder;
import com.intellij.openapi.extensions.PluginDescriptor;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.util.Condition;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.testFramework.LoggedErrorProcessor;
import com.intellij.testFramework.TestLoggerFactory;
import com.intellij.testFramework.TestLoggerKt;
import com.intellij.util.KeyedLazyInstance;
import com.intellij.util.messages.MessageBus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.InvocationInterceptor;
import org.junit.jupiter.api.extension.ReflectiveInvocationContext;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

public class ExtensionPointImplTest {
  private Disposable disposable = Disposer.newDisposable();

  @AfterEach
  public void tearDown() {
    if (disposable != null) {
      Disposer.dispose(disposable);
    }
  }

  static {
    Logger.setFactory(TestLoggerFactory.class);
  }
  @RegisterExtension
  static final InvocationInterceptor checkNoControlFlowExceptionsAreLogged = new InvocationInterceptor() {
    @Override
    public void interceptTestMethod(@NotNull Invocation<Void> invocation,
                                    @NotNull ReflectiveInvocationContext<Method> invocationContext,
                                    @NotNull ExtensionContext extensionContext) throws Throwable {
      checkNoControlFlowExceptionsAreLogged(invocation);
    }

    @Override
    public void interceptAfterEachMethod(@NotNull Invocation<Void> invocation,
                                         @NotNull ReflectiveInvocationContext<Method> invocationContext,
                                         @NotNull ExtensionContext extensionContext) throws Throwable {
      checkNoControlFlowExceptionsAreLogged(invocation);
    }

    private void checkNoControlFlowExceptionsAreLogged(@NotNull Invocation<Void> invocation) throws Throwable {
      LoggedErrorProcessor.executeWith(new LoggedErrorProcessor() {
        @Override
        public boolean processWarn(@NotNull String category, @NotNull String message, @Nullable Throwable t) {
          assertThat(message).doesNotContain("Control-flow exceptions (e.g. this");

          return !message.contains("Cancellation while notifying");
        }
      }, () -> invocation.proceed());
    }
  };

  @Test
  public void testCreate() {
    ExtensionPointImpl<@NotNull Integer> extensionPoint = buildExtensionPoint(Integer.class);
    assertThat(extensionPoint.name).isEqualTo("ext.point.one");
    assertThat(extensionPoint.className).isEqualTo(Integer.class.getName());
  }

  @Test
  public void testUnregisterObject() {
    ExtensionPoint<@NotNull Integer> extensionPoint = buildExtensionPoint(Integer.class);
    extensionPoint.registerExtension(123, disposable);
    assertThat(extensionPoint.getExtensionList()).hasSize(1);

    Disposer.dispose(disposable);
    disposable = null;

    assertThat(extensionPoint.getExtensionList()).isEmpty();
  }

  @Test
  public void testRegisterObject() {
    ExtensionPoint<@NotNull Integer> extensionPoint = buildExtensionPoint(Integer.class);
    extensionPoint.registerExtension(123, disposable);
    Object[] extensions = extensionPoint.getExtensions();
    assertThat(extensions).describedAs("One extension").hasSize(1);
    assertThat(extensions).isInstanceOf(Integer[].class);
    assertThat(extensions[0]).isEqualTo(123);
  }

  @Test
  public void testRegistrationOrder() {
    ExtensionPoint<@NotNull Integer> extensionPoint = buildExtensionPoint(Integer.class);
    extensionPoint.registerExtension(123, disposable);
    extensionPoint.registerExtension(321, LoadingOrder.FIRST, disposable);
    Object[] extensions = extensionPoint.getExtensions();
    assertThat(extensions).hasSize(2);
    assertThat(extensions[0]).isEqualTo(321);
  }

  @Test
  public void testListener() {
    ExtensionPoint<@NotNull Integer> extensionPoint = buildExtensionPoint(Integer.class);
    final boolean[] added = new boolean[1];
    final boolean[] removed = new boolean[1];
    extensionPoint.addExtensionPointListener(new ExtensionPointListener<Integer>() {
      @Override
      public void extensionAdded(@NotNull Integer extension, final @NotNull PluginDescriptor pluginDescriptor) {
        added[0] = true;
      }

      @Override
      public void extensionRemoved(@NotNull Integer extension, final @NotNull PluginDescriptor pluginDescriptor) {
        removed[0] = true;
      }
    }, true, null);
    assertThat(added[0]).isFalse();
    assertThat(removed[0]).isFalse();
    extensionPoint.registerExtension(123, disposable);
    assertThat(added[0]).isTrue();
    assertThat(removed[0]).isFalse();
    added[0] = false;

    Disposer.dispose(disposable);
    disposable = null;

    assertThat(added[0]).isFalse();
    assertThat(removed[0]).isTrue();
  }

  @Test
  public void testLateListener() {
    ExtensionPoint<@NotNull Integer> extensionPoint = buildExtensionPoint(Integer.class);
    final boolean[] added = new boolean[1];
    extensionPoint.registerExtension(123, disposable);
    //noinspection ConstantConditions
    assertThat(added[0]).isFalse();
    extensionPoint.addExtensionPointListener(new ExtensionPointListener<Integer>() {
      @Override
      public void extensionAdded(@NotNull Integer extension, @NotNull PluginDescriptor pluginDescriptor) {
        added[0] = true;
      }
    }, true, null);
    assertThat(added[0]).isTrue();
  }

  @Test
  @SuppressWarnings("unchecked")
  public void testIncompatibleExtension() {
    @SuppressWarnings("rawtypes")
    ExtensionPoint extensionPoint = buildExtensionPoint(Integer.class);

    try {
      extensionPoint.registerExtension((double)0, disposable);
      fail("must throw");
    }
    catch (RuntimeException ignored) {
    }

    assertThat(extensionPoint.getExtensionList()).isEmpty();

    extensionPoint.registerExtension(0, disposable);
    assertThat(extensionPoint.getExtensionList()).hasSize(1);
  }

  @Test
  public void testIncompatibleAdapter() throws Exception {
    DefaultLogger.disableStderrDumping(disposable);
    TestLoggerKt.rethrowLoggedErrorsIn(() -> {
      ExtensionPointImpl<@NotNull Integer> extensionPoint = buildExtensionPoint(Integer.class);
      extensionPoint.addExtensionAdapter(newStringAdapter());
      assertThatThrownBy(() -> {
        extensionPoint.getExtensionList();
      }).hasMessageContaining("Extension java.lang.String does not implement class java.lang.Integer");
    });
  }

  @Test
  public void testCompatibleAdapter() {
    ExtensionPointImpl<@NotNull Integer> extensionPoint = buildExtensionPoint(Integer.class);
    extensionPoint.registerExtension(0, disposable);
    assertThat(extensionPoint.getExtensions()).hasSize(1);
  }

  @Test
  public void cancelledRegistration() {
    doTestInterruptedAdapterProcessing(() -> {
      throw new ProcessCanceledException();
    }, (extensionPoint, adapter) -> {
      assertThatThrownBy(extensionPoint::getExtensionList).isInstanceOf(ProcessCanceledException.class);

      adapter.setFire(null);
      List<String> extensions = extensionPoint.getExtensionList();
      assertThat(extensionPoint.getExtensionList()).hasSize(3);

      assertThat(extensions.get(0)).isEqualTo("second");
      assertThat(extensions.get(1)).isIn("", "first");
      assertThat(extensions.get(2)).isIn("", "first");
      assertThat(extensions.get(2)).isNotEqualTo(extensions.get(1));
    });
  }

  @Test
  public void notApplicableRegistration() {
    doTestInterruptedAdapterProcessing(() -> {
      throw ExtensionNotApplicableException.create();
    }, (extensionPoint, adapter) -> {
      assertThat(extensionPoint.getExtensionList()).hasSize(2);
      adapter.setFire(null);
      // even if now extension is applicable, adapters is not reprocessed and result is the same
      assertThat(extensionPoint.getExtensionList()).hasSize(2);
    });
  }

  @Test
  public void iteratorAndNotApplicableRegistration() {
    ExtensionPointImpl<@NotNull String> extensionPoint = buildExtensionPoint(String.class);

    extensionPoint.registerExtension("first", disposable);

    MyShootingComponentAdapter adapter = newStringAdapter();
    extensionPoint.addExtensionAdapter(adapter);
    adapter.setFire(() -> {
      throw ExtensionNotApplicableException.create();
    });

    extensionPoint.registerExtension("third", disposable);

    Iterator<String> iterator = extensionPoint.asSequence().iterator();
    assertThat(iterator.hasNext()).isTrue();
    assertThat(iterator.next()).isEqualTo("first");
    assertThat(iterator.hasNext()).isTrue();
    assertThat(iterator.next()).isEqualTo("third");
    assertThat(iterator.hasNext()).isFalse();
  }

  private void doTestInterruptedAdapterProcessing(@NotNull Runnable firework,
                                                  @NotNull BiConsumer<ExtensionPointImpl<@NotNull String>, MyShootingComponentAdapter> test) {
    ExtensionPointImpl<@NotNull String> extensionPoint = buildExtensionPoint(String.class);
    MyShootingComponentAdapter adapter = newStringAdapter();

    extensionPoint.registerExtension("first", disposable);
    assertThat(extensionPoint.getExtensionList()).hasSize(1);

    // registers a wrapping adapter
    extensionPoint.registerExtension("second", LoadingOrder.FIRST, disposable);
    extensionPoint.addExtensionAdapter(adapter);
    adapter.setFire(firework);

    test.accept(extensionPoint, adapter);
  }

  @Test
  public void testListenerNotifications() {
    ExtensionPoint<@NotNull String> extensionPoint = buildExtensionPoint(String.class);

    final List<String> extensions = new ArrayList<>();
    extensionPoint.addExtensionPointListener(new ExtensionPointListener<String>() {
      @Override
      public void extensionAdded(@NotNull String extension, @NotNull PluginDescriptor pluginDescriptor) {
        extensions.add(extension);
      }
    }, true, null);

    extensionPoint.registerExtension("first", disposable);
    assertThat(extensions).contains("first");

    extensionPoint.registerExtension("second", LoadingOrder.FIRST, disposable);

    MyShootingComponentAdapter adapter = newStringAdapter();
    ((ExtensionPointImpl<?>)extensionPoint).addExtensionAdapter(adapter);
    adapter.setFire(() -> {
      throw new ProcessCanceledException();
    });
    assertThatThrownBy(extensionPoint::getExtensionList).isInstanceOf(ProcessCanceledException.class);
    assertThat(extensions).contains("first", "second");

    adapter.setFire(null);
    extensionPoint.getExtensionList();
    assertThat(extensions).contains("first", "second", "");
  }
  @Test
  public void testThrowingListenersMustNotCrashEverythingElse() {
    ExtensionPoint<@NotNull String> extensionPoint = buildExtensionPoint(String.class);
    
    extensionPoint.addExtensionPointListener(new ExtensionPointAdapter<>() {
      @Override
      public void extensionListChanged() {
        throw new ProcessCanceledException();
      }
    }, true, null);

    extensionPoint.registerExtension("first", disposable);
  }

  @Test
  public void testClearCacheOnUnregisterExtensions() {
    ExtensionPoint<@NotNull String> extensionPoint = buildExtensionPoint(String.class);

    List<Integer> sizeList = new ArrayList<>();
    extensionPoint.addExtensionPointListener(new ExtensionPointListener<String>() {
      @Override
      public void extensionRemoved(@NotNull String extension, @NotNull PluginDescriptor pluginDescriptor) {
        sizeList.add(extensionPoint.getExtensionList().size());
      }
    }, true, null);

    //noinspection deprecation
    extensionPoint.registerExtension("first");
    assertThat(extensionPoint.getExtensionList().size()).isEqualTo(1);
    extensionPoint.unregisterExtensions((adapterName, adapter) -> false, false);
    assertThat(sizeList).contains(0);
  }

  @Test
  public void clientsCannotModifyCachedExtensions() {
    ExtensionPointImpl<@NotNull Integer> extensionPoint = buildExtensionPoint(Integer.class);
    extensionPoint.registerExtension(4, disposable);
    extensionPoint.registerExtension(2, disposable);

    Integer[] extensions = extensionPoint.getExtensions();
    assertThat(extensions).containsExactly(4, 2);
    Arrays.sort(extensions);
    assertThat(extensions).containsExactly(2, 4);

    assertThat(extensionPoint.getExtensionList()).containsExactly(4, 2);

    Function<Integer, String> f = it -> "foo";
    assertThat(ExtensionProcessingHelper.INSTANCE.getByGroupingKey(extensionPoint, f.getClass(), "foo", f)).isEqualTo(
      extensionPoint.getExtensionList());
    assertThat(ExtensionProcessingHelper.INSTANCE.getByKey(extensionPoint, 2, ExtensionPointImplTest.class, Function.identity(),
                                                           Function.identity())).isEqualTo(2);
    Function<Integer, Integer> f2 = (Integer it) -> it * 2;
    assertThat(ExtensionProcessingHelper.INSTANCE.getByKey(extensionPoint, 2, f2.getClass(), Function.identity(), f2)).isEqualTo(4);

    Function<Integer, Integer> filteringKeyMapper = it -> it < 3 ? it : null;
    assertThat(ExtensionProcessingHelper.INSTANCE.getByKey(extensionPoint, 2, filteringKeyMapper.getClass(), filteringKeyMapper,
                                                           Function.identity())).isEqualTo(2);
    assertThat(ExtensionProcessingHelper.INSTANCE.getByKey(extensionPoint, 4, filteringKeyMapper.getClass(), filteringKeyMapper,
                                                           Function.identity())).isNull();
    Function<@NotNull Integer, @Nullable Integer> f3 = (Integer it) -> (Integer)null;
    assertThat(ExtensionProcessingHelper.INSTANCE.getByKey(extensionPoint, 4, f3.getClass(), Function.identity(), f3)).isNull();
  }

  @Test
  public void keyedExtensionDisposable() {
    BeanExtensionPoint<KeyedLazyInstance<Integer>> extensionPoint =
      new BeanExtensionPoint<>("foo", KeyedLazyInstance.class.getName(), new DefaultPluginDescriptor("test"), new MyComponentManager(),
                               true);
    KeyedLazyInstance<Integer> extension = new KeyedLazyInstance<Integer>() {
      @Override
      public @NotNull String getKey() {
        return "one";
      }

      @Override
      public @NotNull Integer getInstance() {
        return 1;
      }
    };
    extensionPoint.registerExtension(extension);
    Disposable disposable = ExtensionPointUtil.createKeyedExtensionDisposable(extension.getInstance(), extensionPoint);
    extensionPoint.unregisterExtension(extension);
    assertThat(Disposer.isDisposed(disposable)).isTrue();
    Disposer.dispose(extensionPoint.componentManager);
  }

  private static @NotNull <T> ExtensionPointImpl<@NotNull T> buildExtensionPoint(@NotNull Class<T> aClass) {
    return new InterfaceExtensionPoint<>("ext.point.one", aClass.getName(), new DefaultPluginDescriptor("test"), new MyComponentManager(),
                                         aClass, false, false);
  }

  private static MyShootingComponentAdapter newStringAdapter() {
    return new MyShootingComponentAdapter(String.class.getName());
  }

  private static final class MyShootingComponentAdapter extends XmlExtensionAdapter {
    private Runnable myFire;

    MyShootingComponentAdapter(@NotNull String implementationClass) {
      super(implementationClass, new DefaultPluginDescriptor("test"), null, LoadingOrder.ANY, null,
            InterfaceExtensionImplementationClassResolver.INSTANCE);
    }

    public synchronized void setFire(@Nullable Runnable fire) {
      myFire = fire;
    }

    @Override
    public synchronized @Nullable <T> T createInstance(@NotNull ComponentManager componentManager) {
      if (myFire != null) {
        try {
          myFire.run();
        }
        catch (ExtensionNotApplicableException e) {
          return null;
        }
      }
      return super.createInstance(componentManager);
    }
  }

  public static final class MyComponentManager implements ComponentManager {
    @Override
    public <T> T instantiateClass(@NotNull Class<T> aClass, @NotNull PluginId pluginId) {
      try {
        Constructor<T> constructor = aClass.getDeclaredConstructor();
        constructor.setAccessible(true);
        return constructor.newInstance();
      }
      catch (Exception e) {
        throw new RuntimeException(e);
      }
    }

    @Override
    public <T> T getComponent(@NotNull Class<T> interfaceClass) {
      return null;
    }

    @Override
    public boolean hasComponent(@NotNull Class<?> interfaceClass) {
      throw new UnsupportedOperationException();
    }

    @Override
    public boolean isInjectionForExtensionSupported() {
      return false;
    }

    @Override
    public @NotNull MessageBus getMessageBus() {
      throw new UnsupportedOperationException();
    }

    @Override
    public boolean isDisposed() {
      return false;
    }

    @Override
    public @NotNull Condition<?> getDisposed() {
      throw new UnsupportedOperationException();
    }

    @Override
    public <T> T getService(@NotNull Class<T> serviceClass) {
      throw new UnsupportedOperationException();
    }

    @Override
    public @NotNull ExtensionsArea getExtensionArea() {
      throw new UnsupportedOperationException();
    }

    @Override
    public <T> T instantiateClassWithConstructorInjection(@NotNull Class<T> aClass,
                                                          @NotNull Object key,
                                                          @NotNull PluginId pluginId) {
      throw new UnsupportedOperationException();
    }

    @Override
    public <T> @NotNull Class<T> loadClass(@NotNull String className, @NotNull PluginDescriptor pluginDescriptor)
      throws ClassNotFoundException {
      //noinspection unchecked
      return (Class<T>)Class.forName(className);
    }

    @Override
    public <T> @NotNull T instantiateClass(@NotNull String className, @NotNull PluginDescriptor pluginDescriptor) {
      throw new UnsupportedOperationException();
    }

    @Override
    public @NotNull ActivityCategory getActivityCategory(boolean isExtension) {
      return ActivityCategory.APP_EXTENSION;
    }

    @Override
    public void dispose() {
    }

    @Override
    public @Nullable <T> T getUserData(@NotNull Key<T> key) {
      return null;
    }

    @Override
    public <T> void putUserData(@NotNull Key<T> key, @Nullable T value) {
    }

    @Override
    public @NotNull RuntimeException createError(@NotNull @NonNls String message, @NotNull PluginId pluginId) {
      return new RuntimeException(message);
    }

    @Override
    public @NotNull RuntimeException createError(@NotNull @NonNls String message,
                                                 @Nullable Throwable error,
                                                 @NotNull PluginId pluginId,
                                                 @Nullable Map<String, String> attachments) {
      return new RuntimeException(message);
    }

    @Override
    public @NotNull RuntimeException createError(@NotNull Throwable error, @NotNull PluginId pluginId) {
      return new RuntimeException(error);
    }
  }
}
