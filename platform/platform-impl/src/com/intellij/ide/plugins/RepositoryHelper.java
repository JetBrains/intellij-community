// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins;

import com.intellij.configurationStore.ForeignStateReader;
import com.intellij.ide.IdeBundle;
import com.intellij.ide.plugins.marketplace.MarketplaceRequests;
import com.intellij.ide.plugins.marketplace.utils.MarketplaceCustomizationService;
import com.intellij.ide.plugins.newui.PluginNodeModelBuilderFactory;
import com.intellij.ide.plugins.newui.PluginUiModel;
import com.intellij.ide.plugins.newui.PluginUiModelAdapter;
import com.intellij.ide.plugins.newui.PluginUiModelBuilderFactory;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.impl.ApplicationInfoImpl;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.updateSettings.impl.PluginDownloader;
import com.intellij.openapi.updateSettings.impl.UpdateSettings;
import com.intellij.openapi.updateSettings.impl.UpdateSettingsProvider;
import com.intellij.openapi.util.BuildNumber;
import com.intellij.openapi.util.io.FileUtilRt;
import com.intellij.util.Url;
import com.intellij.util.Urls;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.io.URLUtil;
import com.intellij.util.system.CpuArch;
import com.intellij.util.text.VersionComparatorUtil;
import org.jdom.JDOMException;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.intellij.ide.plugins.BrokenPluginFileKt.isBrokenPlugin;
import static com.intellij.ide.plugins.PluginManagerCore.ULTIMATE_PLUGIN_ID;
import static com.intellij.ide.plugins.RepositoryHelper.CustomPluginRepositorySource.CUSTOM_BUILT_IN_REPOSITORY_PROPERTY;
import static com.intellij.ide.plugins.RepositoryHelper.CustomPluginRepositorySource.IDEA_PLUGIN_HOSTS_PROPERTY;
import static com.intellij.ide.plugins.RepositoryHelper.CustomPluginRepositorySource.STORED_SETTINGS;
import static com.intellij.ide.plugins.RepositoryHelper.CustomPluginRepositorySource.UPDATE_SETTINGS_PROVIDERS;
import static com.intellij.ide.plugins.marketplace.utils.MarketplaceUrlsKt.buildOsParameter;

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
public final class RepositoryHelper {
  private static final Logger LOG = Logger.getInstance(RepositoryHelper.class);

  /// Duplicates `VmOptionsGenerator.CUSTOM_BUILT_IN_PLUGIN_REPOSITORY_PROPERTY`
  private static final String CUSTOM_BUILT_IN_PLUGIN_REPOSITORY_PROPERTY = "intellij.plugins.custom.built.in.repository.url";
  private static final String PLUGIN_LIST_FILE = "availables.xml";

  /// Returns a list of configured custom plugin repository hosts.
  public static @NotNull List<@NotNull String> getCustomPluginRepositoryHosts() {
    var hosts = new ArrayList<String>();
    var sources = new CustomPluginRepositorySource[]{
      STORED_SETTINGS, IDEA_PLUGIN_HOSTS_PROPERTY, UPDATE_SETTINGS_PROVIDERS, CUSTOM_BUILT_IN_REPOSITORY_PROPERTY
    };
    for (var source : sources) {
      hosts.addAll(source.getRepositoryUrls());
    }
    ContainerUtil.removeDuplicates(hosts);
    return hosts;
  }

  /// Returns a list of configured plugin hosts.
  /// Note that the list always ends with the `null` element denoting the main plugin repository (Marketplace).
  public static @NotNull List<@Nullable String> getPluginHosts() {
    List<@Nullable String> hosts = getCustomPluginRepositoryHosts();
    hosts.add(null); // main plugin repository
    return hosts;
  }

  /// @deprecated use [#loadPluginModels(String, BuildNumber, ProgressIndicator)] instead.
  @Deprecated(forRemoval = true)
  public static @NotNull List<IdeaPluginDescriptor> loadPlugins(@Nullable String repositoryUrl, @Nullable ProgressIndicator indicator) throws IOException {
    return new ArrayList<>(loadPlugins(repositoryUrl, null, indicator));
  }

