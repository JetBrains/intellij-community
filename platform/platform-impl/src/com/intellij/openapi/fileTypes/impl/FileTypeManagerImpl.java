// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileTypes.impl;

import com.intellij.concurrency.ConcurrentCollectionFactory;
import com.intellij.diagnostic.PluginException;
import com.intellij.ide.highlighter.custom.SyntaxTable;
import com.intellij.ide.plugins.IdeaPluginDescriptor;
import com.intellij.ide.plugins.PluginConflictReporter;
import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.ide.plugins.PluginUtil;
import com.intellij.ide.plugins.PluginUtils;
import com.intellij.ide.plugins.StartupAbortedException;
import com.intellij.ide.scratch.ScratchUtil;
import com.intellij.lang.Language;
import com.intellij.model.SideEffectGuard;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.AccessToken;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.SettingsCategory;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.extensions.DefaultPluginDescriptor;
import com.intellij.openapi.extensions.ExtensionPointListener;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.extensions.PluginDescriptor;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.fileTypes.ExactFileNameMatcher;
import com.intellij.openapi.fileTypes.ExtensionFileNameMatcher;
import com.intellij.openapi.fileTypes.FileNameMatcher;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeConsumer;
import com.intellij.openapi.fileTypes.FileTypeEvent;
import com.intellij.openapi.fileTypes.FileTypeFactory;
import com.intellij.openapi.fileTypes.FileTypeListener;
import com.intellij.openapi.fileTypes.FileTypesBundle;
import com.intellij.openapi.fileTypes.LanguageFileType;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.fileTypes.StdFileTypes;
import com.intellij.openapi.fileTypes.UnknownFileType;
import com.intellij.openapi.fileTypes.UserBinaryFileType;
import com.intellij.openapi.fileTypes.UserFileType;
import com.intellij.openapi.fileTypes.ex.ExternalizableFileType;
import com.intellij.openapi.fileTypes.ex.FileTypeChooser;
import com.intellij.openapi.fileTypes.ex.FileTypeIdentifiableByVirtualFile;
import com.intellij.openapi.fileTypes.ex.FileTypeManagerEx;
import com.intellij.openapi.fileTypes.impl.copy1.IgnoredPatternSet;
import com.intellij.openapi.options.NonLazySchemeProcessor;
import com.intellij.openapi.options.Scheme;
import com.intellij.openapi.options.SchemeManager;
import com.intellij.openapi.options.SchemeManagerFactory;
import com.intellij.openapi.options.SchemeState;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.updateSettings.impl.pluginsAdvertisement.PluginAdvertiserExtensionsStateService;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.InvalidDataException;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.util.io.FileUtilRt;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.util.text.StringUtilRt;
import com.intellij.openapi.util.text.Strings;
import com.intellij.openapi.vfs.AsyncFileListener;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.VirtualFileWithAssignedFileType;
import com.intellij.openapi.vfs.VirtualFileWithId;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.openapi.vfs.newvfs.impl.CachedFileType;
import com.intellij.openapi.vfs.newvfs.impl.FakeVirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.StubVirtualFile;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ConcurrencyUtil;
import com.intellij.util.ModalityUiUtil;
import com.intellij.util.ObjectUtils;
import com.intellij.util.PlatformUtils;
import com.intellij.util.ResourceUtil;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.containers.CollectionFactory;
import com.intellij.util.containers.ConcurrentIntObjectMap;
import com.intellij.util.containers.ContainerUtil;
import kotlin.Unit;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.flow.MutableSharedFlow;
import org.jdom.Element;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.VisibleForTesting;
import org.jetbrains.jps.model.fileTypes.FileNameMatcherFactory;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;
import java.util.function.Function;

import static com.intellij.openapi.fileTypes.impl.AlarmAdapterKt.singleAlarm;

@State(
  name = "FileTypeManager",
  storages = @Storage("filetypes.xml"),
  additionalExportDirectory = FileTypeManagerImpl.FILE_SPEC,
  category = SettingsCategory.CODE)
public class FileTypeManagerImpl extends FileTypeManagerEx implements PersistentStateComponent<Element>, ExtensionPointListener<FileTypeBean> {
  @ApiStatus.Internal
  public static final ExtensionPointName<FileTypeBean> EP_NAME = new ExtensionPointName<>("com.intellij.fileType");
  private static final Logger LOG = Logger.getInstance(FileTypeManagerImpl.class);
  @SuppressWarnings("deprecation")
  private static final FileTypeListener STD_FILE_TYPES_UPDATER = new StdFileTypes.StdFileTypesUpdater();

  // You must update all existing default configurations accordingly
  @ApiStatus.Internal
  public static final int VERSION = 19;

  // must be sorted
  @SuppressWarnings("SpellCheckingInspection")
  @ApiStatus.Internal
  public static final List<String> DEFAULT_IGNORED = List.of("*.pyc", "*.pyo", "*.rbc", "*.yarb", "*~", ".DS_Store", ".git", ".hg",
                                                      ".mypy_cache", ".pytest_cache", ".ruff_cache",
                                                      ".svn", "CVS", "__pycache__", "_svn", "vssver.scc", "vssver2.scc");

  static final String FILE_SPEC = "filetypes";
  private static final String ELEMENT_EXTENSION_MAP = "extensionMap";
  private static final String ELEMENT_FILETYPE = "filetype";
  private static final String ELEMENT_IGNORE_FILES = "ignoreFiles";
  private static final String ATTRIBUTE_LIST = "list";
  private static final String ATTRIBUTE_VERSION = "version";
  private static final String ATTRIBUTE_NAME = "name";
  private static final String ATTRIBUTE_DESCRIPTION = "description";

  private static final String[] FILE_TYPES_WITH_PREDEFINED_EXTENSIONS = {"JSP", "JSPX", "DTD", "HTML", "Properties", "XHTML"};
  private volatile CachedFileTypes CACHED;

  private final Set<FileTypeWithDescriptor> defaultTypes = CollectionFactory.createSmallMemoryFootprintSet();
  @ApiStatus.Internal
  @VisibleForTesting
  public final FileTypeDetectionService detectionService;
  private FileTypeIdentifiableByVirtualFile[] specialFileTypes = FileTypeIdentifiableByVirtualFile.EMPTY_ARRAY;

  FileTypeAssocTable<FileTypeWithDescriptor> patternsTable = FileTypeAssocTableUtil.newScalableFileTypeAssocTable();
  private final IgnoredPatternSet ignoredPatterns = new IgnoredPatternSet(DEFAULT_IGNORED);
  private final IgnoredFileCache myIgnoredFileCache = new IgnoredFileCache(name -> ignoredPatterns.isIgnored(name));

  private final FileTypeAssocTable<FileType> initialAssociations = FileTypeAssocTableUtil.newScalableFileTypeAssocTable();
  private final Map<FileNameMatcher, String> unresolvedMappings = new HashMap<>();
  private final Map<String, String> unresolvedHashBangs = new HashMap<>(); // hashbang string -> file type
  private final RemovedMappingTracker removedMappingTracker = new RemovedMappingTracker();
  private final ConflictingFileTypeMappingTracker conflictingMappingTracker = new ConflictingFileTypeMappingTracker(removedMappingTracker);
  /// rw-guarded by [myPendingInitializationLock]
  private final Map<String, FileTypeBean> pendingFileTypes = new LinkedHashMap<>();
  /// rw-guarded by [myPendingInitializationLock]
  private final FileTypeAssocTable<FileTypeBean> pendingAssociations = FileTypeAssocTableUtil.newScalableFileTypeAssocTable();
  private final ReadWriteLock myPendingInitializationLock = new ReentrantReadWriteLock();

  // maps pluginId -> duplicates for this plugin
  private final Map<PluginDescriptor, Set<FileTypeWithDescriptor>> fileTypesPerPlugin = new ConcurrentHashMap<>();
  private final MutableSharedFlow<Unit> checkDuplicatedAlarm;
  private @Nullable List<FileTypeEvent> myDeferredFileTypeEvents;

  private @Nullable Consumer<? super ConflictingFileTypeMappingTracker.ResolveConflictResult> conflictResultConsumer;

  private record StandardFileType(@NotNull FileType fileType,
                                  @NotNull PluginDescriptor pluginDescriptor,
                                  @NotNull List<FileNameMatcher> matchers) {
      private @NotNull FileTypeWithDescriptor getDescriptor() {
        return new FileTypeWithDescriptor(fileType, pluginDescriptor);
      }
    }

  private final Map<String, StandardFileType> standardFileTypes = new LinkedHashMap<>();
  private final SchemeManager<FileTypeWithDescriptor> schemeManager;

  @ApiStatus.Internal
  public FileTypeManagerImpl(@NotNull CoroutineScope coroutineScope) throws IOException {
    detectionService = new FileTypeDetectionService(this, coroutineScope);

    NonLazySchemeProcessor<FileTypeWithDescriptor, FileTypeWithDescriptor> abstractTypesProcessor = new NonLazySchemeProcessor<>() {
      @Override
      public @NotNull FileTypeWithDescriptor readScheme(@NotNull Element element, boolean duringLoad) {
        if (!duringLoad) {
          fireBeforeFileTypesChanged();
        }
        IdeaPluginDescriptor pluginDescriptor = coreIdeaPluginDescriptor();
        AbstractFileType type = (AbstractFileType)loadFileType("filetypes.xml",
                                                               element,
                                                               pluginDescriptor,
                                                               PluginAdvertiserExtensionsStateService.Companion.getInstance(),
                                                               false);
        if (!duringLoad) {
          fireFileTypesChanged(type, null);
        }
        return new FileTypeWithDescriptor(type, pluginDescriptor);
      }

      @Override
      public @NotNull SchemeState getState(@NotNull FileTypeWithDescriptor ftd) {
        if (!(ftd.fileType() instanceof AbstractFileType) || !shouldSave(ftd.fileType())) {
          return SchemeState.NON_PERSISTENT;
        }
        if (!defaultTypes.contains(ftd)) {
          return SchemeState.POSSIBLY_CHANGED;
        }
        return ((AbstractFileType)ftd.fileType()).isModified() ? SchemeState.POSSIBLY_CHANGED : SchemeState.NON_PERSISTENT;
      }

      @Override
      public @NotNull Element writeScheme(@NotNull FileTypeWithDescriptor ftd) {
        Element root = new Element(ELEMENT_FILETYPE);

        AbstractFileType fileType = (AbstractFileType)ftd.fileType();
        root.setAttribute("binary", String.valueOf(fileType.isBinary()));
        if (!Strings.isEmpty(fileType.getDefaultExtension())) {
          root.setAttribute("default_extension", fileType.getDefaultExtension());
        }
        root.setAttribute(ATTRIBUTE_DESCRIPTION, fileType.getDescription());
        root.setAttribute(ATTRIBUTE_NAME, fileType.getName());

        fileType.writeExternal(root);

        Element map = new Element(ELEMENT_EXTENSION_MAP);
        writeExtensionsMap(map, ftd, false);
        if (!map.getChildren().isEmpty()) {
          root.addContent(map);
        }
        return root;
      }

      @Override
      public void onSchemeDeleted(@NotNull FileTypeWithDescriptor scheme) {
        ModalityUiUtil.invokeLaterIfNeeded(ModalityState.nonModal(), () -> {
          Application app = ApplicationManager.getApplication();
          app.runWriteAction(() -> fireBeforeFileTypesChanged());
          patternsTable.removeAllAssociations(scheme);
          app.runWriteAction(() -> fireFileTypesChanged(null, scheme.fileType()));
        });
      }
    };
    schemeManager = SchemeManagerFactory.getInstance().create(FILE_SPEC, abstractTypesProcessor, null, null, SettingsCategory.CODE);

    checkDuplicatedAlarm = singleAlarm(400, coroutineScope, this::checkUnique);
    EP_NAME.addExtensionPointListener(this, this);
    FileTypeOverrider.EP_NAME.addExtensionPointListener(coroutineScope, new ExtensionPointListener<>() {
      @Override
      public void extensionAdded(FileTypeOverrider extension, @NotNull PluginDescriptor pluginDescriptor) {
        fileTypeOverriderCache = null;
      }

      @Override
      public void extensionRemoved(FileTypeOverrider extension, @NotNull PluginDescriptor pluginDescriptor) {
        fileTypeOverriderCache = null;
      }
    });
  }

