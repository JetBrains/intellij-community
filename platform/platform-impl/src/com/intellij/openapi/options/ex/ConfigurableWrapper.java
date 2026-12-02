// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.options.ex;

import com.intellij.diagnostic.PluginException;
import com.intellij.ide.ui.search.SearchUtilKt;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.extensions.ExtensionPoint;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.extensions.ExtensionsArea;
import com.intellij.openapi.extensions.PluginDescriptor;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.ConfigurableEP;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.options.NonDefaultProjectConfigurable;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.openapi.options.UnnamedConfigurable;
import com.intellij.openapi.options.newEditor.ConfigurableMarkerProvider;
import com.intellij.openapi.project.Project;
import com.intellij.util.ArrayUtil;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import javax.swing.JComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

public class ConfigurableWrapper implements SearchableConfigurable, Weighted, HierarchicalConfigurable, ConfigurableMarkerProvider {
  static final Logger LOG = Logger.getInstance(ConfigurableWrapper.class);
  private static final Set<String> WARNED_DYNAMIC_CONFIGURABLE_TYPES = ConcurrentHashMap.newKeySet();

  public static @Nullable <T extends UnnamedConfigurable> T wrapConfigurable(@NotNull ConfigurableEP<T> ep) {
    return wrapConfigurable(ep, false);
  }

  public static @Nullable <T extends UnnamedConfigurable> T wrapConfigurable(@NotNull ConfigurableEP<T> ep, boolean settings) {
    if (!ep.canCreateConfigurable()) {
      return null;
    }
    if (settings || ep.displayName != null || ep.key != null || ep.parentId != null || ep.groupId != null) {
      //noinspection unchecked
      return (T)(!ep.dynamic && ep.children == null && ep.childrenEPName == null ? new ConfigurableWrapper(ep) : new CompositeWrapper(ep));
    }
    return createConfigurable(ep, LOG.isDebugEnabled());
  }

  private static @Nullable <T extends UnnamedConfigurable> T createConfigurable(@NotNull ConfigurableEP<T> ep, boolean log) {
    try {
      long time = System.currentTimeMillis();
      T configurable = ep.createConfigurable();
      if (configurable instanceof Configurable) {
        ConfigurableCardPanel.warn((Configurable)configurable, "init", time);
        if (log) {
          LOG.debug("cannot create configurable wrapper for " + configurable.getClass());
        }
      }
      return configurable;
    }
    catch (CancellationException e) {
      throw e;
    }
    catch (Throwable e) {
      LOG.error(e);
      return null;
    }
  }

  public static @Unmodifiable <T extends UnnamedConfigurable> List<T> createConfigurables(@NotNull ExtensionPointName<? extends ConfigurableEP<T>> name) {
    Collection<? extends ConfigurableEP<T>> collection = name.getExtensionList();
    if (collection.isEmpty()) {
      return Collections.emptyList();
    }

    List<T> result = new ArrayList<>(collection.size());
    for (ConfigurableEP<T> item : collection) {
      T o = wrapConfigurable(item, false);
      if (o != null) {
        result.add(o);
      }
    }
    return result.isEmpty() ? Collections.emptyList() : result;
  }

  public static boolean hasOwnContent(UnnamedConfigurable configurable) {
    SearchableConfigurable.Parent parent = cast(SearchableConfigurable.Parent.class, configurable);
    return parent != null && parent.hasOwnContent();
  }

  public static boolean isNonDefaultProject(Configurable configurable) {
    //noinspection deprecation
    return configurable instanceof NonDefaultProjectConfigurable ||
           (configurable instanceof ConfigurableWrapper && ((ConfigurableWrapper)configurable).myEp.nonDefaultProject);
  }

  @Override
  public void focusOn(@Nls @NotNull String label) {
    Configurable unwrapped = cast(Configurable.class, this);
    if (unwrapped != null && unwrapped != this) {
      unwrapped.focusOn(label);
    }
  }

  @ApiStatus.Internal
  public static <T> boolean tryToCast(@NotNull Class<T> type, @Nullable UnnamedConfigurable configurable) {
    if (cast(type, configurable) != null) {
      return true;
    }
    if (configurable instanceof ClassCastChecker checker) {
      return checker.tryToCast(type);
    }
    return false;
  }

  /**
   * A page of several projects answers a cast with its page of the selected project,
   * unless the page itself is of the type.
   */
  private static @Nullable UnnamedConfigurable unwrapFrameProject(@NotNull Class<?> type, @Nullable UnnamedConfigurable configurable) {
    if (configurable instanceof FrameProjectConfigurable frameProject && !type.isInstance(configurable)) {
      return frameProject.getSelectedDelegate();
    }
    return configurable;
  }