  /// @deprecated use [#loadPluginModels(String, BuildNumber, ProgressIndicator)] instead.
  @Deprecated(forRemoval = true)
  public static @NotNull @Unmodifiable List<PluginNode> loadPlugins(
    @Nullable String repositoryUrl,
    @Nullable BuildNumber build,
    @Nullable ProgressIndicator indicator
  ) throws IOException {
    var models = loadPluginModels(repositoryUrl, build, indicator, PluginNodeModelBuilderFactory.INSTANCE);
    return ContainerUtil.map(models, it -> (PluginNode)it.getDescriptor());
  }

  public static @NotNull List<PluginUiModel> loadPluginModels(
    @Nullable String repositoryUrl,
    @Nullable BuildNumber build,
    @Nullable ProgressIndicator indicator
  ) throws IOException {
    return loadPluginModels(repositoryUrl, build, indicator, PluginUiModelBuilderFactory.getInstance());
  }

  @ApiStatus.Internal
  public static @NotNull List<PluginUiModel> loadPluginModels(
    @Nullable String repositoryUrl,
    @Nullable BuildNumber build,
    @Nullable ProgressIndicator indicator,
    @NotNull PluginUiModelBuilderFactory factory
  ) throws IOException {
    if (repositoryUrl != null) {
      return loadCustomRepository(repositoryUrl, build, indicator, factory).plugins();
    }

    if (ApplicationInfoImpl.getShadowInstance().usesJetBrainsPluginRepository()) {
      LOG.error("Using deprecated API for getting plugins from Marketplace");
    }
    var base = MarketplaceCustomizationService.getInstance().getPluginsListUrl();
    var url = prepareRepositoryRequest(
      Urls.newFromEncoded(base).addParameters(Map.of("uuid", PluginDownloader.getMarketplaceDownloadsUUID())), build, indicator
    );
    var pluginListFile = Paths.get(PathManager.getPluginsPath(), PLUGIN_LIST_FILE);
    var message = IdeBundle.message("progress.downloading.list.of.plugins", url.getAuthority());
    var plugins = MarketplaceRequests.readOrUpdateFile(
      pluginListFile, url.toExternalForm(), indicator, message, input -> MarketplaceRequests.parsePluginList(input, factory)
    );
    return process(plugins, build != null ? build : PluginManagerCore.getBuildNumber(), null);
  }

  static @NotNull CustomRepositoryContent loadCustomRepository(
    @NotNull String repositoryUrl,
    @Nullable BuildNumber build,
    @Nullable ProgressIndicator indicator,
    @NotNull PluginUiModelBuilderFactory factory
  ) throws IOException {
    var url = prepareRepositoryRequest(Urls.newFromEncoded(repositoryUrl), build, indicator);
    var message = IdeBundle.message("progress.downloading.list.of.plugins", url.getAuthority());
    return MarketplaceRequests.readOrUpdateFile(null, url.toExternalForm(), indicator, message, input -> {
      var content = MarketplaceRequests.parseRepositoryContent(input, factory);
      var targetBuild = build != null ? build : PluginManagerCore.getBuildNumber();
      var plugins = process(content.getPlugins(), targetBuild, repositoryUrl);
      var bundles = PluginBundleRepository.processRecords(content.getBundleRecords(), repositoryUrl, targetBuild);
      var bundleErrors = bundles.getErrors();
      if (!bundleErrors.isEmpty()) {
        LOG.warn("Invalid bundle records in repository '" + repositoryUrl + "'\n" +
                 String.join("\n", bundleErrors));
      }
      return new CustomRepositoryContent(plugins, bundles.getBundles(), bundleErrors);
    });
  }

  record CustomRepositoryContent(
    @NotNull List<PluginUiModel> plugins,
    @NotNull List<PluginBundleRepositoryEntry> bundles,
    @NotNull List<String> bundleErrors
  ) { }

  private static @NotNull Url prepareRepositoryRequest(
    @NotNull Url url,
    @Nullable BuildNumber build,
    @Nullable ProgressIndicator indicator
  ) {
    if (!URLUtil.FILE_PROTOCOL.equals(url.getScheme())) {
      url = url.addParameters(Map.of(
        "build", ApplicationInfoImpl.orFromPluginCompatibleBuild(build),
        "os", buildOsParameter(),
        "arch", CpuArch.CURRENT.name()
      ));
    }
    if (indicator != null) {
      indicator.setText2(IdeBundle.message("progress.connecting.to.plugin.manager", url.getAuthority()));
    }
    LOG.debug("Downloading list of plugins from " + url.toExternalForm());
    return url;
  }

