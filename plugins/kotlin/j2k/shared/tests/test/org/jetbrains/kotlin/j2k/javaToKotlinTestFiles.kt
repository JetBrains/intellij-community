// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.j2k

import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import java.io.File

internal fun JavaCodeInsightTestFixture.addSharedTestDataFile(fileName: String, dirName: String? = null) {
    addTestFile(File(KotlinRoot.DIR, "j2k/shared/tests/testData/$fileName"), dirName)
}

internal fun JavaCodeInsightTestFixture.addTestFile(file: File, dirName: String? = null): VirtualFile {
    val filePath = (if (dirName != null) "$dirName/" else "") + file.name
    return addFileToProject(filePath, FileUtil.loadFile(file, true)).virtualFile
}

// Needed to make the Kotlin compiler think it is running on JDK 16+
// see org.jetbrains.kotlin.resolve.jvm.checkers.JvmRecordApplicabilityChecker
internal fun JavaCodeInsightTestFixture.addJavaLangRecordClass() {
    addClass(
        """
        package java.lang;
        public abstract class Record {}
        """.trimIndent()
    )
}

internal fun JavaCodeInsightTestFixture.addJpaAnnotations() {
    for (pkg in listOf("javax.persistence", "jakarta.persistence")) {
        for (name in listOf(
            "Column", "Embedded", "GeneratedValue", "Id", "ManyToMany", "OneToMany", "Transient", "Version"
        )) {
            addClass(
                """
                package $pkg;

                import java.lang.annotation.Target;
                import static java.lang.annotation.ElementType.FIELD;
                import static java.lang.annotation.ElementType.METHOD;

                @Target({METHOD, FIELD})
                public @interface $name {}
                """.trimIndent()
            )
        }
        for (name in listOf("Embeddable", "Entity", "MappedSuperclass")) {
            addClass(
                """
                package $pkg;

                import java.lang.annotation.Target;
                import static java.lang.annotation.ElementType.TYPE;

                @Target(TYPE)
                public @interface $name {}
                """.trimIndent()
            )
        }
    }
}

internal fun JavaCodeInsightTestFixture.addMockitoAnnotations() {
    addClass(
        """
        package org.mockito;

        public @interface Mock {}
        """.trimIndent()
    )
}

internal fun JavaCodeInsightTestFixture.addJunitTestAnnotations() {
    addClass(
        """
        package org.junit;

        public @interface Test {}
        """.trimIndent()
    )
    addClass(
        """
        package org.junit.jupiter.api;

        public @interface Test {}
        """.trimIndent()
    )
}