  public static @Nullable <T> T cast(@NotNull Class<T> type, @Nullable UnnamedConfigurable configurable) {
    configurable = unwrapFrameProject(type, configurable);
    if (configurable instanceof ConfigurableWrapper wrapper) {
      if (wrapper.myConfigurable == null) {
        Class<?> configurableType = wrapper.getExtensionPoint().getConfigurableType();
        if (configurableType != null) {
          if (!type.isAssignableFrom(configurableType)) {
            // do not create configurable that cannot be cast to the specified type
            return null;
          }
        }
      }
      configurable = wrapper.getConfigurable();
    }
    return type.isInstance(configurable) ? type.cast(configurable) : null;
  }

  /**
   * If the configurable behind a {@link ConfigurableWrapper} has not been created yet, returns {@code null}
   * instead of forcing its construction. Intended for EDT-sensitive paths such as Settings tree rendering,
   * where eager configurable construction may block the EDT (for example, on persistent state reads over
   * IJent/WSL). See IJPL-246986.
   */
  @ApiStatus.Internal
  public static @Nullable <T> T castIfCreated(@NotNull Class<T> type, @Nullable UnnamedConfigurable configurable) {
    configurable = unwrapFrameProject(type, configurable);
    if (configurable instanceof ConfigurableWrapper wrapper) {
      if (wrapper.myConfigurable == null) {
        return null;
      }
      configurable = wrapper.myConfigurable;
    }
    return type.isInstance(configurable) ? type.cast(configurable) : null;
  }

  private final ConfigurableEP<?> myEp;
  private volatile @Nullable String myDeclaredDisplayName;
  int myWeight; // see ConfigurableExtensionPointUtil.getConfigurableToReplace

  private ConfigurableWrapper(@NotNull ConfigurableEP<?> ep) {
    myEp = ep;
    myWeight = ep.groupWeight;
  }

  private @Nullable UnnamedConfigurable myConfigurable;

  public @Nullable UnnamedConfigurable getRawConfigurable() {
    return myConfigurable;
  }

  public UnnamedConfigurable getConfigurable() {
    if (myConfigurable == null) {
      myConfigurable = createConfigurable(myEp, false);
      if (myConfigurable == null) {
        String message = "Can't instantiate configurable for " + myEp;
        PluginDescriptor pluginDescriptor = myEp.getPluginDescriptor();
        if (pluginDescriptor != null) {
          LOG.error(new PluginException(message, pluginDescriptor.getPluginId()));
        }
        else {
          LOG.error(message);
        }
      }
      else if (LOG.isDebugEnabled()) {
        LOG.debug("created configurable for " + myConfigurable.getClass());
      }
    }
    return myConfigurable;
  }

  @Override
  public int getWeight() {
    return myWeight;
  }

  private @NotNull String getDeclaredDisplayName() {
    String displayName = myDeclaredDisplayName;
    if (displayName == null) {
      displayName = myEp.getDisplayName();
      myDeclaredDisplayName = displayName;
    }
    return displayName;
  }

  @Override
  public @Nullable String getDisplayNameFast() {
    return myEp.displayName == null && myEp.key == null ? null : getDeclaredDisplayName();
  }

  @Override
  public @Nls String getDisplayName() {
    if (myEp.displayName == null && myEp.key == null) {
      boolean loaded = myConfigurable != null;
      Configurable configurable = cast(Configurable.class, this);
      if (configurable != null) {
        String name = SearchUtilKt.getDisplayNameSafely(configurable);
        if (!loaded) {
          String message = "No display name specified in plugin descriptor XML file for configurable " + configurable.getClass().getName() + ";\n" +
                           "specify it using 'displayName' or 'key' attribute to avoid necessity to load the configurable class when Settings dialog is opened";
          PluginDescriptor pluginDescriptor = myEp.getPluginDescriptor();
          PluginId pluginId = pluginDescriptor != null ? pluginDescriptor.getPluginId() : null;
          LOG.error(new PluginException(message, pluginId));
        }
        return name;
      }
    }
    return getDeclaredDisplayName();
  }

  public String getProviderClass() {
    return myEp.providerClass;
  }

  public @Nullable Project getProject() {
    return myEp.getProject();
  }

  @Override
  public @Nullable String getHelpTopic() {
    UnnamedConfigurable configurable = getConfigurable();
    return configurable instanceof Configurable ? ((Configurable)configurable).getHelpTopic() : null;
  }

  @Override
  public @Nullable JComponent createComponent() {
    UnnamedConfigurable configurable = getConfigurable();
    return configurable == null ? null : configurable.createComponent();
  }

  @Override
  public boolean isModified() {
    return getConfigurable().isModified();
  }