  private static List<PluginUiModel> process(List<PluginUiModel> uiModels, BuildNumber build, @Nullable String repositoryUrl) {
    var result = new LinkedHashMap<PluginId, PluginUiModel>(uiModels.size());

    var isPaidPluginsRequireMarketplacePlugin = arePaidPluginsRequireMarketplacePlugin();

    for (var model : uiModels) {
      var pluginId = model.getPluginId();
      if ("unknown".equals(pluginId.toString()) || repositoryUrl != null && model.getDownloadUrl() == null) {
        LOG.debug("Malformed plugin record (id:" + pluginId + " repository:" + repositoryUrl + ")");
        continue;
      }

      if (isBrokenPlugin(model.getPluginId(), model.getVersion()) || PluginManagerCore.isIncompatible(model.getDescriptor(), build)) {
        LOG.debug("Incompatible plugin (id:" + pluginId + " repository:" + repositoryUrl + ")");
        continue;
      }

      if (repositoryUrl != null) {
        model.setRepositoryName(repositoryUrl);
      }

      if (model.getName() == null) {
        var url = model.getDownloadUrl();
        if (url != null) {
          model.setName(FileUtilRt.getNameWithoutExtension(url.substring(url.lastIndexOf('/') + 1)));
        }
      }

      var previous = result.get(pluginId);
      if (previous == null || VersionComparatorUtil.compare(model.getVersion(), previous.getVersion()) > 0) {
        result.put(pluginId, model);
      }

      addMarketplacePluginDependencyIfRequired(model, isPaidPluginsRequireMarketplacePlugin);
    }

    return List.copyOf(result.values());
  }

  /// If a plugin is paid (has `productCode`) and the IDE is not JetBrains "ultimate", then `MARKETPLACE_PLUGIN_ID` is required.
  @ApiStatus.Internal
  public static void addMarketplacePluginDependencyIfRequired(@NotNull PluginUiModel model) {
    var isPaidPluginsRequireMarketplacePlugin = arePaidPluginsRequireMarketplacePlugin();
    addMarketplacePluginDependencyIfRequired(model, isPaidPluginsRequireMarketplacePlugin);
  }

  private static boolean arePaidPluginsRequireMarketplacePlugin() {
    var core = PluginManagerCore.findPlugin(PluginManagerCore.CORE_ID);
    return (
      core == null ||
      !core.getPluginAliases().contains(ULTIMATE_PLUGIN_ID) ||
      !ApplicationInfoImpl.getShadowInstance().isVendorJetBrains()
    );
  }

  private static void addMarketplacePluginDependencyIfRequired(PluginUiModel node, boolean isPaidPluginsRequireMarketplacePlugin) {
    if (isPaidPluginsRequireMarketplacePlugin && node.getProductCode() != null) {
      node.addDependency(PluginManagerCore.MARKETPLACE_PLUGIN_ID, false);
    }
  }

  @ApiStatus.Internal
  @SuppressWarnings("SSBasedInspection")
  public static @NotNull @Unmodifiable Collection<PluginNode> mergePluginsFromRepositories(
    @NotNull List<PluginNode> marketplacePlugins,
    @NotNull List<PluginNode> customPlugins,
    boolean addMissing
  ) {
    var marketplaceModels = ContainerUtil.map(marketplacePlugins, PluginUiModelAdapter::new);
    var customPluginsModels = ContainerUtil.map(customPlugins, PluginUiModelAdapter::new);
    var mergedPluginModels = mergePluginModelsFromRepositories(marketplaceModels, customPluginsModels, addMissing);
    return ContainerUtil.map(mergedPluginModels, model -> (PluginNode)model.getDescriptor());
  }

  @ApiStatus.Internal
  public static @NotNull Collection<PluginUiModel> mergePluginModelsFromRepositories(
    @NotNull List<? extends PluginUiModel> marketplacePlugins,
    @NotNull List<? extends PluginUiModel> customPlugins,
    boolean addMissing
  ) {
    var compatiblePluginMap = new LinkedHashMap<PluginId, PluginUiModel>(marketplacePlugins.size());

    for (var marketplacePlugin : marketplacePlugins) {
      compatiblePluginMap.put(marketplacePlugin.getPluginId(), marketplacePlugin);
    }

    for (var customPlugin : customPlugins) {
      var pluginId = customPlugin.getPluginId();
      var plugin = compatiblePluginMap.get(pluginId);
      if (
        plugin == null && addMissing ||
        plugin != null && customPlugin.getVersion() != null &&
          PluginDownloader.compareVersionsSkipBrokenAndIncompatible(customPlugin.getVersion(), plugin.getDescriptor()) > 0
      ) {
        compatiblePluginMap.put(pluginId, customPlugin);
      }
    }

    return compatiblePluginMap.values();
  }

