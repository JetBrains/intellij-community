// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.parcelize.ide.test

import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.fir.extensions.FirExtensionRegistrarAdapter
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.quickfix.tests.k2QuickFixTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.parcelize.ParcelizeNames
import org.jetbrains.kotlin.parcelize.fir.FirParcelizeExtensionRegistrar
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach

private val WITH_PARCELIZE_KOTLIN_TEST = KotlinWithJdkAndRuntimeLightProjectDescriptor(
    arrayListOf(
        TestKotlinArtifacts.kotlinStdlib,
        TestKotlinArtifacts.parcelizeRuntime
    ),
    arrayListOf(TestKotlinArtifacts.kotlinStdlibSources)
)

/**
 * Runs the K2 quick fix tests with the Parcelize compiler plugin and the `android.os.Parcel` and `android.os.Parcelable` stubs.
 */
abstract class AbstractParcelizeK2QuickFixTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = WITH_PARCELIZE_KOTLIN_TEST)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        val tester = k2QuickFixTester(fixture)
        KotlinTestUtils.runTest({ tester.doTest(it) }, javaClass, testDataFilePath)
    }

    @BeforeEach
    fun setUpParcelize() {
        fixture.addClass("""package android.os;
            public final class Parcel {
                public int readInt() { throw new RuntimeException("Stub!"); }
                public String readString() { throw new RuntimeException("Stub!"); }
                public void writeInt(int val) { throw new RuntimeException("Stub!"); }
                public void writeString(String val) { throw new RuntimeException("Stub!"); }
            }""")
        fixture.addClass(
            """package android.os;
               public interface Parcelable {
                    int CONTENTS_FILE_DESCRIPTOR = 1;
                    int PARCELABLE_WRITE_RETURN_VALUE = 1;
                    int describeContents();
                    void writeToParcel(Parcel var1, int var2);
                    interface ClassLoaderCreator<T> extends Creator<T> {
                        T createFromParcel(Parcel var1, ClassLoader var2);
                    }
                    interface Creator<T> {
                        T createFromParcel(Parcel var1);
                        T[] newArray(int var1);
                    }
               }"""
        )
        val extensionPoint = fixture.project.extensionArea.getExtensionPoint<FirExtensionRegistrarAdapter>(FirExtensionRegistrarAdapter.name)
        extensionPoint.registerExtension(
            FirParcelizeExtensionRegistrar(ParcelizeNames.PARCELIZE_CLASS_FQ_NAMES),
            fixture.testRootDisposable
        )
    }

    @AfterEach
    fun invalidateK2Caches() {
        runInEdtAndWait { fixture.project.invalidateCaches() }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(WITH_PARCELIZE_KOTLIN_TEST)
    }
}