  @Override
  public void apply() throws ConfigurationException {
    getConfigurable().apply();
  }

  @Override
  public void reset() {
    getConfigurable().reset();
  }

  @Override
  public void disposeUIResources() {
    UnnamedConfigurable configurable = myConfigurable;
    if (configurable != null) {
      configurable.disposeUIResources();
      myConfigurable = null;
    }
  }

  @Override
  public void cancel() {
    UnnamedConfigurable configurable = myConfigurable;
    if (configurable != null) {
      configurable.cancel();
    }
  }

  @Override
  public @NotNull String getId() {
    if (myEp.id != null) {
      return myEp.id;
    }
    boolean loaded = myConfigurable != null;
    SearchableConfigurable configurable = cast(SearchableConfigurable.class, this);
    if (configurable != null) {
      String id = configurable.getId();
      if (!loaded) {
        LOG.debug("XML does not provide id for " + configurable.getClass());
      }
      return id;
    }
    // order from #ConfigurableEP(PicoContainer, Project)
    return myEp.providerClass != null
           ? myEp.providerClass
           : myEp.instanceClass != null
             ? myEp.instanceClass
             : myEp.implementationClass;
  }

  public @NotNull ConfigurableEP<?> getExtensionPoint() {
    return myEp;
  }

  @Override
  public String getParentId() {
    return myEp.parentId;
  }

  @Override
  public ConfigurableWrapper addChild(Configurable configurable) {
    return new CompositeWrapper(myEp, configurable);
  }

  @Override
  public String toString() {
    return getDisplayName();
  }

  @Override
  public @Nullable Runnable enableSearch(String option) {
    final UnnamedConfigurable configurable = getConfigurable();
    return configurable instanceof SearchableConfigurable ? ((SearchableConfigurable)configurable).enableSearch(option) : null;
  }

  @Override
  public @NotNull Class<?> getOriginalClass() {
    final UnnamedConfigurable configurable = getConfigurable();
    return configurable instanceof SearchableConfigurable
           ? ((SearchableConfigurable)configurable).getOriginalClass()
           : configurable != null
             ? configurable.getClass()
             : getClass();
  }

  @ApiStatus.Experimental
  @Override
  public boolean isSearchableInActions() {
    UnnamedConfigurable configurable = myConfigurable;
    if (configurable instanceof SearchableConfigurable searchableConfigurable) {
      return searchableConfigurable.isSearchableInActions();
    }

    return myEp.searchableInActions;
  }

  private @Nls @Nullable String markerText = null;

  @Override
  public @Nls @Nullable String getMarkerText() {
    return markerText;
  }

  @Override
  public void setMarkerText(@Nls @Nullable String text) {
    markerText = text;
  }

  @ApiStatus.Internal
  public static final class CompositeWrapper extends ConfigurableWrapper implements Configurable.Composite {

    private Configurable[] myKids;
    private Comparator<Configurable> myComparator = COMPARATOR;
    private Predicate<? super Configurable> myFilter;
    private boolean isInitialized;

    private CompositeWrapper(@NotNull ConfigurableEP ep, Configurable... kids) {
      super(ep);
      myKids = kids;
    }

    @Override
    public @NotNull Configurable @NotNull [] getConfigurables() {
      if (isInitialized) {
        return myKids;
      }

      long time = System.currentTimeMillis();
      ArrayList<@NotNull Configurable> list = new ArrayList<>();
      if (super.myEp.dynamic) {
        Composite composite = cast(Composite.class, this);
        if (composite != null) {
          var configurables = SearchUtilKt.getConfigurablesSafely(composite);
          if (configurables != null) {
            Collections.addAll(list, configurables);
          }
        }
        else {
          warnDynamicNonComposite();
        }
      }
      if (super.myEp.children != null) {
        for (ConfigurableEP<?> ep : super.myEp.getChildren()) {
          if (ep.isAvailable()) {
            ContainerUtil.addIfNotNull(list, (Configurable)wrapConfigurable(ep));
          }
        }
      }
      if (super.myEp.childrenEPName != null) {
        Project project = super.myEp.getProject();
        ExtensionsArea area = project == null ? ApplicationManager.getApplication().getExtensionArea() : project.getExtensionArea();
        ExtensionPoint<Object> point = area.getExtensionPointIfRegistered(super.myEp.childrenEPName);
        List<Object> extensions;
        if (point == null) {
          LOG.warn("Cannot find extension point " + super.myEp.childrenEPName + " in " + area);
          extensions = Collections.emptyList();
        }
        else {
          extensions = point.getExtensionList();
        }
        if (!extensions.isEmpty()) {
          if (extensions.get(0) instanceof ConfigurableEP) {
            for (Object object : extensions) {
              ContainerUtil.addIfNotNull(list, (Configurable)wrapConfigurable((ConfigurableEP<?>)object));
            }
          }
          else if (!super.myEp.dynamic) {
            Composite composite = cast(Composite.class, this);
            if (composite != null) {
              Collections.addAll(list, composite.getConfigurables());
            }
          }
        }
      }
      Collections.addAll(list, myKids);

      if (!(getRawConfigurable() instanceof Configurable.WithEpDependencies)) {
        // sort by default
        list.sort(COMPARATOR);
      }

      // sort configurables is needed
      for (Configurable configurable : list) {
        if (configurable instanceof Weighted) {
          if (((Weighted)configurable).getWeight() != 0) {
            myComparator = COMPARATOR;
            list.sort(myComparator);
            break;
          }
        }
      }
      if (myFilter != null) {
        list.removeIf(Predicate.not(myFilter));
      }
      myKids = list.toArray(new Configurable[0]);
      isInitialized = true;
      ConfigurableCardPanel.warn(this, "children", time);
      return myKids;
    }