  private FileTypeOverrider[] fileTypeOverriderCache;

  @Override
  @ApiStatus.Internal
  public void extensionAdded(@NotNull FileTypeBean fileTypeBean, @NotNull PluginDescriptor pluginDescriptor) {
    fireBeforeFileTypesChanged();
    initializeMatchers(pluginDescriptor, fileTypeBean);
    FileType fileType;
    myPendingInitializationLock.writeLock().lock();
    try {
      StandardFileType type = standardFileTypes.get(fileTypeBean.name);
      if (type != null) {
        fileType = mergeOrInstantiateFileTypeBean(fileTypeBean);
      }
      else {
        FileTypeBean pendingBean = pendingFileTypes.get(fileTypeBean.name);
        if (pendingBean != null) {
          pendingBean.addMatchers(fileTypeBean.getMatchers());
          for (FileNameMatcher matcher : fileTypeBean.getMatchers()) {
            pendingAssociations.addAssociation(matcher, pendingBean);
          }
        }
        else if (fileTypeBean.implementationClass != null) {
          registerPendingFileType(fileTypeBean);
        }
        else {
          LOG.error(new PluginException("Trying to add extensions to non-registered file type " + fileTypeBean.name,
                                        pluginDescriptor.getPluginId()));
        }
        fileType = null;
      }
    }
    finally {
      myPendingInitializationLock.writeLock().unlock();
    }
    fireFileTypesChanged(new FileTypeEvent(this, fileType, null, fileTypeBean.name));
  }

  @Override
  @ApiStatus.Internal
  public void extensionRemoved(@NotNull FileTypeBean extension, @NotNull PluginDescriptor pluginDescriptor) {
    if (withReadLock(() -> pendingFileTypes.containsKey(extension.name))) {
      fireBeforeFileTypesChanged();
      FileTypeBean pendingBean;
      myPendingInitializationLock.writeLock().lock();
      try {
        pendingBean = pendingFileTypes.get(extension.name);
        if (pendingBean != null) {
          if (extension.implementationClass != null) {
            pendingFileTypes.remove(extension.name);
            pendingAssociations.removeAllAssociations(pendingBean);
          }
          else {
            pendingBean.removeMatchers(extension.getMatchers());
            for (FileNameMatcher matcher : extension.getMatchers()) {
              pendingAssociations.removeAssociation(matcher, pendingBean);
            }
          }
        }
      }
      finally {
        myPendingInitializationLock.writeLock().unlock();
      }
      if (pendingBean != null) {
        fireFileTypesChanged(null, null);
        return;
      }
    }
    if (extension.implementationClass != null) {
      FileType fileType = findFileTypeByName(extension.name);
      if (fileType != null) {
        doUnregisterFileType(fileType, pluginDescriptor);
      }
    }
    else {
      StandardFileType stdFileType = standardFileTypes.get(extension.name);
      if (stdFileType != null) {
        unregisterMatchers(stdFileType, extension);
      }
    }
  }

  @TestOnly
  @ApiStatus.Internal
  public void listenAsyncVfsEvents() {
    // do not use MyAsyncVfsListener because it calls wrong FileTypeManagerImpl instance
    VirtualFileManager.getInstance().addAsyncFileListenerBackgroundable(detectionService::prepareChange, this);
  }

  static final class MyAsyncVfsListener implements AsyncFileListener {
    @Override
    public @Nullable ChangeApplier prepareChange(@NotNull List<? extends @NotNull VFileEvent> events) {
      return ((FileTypeManagerImpl)getInstance()).detectionService.prepareChange(events);
    }
  }

  @ApiStatus.Internal
  public record FileTypeWithDescriptor(@NotNull FileType fileType, @NotNull PluginDescriptor pluginDescriptor) implements Scheme {
    private static final PluginDescriptor WILD_CARD = new DefaultPluginDescriptor("WILD_CARD");

    @Override
    public boolean equals(Object o) {
      return this == o || o != null && getClass() == o.getClass() && fileType().equals(((FileTypeWithDescriptor)o).fileType());
    }

    @Override
    public int hashCode() {
      return fileType().hashCode();
    }

    @Override
    public @NotNull String toString() {
      return fileType() + " from '" +
             (pluginDescriptor() == WILD_CARD ? "*" :
              PluginManagerCore.CORE_ID.equals(pluginDescriptor().getPluginId()) ? "CORE" :
              pluginDescriptor()) + "'";
    }

    // equals to all FileTypeWithDescriptor with this fileType
    @ApiStatus.Internal
    public static @NotNull FileTypeWithDescriptor allFor(@NotNull FileType fileType) {
      return new FileTypeWithDescriptor(fileType, WILD_CARD);
    }

    @Override
    public @NotNull String getName() {
      return fileType().getName();
    }
  }

  @ApiStatus.Internal
  public static @NotNull IdeaPluginDescriptor coreIdeaPluginDescriptor() {
    return Objects.requireNonNull(PluginManagerCore.getPlugin(PluginManagerCore.CORE_ID), "The core plugin is amiss");
  }

  private void unregisterMatchers(@NotNull StandardFileType stdFileType, @NotNull FileTypeBean extension) {
    ApplicationManager.getApplication().runWriteAction(() -> {
      stdFileType.matchers.removeAll(extension.getMatchers());
      for (FileNameMatcher matcher : extension.getMatchers()) {
        patternsTable.removeAssociation(matcher, stdFileType.getDescriptor());
        initialAssociations.removeAssociation(matcher, stdFileType.fileType);
      }
      fireFileTypesChanged(stdFileType.fileType, null);
    });
  }

  private void initStandardFileTypes() {
    instantiatePendingFileTypes();

    loadFileTypeBeans();

    //noinspection deprecation
    FileTypeFactory.FILE_TYPE_FACTORY_EP.processWithPluginDescriptor((factory, pluginDescriptor) -> {
      try {
        factory.createFileTypes(new PluginFileTypeConsumer(pluginDescriptor));
      }
      catch (ProcessCanceledException | StartupAbortedException e) {
        throw e;
      }
      catch (Throwable e) {
        throw new StartupAbortedException("Cannot create file types", new PluginException(e, pluginDescriptor.getPluginId()));
      }
      return Unit.INSTANCE;
    });

    PluginAdvertiserExtensionsStateService pluginAdvertiserExtensionsStateService =
      PluginAdvertiserExtensionsStateService.Companion.getInstance();
    pluginAdvertiserExtensionsStateService.clearLocalPlugins(PluginManagerCore.CORE_ID);
    for (StandardFileType pair : standardFileTypes.values()) {
      if (schemeManager.findSchemeByName(pair.fileType.getName()) == null) {
        registerFileTypeWithoutNotification(pair.fileType,
                                            pair.pluginDescriptor,
                                            pair.matchers,
                                            pluginAdvertiserExtensionsStateService,
                                            true);
      }
    }

    try {
      byte[] defaultFileTypeData = ResourceUtil.getResourceAsBytes("defaultFileTypes.xml", FileTypeManagerImpl.class.getClassLoader());
      if (defaultFileTypeData != null) {
        Element defaultFileTypesElement = JDOMUtil.load(defaultFileTypeData);
        IdeaPluginDescriptor coreIdeaPluginDescriptor = coreIdeaPluginDescriptor();
        for (Element e : defaultFileTypesElement.getChildren()) {
          if ("filetypes".equals(e.getName())) {
            for (Element element : e.getChildren(ELEMENT_FILETYPE)) {
              String fileTypeName = element.getAttributeValue(ATTRIBUTE_NAME);
              if (pendingFileTypes.get(fileTypeName) == null) {
                loadFileType("defaultFileTypes.xml", element, coreIdeaPluginDescriptor, pluginAdvertiserExtensionsStateService, true);
              }
            }
          }
          else if (ELEMENT_EXTENSION_MAP.equals(e.getName())) {
            readGlobalMappings(e, true);
          }
        }

        if (PlatformUtils.isIdeaCommunity()) {
          Element extensionMap = new Element(ELEMENT_EXTENSION_MAP);
          extensionMap.addContent(new Element(AbstractFileType.ELEMENT_MAPPING)
                                    .setAttribute(AbstractFileType.ATTRIBUTE_EXT, "jspx")
                                    .setAttribute(AbstractFileType.ATTRIBUTE_TYPE, "XML"));
          //noinspection SpellCheckingInspection
          extensionMap.addContent(new Element(AbstractFileType.ELEMENT_MAPPING)
                                    .setAttribute(AbstractFileType.ATTRIBUTE_EXT, "tagx")
                                    .setAttribute(AbstractFileType.ATTRIBUTE_TYPE, "XML"));
          readGlobalMappings(extensionMap, true);
        }
      }
    }
    catch (Exception e) {
      LOG.error(e);
    }
  }

  @TestOnly
  @ApiStatus.Internal
  public void clearStandardFileTypesBeforeTest() {
    assert ApplicationManager.getApplication().isUnitTestMode();
    myPendingInitializationLock.writeLock().lock();
    try {
      pendingAssociations.clear();
      pendingFileTypes.clear();
      for (Map.Entry<String, StandardFileType> entry : standardFileTypes.entrySet()) {
        String name = entry.getKey();
        StandardFileType stdType = entry.getValue();
        FileType type = stdType.fileType;
        FileTypeWithDescriptor ftd = stdType.getDescriptor();
        for (FileNameMatcher matcher : stdType.matchers) {
          removeAssociation(ftd, matcher, false);
        }
        schemeManager.removeScheme(name);
        removeFromDuplicates(type, ftd.pluginDescriptor());
      }
      standardFileTypes.clear();
      for (FileTypeWithDescriptor ftd : defaultTypes) {
        String name = ftd.getName();
        FileType defaultType = ftd.fileType();
        List<FileNameMatcher> matchers = getAssociations(defaultType);
        for (FileNameMatcher matcher : matchers) {
          removeAssociation(ftd, matcher, false);
        }
        schemeManager.removeScheme(name);
        removeFromDuplicates(defaultType, ftd.pluginDescriptor());
      }
      defaultTypes.clear();
    }
    finally {
      myPendingInitializationLock.writeLock().unlock();
    }
  }

  private void removeFromDuplicates(@NotNull FileType type, @NotNull PluginDescriptor pluginDescriptor) {
    fileTypesPerPlugin
      .computeIfAbsent(pluginDescriptor, _ -> ConcurrentCollectionFactory.createConcurrentSet())
      .removeIf(descriptor -> descriptor.fileType().equals(type));
  }

