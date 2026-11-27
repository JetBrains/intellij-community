// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tools.build.bazel.jvmIncBuilder.impl;

import com.intellij.tools.build.bazel.jvmIncBuilder.BuildContext;
import com.intellij.tools.build.bazel.jvmIncBuilder.BuildProcessLogger;
import com.intellij.tools.build.bazel.jvmIncBuilder.CLFlags;
import com.intellij.tools.build.bazel.jvmIncBuilder.DataPaths;
import com.intellij.tools.build.bazel.jvmIncBuilder.DiagnosticSink;
import com.intellij.tools.build.bazel.jvmIncBuilder.ExitCode;
import com.intellij.tools.build.bazel.jvmIncBuilder.Message;
import com.intellij.tools.build.bazel.jvmIncBuilder.StorageManager;
import com.intellij.tools.build.bazel.jvmIncBuilder.ZipOutputBuilder;
import com.intellij.tools.build.bazel.jvmIncBuilder.impl.fir.ImplicitTypeTrackerPluginRegistrar;
import com.intellij.tools.build.bazel.jvmIncBuilder.runner.CompilerDataSink;
import com.intellij.tools.build.bazel.jvmIncBuilder.runner.CompilerRunner;
import com.intellij.tools.build.bazel.jvmIncBuilder.runner.OutputOrigin;
import com.intellij.tools.build.bazel.jvmIncBuilder.runner.OutputSink;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import kotlin.metadata.jvm.KmPackageParts;
import kotlin.metadata.jvm.KotlinModuleMetadata;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.jps.dependency.NodeSource;
import org.jetbrains.jps.dependency.NodeSourcePathMapper;
import org.jetbrains.jps.dependency.java.LookupNameUsage;
import org.jetbrains.kotlin.backend.common.output.OutputFile;
import org.jetbrains.kotlin.backend.common.output.OutputFileCollection;
import org.jetbrains.kotlin.build.GeneratedFile;
import org.jetbrains.kotlin.build.GeneratedJvmClass;
import org.jetbrains.kotlin.cli.common.CLIConfigurationKeys;
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments;
import org.jetbrains.kotlin.cli.common.config.ContentRoot;
import org.jetbrains.kotlin.cli.common.messages.MessageCollector;
import org.jetbrains.kotlin.cli.jvm.config.VirtualJvmClasspathRoot;
import org.jetbrains.kotlin.cli.pipeline.AbstractCliPipeline;
import org.jetbrains.kotlin.com.intellij.openapi.progress.ProcessCanceledException;
import org.jetbrains.kotlin.com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.kotlin.compiler.plugin.CliOptionValue;
import org.jetbrains.kotlin.compiler.plugin.CommandLineProcessor;
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar;
import org.jetbrains.kotlin.config.CompilerConfiguration;
import org.jetbrains.kotlin.config.Services;
import org.jetbrains.kotlin.incremental.ConstantRef;
import org.jetbrains.kotlin.incremental.ImportTrackerImpl;
import org.jetbrains.kotlin.incremental.InlineConstTrackerImpl;
import org.jetbrains.kotlin.incremental.LookupTrackerImpl;
import org.jetbrains.kotlin.incremental.components.ImportTracker;
import org.jetbrains.kotlin.incremental.components.InlineConstTracker;
import org.jetbrains.kotlin.incremental.components.LookupTracker;
import org.jetbrains.kotlin.load.kotlin.incremental.components.IncrementalCache;
import org.jetbrains.kotlin.load.kotlin.incremental.components.IncrementalCompilationComponents;
import org.jetbrains.kotlin.metadata.deserialization.MetadataVersion;
import org.jetbrains.kotlin.progress.CompilationCanceledException;
import org.jetbrains.kotlin.progress.CompilationCanceledStatus;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