    private void warnDynamicNonComposite() {
      UnnamedConfigurable configurable = getRawConfigurable();
      Class<?> configurableType = configurable == null ? super.myEp.getConfigurableType() : configurable.getClass();
      if (configurableType == null ||
          Composite.class.isAssignableFrom(configurableType) ||
          Configurable.WithEpDependencies.class.isAssignableFrom(configurableType)) {
        return;
      }

      String providerClassName = super.myEp.providerClass;
      if (providerClassName != null) {
        Class<?> providerType = super.myEp.findClassOrNull(providerClassName);
        if (providerType != null && Configurable.WithEpDependencies.class.isAssignableFrom(providerType)) {
          return;
        }
      }

      if (!WARNED_DYNAMIC_CONFIGURABLE_TYPES.add(configurableType.getName())) {
        return;
      }

      PluginDescriptor pluginDescriptor = super.myEp.getPluginDescriptor();
      String pluginId = pluginDescriptor == null ? "<unknown>" : pluginDescriptor.getPluginId().getIdString();
      String message = "Configurable " + configurableType.getName() + " with id '" + super.myEp.id +
                       "' in plugin '" + pluginId + "' declares dynamic=true but does not implement Configurable.Composite";
      LOG.warn(message);
    }

    @Override
    public ConfigurableWrapper addChild(Configurable configurable) {
      if (myComparator != null) {
        int index = Arrays.binarySearch(myKids, configurable, myComparator);
        if (index >= 0) {
          logColliding(configurable, index);
        }
        int insertionIndex = index >= 0 ? index : -1 - index;
        myKids = ArrayUtil.insert(myKids, insertionIndex, configurable);
      }
      else {
        myKids = ArrayUtil.append(myKids, configurable);
      }
      return this;
    }

    private void logColliding(@Nullable Configurable incoming, int existingIndex) {
      String parentId = safeId(this);
      String parentName = safeDisplayName(this);
      String incomingName = safeDisplayName(incoming);
      String incomingClass = incoming == null ? "null" : incoming.getClass().getName();
      Configurable existing = (myKids != null && existingIndex >= 0 && existingIndex < myKids.length)
                              ? myKids[existingIndex]
                              : null;
      String existingName = safeDisplayName(existing);
      String existingClass = existing == null ? "null" : existing.getClass().getName();
      LOG.error("Similar configurable already exists. Configurable display-name collision under parent id='" + parentId
               + "' name='" + parentName + "': incoming displayName='" + incomingName
               + "' class=" + incomingClass + "; existing displayName='" + existingName
               + "' class=" + existingClass);
    }

    private static String safeDisplayName(@Nullable Configurable configurable) {
      if (configurable == null) return "null";
      try {
        return String.valueOf(configurable.getDisplayName());
      }
      catch (Throwable t) {
        return "<getDisplayName threw " + t.getClass().getSimpleName() + ">";
      }
    }

    private static String safeId(@Nullable SearchableConfigurable configurable) {
      if (configurable == null) return "null";
      try {
        return configurable.getId();
      }
      catch (Throwable t) {
        return "<getId threw " + t.getClass().getSimpleName() + ">";
      }
    }

    public void setFilter(Predicate<? super Configurable> filter) {
      myFilter = filter;
    }

    /**
     * The children that the grouping by the parent id added to this page, see {@link #addChild}.
     * After {@link #getConfigurables()} the answer is every child.
     */
    Configurable @NotNull [] getAddedConfigurables() {
      return myKids;
    }

    /** Makes {@code kids} the children of this page, in their order. The page then builds no child itself. */
    void setConfigurables(Configurable @NotNull [] kids) {
      myKids = kids;
      isInitialized = true;
    }
  }
}