  private void loadFileTypeBeans() {
    List<FileTypeBean> fileTypeBeans = EP_NAME.getExtensionList();

    for (FileTypeBean bean : fileTypeBeans) {
      initializeMatchers(bean.getPluginDescriptor(), bean);
    }

    for (FileTypeBean bean : fileTypeBeans) {
      if (bean.implementationClass == null) continue;

      if (pendingFileTypes.containsKey(bean.name)) {
        handleFileTypesConflict(bean, pendingFileTypes.get(bean.name));
        continue;
      }

      registerPendingFileType(bean);
    }

    // Register additional extensions for file types
    for (FileTypeBean bean : fileTypeBeans) {
      if (bean.implementationClass != null) continue;
      FileTypeBean oldBean = pendingFileTypes.get(bean.name);
      if (oldBean == null) {
        LOG.error(new PluginException("Trying to add extensions to non-registered file type " + bean.name, bean.getPluginId()));
        continue;
      }
      oldBean.addMatchers(bean.getMatchers());
      for (FileNameMatcher matcher : bean.getMatchers()) {
        pendingAssociations.addAssociation(matcher, oldBean);
      }
    }
  }

  private void registerPendingFileType(@NotNull FileTypeBean bean) {
    pendingFileTypes.put(bean.name, bean);
    for (FileNameMatcher matcher : bean.getMatchers()) {
      pendingAssociations.addAssociation(matcher, bean);
    }
  }

  private static void handleFileTypesConflict(@NotNull FileTypeBean bean, @NotNull FileTypeBean otherBean) {
    Application application = ApplicationManager.getApplication();
    if (application != null) {
      PluginConflictReporter conflictReporter = application.getService(PluginConflictReporter.class);
      if (conflictReporter != null) {
        Set<PluginId> conflictingPlugins = new HashSet<>();
        // assume core plugins are not foolish enough to register two file types with the same name,
        // and if they are, the tests are going to catch that
        conflictingPlugins.add(bean.getPluginId());
        conflictingPlugins.add(otherBean.getPluginId());
        boolean hasConflictWithPlatform = PluginManagerCore.CORE_ID.equals(bean.getPluginId()) ||
                                          PluginManagerCore.CORE_ID.equals(otherBean.getPluginId());
        conflictReporter.reportConflict(conflictingPlugins, hasConflictWithPlatform);
        return;
      }
    }

    LOG.error(new PluginException("Trying to override already registered file type '" + bean.name + "'", bean.getPluginId()));
  }

  private static void initializeMatchers(@NotNull Object context, @NotNull FileTypeBean bean) {
    bean.addMatchers(parseExtensions(context, Strings.notNullize(bean.extensions)));
    bean.addMatchers(parse(context, Strings.notNullize(bean.fileNames), token -> new ExactFileNameMatcher(token)));
    bean.addMatchers(parse(context, Strings.notNullize(bean.fileNamesCaseInsensitive), token -> new ExactFileNameMatcher(token, true)));
    bean.addMatchers(parse(context, Strings.notNullize(bean.patterns), token -> FileNameMatcherFactory.getInstance().createMatcher(token)));
  }

  private void instantiatePendingFileTypes() {
    Collection<FileTypeBean> fileTypes =
      withReadLock(() -> pendingFileTypes.isEmpty() ? Collections.emptyList() : new ArrayList<>(pendingFileTypes.values()));
    for (FileTypeBean fileTypeBean : fileTypes) {
      mergeOrInstantiateFileTypeBean(fileTypeBean);
    }
  }

  private @NotNull FileType mergeOrInstantiateFileTypeBean(@NotNull FileTypeBean fileTypeBean) {
    myPendingInitializationLock.writeLock().lock();
    try {
      StandardFileType type = standardFileTypes.get(fileTypeBean.name);
      if (type == null) {
        return getFileTypeOrUnknown(instantiateFileTypeBean(fileTypeBean));
      }
      addBeanMatchers(type, fileTypeBean);
      return type.fileType;
    }
    finally {
      myPendingInitializationLock.writeLock().unlock();
    }
  }

  /**
   * Adds matchers of an extension-only {@code bean} to the registered {@code type}, except the ones the user removed from it.
   * The caller holds the {@link #myPendingInitializationLock} write lock.
   */
  private void addBeanMatchers(@NotNull StandardFileType type, @NotNull FileTypeBean bean) {
    type.matchers.addAll(bean.getMatchers());
    List<FileNameMatcher> removedByUser = removedMappingTracker.getMappingsForFileType(type.fileType.getName());
    for (FileNameMatcher matcher : bean.getMatchers()) {
      if (removedByUser.contains(matcher)) {
        continue;
      }
      patternsTable.addAssociation(matcher, type.getDescriptor());
      initialAssociations.addAssociation(matcher, type.fileType);
    }
  }

  @ApiStatus.Internal
  public final Set<String> INSTANTIATED = PluginManagerCore.isUnitTestMode ? ConcurrentHashMap.newKeySet() : null;

  private @Nullable FileTypeWithDescriptor instantiateFileTypeBean(@NotNull FileTypeBean bean) {
    myPendingInitializationLock.writeLock().lock();
    try {
      String fileTypeName = bean.name;
      // DCL
      StandardFileType type = standardFileTypes.get(fileTypeName);
      if (type != null) {
        addBeanMatchers(type, bean);
        return type.getDescriptor();
      }

      if (!pendingFileTypes.containsKey(fileTypeName)) {
        FileTypeWithDescriptor ftd = schemeManager.findSchemeByName(fileTypeName);
        if (ftd != null && !(ftd.fileType() instanceof AbstractFileType)) {
          return ftd;
        }
      }

      PluginId pluginId = bean.getPluginDescriptor().getPluginId();
      FileType fileType = null;
      try {
        Class<Object> aClass = ApplicationManager.getApplication().loadClass(bean.implementationClass, bean.getPluginDescriptor());
        Field field = getField(bean, aClass);
        if (field != null) {
          field.setAccessible(true);
          fileType = (FileType)field.get(null);
        }
        if (fileType == null) {
          if (INSTANTIATED != null && !INSTANTIATED.add(fileTypeName)) {
            throw new IllegalStateException("File types are singletons but '" + fileTypeName + "' was instantiated twice. " +
                                            "Descriptor=" + bean.getPluginDescriptor() + "; fieldName=" + bean.fieldName + "." +
                                            " Add static final instance field to the class '" + bean.implementationClass + "', like this: `private static final " +
                                            bean.implementationClass + " INSTANCE = new " + bean.implementationClass + "()` to avoid double instantiation");
          }
          fileType = ApplicationManager.getApplication().instantiateClass(bean.implementationClass, bean.getPluginDescriptor());
        }
      }
      catch (CancellationException e) {
        throw e;
      }
      catch (Exception e) {
        // no need to wrap into PluginException - instantiateClass and loadClass both do this if needed
        LOG.error(e);
        return null;
      }

      if (!fileType.getName().equals(fileTypeName)) {
        LOG.error(new PluginException("Incorrect name specified in <fileType>, should be " + fileType.getName() + ", actual " + fileTypeName, pluginId));
      }
      if (fileType instanceof LanguageFileType languageFileType) {
        String expectedLanguage = languageFileType.isSecondary() ? null : languageFileType.getLanguage().getID();
        if (!Objects.equals(bean.language, expectedLanguage)) {
          LOG.error(new PluginException("Incorrect language specified in <fileType> for " + fileType.getName() +
                                        ", should be " + expectedLanguage + ", actual " + bean.language, pluginId));
        }
      }

      StandardFileType standardFileType = new StandardFileType(fileType, bean.getPluginDescriptor(), bean.getMatchers());
      standardFileTypes.put(bean.name, standardFileType);
      PluginAdvertiserExtensionsStateService pluginAdvertiserExtensionsStateService =
        PluginAdvertiserExtensionsStateService.Companion.getInstance();
      registerFileTypeWithoutNotification(fileType,
                                          bean.getPluginDescriptor(),
                                          standardFileType.matchers,
                                          pluginAdvertiserExtensionsStateService,
                                          true);

      if (bean.hashBangs != null) {
        for (String hashBang : StringUtil.split(bean.hashBangs, ";")) {
          patternsTable.addHashBangPattern(hashBang, new FileTypeWithDescriptor(fileType, bean.getPluginDescriptor()));
          initialAssociations.addHashBangPattern(hashBang, fileType);
        }
      }

      pendingAssociations.removeAllAssociations(bean);
      pendingFileTypes.remove(fileTypeName);

      return new FileTypeWithDescriptor(fileType, bean.getPluginDescriptor());
    }
    finally {
      myPendingInitializationLock.writeLock().unlock();
    }
  }

  private static @Nullable Field getField(@NotNull FileTypeBean bean, Class<Object> aClass) throws NoSuchFieldException {
    if (bean.fieldName != null) {
      try {
        return aClass.getDeclaredField(bean.fieldName);
      }
      catch (NoSuchFieldException e) {
        PluginException ex =
          PluginException.createByClass("File type " + aClass.getName() + " has no field " + bean.fieldName, e, aClass);
        LOG.error(ex);
        throw e;
      }
    }

    Field field = null;
    // find the only static field inside the file type class which type == aClass
    Field[] declaredFields = aClass.getDeclaredFields();
    for (Field declaredField : declaredFields) {
      if (Modifier.isStatic(declaredField.getModifiers()) && declaredField.getType() == aClass) {
        if (field == null) {
          field = declaredField;
        }
        else {
          // ambiguity: two static fields, use neither to avoid surprises
          field = null;
          break;
        }
      }
    }
    return field;
  }

  @TestOnly
  @ApiStatus.Internal
  public boolean toLog;

  boolean toLog() {
    return toLog;
  }

  void log(@NonNls String message) {
    LOG.debug(message + " - " + Thread.currentThread());
  }

  @TestOnly
  @ApiStatus.Internal
  public void drainReDetectQueue() {
    detectionService.drainReDetectQueue();
  }

  @TestOnly
  @ApiStatus.Internal
  public @NotNull Collection<VirtualFile> dumpReDetectQueue() {
    return detectionService.dumpReDetectQueue();
  }

  @TestOnly
  @ApiStatus.Internal
  public void reDetectAsync(boolean enable) {
    detectionService.reDetectAsync(enable);
  }

  @Override
  public @NotNull FileType getStdFileType(@NotNull String name) {
    instantiatePendingFileTypeByName(name);
    StandardFileType stdFileType = withReadLock(() -> standardFileTypes.get(name));
    return stdFileType != null ? stdFileType.fileType : PlainTextFileType.INSTANCE;
  }

  @ApiStatus.Internal
  public @NotNull List<FileNameMatcher> getStandardMatchers(@NotNull FileType type) {
    StandardFileType stdFileType = standardFileTypes.get(type.getName());
    return (stdFileType != null) ? stdFileType.matchers : Collections.emptyList();
  }

  private void instantiatePendingFileTypeByName(@NotNull String name) {
    FileTypeBean bean = withReadLock(() -> pendingFileTypes.get(name));
    if (bean != null) {
      instantiateFileTypeBean(bean);
    }
  }

  @Override
  @ApiStatus.Internal
  public void initializeComponent() {
    initStandardFileTypes();

    if (!pendingFileTypes.isEmpty()) {
      instantiatePendingFileTypes();
    }

    if (!unresolvedMappings.isEmpty()) {
      for (StandardFileType pair : standardFileTypes.values()) {
        registerReDetectedMappings(pair);
      }
    }

    // resolve unresolved mappings before certain plugin is initialized
    if (!unresolvedMappings.isEmpty()) {
      for (StandardFileType pair : standardFileTypes.values()) {
        bindUnresolvedMappings(pair);
      }
    }
    if (!unresolvedMappings.isEmpty()) {
      for (Map.Entry<FileNameMatcher, String> entry : unresolvedMappings.entrySet()) {
        tryToResolveMapping(entry.getValue(), entry.getKey());
      }
    }
    if (!unresolvedHashBangs.isEmpty()) {
      Map<String, String> hashBangs = new HashMap<>(unresolvedHashBangs);
      unresolvedHashBangs.clear();
      registerHashBangs(hashBangs, false);
    }

    boolean isAtLeastOneStandardFileTypeHasBeenRead = false;
    for (FileTypeWithDescriptor ftd : schemeManager.loadSchemes()) {
      isAtLeastOneStandardFileTypeHasBeenRead |= initialAssociations.hasAssociationsFor(ftd.fileType());
    }
    if (isAtLeastOneStandardFileTypeHasBeenRead) {
      restoreStandardFileExtensions();
    }
  }