import static com.intellij.tools.build.bazel.jvmIncBuilder.impl.KotlinPluginsKt.configurePlugins;
import static com.intellij.tools.build.bazel.jvmIncBuilder.impl.KotlinPluginsKt.sortCompilerPluginRegistrarsByOrderConstraints;
import static org.jetbrains.jps.util.Iterators.collect;
import static org.jetbrains.jps.util.Iterators.filter;
import static org.jetbrains.jps.util.Iterators.find;
import static org.jetbrains.jps.util.Iterators.flat;
import static org.jetbrains.jps.util.Iterators.isEmpty;
import static org.jetbrains.jps.util.Iterators.map;
import static org.jetbrains.kotlin.cli.common.ExitCode.OK;
import static org.jetbrains.kotlin.cli.common.arguments.ParseCommandLineArgumentsKt.parseCommandLineArguments;
import static org.jetbrains.kotlin.cli.plugins.PluginsOptionsParserKt.processCompilerPluginOptions;


/** @noinspection IO_FILE_USAGE*/
public class KotlinCompilerRunner implements CompilerRunner {
  private final BuildContext myContext;
  private final StorageManager myStorageManager;
  @NotNull NodeSourcePathMapper myPathMapper;

  private LookupTrackerImpl lookupTracker;
  private InlineConstTrackerImpl inlineConstTracker;
  private ImportTrackerImpl importTracker;
  private ImplicitTypeDependencyTracker inferredTypeTracker;
  private final @NotNull Map<@NotNull String, @NotNull PluginClasspathConfig> myPluginIdToPluginClasspath = new LinkedHashMap<>(); // preserve the order in which plugins were listed
  private final @NotNull Map<@NotNull String, List<CliOptionValue>> myInternalPluginIdToOptions = new HashMap<>();
  private final List<String> myJavaSources;

  public KotlinCompilerRunner(BuildContext context, StorageManager storageManager)  {
    myContext = context;
    myStorageManager = storageManager;
    myPathMapper = context.getPathMapper();

    // classpath map for compiler plugins
    Map<CLFlags, List<String>> flags = context.getFlags();
    Iterator<String> pluginCp = CLFlags.PLUGIN_CLASSPATH.getValue(flags).iterator();
    Path baseDir = context.getBaseDir();
    for (String pluginId : CLFlags.PLUGIN_ID.getValue(flags)) {
      String classpath = pluginCp.hasNext()? pluginCp.next() : "";
      myPluginIdToPluginClasspath.put(pluginId, new PluginClasspathConfig(
        classpath.isBlank()? List.of() : collect(map(List.of(classpath.split(":")), relPath -> baseDir.resolve(relPath).toAbsolutePath().normalize()), new ArrayList<>())
      ));
    }

    for (String entry : CLFlags.PLUGIN_OPTIONS.getValue(flags)) {
      @Nullable CliOptionValue optionValue = parsePluginOptionValue(entry);
      if (optionValue == null) {
        context.report(Message.error(this, "Unsupported compiler plugin option flag format: \"" + entry + "\""));
      }
      else {
        myInternalPluginIdToOptions.computeIfAbsent(optionValue.getPluginId(), k -> new ArrayList<>()).add(optionValue);
      }
    }

    myJavaSources = collect(
      map(filter(context.getSources().getElements(), KotlinCompilerRunner::isJavaSource), ns -> myPathMapper.toPath(ns).toString()), new ArrayList<>()
    );
  }

  @Override
  public String getName() {
    return "Kotlinc Runner";
  }

  @Override
  public boolean canCompile(NodeSource src) {
    return isKotlinSource(src);
  }

  private static boolean isKotlinSource(NodeSource src) {
    return src.toString().endsWith(".kt");
  }
  
  private static boolean isJavaSource(NodeSource src) {
    return src.toString().endsWith(".java");
  }