  /// Returns a list of plugins compatible with the current build, loaded from all configured custom repositories.
  @ApiStatus.Internal
  public static @NotNull List<PluginNode> loadPluginsFromCustomRepositories(@Nullable ProgressIndicator indicator) {
    return loadPluginsFromCustomRepositories(indicator, PluginUiModelBuilderFactory.getInstance());
  }

  @ApiStatus.Internal
  public static @NotNull List<PluginNode> loadPluginsFromCustomRepositories(
    @Nullable ProgressIndicator indicator,
    @NotNull PluginUiModelBuilderFactory factory
  ) {
    var ids = new HashSet<PluginId>();
    var result = new ArrayList<PluginNode>();

    for (var host : getCustomPluginRepositoryHosts()) {
      try {
        var models = loadPluginModels(host, null, indicator, factory);
        for (var model : models) {
          if (ids.add(model.getPluginId())) {
            result.add((PluginNode)model.getDescriptor());
          }
        }
      }
      catch (IOException e) {
        LOG.info("Couldn't load plugins from " + host + ": " + e);
        LOG.debug(e);
      }
    }

    return result;
  }

  /// Looks for the given plugins in the Marketplace and custom repositories. Only compatible plugins are returned.
  public static @NotNull @Unmodifiable Collection<PluginNode> loadPlugins(@NotNull Set<PluginId> pluginIds) {
    @SuppressWarnings("deprecation") var mpPlugins = MarketplaceRequests.loadLastCompatiblePluginDescriptors(pluginIds);
    var customPlugins = loadPluginsFromCustomRepositories(null).stream().filter(p -> pluginIds.contains(p.getPluginId())).toList();
    return mergePluginsFromRepositories(mpPlugins, customPlugins, true);
  }

  @ApiStatus.Internal
  public static void updatePluginHostsFromConfigDir(@NotNull Path oldConfigDir, @NotNull Logger logger) {
    logger.info("reading plugin repositories from " + oldConfigDir);
    try {
      var state = ForeignStateReader.readApplicationState(UpdateSettings.class, oldConfigDir);
      if (state != null) {
        var hosts = state.getPluginHosts();
        if (!hosts.isEmpty()) {
          amendPluginHostsProperty(hosts);
          logger.info("plugin hosts: " + System.getProperty("idea.plugin.hosts"));
        }
      }
    }
    catch (InvalidPathException | IOException | JDOMException e) {
      logger.error("... failed: " + e.getMessage());
    }
  }

  @ApiStatus.Internal
  public static void amendPluginHostsProperty(@NotNull Collection<String> repositoryUrls) {
    var hosts = System.getProperty("idea.plugin.hosts");
    var newHosts = String.join(";", repositoryUrls);
    if (hosts != null && !hosts.isBlank()) {
      newHosts = hosts + ";" + newHosts;
    }
    System.setProperty("idea.plugin.hosts", newHosts);
  }

  enum CustomPluginRepositorySource {
    STORED_SETTINGS {
      @Override
      public @NotNull List<String> getRepositoryUrls() {
        return UpdateSettings.getInstance().getStoredPluginHosts();
      }
    },
    IDEA_PLUGIN_HOSTS_PROPERTY {
      @Override
      public @NotNull List<String> getRepositoryUrls() {
        var pluginHosts = System.getProperty("idea.plugin.hosts");
        return pluginHosts == null ? List.of() : Arrays.asList(pluginHosts.split(";"));
      }
    },
    UPDATE_SETTINGS_PROVIDERS {
      @Override
      public @NotNull List<String> getRepositoryUrls() {
        return UpdateSettingsProvider.getRepositoriesFromProviders();
      }
    },
    CUSTOM_BUILT_IN_REPOSITORY_PROPERTY {
      @Override
      public @NotNull List<String> getRepositoryUrls() {
        var pluginsUrl = System.getProperty(CUSTOM_BUILT_IN_PLUGIN_REPOSITORY_PROPERTY);
        return pluginsUrl == null ? List.of() : Arrays.asList(pluginsUrl.split(","));
      }
    };

    public abstract @NotNull List<String> getRepositoryUrls();
  }
}