  private void tryToResolveMapping(@NotNull String typeName, @NotNull FileNameMatcher matcher) {
    FileTypeWithDescriptor ftd = getFileTypeWithDescriptorByName(typeName);
    if (ftd != null) {
      associate(ftd, matcher, false);
    }
  }

  @Override
  public @NotNull FileType getFileTypeByFileName(@NotNull String fileName) {
    return getFileTypeByFileName((CharSequence)fileName);
  }

  @Override
  public @NotNull FileType getFileTypeByFileName(@NotNull CharSequence fileName) {
    FileTypeBean pendingFileType = withReadLock(() -> pendingAssociations.findAssociatedFileType(fileName));
    if (pendingFileType != null) {
      instantiateFileTypeBean(pendingFileType);
    }
    FileTypeWithDescriptor ftd = withReadLock(() -> patternsTable.findAssociatedFileType(fileName));
    return getFileTypeOrUnknown(ftd);
  }

  /**
   * True when {@code fileName} is Plain Text now and a Plain Text matcher that accepts it comes from the user,
   * not from a plugin or default mapping.
   */
  @ApiStatus.Internal
  public boolean isPlainTextReassignedByUser(@NotNull CharSequence fileName) {
    if (getFileTypeByFileName(fileName) != PlainTextFileType.INSTANCE) return false;
    return !withReadLock(() -> getUserPlainTextMatchers(fileName)).isEmpty();
  }

  /**
   * Removes the user Plain Text matchers that accept {@code fileName}; plugin and default mappings stay.
   */
  public void removePlainTextAssociationsForFile(@NotNull CharSequence fileName) {
    ThreadingAssertions.assertEventDispatchThread();
    SideEffectGuard.checkSideEffectAllowed(SideEffectGuard.EffectType.SETTINGS);
    myPendingInitializationLock.writeLock().lock();
    try {
      makeFileTypesChange("removePlainTextAssociationsForFile(" + fileName + ")", () -> {
        FileTypeWithDescriptor plainText = FileTypeWithDescriptor.allFor(PlainTextFileType.INSTANCE);
        for (FileNameMatcher matcher : getUserPlainTextMatchers(fileName)) {
          patternsTable.removeAssociation(matcher, plainText);
        }
      });
    }
    finally {
      myPendingInitializationLock.writeLock().unlock();
    }
  }

  /**
   * Plain Text matchers that accept {@code fileName} and do not come from a plugin or default mapping.
   * The caller holds {@link #myPendingInitializationLock}.
   */
  private @NotNull List<FileNameMatcher> getUserPlainTextMatchers(@NotNull CharSequence fileName) {
    List<FileNameMatcher> initial = initialAssociations.getAssociations(PlainTextFileType.INSTANCE);
    List<FileNameMatcher> result = new ArrayList<>();
    for (FileNameMatcher matcher : patternsTable.getAssociations(FileTypeWithDescriptor.allFor(PlainTextFileType.INSTANCE))) {
      if (matcher.acceptsCharSequence(fileName) && !initial.contains(matcher)) {
        result.add(matcher);
      }
    }
    return result;
  }

  @Override
  @ApiStatus.Internal
  public void freezeFileTypeTemporarilyIn(@NotNull VirtualFile file, @NotNull Runnable runnable) {
    freezeFileTypeTemporarilyWithProvidedValueIn(file, null, runnable);
  }

  @ApiStatus.Internal
  public void freezeFileTypeTemporarilyWithProvidedValueIn(@NotNull VirtualFile file,
                                                           @Nullable FileType cachedFileType,
                                                           @NotNull Runnable runnable) {
    FileType fileType = file.isDirectory() ? null :
      cachedFileType == null ? file.getFileType() : cachedFileType;
    cacheFileTypesInside(() -> {
      if (fileType != null && file instanceof VirtualFileWithId vfid) {
        CACHED.fileTypes().put(vfid.getId(), fileType);
      }
      runnable.run();
    });
  }

  @Override
  public @NotNull FileType getFileTypeByFile(@NotNull VirtualFile file) {
    return getFileTypeByFile(file, null);
  }

  @Override
  public boolean isFileOfType(@NotNull VirtualFile virtualFile, @NotNull FileType requestedFileType) {
    //MAYBE RC: shouldn't we first check file.isValid() and return false eagerly?
    FileType temporarilyFixedFileType = getTemporarilyFixedFileType(virtualFile);
    if (temporarilyFixedFileType != null) return temporarilyFixedFileType.equals(requestedFileType);

    instantiatePendingFileTypes();

    FileTypeOverrider[] overriders = fileTypeOverriderCache;
    if (overriders == null) {
      fileTypeOverriderCache = overriders = FileTypeOverrider.EP_NAME.getExtensions();
    }
    for (FileTypeOverrider overrider : overriders) {
      FileType overriddenFileType = overrider.getOverriddenFileType(virtualFile);
      if (overriddenFileType != null) {
        return overriddenFileType.equals(requestedFileType);
      }
    }

    if (virtualFile instanceof VirtualFileWithAssignedFileType) {
      FileType fileType = ((VirtualFileWithAssignedFileType)virtualFile).getAssignedFileType();
      if (fileType != null) {
        return fileType.equals(requestedFileType);
      }
    }

    if (requestedFileType instanceof FileTypeIdentifiableByVirtualFile
        && ((FileTypeIdentifiableByVirtualFile)requestedFileType).isMyFileType(virtualFile)) {
      return true;
    }
    // otherwise, we can skip all the mySpecialFileTypes because it's certain this file type is not one of them

    FileType fileType = getFileTypeByFileName(virtualFile.getNameSequence());
    if (fileType == UnknownFileType.INSTANCE) {
      fileType = null;
    }
    if (fileType == null && virtualFile instanceof FakeVirtualFile && ScratchUtil.isScratch(virtualFile.getParent())) {
      return PlainTextFileType.INSTANCE.equals(requestedFileType);
    }
    if (fileType == null || fileType == DetectedByContentFileType.INSTANCE) {
      FileType detected = detectionService.getOrDetectFromContent(virtualFile, null, fileType);
      if (detected == UnknownFileType.INSTANCE && fileType == DetectedByContentFileType.INSTANCE) {
        return DetectedByContentFileType.INSTANCE.equals(requestedFileType);
      }
      return requestedFileType.equals(detected);
    }
    return requestedFileType.equals(fileType);
  }

  private record CachedFileTypes(@NotNull ConcurrentIntObjectMap<FileType> fileTypes, @NotNull AtomicInteger useCount) {}

  @ApiStatus.Internal
  public void cacheFileTypesInside(@NotNull Runnable runnable) {
    CachedFileTypes cached;
    synchronized (this) {
      cached = CACHED;
      if (cached == null) {
        CACHED = cached = new CachedFileTypes(ConcurrentCollectionFactory.createConcurrentIntObjectMap(), new AtomicInteger(1));
      }
      else {
        cached.useCount().incrementAndGet();
      }
    }
    try {
      runnable.run();
    }
    finally {
      synchronized (this) {
        if (cached.useCount().decrementAndGet() == 0) {
          CACHED = null;
        }
      }
    }
  }
  @Override
  public @NotNull FileType getFileTypeByFile(@NotNull VirtualFile virtualFile, byte @Nullable [] content) {
    FileType temporarilyFixedFileType = getTemporarilyFixedFileType(virtualFile);
    if (temporarilyFixedFileType != null) return temporarilyFixedFileType;

    FileType overriddenFileType = getByOverrides(virtualFile);
    if (overriddenFileType != null) {
      return overriddenFileType;
    }

    FileType fileType = getByFile(virtualFile);
    if (virtualFile instanceof StubVirtualFile) {
      if (fileType == null && content == null && virtualFile instanceof FakeVirtualFile) {
        if (ScratchUtil.isScratch(virtualFile.getParent())) return PlainTextFileType.INSTANCE;
      }
    }
    else if (fileType == null || fileType == DetectedByContentFileType.INSTANCE) {
      // should run detectors for 'DetectedByContentFileType' type and if failed, return text
      fileType = detectionService.getOrDetectFromContent(virtualFile, content, fileType);
    }
    FileType result = fileType == null ? UnknownFileType.INSTANCE : fileType;
    CachedFileTypes cached = CACHED;
    if (cached != null && virtualFile instanceof VirtualFileWithId vfid) {
      cached.fileTypes().put(vfid.getId(), result);
    }
    return result;
  }

  private @Nullable FileType getByOverrides(@NotNull VirtualFile virtualFile) {
    FileTypeOverrider[] overriders = fileTypeOverriderCache;
    if (overriders == null) {
      overriders = FileTypeOverrider.EP_NAME.getExtensions();
      fileTypeOverriderCache = overriders;
    }

    for (FileTypeOverrider overrider : overriders) {
      FileType overriddenFileType = overrider.getOverriddenFileType(virtualFile);
      if (overriddenFileType != null) {
        return overriddenFileType;
      }
    }

    return null;
  }

  private FileType getTemporarilyFixedFileType(@NotNull VirtualFile file) {
    CachedFileTypes cached = CACHED;
    return cached != null && file instanceof VirtualFileWithId vfId ? cached.fileTypes().get(vfId.getId()) : null;
  }

  // null means all conventional detect methods returned UnknownFileType.INSTANCE, have to detect from content
  @SuppressWarnings("DanglingJavadoc")
  @Nullable
  FileType getByFile(@NotNull VirtualFile file) {
    FileType temporarilyFixedFileType = getTemporarilyFixedFileType(file);
    if (temporarilyFixedFileType != null) return temporarilyFixedFileType;

    instantiatePendingFileTypes();

    if (file instanceof VirtualFileWithAssignedFileType) {
      FileType fileType = ((VirtualFileWithAssignedFileType)file).getAssignedFileType();
      if (fileType != null) {
        return fileType;
      }
    }

    for (FileTypeIdentifiableByVirtualFile specialType : specialFileTypes) {
      if (specialType.isMyFileType(file)) {
        if (toLog()) {
          log("getByFile(" + file.getName() + "): Special file type: " + specialType.getName());
        }
        return specialType;
      }
    }

    FileType fileType = getFileTypeByFileName(file.getNameSequence());
    if (fileType == UnknownFileType.INSTANCE) {
      /**
        {@link DetectedByContentFileType} is a special SpecialFileType (and not actual {@link FileTypeIdentifiableByVirtualFile} at that):
        Its {@link DetectedByContentFileType#isMyFileType(VirtualFile)} has to be called after all other {@link FileTypeIdentifiableByVirtualFile#isMyFileType(VirtualFile)}
        to avoid (mis)detecting some empty special file as DetectedByContentFileType
       */
      if (DetectedByContentFileType.isMyFileType(file)) {
        return DetectedByContentFileType.INSTANCE;
      }
      fileType = null;
    }
    if (toLog()) {
      log("F: getByFile(" + file.getName() + ") By name file type: "+(fileType == null ? null : fileType.getName()));
    }
    return fileType;
  }