  @Override
  public ExitCode compile(Iterable<NodeSource> sources, Iterable<NodeSource> deletedSources, DiagnosticSink diagnostic, OutputSink out) throws Exception {
    try {

      ZipOutputBuilder outputBuilder = myStorageManager.getOutputBuilder();
      ZipOutputBuilder abiOutputBuilder = myStorageManager.getAbiOutputBuilder();

      String moduleEntryPath = find(outputBuilder.listEntries("META-INF/"), n -> n.endsWith(DataPaths.KOTLIN_MODULE_EXTENSION));
      byte[] moduleEntryContent = moduleEntryPath != null? outputBuilder.getContent(moduleEntryPath) : null;
      byte[] abiModuleEntryContent = moduleEntryPath != null && abiOutputBuilder != null? abiOutputBuilder.getContent(moduleEntryPath) : null;

      IncrementalCache incCache = new KotlinIncrementalCacheImpl(myStorageManager, flat(deletedSources, sources), moduleEntryPath, moduleEntryContent);
      
      if (isEmpty(sources)) {
        if (moduleEntryPath != null && !isEmpty(deletedSources)) {
          // ObsoletePackageParts here are only classes corresponding to deleted sources
          outputBuilder.putEntry(moduleEntryPath, cleanObsoletePackageParts(incCache, moduleEntryContent));
          if (abiOutputBuilder != null){
            abiOutputBuilder.putEntry(moduleEntryPath, cleanObsoletePackageParts(incCache, abiModuleEntryContent));
          }
        }
        return ExitCode.OK;
      }

      if (moduleEntryPath != null && myStorageManager.getCompositeOutputBuilder().deleteEntry(moduleEntryPath)) { // ensure previous state is removed
        BuildProcessLogger logger = myContext.getBuildLogger();
        if (logger.isEnabled()) {
          logger.logDeletedPaths(List.of(moduleEntryPath));
        }
      }

      K2JVMCompilerArguments kotlinArgs = buildKotlinCompilerArguments(myContext, sources);
      OutputVirtualFile outputFileSystemRoot = new OutputFileSystem(new KotlinVirtualFileProvider(out)).root;
      Services services = buildServices(kotlinArgs.getModuleName(), incCache, outputFileSystemRoot);
      MessageCollector messageCollector = new KotlinMessageCollector(diagnostic, this);
      // todo: make sure if we really need to process generated outputs after the compilation and not "in place"
      List<GeneratedClass> generatedClasses = new ArrayList<>();
      AbstractCliPipeline<K2JVMCompilerArguments> pipeline = createPipeline(kotlinArgs, out, outputFileSystemRoot, generatedFile -> {
        String jvmClassName = null;
        if (generatedFile instanceof KotlinJvmGeneratedFile jvmClass) {
          jvmClassName = jvmClass.getOutputClass().getClassName().getInternalName();
        }
        else if (generatedFile instanceof GeneratedJvmClass jvmClass) {
          jvmClassName = jvmClass.getOutputClass().getClassName().getInternalName();
        }
        if (jvmClassName != null) {
          for (File sourceFile : generatedFile.getSourceFiles()) {
            generatedClasses.add(new GeneratedClass(jvmClassName, sourceFile));
          }
        }
      });

      boolean completedOk = false;
      try {
        logCompiledFiles(myContext, sources);

        org.jetbrains.kotlin.cli.common.ExitCode exitCode = pipeline.execute(kotlinArgs, services, messageCollector);

        // todo: provide this info under 'verbose' flag
        //if (messageCollector.hasErrors()) {
        //  diagnostic.report(Message.create(this, Message.Kind.INFO, "Compilation finished with errors. Compiler options used: " + myContext.getBuilderOptions().getKotlinOptions()));
        //}

        completedOk = exitCode == OK;
        return completedOk? ExitCode.OK : ExitCode.ERROR;
      }
      finally {
        processTrackers(out, generatedClasses);
        if (moduleEntryPath != null) {
          if (outputBuilder.getContent(moduleEntryPath) == null) {
            // restore adjusted module entry
            outputBuilder.putEntry(moduleEntryPath, cleanObsoletePackageParts(incCache, moduleEntryContent));
          }
          if (abiOutputBuilder != null && abiOutputBuilder.getContent(moduleEntryPath) == null) {
            // restore adjusted module entry
            abiOutputBuilder.putEntry(moduleEntryPath, cleanObsoletePackageParts(incCache, abiModuleEntryContent));
          }
        }
      }
    }
    catch (ProcessCanceledException ce) {
      throw ce;
    }
    catch (Throwable e) {
      diagnostic.report(Message.create(this, e));
      return ExitCode.ERROR;
    }
  }

