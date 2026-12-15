// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.configuration;

import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.externalSystem.service.project.IdeModifiableModelsProvider;
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.RootsChangeRescanningInfo;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.LibraryOrderEntry;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.OrderEnumerator;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.roots.RootPolicy;
import com.intellij.openapi.roots.ex.ProjectRootManagerEx;
import com.intellij.openapi.roots.libraries.Library;
import com.intellij.openapi.util.EmptyRunnable;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiJavaModule;
import com.intellij.psi.PsiRequiresStatement;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import kotlin.KotlinVersion;
import kotlin.jvm.functions.Function0;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.kotlin.cli.common.arguments.K2JSCompilerArguments;
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments;
import org.jetbrains.kotlin.cli.common.arguments.ManualLanguageFeatureSetting;
import org.jetbrains.kotlin.config.IKotlinFacetSettings;
import org.jetbrains.kotlin.config.JvmTarget;
import org.jetbrains.kotlin.config.KotlinFacetSettingsProvider;
import org.jetbrains.kotlin.config.LanguageVersion;
import org.jetbrains.kotlin.idea.base.facet.platform.TargetPlatformDetectorUtils;
import org.jetbrains.kotlin.idea.base.indices.JavaIndicesUtils;
import org.jetbrains.kotlin.idea.base.platforms.KotlinJavaScriptStdlibDetectorFacility;
import org.jetbrains.kotlin.idea.base.projectStructure.LanguageVersionSettingsProviderUtils;
import org.jetbrains.kotlin.idea.base.psi.JavaPsiUtils;
import org.jetbrains.kotlin.idea.compiler.configuration.IdeKotlinVersion;
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinCommonCompilerArgumentsHolder;
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinPluginLayout;
import org.jetbrains.kotlin.idea.configuration.ConfigureKotlinTestFixture;
import org.jetbrains.kotlin.idea.facet.FacetUtilsKt;
import org.jetbrains.kotlin.idea.facet.KotlinFacet;
import org.jetbrains.kotlin.idea.macros.KotlinBundledUsageDetector;
import org.jetbrains.kotlin.platform.TargetPlatform;
import org.jetbrains.kotlin.platform.js.JsPlatforms;
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms;
import org.jetbrains.kotlin.utils.PathUtil;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.stream.StreamSupport;

import static com.intellij.testFramework.EdtTestUtilKt.runInEdtAndGet;
import static org.assertj.core.api.Assertions.assertThat;
import static org.jetbrains.kotlin.idea.configuration.ConfigureKotlinTestFixtureKt.configureKotlinTestFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static java.util.Collections.emptyList;
import static java.util.Collections.singletonList;
import static org.jetbrains.kotlin.idea.configuration.AddRequiresDirectiveFacilityKt.KOTLIN_STDLIB_MODULE_NAME;

@TestApplication
public class ConfigureKotlinTest {
    private final TestFixture<ConfigureKotlinTestFixture> configureKotlin = configureKotlinTestFixture(false);

    @Test
    public void testNewLibrary() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        fixture.doTestSingleJvmModule();

        String kotlinVersion = KotlinPluginLayout.getStandaloneCompilerVersion().getArtifactVersion();