  @Override
  public FileType findFileTypeByName(@NotNull String fileTypeName) {
    FileType type = getStdFileType(fileTypeName);
    // TODO: Abstract file types are not std one, so need to be restored specially,
    // currently there are 6 of them and restoration does not happen very often so just iteration is enough
    if (type != PlainTextFileType.INSTANCE || fileTypeName.equals(type.getName())) {
      return type;
    }
    for (FileTypeWithDescriptor ftd: getAllFileTypeWithDescriptors()) {
      if (fileTypeName.equals(ftd.fileType().getName())) {
        return ftd.fileType();
      }
    }
    return null;
  }

  private @NotNull List<FileTypeWithDescriptor> getAllFileTypeWithDescriptors() {
    return schemeManager.getAllSchemes();
  }

  @Override
  public @Nullable LanguageFileType findFileTypeByLanguage(@NotNull Language language) {
    FileTypeBean bean = withReadLock(() -> {
      for (FileTypeBean b : pendingFileTypes.values()) {
        if (language.getID().equals(b.language)) {
          return b;
        }
      }
      return null;
    });
    if (bean != null) {
      FileTypeWithDescriptor descriptor = instantiateFileTypeBean(bean);
      return descriptor != null ? (LanguageFileType)descriptor.fileType() : null;
    }

    // Do not use getRegisteredFileTypes(), to avoid instantiating all pending file types
    return withReadLock(() -> language.findMyFileType(ContainerUtil.map2Array(getAllFileTypeWithDescriptors(), FileType.EMPTY_ARRAY, ftd-> ftd.fileType())));
  }

  @Override
  public @NotNull FileType getFileTypeByExtension(@NotNull String extension) {
    return getFileTypeWithDescriptorByExtension(extension).fileType();
  }

  @ApiStatus.Internal
  public @NotNull FileTypeWithDescriptor getFileTypeWithDescriptorByExtension(@NotNull String extension) {
    FileTypeBean pendingFileType = withReadLock(() -> pendingAssociations.findByExtension(extension));
    if (pendingFileType != null) {
      instantiateFileTypeBean(pendingFileType);
    }
    FileTypeWithDescriptor descriptor = withReadLock(() -> patternsTable.findByExtension(extension));
    return descriptor == null ? coreDescriptorFor(UnknownFileType.INSTANCE) : descriptor;
  }

  @TestOnly
  public void registerFileType(@NotNull FileType type, @NotNull List<? extends FileNameMatcher> defaultAssociations, @NotNull Disposable disposable,
                               @NotNull PluginDescriptor pluginDescriptor) {
    if (!ApplicationManager.getApplication().isUnitTestMode()) throw new IllegalStateException();
    doRegisterFileType(type, defaultAssociations);
    Disposer.register(disposable, () -> doUnregisterFileType(type, pluginDescriptor));
  }

  private void doRegisterFileType(@NotNull FileType type, @NotNull List<? extends FileNameMatcher> defaultAssociations) {
    PluginAdvertiserExtensionsStateService pluginAdvertiserExtensionsStateService =
      PluginAdvertiserExtensionsStateService.Companion.getInstance();

    ApplicationManager.getApplication().runWriteAction(() -> {
      fireBeforeFileTypesChanged();
      registerFileTypeWithoutNotification(type,
                                          detectPluginDescriptor(type).pluginDescriptor(),
                                          defaultAssociations,
                                          pluginAdvertiserExtensionsStateService,
                                          true);
      fireFileTypesChanged(type, null);
    });
  }

  @TestOnly
  public void unregisterFileType(@NotNull FileType fileType, @NotNull PluginDescriptor pluginDescriptor) {
    if (!ApplicationManager.getApplication().isUnitTestMode()) throw new IllegalStateException();
    doUnregisterFileType(fileType, pluginDescriptor);
  }

  private void doUnregisterFileType(@NotNull FileType fileType, @NotNull PluginDescriptor pluginDescriptor) {
    ApplicationManager.getApplication().runWriteAction(() -> {
      fireBeforeFileTypesChanged();
      unregisterFileTypeWithoutNotification(fileType);
      standardFileTypes.remove(fileType.getName());
      if (fileType instanceof LanguageFileType) {
        Language language = ((LanguageFileType)fileType).getLanguage();
        if (fileType.getClass().getClassLoader().equals(language.getClass().getClassLoader())) {
          language.unregisterLanguage(pluginDescriptor);
        }
      }
      if (INSTANTIATED != null) {
        INSTANTIATED.remove(fileType.getName());
      }
      fireFileTypesChanged(null, fileType);
    });
  }

  private void unregisterFileTypeWithoutNotification(@NotNull FileType fileType) {
    PluginDescriptor pluginDescriptor = findPluginDescriptor(fileType);
    FileTypeWithDescriptor ftd = FileTypeWithDescriptor.allFor(fileType);
    List<FileNameMatcher> matchers = patternsTable.getAssociations(ftd);
    // delete all records "extension xxx is removed from standard type X because the new fileType grabbed it to itself"
    removedMappingTracker.removeIf(mapping -> mapping.getFileTypeName().equals(fileType.getName()) || matchers.contains(mapping.getFileNameMatcher()));
    patternsTable.removeAllAssociations(ftd);
    initialAssociations.removeAllAssociations(fileType);
    schemeManager.removeScheme(fileType.getName());
    if (fileType instanceof FileTypeIdentifiableByVirtualFile fakeFileType) {
      specialFileTypes = ArrayUtil.remove(specialFileTypes, fakeFileType, FileTypeIdentifiableByVirtualFile.ARRAY_FACTORY);
    }
    if (pluginDescriptor != null) {
      removeFromDuplicates(fileType, pluginDescriptor);
    }
  }

  @Override
  public FileType @NotNull [] getRegisteredFileTypes() {
    return ContainerUtil.map2Array(getRegisteredFileTypeWithDescriptors(), FileType.class, ftd->ftd.fileType);
  }

  @ApiStatus.Internal
  public @NotNull List<FileTypeWithDescriptor> getRegisteredFileTypeWithDescriptors() {
    instantiatePendingFileTypes();
    return getAllFileTypeWithDescriptors();
  }

  @Override
  public @NotNull String getExtension(@NotNull String fileName) {
    return FileUtilRt.getExtension(fileName);
  }

  @Override
  public @NotNull String getIgnoredFilesList() {
    Set<String> masks = ignoredPatterns.getIgnoreMasks();
    return masks.isEmpty() ? "" : String.join(";", masks);
  }

  @Override
  public void setIgnoredFilesList(@NotNull String list) {
    makeFileTypesChange("ignored files list updated: " + list, () -> {
      clearIgnoredFileCache();
      ignoredPatterns.setIgnoreMasks(list);
    });
  }

  @Override
  public boolean isIgnoredFilesListEqualToCurrent(@NotNull String list) {
    Set<String> tempSet = new HashSet<>(list.length()/3);
    StringTokenizer tokenizer = new StringTokenizer(list, ";");
    while (tokenizer.hasMoreTokens()) {
      tempSet.add(tokenizer.nextToken());
    }
    return tempSet.equals(ignoredPatterns.getIgnoreMasks());
  }

  @Override
  public boolean isFileIgnored(@NotNull String name) {
    return ignoredPatterns.isIgnored(name);
  }

  @Override
  public boolean isFileIgnored(@NotNull VirtualFile file) {
    return myIgnoredFileCache.isFileIgnored(file);
  }

  @Override
  public @NotNull List<FileNameMatcher> getAssociations(@NotNull FileType type) {
    instantiatePendingFileTypeByName(type.getName());
    return withReadLock(() -> patternsTable.getAssociations(FileTypeWithDescriptor.allFor(type)));
  }

  @Override
  public void associate(@NotNull FileType type, @NotNull FileNameMatcher matcher) {
    associate(detectPluginDescriptor(type), matcher, true);
  }

  @ApiStatus.Internal
  public static @NotNull FileTypeWithDescriptor detectPluginDescriptor(@NotNull FileType type) {
    PluginDescriptor pluginDescriptor = PluginUtils.getPluginDescriptorOrPlatformByClassName(type.getClass().getName());
    if (pluginDescriptor == null) pluginDescriptor = coreIdeaPluginDescriptor();
    return new FileTypeWithDescriptor(type, pluginDescriptor);
  }

  private static @NotNull FileType getFileTypeOrUnknown(@Nullable FileTypeWithDescriptor ftd) {
    return ftd == null ? UnknownFileType.INSTANCE : ftd.fileType();
  }

  @Override
  public void removeAssociation(@NotNull FileType type, @NotNull FileNameMatcher matcher) {
    removeAssociation(detectPluginDescriptor(type), matcher, true);
  }

  @Override
  public void fireBeforeFileTypesChanged() {
    FileTypeEvent event = new FileTypeEvent(this, null, null, null);
    ApplicationManager.getApplication().getMessageBus().syncPublisher(TOPIC).beforeFileTypesChanged(event);
  }

  @Override
  public void fireFileTypesChanged() {
    fireFileTypesChanged(null, null);
  }

  @Override
  public void makeFileTypesChange(@NotNull String debugReasonMessage, @NotNull Runnable command) {
    PluginId pluginId = PluginUtil.getInstance().findPluginId(new Throwable());
    LOG.info("File types changed: " + debugReasonMessage + (pluginId != null ? ". Caused by plugin '" + pluginId.getIdString() + "'." : ""));
    fireBeforeFileTypesChanged();
    try {
      command.run();
    }
    finally {
      fireFileTypesChanged();
    }
  }

  private void fireFileTypesChanged(@Nullable FileType addedFileType, @Nullable FileType removedFileType) {
    fireFileTypesChanged(new FileTypeEvent(this, addedFileType, removedFileType, null));
  }

  private void fireFileTypesChanged(@NotNull FileTypeEvent event) {
    detectionService.clearCaches();
    CachedFileType.clearCache();
    List<FileTypeEvent> deferred = myDeferredFileTypeEvents;
    if (deferred == null) {
      ApplicationManager.getApplication().getMessageBus().syncPublisher(TOPIC).fileTypesChanged(event);
    }
    else {
      STD_FILE_TYPES_UPDATER.fileTypesChanged(event);
      deferred.add(event);
    }
  }

  /**
   * Defers file type notifications until the token finishes.
   * File type cache invalidation and legacy field updates remain immediate.
   * Call this method in an EDT write action. Finish the token in a write action.
   */
  @ApiStatus.Internal
  public @NotNull AccessToken deferFileTypesChanged() {
    ThreadingAssertions.assertEventDispatchThread();
    ThreadingAssertions.assertWriteAccess();
    if (myDeferredFileTypeEvents != null) {
      return AccessToken.EMPTY_ACCESS_TOKEN;
    }
    List<FileTypeEvent> deferred = new ArrayList<>();
    myDeferredFileTypeEvents = deferred;
    return AccessToken.create(() -> {
      ThreadingAssertions.assertWriteAccess();
      if (myDeferredFileTypeEvents != deferred) {
        return;
      }
      myDeferredFileTypeEvents = null;
      try {
        FileTypeListener publisher = ApplicationManager.getApplication().getMessageBus().syncPublisher(TOPIC);
        for (FileTypeEvent event : deferred) {
          publisher.fileTypesChanged(event);
        }
      }
      finally {
        deferred.clear();
      }
    });
  }