  private static byte[] cleanObsoletePackageParts(IncrementalCache incCache, byte[] moduleEntryContent) {
    Collection<String> _parts = incCache.getObsoletePackageParts();
    if (_parts.isEmpty()) {
      return moduleEntryContent;
    }
    Set<String> obsoletePackageParts = _parts instanceof Set? (Set<String>) _parts : collect(_parts, new HashSet<>());
    KotlinModuleMetadata moduleMeta = KotlinModuleMetadata.read(moduleEntryContent);
    Map<String, KmPackageParts> packageParts = moduleMeta.getKmModule().getPackageParts(); // mutable
    boolean changed = false;
    for (Iterator<Map.Entry<String, KmPackageParts>> packagePartsIterator = packageParts.entrySet().iterator(); packagePartsIterator.hasNext(); ) {
      KmPackageParts parts = packagePartsIterator.next().getValue();
      List<String> facades = parts.getFileFacades(); // mutable
      Map<String, String> multiFileParts = parts.getMultiFileClassParts(); // mutable

      changed |= facades.removeAll(obsoletePackageParts);
      for (Iterator<Map.Entry<String, String>> it = multiFileParts.entrySet().iterator(); it.hasNext(); ) {
        Map.Entry<String, String> entry = it.next();
        if (obsoletePackageParts.contains(entry.getKey())) {
          it.remove();
          changed = true;
        }
      }

      if (facades.isEmpty() && multiFileParts.isEmpty()) {
        packagePartsIterator.remove();
        changed = true;
      }
    }
    return changed? replaceWrittenFields(moduleEntryContent, moduleMeta.write()) : moduleEntryContent;
  }

  /**
   * {@link KotlinModuleMetadata#write()} writes only the package parts of a module entry, and its own flags into the header.
   * The header and the other fields must stay as the Kotlin compiler wrote them.
   *
   * @param writtenContent the changed module entry, as {@link KotlinModuleMetadata#write()} gives it
   * @return the old module entry, in which the bytes that {@link KotlinModuleMetadata#write()} writes come from {@code writtenContent}
   */
  private static byte[] replaceWrittenFields(byte[] moduleEntryContent, byte[] writtenContent) {
    // KotlinModuleMetadata writes the first fields of the old module entry, and the Kotlin compiler wrote the other fields after them
    byte[] writtenOldContent = KotlinModuleMetadata.read(moduleEntryContent).write();
    int headerLength = getHeaderLength(moduleEntryContent);
    int writtenHeaderLength = getHeaderLength(writtenOldContent);
    int otherFieldsOffset = headerLength + writtenOldContent.length - writtenHeaderLength;
    if (otherFieldsOffset > moduleEntryContent.length ||
        !Arrays.equals(moduleEntryContent, headerLength, otherFieldsOffset, writtenOldContent, writtenHeaderLength, writtenOldContent.length)) {
      return writtenContent; // the old module entry has another form, so the place of its other fields is not known
    }
    ByteArrayOutputStream result = new ByteArrayOutputStream(moduleEntryContent.length);
    result.write(moduleEntryContent, 0, headerLength);
    result.write(writtenContent, writtenHeaderLength, writtenContent.length - writtenHeaderLength);
    result.write(moduleEntryContent, otherFieldsOffset, moduleEntryContent.length - otherFieldsOffset);
    return result.toByteArray();
  }

  private static int getHeaderLength(byte[] moduleEntryContent) {
    // The header: the count of the version numbers, the version numbers, the flags.
    // KotlinModuleMetadata.write() fails for a version that has no flags.
    return Integer.BYTES * (ByteBuffer.wrap(moduleEntryContent).getInt() + 2);
  }