        ModuleRootManager.getInstance(fixture.getModule()).orderEntries().forEachLibrary(library -> {
            assertThat(Arrays.stream(library.getRootProvider().getFiles(OrderRootType.CLASSES)).map(VirtualFile::getName).toArray()).containsExactlyInAnyOrder(
                    PathUtil.KOTLIN_JAVA_STDLIB_NAME + "-" + kotlinVersion + ".jar",
                    PathUtil.KOTLIN_JAVA_RUNTIME_JDK7_NAME + "-" + kotlinVersion + ".jar",
                    PathUtil.KOTLIN_JAVA_RUNTIME_JDK8_NAME + "-" + kotlinVersion + ".jar",
                    "annotations-13.0.jar"
            );

            assertThat(Arrays.stream(library.getRootProvider().getFiles(OrderRootType.SOURCES)).map(VirtualFile::getName).toArray()).containsExactlyInAnyOrder(
                    PathUtil.KOTLIN_JAVA_STDLIB_NAME + "-" + kotlinVersion + "-sources.jar",
                    PathUtil.KOTLIN_JAVA_RUNTIME_JDK7_NAME + "-" + kotlinVersion + "-sources.jar",
                    PathUtil.KOTLIN_JAVA_RUNTIME_JDK8_NAME + "-" + kotlinVersion + "-sources.jar",
                    "annotations-13.0-sources.jar"
            );

            return true;
        });
    }

    @Test
    public void testLibraryWithoutPaths() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        fixture.doTestSingleJvmModule();
    }

    @Test
    public void testStdlibDoesntHaveCompileScope() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        fixture.doTestSingleJvmModule();
    }

    @Test
    public void testTwoModules() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        Module[] modules = fixture.getModules();
        for (Module module : modules) {
            fixture.assertNotConfigured(module, fixture.getJvmConfigurator());
            fixture.configure(module, fixture.getJvmConfigurator());
            fixture.assertConfigured(module, fixture.getJvmConfigurator());
        }
    }

    @Test
    public void testKotlinBundledUsedInLibraryClasses() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        assertTrue(KotlinBundledUsageDetector.isKotlinBundledPotentiallyUsedInLibraries(fixture.getProject()));
    }

    @Test
    public void testKotlinBundledUsedInModuleLibraryClasses() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        assertTrue(KotlinBundledUsageDetector.isKotlinBundledPotentiallyUsedInLibraries(fixture.getProject()));
    }

    @Test
    public void testKotlinBundledUsedInUnusedLibraryClasses() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        // it is true because [org.jetbrains.kotlin.idea.macros.KotlinBundledUsageDetector.ModelChangeListener] triggers once per project
        // we must have [org.jetbrains.kotlin.idea.macros.KotlinBundledUsageDetector.MyStartupActivity] to process reopened projects
        assertTrue(KotlinBundledUsageDetector.isKotlinBundledPotentiallyUsedInLibraries(fixture.getProject()));
    }

    // The JS configurator does not work with the new klib format because it requires target platforms to be set correctly
    //public void testNewLibrary_js() {
    //    doTestSingleJsModule();
    //}

    // The JS configurator does not work with the new klib format because it requires target platforms to be set correctly
    //public void testJsLibraryWithoutPaths_js() {
    //    doTestSingleJsModule();
    //}

    @Test
    public void testProjectWithoutFacetWithRuntime106WithoutLanguageLevel() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        assertEquals(LanguageVersion.KOTLIN_1_0, LanguageVersionSettingsProviderUtils.getLanguageVersionSettings(fixture.getModule()).getLanguageVersion());
        assertEquals(LanguageVersion.KOTLIN_1_0, LanguageVersionSettingsProviderUtils.getLanguageVersionSettings(fixture.getProject()).getLanguageVersion());

        KotlinCommonCompilerArgumentsHolder.Companion.getInstance(fixture.getProject()).update(settings -> {
            settings.setLanguageVersion(LanguageVersion.KOTLIN_1_6.getVersionString());
            return null;
        });

        // Emulate project root change, as after changing Kotlin language settings in the preferences
        WriteAction.runAndWait(() -> {
            ProjectRootManagerEx.getInstanceEx(fixture.getProject()).makeRootsChange(EmptyRunnable.INSTANCE, RootsChangeRescanningInfo.NO_RESCAN_NEEDED);
        });

        assertEquals(LanguageVersion.KOTLIN_1_6, LanguageVersionSettingsProviderUtils.getLanguageVersionSettings(fixture.getModule()).getLanguageVersion());
        assertEquals(LanguageVersion.KOTLIN_1_6, LanguageVersionSettingsProviderUtils.getLanguageVersionSettings(fixture.getProject()).getLanguageVersion());
    }

    @Test
    public void testProjectWithoutFacetWithRuntime11WithoutLanguageLevel() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        assertEquals(LanguageVersion.KOTLIN_1_1, LanguageVersionSettingsProviderUtils.getLanguageVersionSettings(fixture.getModule()).getLanguageVersion());
        assertEquals(LanguageVersion.KOTLIN_1_1, LanguageVersionSettingsProviderUtils.getLanguageVersionSettings(fixture.getProject()).getLanguageVersion());
    }

    @Test
    public void testProjectWithoutFacetWithRuntime11WithLanguageLevel10() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        assertEquals(LanguageVersion.KOTLIN_1_0, LanguageVersionSettingsProviderUtils.getLanguageVersionSettings(fixture.getModule()).getLanguageVersion());
        assertEquals(LanguageVersion.KOTLIN_1_0, LanguageVersionSettingsProviderUtils.getLanguageVersionSettings(fixture.getProject()).getLanguageVersion());
    }

    @Test
    public void testProjectWithFacetWithRuntime11WithLanguageLevel10() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        assertEquals(LanguageVersion.KOTLIN_1_0, LanguageVersionSettingsProviderUtils.getLanguageVersionSettings(fixture.getModule()).getLanguageVersion());
        assertEquals(
                KotlinPluginLayout.getStandaloneCompilerVersion().getLanguageVersion(),
                LanguageVersionSettingsProviderUtils.getLanguageVersionSettings(fixture.getProject()).getLanguageVersion()
        );
    }

    @Test
    public void testJsLibraryVersion11() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        Library jsRuntime = getFirstLibrary(fixture.getProject());
        IdeKotlinVersion version = KotlinJavaScriptStdlibDetectorFacility.INSTANCE.getStdlibVersion(fixture.getProject(), jsRuntime);
        assertEquals(new KotlinVersion(1, 1, 0), version.getKotlinVersion());
    }

    @Test
    public void testJsLibraryVersion106() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        Library jsRuntime = getFirstLibrary(fixture.getProject());
        IdeKotlinVersion version = KotlinJavaScriptStdlibDetectorFacility.INSTANCE.getStdlibVersion(fixture.getProject(), jsRuntime);
        assertEquals(new KotlinVersion(1, 0, 6), version.getKotlinVersion());
    }

    @Test
    public void testJvmProjectWithV1FacetConfig() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        IKotlinFacetSettings settings = KotlinFacetSettingsProvider.Companion.getInstance(fixture.getProject()).getInitializedSettings(fixture.getModule());
        K2JVMCompilerArguments arguments = (K2JVMCompilerArguments) settings.getCompilerArguments();
        assertFalse(settings.getUseProjectSettings());
        assertEquals(LanguageVersion.KOTLIN_1_1, settings.getLanguageLevel());
        assertEquals(LanguageVersion.KOTLIN_1_0, settings.getApiLevel());
        assertEquals(JvmPlatforms.INSTANCE.getJvm8(), settings.getTargetPlatform());
        assertEquals("1.1", arguments.getLanguageVersion());
        assertEquals("1.0", arguments.getApiVersion());
        assertEquals("1.7", arguments.getJvmTarget());
        assertEquals("-version -Xallow-kotlin-package -Xskip-metadata-version-check",
                     settings.getCompilerSettings().getAdditionalArguments());
    }

    @Test
    public void testJsProjectWithV1FacetConfig() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        IKotlinFacetSettings settings = KotlinFacetSettingsProvider.Companion.getInstance(fixture.getProject()).getInitializedSettings(fixture.getModule());
        K2JSCompilerArguments arguments = (K2JSCompilerArguments) settings.getCompilerArguments();
        assertFalse(settings.getUseProjectSettings());
        assertEquals(LanguageVersion.KOTLIN_1_1, settings.getLanguageLevel());
        assertEquals(LanguageVersion.KOTLIN_1_0, settings.getApiLevel());
        assertEquals(JsPlatforms.INSTANCE.getDefaultJsPlatform(), settings.getTargetPlatform());
        assertEquals("1.1", arguments.getLanguageVersion());
        assertEquals("1.0", arguments.getApiVersion());
        assertEquals("amd", arguments.getModuleKind());
        assertEquals("-version -meta-info", settings.getCompilerSettings().getAdditionalArguments());
    }

    @Test
    public void testJvmProjectWithV2FacetConfig() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        IKotlinFacetSettings settings = KotlinFacetSettingsProvider.Companion.getInstance(fixture.getProject()).getInitializedSettings(fixture.getModule());
        K2JVMCompilerArguments arguments = (K2JVMCompilerArguments) settings.getCompilerArguments();
        assertFalse(settings.getUseProjectSettings());
        assertEquals(LanguageVersion.KOTLIN_1_1, settings.getLanguageLevel());
        assertEquals(LanguageVersion.KOTLIN_1_0, settings.getApiLevel());
        assertEquals(JvmPlatforms.INSTANCE.getJvm8(), settings.getTargetPlatform());
        assertEquals("1.1", arguments.getLanguageVersion());
        assertEquals("1.0", arguments.getApiVersion());
        assertEquals("1.7", arguments.getJvmTarget());
        assertEquals("-version -Xallow-kotlin-package -Xskip-metadata-version-check",
                     settings.getCompilerSettings().getAdditionalArguments());
    }

    @Test
    public void testJsProjectWithV2FacetConfig() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        IKotlinFacetSettings settings = KotlinFacetSettingsProvider.Companion.getInstance(fixture.getProject()).getInitializedSettings(fixture.getModule());
        K2JSCompilerArguments arguments = (K2JSCompilerArguments) settings.getCompilerArguments();
        assertFalse(settings.getUseProjectSettings());
        assertEquals(LanguageVersion.KOTLIN_1_1, settings.getLanguageLevel());
        assertEquals(LanguageVersion.KOTLIN_1_0, settings.getApiLevel());
        assertEquals(JsPlatforms.INSTANCE.getDefaultJsPlatform(), settings.getTargetPlatform());
        assertEquals("1.1", arguments.getLanguageVersion());
        assertEquals("1.0", arguments.getApiVersion());
        assertEquals("amd", arguments.getModuleKind());
        assertEquals("-version -meta-info", settings.getCompilerSettings().getAdditionalArguments());
    }

    @Test
    public void testJvmProjectWithV3FacetConfig() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        IKotlinFacetSettings settings = KotlinFacetSettingsProvider.Companion.getInstance(fixture.getProject()).getInitializedSettings(fixture.getModule());
        K2JVMCompilerArguments arguments = (K2JVMCompilerArguments) settings.getCompilerArguments();
        assertFalse(settings.getUseProjectSettings());
        assertEquals(LanguageVersion.KOTLIN_1_1, settings.getLanguageLevel());
        assertEquals(LanguageVersion.KOTLIN_1_0, settings.getApiLevel());
        assertEquals(JvmPlatforms.INSTANCE.getJvm8(), settings.getTargetPlatform());
        assertEquals("1.1", arguments.getLanguageVersion());
        assertEquals("1.0", arguments.getApiVersion());
        assertEquals("1.7", arguments.getJvmTarget());
        assertEquals("-version -Xallow-kotlin-package -Xskip-metadata-version-check",
                     settings.getCompilerSettings().getAdditionalArguments());
    }

    @Test
    public void testJvmProjectWithV4FacetConfig() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        IKotlinFacetSettings settings = KotlinFacetSettingsProvider.Companion.getInstance(fixture.getProject()).getInitializedSettings(fixture.getModule());
        K2JVMCompilerArguments arguments = (K2JVMCompilerArguments) settings.getCompilerArguments();
        assertFalse(settings.getUseProjectSettings());
        assertEquals(LanguageVersion.KOTLIN_1_4, settings.getLanguageLevel());
        assertEquals(LanguageVersion.KOTLIN_1_2, settings.getApiLevel());
        assertEquals(JvmPlatforms.INSTANCE.getJvm8(), settings.getTargetPlatform());
        assertEquals("1.4", arguments.getLanguageVersion());
        assertEquals("1.2", arguments.getApiVersion());
        assertEquals("1.8", arguments.getJvmTarget());
        assertEquals("-version -Xallow-kotlin-package -Xskip-metadata-version-check", settings.getCompilerSettings().getAdditionalArguments());
    }

    @Test
    public void testJvmProjectWithJvmTarget11() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        IKotlinFacetSettings settings = KotlinFacetSettingsProvider.Companion.getInstance(fixture.getProject()).getInitializedSettings(fixture.getModule());
        assertEquals(JvmPlatforms.INSTANCE.jvmPlatformByTargetVersion(JvmTarget.JVM_11), settings.getTargetPlatform());
    }

    @Test
    public void testImplementsDependency() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        ModuleManager moduleManager = ModuleManager.getInstance(fixture.getProject());

        Module module1 = moduleManager.findModuleByName("module1");
        assert module1 != null;

        Module module2 = moduleManager.findModuleByName("module2");
        assert module2 != null;

        assertEquals(emptyList(), KotlinFacet.Companion.get(module1).getConfiguration().getSettings().getImplementedModuleNames());
        assertEquals(singletonList("module1"),
                     KotlinFacet.Companion.get(module2).getConfiguration().getSettings().getImplementedModuleNames());
    }

    @Test
    public void testJava9WithModuleInfo() {
        configureFacetAndCheckJvm(JvmTarget.JVM_9);
    }

    @Test
    public void testJava9WithModuleInfoWithStdlibAlready() {
        checkAddStdlibModule();
    }

    @Test
    public void testProjectWithFreeArgs() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        assertEquals(singletonList("true"),
                     KotlinCommonCompilerArgumentsHolder.Companion.getInstance(fixture.getProject()).getSettings().getFreeArgs());
    }

    @Test
    public void testProjectWithInternalArgs() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        List<ManualLanguageFeatureSetting> internalArguments =
                KotlinCommonCompilerArgumentsHolder.Companion.getInstance(fixture.getProject()).getSettings().getInternalArguments();
        assertEquals(
                0,
                internalArguments.size()
        );
    }

    private void checkAddStdlibModule() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        fixture.doTestSingleJvmModule();

        Module module = fixture.getModule();
        Sdk moduleSdk = ModuleRootManager.getInstance(fixture.getModule()).getSdk();
        assertNotNull(moduleSdk, "Module SDK is not defined");

        PsiJavaModule javaModule = runInEdtAndGet(() -> JavaIndicesUtils.findModuleInfoFile(fixture.getProject(), module.getModuleScope()));
        assertNotNull(javaModule);

        PsiRequiresStatement stdlibDirective = JavaPsiUtils.findRequireDirective(javaModule, KOTLIN_STDLIB_MODULE_NAME);
        assertNotNull(stdlibDirective, "Require directive for " + KOTLIN_STDLIB_MODULE_NAME + " is expected");

        long numberOfStdlib = StreamSupport.stream(javaModule.getRequires().spliterator(), false)
                .filter((statement) -> KOTLIN_STDLIB_MODULE_NAME.equals(statement.getModuleName()))
                .count();

        assertEquals(1, numberOfStdlib, "Only one standard library directive is expected");
    }

    private void configureFacetAndCheckJvm(JvmTarget jvmTarget) {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
      IdeModifiableModelsProvider modelsProvider = ProjectDataManager.getInstance().createModifiableModelsProvider(fixture.getProject());
        try {
            KotlinFacet facet = FacetUtilsKt.getOrCreateFacet(fixture.getModule(), modelsProvider, false, null, false);
            TargetPlatform platform = JvmPlatforms.INSTANCE.jvmPlatformByTargetVersion(jvmTarget);
            FacetUtilsKt.configureFacet(facet, IdeKotlinVersion.get("1.4.0"), platform, modelsProvider);
            assertEquals(platform, facet.getConfiguration().getSettings().getTargetPlatform());
            assertEquals(jvmTarget.getDescription(),
                         ((K2JVMCompilerArguments) facet.getConfiguration().getSettings().getCompilerArguments()).getJvmTarget());
        } finally {
            runInEdtAndGet(new Function0<Void>() {
                @Override
                public Void invoke() {
                    modelsProvider.dispose();
                    return null;
                }
            });
        }
    }

    @Test
    public void testJvm8InProjectJvm6InModule() {
        configureFacetAndCheckJvm(JvmTarget.JVM_1_6);
    }

    @Test
    public void testJvm6InProjectJvm8InModule() {
        configureFacetAndCheckJvm(JvmTarget.JVM_1_8);
    }

    @Test
    public void testProjectWithoutFacetWithJvmTarget18() {
        ConfigureKotlinTestFixture fixture = configureKotlin.get();
        assertEquals(JvmPlatforms.INSTANCE.getJvm8(), TargetPlatformDetectorUtils.getPlatform(fixture.getModule()));
    }

    private static Library getFirstLibrary(@NotNull Project project) {
        Ref<Library> ref = new Ref<>();
        OrderEnumerator.orderEntries(project).forEachLibrary((library) ->{
            ref.set(library);
            return true;
        });
        return ref.get();
    }

    private static class LibraryCountingRootPolicy extends RootPolicy<Integer> {
        @Override
        public Integer visitLibraryOrderEntry(@NotNull LibraryOrderEntry libraryOrderEntry, Integer value) {
            return value + 1;
        }
    }
}