  @Override
  public void loadState(@NotNull Element state) {
    int savedVersion = StringUtilRt.parseInt(state.getAttributeValue(ATTRIBUTE_VERSION), 0);

    for (Element element : state.getChildren()) {
      if (ELEMENT_IGNORE_FILES.equals(element.getName())) {
        ignoredPatterns.setIgnoreMasks(Strings.notNullize(element.getAttributeValue(ATTRIBUTE_LIST)));
      }
      else if (ELEMENT_EXTENSION_MAP.equals(element.getName())) {
        readGlobalMappings(element, false);
      }
    }

    migrateFromOldVersion(savedVersion);

    clearIgnoredFileCache();

    detectionService.loadState(state);
  }

  void clearIgnoredFileCache() {
    myIgnoredFileCache.clearCache();
  }

  private void migrateFromOldVersion(int savedVersion) {
    if (savedVersion < 4) {
      if (savedVersion == 0) {
        addIgnore(".svn");
      }

      if (savedVersion < 2) {
        restoreStandardFileExtensions();
      }

      addIgnore("*.pyc");
      addIgnore("*.pyo");
      addIgnore(".git");
    }

    if (savedVersion < 6) {
      addIgnore("_svn");
    }

    if (savedVersion < 7) {
      addIgnore(".hg");
    }

    if (savedVersion < 8) {
      addIgnore("*~");
    }

    if (savedVersion < 9) {
      addIgnore("__pycache__");
    }

    if (savedVersion < 11) {
      addIgnore("*.rbc");
    }

    if (savedVersion < 13) {
      // we want *.lib back since it's an important user artifact for CLion, also for IDEA project itself, since we have some libs.
      unignoreMask("*.lib");
    }

    if (savedVersion < 15) {
      // we want .bundle back, bundler keeps useful data there
      unignoreMask(".bundle");
    }

    if (savedVersion < 16) {
      // we want .tox back to allow users to select interpreters from it
      unignoreMask(".tox");
    }

    if (savedVersion < 17) {
      addIgnore("*.rbc");
    }

    if (savedVersion < 18) {
      // we want .hprof back, we can open it in our profiler
      unignoreMask("*.hprof");
    }

    if (savedVersion < 19) {
      addIgnore(".mypy_cache");
      addIgnore(".ruff_cache");
      addIgnore(".pytest_cache");
    }
  }

  private void unignoreMask(@NotNull String maskToRemove) {
    Set<String> masks = new LinkedHashSet<>(ignoredPatterns.getIgnoreMasks());
    masks.remove(maskToRemove);

    ignoredPatterns.clearPatterns();
    for (String each : masks) {
      ignoredPatterns.addIgnoreMask(each);
    }
  }

  private void readGlobalMappings(@NotNull Element e, boolean isAddToInit) {
    removedMappingTracker.load(e);

    for (Pair<FileNameMatcher, String> association : AbstractFileType.readAssociations(e)) {
      String fileTypeName = association.getSecond();
      FileNameMatcher matcher = association.getFirst();
      FileTypeWithDescriptor ftd = getFileTypeWithDescriptorByName(fileTypeName);
      FileType type = ftd == null ? null : ftd.fileType();
      FileTypeBean pendingFileTypeBean = pendingAssociations.findAssociatedFileType(matcher);
      if (pendingFileTypeBean != null) {
        instantiateFileTypeBean(pendingFileTypeBean);
      }

      if (type == null) {
        unresolvedMappings.put(matcher, fileTypeName);
      }
      else {
        if (PlainTextFileType.INSTANCE.equals(type)) {
          FileTypeWithDescriptor textFtd = patternsTable.findAssociatedFileType(matcher);
          FileType newFileType = textFtd==null? null: textFtd.fileType();
          if (newFileType != null && newFileType != PlainTextFileType.INSTANCE && newFileType != UnknownFileType.INSTANCE) {
            removedMappingTracker.add(matcher, newFileType.getName(), false);
          }
        }
        associate(ftd, matcher, false);
        if (isAddToInit) {
          initialAssociations.addAssociation(matcher, type);
        }
      }
    }

    Map<String, String> hashBangs = readHashBangs(e);
    registerHashBangs(hashBangs, isAddToInit);

    for (RemovedMappingTracker.RemovedMapping mapping : removedMappingTracker.getRemovedMappings()) {
      FileTypeWithDescriptor ftd = getFileTypeWithDescriptorByName(mapping.getFileTypeName());
      if (ftd != null) {
        removeAssociation(ftd, mapping.getFileNameMatcher(), false);
      }
    }
  }

  private void registerHashBangs(@NotNull Map<String, String> hashBangs, boolean isAddToInit) {
    for (Map.Entry<String, String> entry : hashBangs.entrySet()) {
      String hashBang = entry.getKey();
      String typeName = entry.getValue();
      FileTypeWithDescriptor ftd = getFileTypeWithDescriptorByName(typeName);
      if (ftd == null) {
        unresolvedHashBangs.put(hashBang, typeName);
      }
      else {
        patternsTable.addHashBangPattern(hashBang, ftd);
        if (isAddToInit) {
          initialAssociations.addHashBangPattern(hashBang, ftd.fileType());
        }
      }
    }
  }

  private static @NotNull Map<String, String> readHashBangs(@NotNull Element e) {
    List<Element> children = e.getChildren("hashBang");
    Map<String, String> result = new HashMap<>();
    for (Element hashBangTag : children) {
      String typeName = hashBangTag.getAttributeValue("type");
      if (typeName == null) continue;
      String hashBangPattern = hashBangTag.getAttributeValue("value");
      if (hashBangPattern == null) continue;
      result.put(hashBangPattern, typeName);
    }
    return result;
  }

  private void addIgnore(@NotNull String ignoreMask) {
    ignoredPatterns.addIgnoreMask(ignoreMask);
  }

  private void restoreStandardFileExtensions() {
    for (String name : FILE_TYPES_WITH_PREDEFINED_EXTENSIONS) {
      StandardFileType stdFileType = standardFileTypes.get(name);
      if (stdFileType != null) {
        FileType fileType = stdFileType.fileType;
        for (FileNameMatcher matcher : patternsTable.getAssociations(FileTypeWithDescriptor.allFor(fileType))) {
          FileType defaultFileType = initialAssociations.findAssociatedFileType(matcher);
          if (defaultFileType != null && defaultFileType != fileType) {
            removeAssociation(coreDescriptorFor(fileType), matcher, false);
            associate(coreDescriptorFor(defaultFileType), matcher, false);
          }
        }

        for (FileNameMatcher matcher : initialAssociations.getAssociations(fileType)) {
          associate(coreDescriptorFor(fileType), matcher, false);
        }
      }
    }
  }

  @Override
  @ApiStatus.Internal
  public @NotNull Element getState() {
    return withReadLock(() -> {
      Element state = new Element("state");

      List<String> ignoreFiles = new ArrayList<>(ignoredPatterns.getIgnoreMasks());
      ignoreFiles.sort(null);
      if (!isEqualToDefaultIgnoreMasks(ignoreFiles)) {
        // empty means empty list - we need to distinguish null and empty to apply or not to apply default value
        state.addContent(new Element(ELEMENT_IGNORE_FILES).setAttribute(ATTRIBUTE_LIST, String.join(";", ignoreFiles)));
      }

      Element extensionMap = new Element(ELEMENT_EXTENSION_MAP);

      List<FileTypeWithDescriptor> notExternalizableFileTypes = new ArrayList<>();
      for (FileTypeWithDescriptor fileTypeDescriptor: getAllFileTypeWithDescriptors()) {
        if (!(fileTypeDescriptor.fileType() instanceof AbstractFileType) || defaultTypes.contains(fileTypeDescriptor)) {
          notExternalizableFileTypes.add(fileTypeDescriptor);
        }
      }
      if (!notExternalizableFileTypes.isEmpty()) {
        notExternalizableFileTypes.sort(Comparator.comparing(it -> it.fileType().getName()));
        for (FileTypeWithDescriptor ftd : notExternalizableFileTypes) {
          writeExtensionsMap(extensionMap, ftd, true);
        }
      }

      // https://youtrack.jetbrains.com/issue/IDEA-138366
      removedMappingTracker.save(extensionMap);

      if (!unresolvedMappings.isEmpty()) {
        List<Map.Entry<FileNameMatcher, String>> entries = new ArrayList<>(unresolvedMappings.entrySet());
        entries.sort(Comparator.comparing(e -> e.getKey().getPresentableString()));
        for (Map.Entry<FileNameMatcher, String> entry : entries) {
          FileNameMatcher fileNameMatcher = entry.getKey();
          String typeName = entry.getValue();
          Element content = AbstractFileType.writeMapping(typeName, fileNameMatcher, true);
          if (content != null) {
            extensionMap.addContent(content);
          }
        }
      }
      if (!unresolvedHashBangs.isEmpty()) {
        List<Map.Entry<String, String>> entries = new ArrayList<>(unresolvedHashBangs.entrySet());
        entries.sort(Map.Entry.comparingByKey());

        for (Map.Entry<String, String> entry : entries) {
          String pattern = entry.getKey();
          String typeName = entry.getValue();
          writeHashBang(extensionMap, pattern, typeName);
        }
      }

      if (!extensionMap.getChildren().isEmpty()) {
        state.addContent(extensionMap);
      }

      if (!state.getChildren().isEmpty()) {
        state.setAttribute(ATTRIBUTE_VERSION, String.valueOf(VERSION));
      }

      return state;
    });
  }

  private static boolean isEqualToDefaultIgnoreMasks(@NotNull List<String> newList) {
    if (newList.size() != DEFAULT_IGNORED.size()) {
      return false;
    }

    for (int i = 0, n = DEFAULT_IGNORED.size(); i < n; i++) {
      if (!DEFAULT_IGNORED.get(i).equalsIgnoreCase(newList.get(i))) {
        return false;
      }
    }
    return true;
  }

  private void writeExtensionsMap(@NotNull Element extensionMap, @NotNull FileTypeWithDescriptor ftd, boolean specifyTypeName) {
    FileType type = ftd.fileType();
    List<FileNameMatcher> associations = patternsTable.getAssociations(ftd);
    Set<FileNameMatcher> defaultAssociations = new HashSet<>(initialAssociations.getAssociations(type));

    for (FileNameMatcher matcher : associations) {
      boolean isDefaultAssociationContains = defaultAssociations.remove(matcher);
      if (!isDefaultAssociationContains && shouldSave(type)) {
        Element content = AbstractFileType.writeMapping(type.getName(), matcher, specifyTypeName);
        if (content != null) {
          extensionMap.addContent(content);
        }
      }
    }
    List<String> readOnlyHashBangs = initialAssociations.getHashBangPatterns(type);
    List<String> hashBangPatterns = patternsTable.getHashBangPatterns(ftd);
    for (String hashBangPattern : ContainerUtil.sorted(hashBangPatterns)) {
      if (!readOnlyHashBangs.contains(hashBangPattern)) {
        writeHashBang(extensionMap, hashBangPattern, type.getName());
      }
    }
    List<FileNameMatcher> removedMappings = removedMappingTracker.getMappingsForFileType(type.getName());
    // do not store removed mappings which are going to be stored anyway via RemovedMappingTracker.save()
    defaultAssociations.removeIf(matcher -> removedMappings.contains(matcher));
    removedMappingTracker.saveRemovedMappingsForFileType(extensionMap, type.getName(), defaultAssociations, specifyTypeName);
  }

  private static void writeHashBang(@NotNull Element extensionMap, @NotNull String hashBangPattern, @NotNull String typeName) {
    Element hashBangTag = new Element("hashBang");
    hashBangTag.setAttribute("value", hashBangPattern);
    hashBangTag.setAttribute("type", typeName);
    extensionMap.addContent(hashBangTag);
  }

  private FileTypeWithDescriptor getFileTypeWithDescriptorByName(@NotNull String name) {
    instantiatePendingFileTypeByName(name);
    return withReadLock(() -> schemeManager.findSchemeByName(name));
  }