  private record GeneratedClass(String jvmClassName, File source) {
    public String getNormalizedSourcePath() {
      return source.getPath().replace(File.separatorChar, '/');
    }
  }

  private void processTrackers(OutputSink out, List<GeneratedClass> generated) {
    ensureTrackersInitialized();
    processLookupTracker(lookupTracker, out);

    for (GeneratedClass outputClass : generated) {
      processInlineConstTracker(inlineConstTracker, outputClass, out);
      processImportTracker(importTracker, outputClass, out);
    }

    processInferredTypeTracker(inferredTypeTracker, out);
  }

  private static void processInlineConstTracker(InlineConstTrackerImpl inlineConstTracker, GeneratedClass output, OutputSink callback) {
    Map<String, Collection<ConstantRef>> constMap = inlineConstTracker.getInlineConstMap();
    Collection<ConstantRef> constantRefs = constMap.get(output.getNormalizedSourcePath());
    if (constantRefs == null) return;

    List<CompilerDataSink.ConstantRef> cRefs = new ArrayList<>();
    for (ConstantRef cRef : constantRefs) {
      String constType = cRef.getConstType();
      String descriptor = switch (constType) {
        case "Byte" -> "B";
        case "Short" -> "S";
        case "Int" -> "I";
        case "Long" -> "J";
        case "Float" -> "F";
        case "Double" -> "D";
        case "Boolean" -> "Z";
        case "Char" -> "C";
        case "String" -> "Ljava/lang/String;";
        default -> null;
      };
      if (descriptor != null) {
        cRefs.add(CompilerDataSink.ConstantRef.create(cRef.getOwner(), cRef.getName(), descriptor));
      }
    }

    if (!cRefs.isEmpty()) {
      callback.registerConstantReferences(output.jvmClassName, cRefs);
    }
  }

  private static void processImportTracker(ImportTrackerImpl importTracker, GeneratedClass output, OutputSink callback) {
    Map<String, Collection<String>> importMap = importTracker.getFilePathToImportedFqNamesMap();
    Collection<String> importedFqNames = importMap.get(output.getNormalizedSourcePath());
    if (importedFqNames != null) {
      callback.registerImports(output.jvmClassName, importedFqNames, collect(filter(importedFqNames, name -> name.endsWith(".*")), new ArrayList<>()));
    }
  }

  private void processLookupTracker(LookupTrackerImpl lookupTracker, OutputSink callback) {
    Map<String, NodeSource> pathMapperCache = new HashMap<>();
    for (var entry : lookupTracker.getLookups().entrySet()) {
      String symbolOwner = entry.getKey().getScope().replace('.', '/');
      String symbolName = entry.getKey().getName();
      LookupNameUsage usage = new LookupNameUsage(symbolOwner, symbolName);

      for (String file : entry.getValue()) {
        callback.registerUsage(pathMapperCache.computeIfAbsent(file, k -> myPathMapper.toNodeSource(k)), usage);
      }
    }
  }

  private void processInferredTypeTracker(ImplicitTypeDependencyTracker tracker, OutputSink callback) {
    // Mark files that have public API declarations with inferred types depending on external definitions.
    // These files need special handling during incremental compilation.
    for (String sourceFilePath : tracker.getAffectedFiles()) {
      NodeSource source = myPathMapper.toNodeSource(sourceFilePath);
      callback.registerImplicitTypes(source);
    }
  }

  private Services buildServices(String moduleName, IncrementalCache cacheImpl, VirtualFile outputRoot) {
    Services.Builder builder = new Services.Builder();
    lookupTracker = new LookupTrackerImpl(LookupTracker.DO_NOTHING.INSTANCE);
    inlineConstTracker = new InlineConstTrackerImpl();
    importTracker = new ImportTrackerImpl();

    builder.register(LookupTracker.class, lookupTracker);
    builder.register(InlineConstTracker.class, inlineConstTracker);
    builder.register(ImportTracker.class, importTracker);
    builder.register(
      IncrementalCompilationComponents.class,
      new KotlinIncrementalCompilationComponents(moduleName, cacheImpl, outputRoot)
    );

    builder.register(CompilationCanceledStatus.class, new CancelStatusImpl(myContext));

    return builder.build();
  }