  private static @NotNull List<FileNameMatcher> parseExtensions(@NotNull Object context, @NotNull String semicolonDelimitedExtensions) {
    return parse(context, semicolonDelimitedExtensions, ext -> new ExtensionFileNameMatcher(ext));
  }

  private static @NotNull List<FileNameMatcher> parse(@NotNull Object context,
                                                      @NotNull String semicolonDelimitedTokens,
                                                      @NotNull Function<? super String, ? extends FileNameMatcher> matcherFactory) {
    if (semicolonDelimitedTokens.isEmpty()) {
      return Collections.emptyList();
    }

    StringTokenizer tokenizer = new StringTokenizer(semicolonDelimitedTokens, FileTypeConsumer.EXTENSION_DELIMITER, false);
    List<FileNameMatcher> list = new ArrayList<>(StringUtil.countChars(semicolonDelimitedTokens, ';')+1);
    while (tokenizer.hasMoreTokens()) {
      String ext = tokenizer.nextToken().trim();
      if (ext.isEmpty()) {
        throw new InvalidDataException("Token must not be empty but got: '"+semicolonDelimitedTokens+"' in "+context);
      }
      list.add(matcherFactory.apply(ext));
    }
    return list;
  }

  /**
   * Registers a standard file type without calling `notifyListeners` on any change event.
   */
  private void registerFileTypeWithoutNotification(@NotNull FileType newFileType,
                                                   @NotNull PluginDescriptor newPluginDescriptor,
                                                   @NotNull List<? extends FileNameMatcher> newMatchers,
                                                   @NotNull PluginAdvertiserExtensionsStateService pluginAdvertiserExtensionsStateService,
                                                   boolean addScheme) {
    FileTypeWithDescriptor newFtd = new FileTypeWithDescriptor(newFileType, newPluginDescriptor);
    if (addScheme) {
      FileTypeWithDescriptor oldFileType = schemeManager.findSchemeByName(newFileType.getName());
      if (oldFileType != null) {
        if (!(oldFileType.fileType() instanceof AbstractFileType)) {
          throw new IllegalArgumentException(newFileType + " already registered");
        }
        removeFromDuplicates(oldFileType.fileType(), oldFileType.pluginDescriptor());
      }
      schemeManager.addScheme(newFtd);
      pendingFileTypes.remove(newFileType.getName());
      pendingAssociations.removeAllAssociations(bean -> bean.name.equals(newFileType.getName()));
      checkFileTypeNamesUniqueness(newFtd);
    }
    List<FileNameMatcher> mappingsRemovedFromNew = removedMappingTracker.getMappingsForFileType(newFileType.getName());
    for (FileNameMatcher newMatcher : newMatchers) {
      if (mappingsRemovedFromNew.contains(newMatcher)) {
        continue;
      }

      FileTypeWithDescriptor oldFtd = patternsTable.findAssociatedFileType(newMatcher);
      List<FileNameMatcher> mappingsRemovedFromOld = oldFtd == null ? Collections.emptyList() : removedMappingTracker.getMappingsForFileType(oldFtd.getName());
      ConflictingFileTypeMappingTracker.ResolveConflictResult result;
      if (mappingsRemovedFromOld.contains(newMatcher)) {
        // no conflict really, new file type wins because removedMapping explicitly said "remove newMatcher from old file type"
        result = new ConflictingFileTypeMappingTracker.ResolveConflictResult(newFtd, "", "", true);
      }
      else {
        result = conflictingMappingTracker.warnAndResolveConflict(this, newMatcher, oldFtd, newFtd);
        if (oldFtd != null) {
          LOG.debug(newMatcher + " had a conflict between " + oldFtd + " and " + newFtd + " and the winner is ... ... ... " + result);
        }
      }
      if (!result.approved() && conflictResultConsumer != null) {
        conflictResultConsumer.accept(result);
      }
      FileTypeWithDescriptor resolvedFtd = result.resolved();
      FileType oldFileType = oldFtd == null ? null : oldFtd.fileType();
      if (!resolvedFtd.equals(oldFtd)) {
        patternsTable.addAssociation(newMatcher, resolvedFtd);
        if (result.approved() && oldFileType != null) {
          removedMappingTracker.add(newMatcher, oldFileType.getName(), true);
        }
      }
      else if (oldFileType instanceof AbstractFileType && result.approved()) {
        patternsTable.addAssociation(newMatcher, newFtd);
      }

      initialAssociations.addAssociation(newMatcher, newFileType);
    }

    if (newFileType instanceof FileTypeIdentifiableByVirtualFile) {
      specialFileTypes = ArrayUtil.append(specialFileTypes, (FileTypeIdentifiableByVirtualFile)newFileType, FileTypeIdentifiableByVirtualFile.ARRAY_FACTORY);
    }

    pluginAdvertiserExtensionsStateService.registerLocalPlugin(newMatchers, newPluginDescriptor);
  }

  private void checkFileTypeNamesUniqueness(@NotNull FileTypeWithDescriptor newDescriptor) {
    fileTypesPerPlugin.computeIfAbsent(newDescriptor.pluginDescriptor(), _ -> ConcurrentHashMap.newKeySet()).add(newDescriptor);
    if (ApplicationManager.getApplication().isUnitTestMode()) {
      checkUnique();
    }
    else {
      checkDuplicatedAlarm.tryEmit(Unit.INSTANCE);
    }
  }

  private void checkUnique() {
    for (Map.Entry<PluginDescriptor, Set<FileTypeWithDescriptor>> entry : fileTypesPerPlugin.entrySet()) {
      checkUnique(entry.getValue());
    }
  }

  private static void checkUnique(@NotNull Set<FileTypeWithDescriptor> descriptors) {
    ConcurrentHashMap<String, FileTypeWithDescriptor> names = new ConcurrentHashMap<>();
    ConcurrentHashMap<String, FileTypeWithDescriptor> displayNames = new ConcurrentHashMap<>();
    ConcurrentHashMap<String, FileTypeWithDescriptor> descriptions = new ConcurrentHashMap<>();
    for (FileTypeWithDescriptor descriptor : descriptors) {
      checkUnique(descriptor, names, "getName", FileType::getName);
      checkUnique(descriptor, displayNames, "getDisplayName", FileType::getDisplayName);
      checkUnique(descriptor, descriptions, "getDescription", FileType::getDescription);
    }
  }

  // check that method "getter" returns unique strings across all file types
  private static void checkUnique(@NotNull FileTypeWithDescriptor newFileTypeWithDescriptor,
                                  @NotNull Map<? super String, FileTypeWithDescriptor> names,
                                  @NotNull String getterName,
                                  @NotNull Function<? super FileType, String> nameExtractor) {
    FileType newFileType = newFileTypeWithDescriptor.fileType();
    String name = nameExtractor.apply(newFileType);
    FileTypeWithDescriptor prevFileTypeWithDescriptor = names.put(name, newFileTypeWithDescriptor);
    if (prevFileTypeWithDescriptor != null && (prevFileTypeWithDescriptor.fileType() instanceof AbstractFileType) == (newFileType instanceof AbstractFileType)) {
      // should be able to override AbstractFileType silently
      String error = "\n" + prevFileTypeWithDescriptor + " (" + prevFileTypeWithDescriptor.fileType().getClass() + ") and" +
                     "\n" + newFileTypeWithDescriptor + " (" + newFileType.getClass() + ")\n" +
                     " both have the same ." + getterName + "(): '" + name + "'. " +
                     "Please override either one's " + getterName + "() to something unique.";
      PluginDescriptor pluginToBlame = prevFileTypeWithDescriptor.pluginDescriptor().isBundled() ? newFileTypeWithDescriptor.pluginDescriptor()
                                                                                                 : prevFileTypeWithDescriptor.pluginDescriptor();
      if (prevFileTypeWithDescriptor.pluginDescriptor().isBundled() || newFileTypeWithDescriptor.pluginDescriptor().isBundled()) {
        // file type from the plugin conflicts with a bundled file type
        LOG.error(new PluginException(error, pluginToBlame.getPluginId()));
      }
      else {
        // two plugins conflict between themselves (or one plugin has multiple personality disordered file types); we wash our hands in this case
        LOG.warn(new PluginException(error, pluginToBlame.getPluginId()));
      }
    }
  }

  private void bindUnresolvedMappings(@NotNull StandardFileType standardFileType) {
    for (FileNameMatcher matcher : new ArrayList<>(unresolvedMappings.keySet())) {
      String name = unresolvedMappings.get(matcher);
      if (standardFileType.fileType.getName().equals(name)) {
        patternsTable.addAssociation(matcher, standardFileType.getDescriptor());
        unresolvedMappings.remove(matcher);
      }
    }

    for (FileNameMatcher matcher : removedMappingTracker.getMappingsForFileType(standardFileType.fileType.getName())) {
      removeAssociation(FileTypeWithDescriptor.allFor(standardFileType.fileType), matcher, false);
    }
  }

  @ApiStatus.Internal
  public static @NotNull FileTypeWithDescriptor coreDescriptorFor(@NotNull FileType fileType) {
    return new FileTypeWithDescriptor(fileType, coreIdeaPluginDescriptor());
  }

  private @NotNull FileType loadFileType(@NotNull Object context,
                                         @NotNull Element typeElement,
                                         @NotNull PluginDescriptor pluginDescriptor,
                                         @NotNull PluginAdvertiserExtensionsStateService pluginAdvertiserExtensionsStateService,
                                         boolean isDefault) {
    String fileTypeName = typeElement.getAttributeValue(ATTRIBUTE_NAME);

    String extensionsStr = ObjectUtils.notNull(typeElement.getAttributeValue("extensions"), "");
    if (isDefault && !extensionsStr.isEmpty()) {
      // todo support wildcards
      extensionsStr = filterAlreadyRegisteredExtensions(extensionsStr);
    }

    FileTypeWithDescriptor ftd = isDefault && fileTypeName != null ? getFileTypeWithDescriptorByName(fileTypeName) : null;
    if (ftd != null) {
      return ftd.fileType();
    }

    Element element = typeElement.getChild(AbstractFileType.ELEMENT_HIGHLIGHTING);
    UserFileType<?> type;
    if (element == null) {
      type = UserBinaryFileType.INSTANCE;
    }
    else {
      SyntaxTable table = AbstractFileType.readSyntaxTable(element);
      type = new AbstractFileType(table);
      ((AbstractFileType)type).initSupport();
    }

    @NlsSafe String fileTypeDescr = typeElement.getAttributeValue(ATTRIBUTE_DESCRIPTION);
    if (isDefault && fileTypeDescr != null && fileTypeDescr.contains("syntax highlighting only")) {
      fileTypeDescr = fileTypeDescr.replace("syntax highlighting only", FileTypesBundle.message("filetype.default.syntax.highlighting.only.description"));
    }
    myPendingInitializationLock.writeLock().lock();
    try {
      String iconPath = typeElement.getAttributeValue("icon");
      setFileTypeAttributes(type, fileTypeName, fileTypeDescr, iconPath);
      registerFileTypeWithoutNotification(type,
                                          pluginDescriptor,
                                          parseExtensions(context, extensionsStr),
                                          pluginAdvertiserExtensionsStateService,
                                          isDefault);

      if (isDefault) {
        defaultTypes.add(new FileTypeWithDescriptor(type, pluginDescriptor));
        if (type instanceof ExternalizableFileType) {
          ((ExternalizableFileType)type).markDefaultSettings();
        }
      }
      else {
        Element extensions = typeElement.getChild(ELEMENT_EXTENSION_MAP);
        if (extensions != null) {
          FileTypeWithDescriptor newFtd = new FileTypeWithDescriptor(type, pluginDescriptor);
          for (Pair<FileNameMatcher, String> association : AbstractFileType.readAssociations(extensions)) {
            associate(newFtd, association.getFirst(), false);
          }
          for (RemovedMappingTracker.RemovedMapping removedAssociation : RemovedMappingTracker.readRemovedMappings(extensions)) {
            removeAssociation(newFtd, removedAssociation.getFileNameMatcher(), false);
          }
        }
      }
      return type;
    }
    finally {
      myPendingInitializationLock.writeLock().unlock();
    }
  }