  private AbstractCliPipeline<K2JVMCompilerArguments> createPipeline(K2JVMCompilerArguments args, OutputSink out, VirtualFile outputRoot, Consumer<GeneratedFile> outputItemCollector) throws IOException {
    return new BazelJvmCliPipeline(createCompilerConfigurationUpdater(args, outputRoot), createOutputConsumer(out, outputItemCollector));
  }

  private @NotNull Function1<? super @NotNull CompilerConfiguration, @NotNull Unit> createCompilerConfigurationUpdater(K2JVMCompilerArguments args, VirtualFile outputRoot) throws IOException {
    var abiConsumer = createAbiOutputConsumer(myStorageManager.getAbiOutputBuilder());
    inferredTypeTracker = new ImplicitTypeDependencyTracker();
    String[] pluginOrderConstraints = args.getPluginOrderConstraints();
    return configuration -> {
      List<ContentRoot> contentRootList = new ArrayList<>();
      contentRootList.add(new VirtualJvmClasspathRoot(outputRoot, false, true));
      contentRootList.addAll(configuration.getList(CLIConfigurationKeys.CONTENT_ROOTS));
      configuration.put(CLIConfigurationKeys.CONTENT_ROOTS, contentRootList);

      configurePlugins(myPluginIdToPluginClasspath, myInternalPluginIdToOptions, abiConsumer, registeredPluginInfo -> {
        CompilerPluginRegistrar registrar = Objects.requireNonNull(registeredPluginInfo.getCompilerPluginRegistrar());
        configuration.add(CompilerPluginRegistrar.Companion.getCOMPILER_PLUGIN_REGISTRARS(), registrar);
        List<CliOptionValue> pluginOptions = registeredPluginInfo.getPluginOptions();
        if (!pluginOptions.isEmpty()) {
          CommandLineProcessor clProcessor = Objects.requireNonNull(registeredPluginInfo.getCommandLineProcessor());
          processCompilerPluginOptions(clProcessor, pluginOptions, configuration);
        }
        return Unit.INSTANCE;
      });

      // Register the inferred type dependency tracker extension
      configuration.add(
        CompilerPluginRegistrar.Companion.getCOMPILER_PLUGIN_REGISTRARS(),
        new ImplicitTypeTrackerPluginRegistrar(inferredTypeTracker)
      );
      
      // -Xcompiler-plugin-order constraints apply to all registrars added to this configuration
      sortCompilerPluginRegistrarsByOrderConstraints(configuration, pluginOrderConstraints);

      return Unit.INSTANCE;
    };
  }

  private @NotNull Function1<? super @NotNull OutputFileCollection, @NotNull Unit> createOutputConsumer(OutputSink outputSink, Consumer<GeneratedFile> clsCollector) {
    return outputCollection -> {
      for (OutputFile generatedOutput : outputCollection.asList()) {
        String relativePath = generatedOutput.getRelativePath().replace(File.separatorChar, '/');
        byte[] outputByteArray = generatedOutput.asByteArray();

        com.intellij.tools.build.bazel.jvmIncBuilder.runner.OutputFile.Kind kind;
        GeneratedFile file;
        if (relativePath.endsWith(".class")) {
          kind = com.intellij.tools.build.bazel.jvmIncBuilder.runner.OutputFile.Kind.bytecode;
          file = new KotlinJvmGeneratedFile(generatedOutput.getSourceFiles(), new File(relativePath), outputByteArray, MetadataVersion.INSTANCE);
        }
        else {
          kind = com.intellij.tools.build.bazel.jvmIncBuilder.runner.OutputFile.Kind.other;
          file = new GeneratedFile(generatedOutput.getSourceFiles(), new File(relativePath));
        }
        clsCollector.accept(file);

        outputSink.addFile(
          new OutputFileImpl(relativePath, kind, outputByteArray, false),
          OutputOrigin.create(OutputOrigin.Kind.kotlin, collect(map(generatedOutput.getSourceFiles(), myPathMapper::toNodeSource), new ArrayList<>()))
        );
      }

      return Unit.INSTANCE;
    };
  }

  private static @Nullable Function1<? super @NotNull OutputFileCollection, @NotNull Unit> createAbiOutputConsumer(@Nullable ZipOutputBuilder abiOutput) {
    return abiOutput == null? null : outputCollection -> {
      for (OutputFile generatedOutput : outputCollection.asList()) {
        String relativePath = generatedOutput.getRelativePath().replace(File.separatorChar, '/');
        abiOutput.putEntry(relativePath, generatedOutput.asByteArray());
      }
      return Unit.INSTANCE;
    };
  }

  // made public for tests
  public K2JVMCompilerArguments buildKotlinCompilerArguments(BuildContext context, Iterable<NodeSource> sources) {
    // todo: hash compiler configuration
    K2JVMCompilerArguments arguments = new K2JVMCompilerArguments();
    parseCommandLineArguments(context.getBuilderOptions().getKotlinOptions(), arguments, true);
    
    // additional setup directly from flags
    // todo: find corresponding cli option for every setting if possible
    Map<CLFlags, List<String>> flags = context.getFlags();
    arguments.setSkipPrereleaseCheck(CLFlags.X_SKIP_PRERELEASE_CHECK.isFlagSet(flags));
    arguments.setSkipMetadataVersionCheck(CLFlags.SKIP_METADATA_VERSION_CHECK.isFlagSet(flags));
    arguments.setAllowUnstableDependencies(CLFlags.X_ALLOW_UNSTABLE_DEPENDENCIES.isFlagSet(flags));
    arguments.setDisableStandardScript(true);
    String apiVersion = CLFlags.API_VERSION.getOptionalScalarValue(flags);
    if (apiVersion != null) {
      arguments.setApiVersion(apiVersion);
    }
    String languageVersion = CLFlags.LANGUAGE_VERSION.getOptionalScalarValue(flags);
    if (languageVersion != null) {
      arguments.setLanguageVersion(languageVersion);
    }
    arguments.setProgressiveMode(CLFlags.PROGRESSIVE.isFlagSet(flags));
    String explicitApiMode = CLFlags.X_EXPLICIT_API_MODE.getOptionalScalarValue(flags);
    if (explicitApiMode != null) {
      arguments.setExplicitApi(explicitApiMode);
    }
    arguments.setAllowKotlinPackage(CLFlags.X_ALLOW_KOTLIN_PACKAGE.isFlagSet(flags));
    arguments.setWhenGuards(CLFlags.X_WHEN_GUARDS.isFlagSet(flags));
    arguments.setLambdas(CLFlags.X_LAMBDAS.getOptionalScalarValue(flags));
    
    String jvmDefault = CLFlags.JVM_DEFAULT.getOptionalScalarValue(flags);
    if (jvmDefault != null) {
      arguments.setJvmDefaultStable(jvmDefault);
    }
    arguments.setContextParameters(CLFlags.X_CONTEXT_PARAMETERS.isFlagSet(flags));
    arguments.setNoCallAssertions(CLFlags.X_NO_CALL_ASSERTIONS.isFlagSet(flags));
    arguments.setNoParamAssertions(CLFlags.X_NO_PARAM_ASSERTIONS.isFlagSet(flags));
    arguments.setRenderInternalDiagnosticNames(CLFlags.X_RENDER_INTERNAL_DIAGNOSTIC_NAMES.isFlagSet(flags));
    arguments.setReportAllWarnings(CLFlags.X_REPORT_ALL_WARNINGS.isFlagSet(flags));
    arguments.setSamConversions(CLFlags.X_SAM_CONVERSIONS.getOptionalScalarValue(flags));
    arguments.setConsistentDataClassCopyVisibility(CLFlags.X_CONSISTENT_DATA_CLASS_COPY_VISIBILITY.isFlagSet(flags));
    Iterable<String> friends = CLFlags.FRIENDS.getValue(flags);
    if (!isEmpty(friends)) {
      arguments.setFriendPaths(ensureCollection(map(friends, p -> context.getBaseDir().resolve(p).normalize().toString())).toArray(String[]::new));
    }
    Iterable<String> pluginOrder = CLFlags.X_COMPILER_PLUGIN_ORDER.getValue(flags);
    if (!isEmpty(pluginOrder)) {
      arguments.setPluginOrderConstraints(ensureCollection(pluginOrder).toArray(String[]::new));
    }
    NodeSourcePathMapper pathMapper = context.getPathMapper();
    arguments.setFreeArgs(collect(flat(map(sources, ns -> pathMapper.toPath(ns).toString()), myJavaSources), new ArrayList<>()));
    return arguments;
  }