  private @NotNull String filterAlreadyRegisteredExtensions(@NotNull String semicolonDelimited) {
    StringTokenizer tokenizer = new StringTokenizer(semicolonDelimited, FileTypeConsumer.EXTENSION_DELIMITER, false);
    StringBuilder builder = null;
    while (tokenizer.hasMoreTokens()) {
      String extension = tokenizer.nextToken().trim();
      if (pendingAssociations.findByExtension(extension) == null && getFileTypeByExtension(extension) == UnknownFileType.INSTANCE) {
        if (builder == null) {
          builder = new StringBuilder();
        }
        else if (!builder.isEmpty()) {
          builder.append(FileTypeConsumer.EXTENSION_DELIMITER);
        }
        builder.append(extension);
      }
    }
    return builder == null ? "" : builder.toString();
  }

  private static void setFileTypeAttributes(@NotNull UserFileType<?> fileType,
                                            @Nullable String name,
                                            @Nullable @NlsContexts.Label String description,
                                            @Nullable String iconPath) {
    if (!Strings.isEmptyOrSpaces(iconPath)) {
      fileType.setIconPath(iconPath);
    }
    if (description != null) {
      fileType.setDescription(description);
    }
    if (name != null) {
      fileType.setName(name);
    }
  }

  private static boolean shouldSave(@NotNull FileType fileType) {
    return fileType != UnknownFileType.INSTANCE && !fileType.isReadOnly();
  }

  @ApiStatus.Internal
  public @NotNull FileTypeAssocTable<FileTypeWithDescriptor> getExtensionMap() {
    instantiatePendingFileTypes();
    return patternsTable;
  }

  @ApiStatus.Internal
  public void setPatternsTable(@NotNull Set<FileTypeWithDescriptor> fileTypes, @NotNull FileTypeAssocTable<FileTypeWithDescriptor> assocTable) {
    Map<FileNameMatcher, FileTypeWithDescriptor> removedMappings = getExtensionMap().getRemovedMappings(assocTable, fileTypes);
    String message = "set patterns table called: file types " + fileTypes + ", ass. table:" + assocTable;
    makeFileTypesChange(message, () -> {
      for (FileTypeWithDescriptor existing : getRegisteredFileTypeWithDescriptors()) {
        if (!fileTypes.contains(existing)) {
          schemeManager.removeScheme(existing);
        }
      }
      for (FileTypeWithDescriptor ftd : fileTypes) {
        schemeManager.addScheme(ftd);
        if (ftd.fileType() instanceof AbstractFileType) {
          ((AbstractFileType)ftd.fileType()).initSupport();
        }
      }
      patternsTable = assocTable.copy();
    });

    removedMappingTracker.removeIf(mapping -> {
      String fileTypeName = mapping.getFileTypeName();
      FileTypeWithDescriptor fileType = getFileTypeWithDescriptorByName(fileTypeName);
      FileNameMatcher matcher = mapping.getFileNameMatcher();
      return fileType != null && assocTable.isAssociatedWith(fileType, matcher);
    });
    for (Map.Entry<FileNameMatcher, FileTypeWithDescriptor> entry : removedMappings.entrySet()) {
      removedMappingTracker.add(entry.getKey(), entry.getValue().fileType().getName(), true);
    }
  }

  void associate(@NotNull FileTypeWithDescriptor ftd, @NotNull FileNameMatcher matcher, boolean fireChange) {
    FileType fileType = ftd.fileType();
    // delete "this matcher is removed from this file type" record
    removedMappingTracker.removeIf(mapping -> matcher.equals(mapping.getFileNameMatcher()) && fileType.getName().equals(mapping.getFileTypeName()));
    if (!patternsTable.isAssociatedWith(ftd, matcher)) {
      Runnable command = () -> patternsTable.addAssociation(matcher, ftd);
      if (fireChange) {
        makeFileTypesChange("file type '" + ftd.fileType() + "' associated with '" + matcher + "'", command);
      }
      else {
        command.run();
      }
    }
  }

  private void removeAssociation(@NotNull FileTypeWithDescriptor ftd, @NotNull FileNameMatcher matcher, boolean fireChange) {
    if (patternsTable.isAssociatedWith(ftd, matcher)) {
      Runnable command = () -> patternsTable.removeAssociation(matcher, ftd);
      if (fireChange) {
        makeFileTypesChange("file type '" + ftd.fileType() + "' association with '" + matcher + "' has been removed", command);
      }
      else {
        command.run();
      }
    }
  }

  @Override
  public FileType getKnownFileTypeOrAssociate(@NotNull VirtualFile file, @NotNull Project project) {
    return FileTypeChooser.getKnownFileTypeOrAssociate(file, project);
  }

  private void registerReDetectedMappings(@NotNull StandardFileType pair) {
    myPendingInitializationLock.writeLock().lock();
    try {
      FileType fileType = pair.fileType;
      if (fileType == PlainTextFileType.INSTANCE) return;
      for (FileNameMatcher matcher : pair.matchers) {
        registerReDetectedMapping(fileType.getName(), matcher);
        if (matcher instanceof ExtensionFileNameMatcher extMatcher) {
          // also check the exact file name matcher
          registerReDetectedMapping(fileType.getName(), new ExactFileNameMatcher("." + extMatcher.getExtension()));
        }
      }
    }
    finally {
      myPendingInitializationLock.writeLock().unlock();
    }
  }

  private void registerReDetectedMapping(@NotNull String fileTypeName, @NotNull FileNameMatcher matcher) {
    String typeName = unresolvedMappings.get(matcher);
    if (typeName != null && !typeName.equals(fileTypeName)) {
      if (!removedMappingTracker.hasRemovedMapping(matcher)) {
        removedMappingTracker.add(matcher, fileTypeName, false);
      }
      unresolvedMappings.remove(matcher);
      tryToResolveMapping(typeName, matcher);
    }
  }

  private <T, E extends Throwable> T withReadLock(@NotNull ThrowableComputable<T, E> computable) throws E {
    return ConcurrencyUtil.withLock(myPendingInitializationLock.readLock(), computable);
  }

  @VisibleForTesting
  @ApiStatus.Internal
  public @NotNull RemovedMappingTracker getRemovedMappingTracker() {
    return removedMappingTracker;
  }

  @ApiStatus.Internal
  public PluginDescriptor findPluginDescriptor(@NotNull FileType fileType) {
    for (FileTypeWithDescriptor ftd : getAllFileTypeWithDescriptors()) {
      if (ftd.fileType().equals(fileType)) {
        return ftd.pluginDescriptor();
      }
    }
    return null;
  }

  private final class PluginFileTypeConsumer implements FileTypeConsumer {
    private final PluginDescriptor myPluginDescriptor;

    PluginFileTypeConsumer(@NotNull PluginDescriptor pluginDescriptor) {
      myPluginDescriptor = pluginDescriptor;
    }

    @Override
    public void consume(@NotNull FileType fileType) {
      register(fileType, myPluginDescriptor, parseExtensions("filetypes.xml/" + fileType.getName(), fileType.getDefaultExtension()));
    }

    @Override
    public void consume(@NotNull FileType fileType, @NotNull String semicolonDelimitedExtensions) {
      register(fileType, myPluginDescriptor, parseExtensions("filetypes.xml/" + fileType.getName(), semicolonDelimitedExtensions));
    }

    @Override
    public void consume(@NotNull FileType fileType, FileNameMatcher @NotNull ... matchers) {
      register(fileType, myPluginDescriptor, Arrays.asList(matchers));
    }

    @Override
    public FileType getStandardFileTypeByName(@NotNull String name) {
      StandardFileType type = standardFileTypes.get(name);
      return type != null ? type.fileType : null;
    }

    private void register(@NotNull FileType fileType,
                          @NotNull PluginDescriptor pluginDescriptor,
                          @NotNull List<FileNameMatcher> fileNameMatchers) {
      String typeName = fileType.getName();
      instantiatePendingFileTypeByName(typeName);
      for (FileNameMatcher matcher : fileNameMatchers) {
        FileTypeBean pendingTypeByMatcher = pendingAssociations.findAssociatedFileType(matcher);
        if (pendingTypeByMatcher != null) {
          PluginId pluginId = pendingTypeByMatcher.getPluginId();
          if (PluginManagerCore.CORE_ID.equals(pluginId)) {
            instantiateFileTypeBean(pendingTypeByMatcher);
          }
        }
      }

      StandardFileType type = standardFileTypes.get(typeName);
      if (type == null) {
        PluginAdvertiserExtensionsStateService pluginAdvertiserExtensionsStateService =
          PluginAdvertiserExtensionsStateService.Companion.getInstance();
        standardFileTypes.put(typeName, new StandardFileType(fileType, pluginDescriptor, fileNameMatchers));
        registerFileTypeWithoutNotification(fileType, pluginDescriptor, fileNameMatchers, pluginAdvertiserExtensionsStateService, true);
      }
      else {
        type.matchers.addAll(fileNameMatchers);
        for (FileNameMatcher matcher : fileNameMatchers) {
          patternsTable.addAssociation(matcher, type.getDescriptor());
        }
      }
    }
  }

  @TestOnly
  @ApiStatus.Internal
  public void setConflictResultConsumer(@Nullable Consumer<? super ConflictingFileTypeMappingTracker.ResolveConflictResult> consumer) {
    if (!ApplicationManager.getApplication().isUnitTestMode()) throw new IllegalStateException();
    conflictResultConsumer = consumer;
  }

  @Override
  @ApiStatus.Internal
  public String toString() {
    return super.toString() + " FileTypeManagerImpl{" +
           "myDetectionService=" + detectionService +
           ", CACHED=" + CACHED +
           ", defaultTypes=" + defaultTypes +
           ", specialFileTypes=" + Arrays.toString(specialFileTypes) +
           ", patternsTable=" + patternsTable +
           ", ignoredPatterns=" + ignoredPatterns +
           ", myIgnoredFileCache=" + myIgnoredFileCache +
           ", initialAssociations=" + initialAssociations +
           ", unresolvedMappings=" + unresolvedMappings +
           ", unresolvedHashBangs=" + unresolvedHashBangs +
           ", removedMappingTracker=" + removedMappingTracker +
           ", conflictingMappingTracker=" + conflictingMappingTracker +
           ", pendingFileTypes=" + pendingFileTypes +
           ", pendingAssociations=" + pendingAssociations +
           ", myPendingInitializationLock=" + myPendingInitializationLock +
           ", fileTypesPerPlugin=" + fileTypesPerPlugin +
           ", checkDuplicatedAlarm=" + checkDuplicatedAlarm +
           ", conflictResultConsumer=" + conflictResultConsumer +
           ", standardFileTypes=" + standardFileTypes +
           ", schemeManager=" + schemeManager +
           ", fileTypeOverriderCache=" + Arrays.toString(fileTypeOverriderCache) +
           ", INSTANTIATED=" + INSTANTIATED +
           ", toLog=" + toLog +
           '}';
  }
}