  private static <T> Collection<T> ensureCollection(Iterable<T> seq) {
    return seq instanceof Collection<T>? (Collection<T>)seq : collect(seq, new ArrayList<>());
  }

  private void ensureTrackersInitialized() {
    List<String> nullTrackers = new ArrayList<>();
    if (lookupTracker == null) nullTrackers.add("lookup tracker");
    if (inlineConstTracker == null) nullTrackers.add("inline const tracker");
    if (importTracker == null) nullTrackers.add("import tracker");
    if (inferredTypeTracker == null) nullTrackers.add("inferred type tracker");

    if (!nullTrackers.isEmpty()) {
      throw new IllegalStateException(
        "Following trackers are not initialized: " + String.join(", ", nullTrackers) +
        ". Make sure buildServices() is called before accessing trackers");
    }
  }

  private static class CancelStatusImpl implements CompilationCanceledStatus {
    private final Reference<BuildContext> myContextRef;

    CancelStatusImpl(BuildContext context) {
      myContextRef = new WeakReference<>(context);
    }

    @Override
    public void checkCanceled() {
      BuildContext ctx = myContextRef.get();
      if (ctx != null && ctx.isCanceled()) {
        throw new CompilationCanceledException();
      }
    }
  }

  private static final String PREFIX = "plugin:";
  private static final String ID_DELIMITER = ":";
  private static final String NAME_VALUE_DELIMITER = "=";
  private static final String BASE_DIR_MACRO = "$BASE_DIR$";

  @Nullable
  private CliOptionValue parsePluginOptionValue(String flagValue) {
    if (flagValue != null && flagValue.startsWith(PREFIX)) {
      int pluginIdEnd = flagValue.indexOf(ID_DELIMITER, PREFIX.length());
      if (pluginIdEnd > 0) {
        String pluginId = flagValue.substring(PREFIX.length(), pluginIdEnd);
        int optionNameStart = pluginIdEnd + ID_DELIMITER.length();
        int optionNameEnd = flagValue.indexOf(NAME_VALUE_DELIMITER, optionNameStart);
        if (optionNameEnd > 0) {
          String optionName = flagValue.substring(optionNameStart, optionNameEnd);
          String optionValue = flagValue.substring(optionNameEnd + NAME_VALUE_DELIMITER.length());

          if (optionValue.contains(BASE_DIR_MACRO)) {
            Path baseDir = myContext.getBaseDir();
            String separator = baseDir.getFileSystem().getSeparator();
            String macroSubst = baseDir.toString();
            if (macroSubst.endsWith(separator)) {
              macroSubst = macroSubst.substring(0, macroSubst.length() - separator.length());
            }
            optionValue = optionValue.replace(BASE_DIR_MACRO, macroSubst);
          }

          return new CliOptionValue(pluginId, optionName, optionValue);
        }
      }
    }
    return null;
  }
}
