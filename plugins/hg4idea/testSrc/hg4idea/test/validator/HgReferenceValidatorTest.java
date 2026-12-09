/*
 * Copyright 2000-2014 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package hg4idea.test.validator;

import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import hg4idea.test.HgPlatformTestContext;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;
import org.zmlx.hg4idea.repo.HgRepository;
import org.zmlx.hg4idea.repo.HgRepositoryImpl;
import org.zmlx.hg4idea.util.HgBranchReferenceValidator;

import java.util.Collection;
import java.util.List;

import static com.intellij.openapi.vcs.Executor.cd;
import static com.intellij.openapi.vcs.Executor.echo;
import static hg4idea.test.HgExecutor.hg;
import static hg4idea.test.HgPlatformTestContext.hgPlatformContextFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@ParameterizedClass(name = "{0}")
@MethodSource("createData")
public class HgReferenceValidatorTest {
  private final TestFixture<HgPlatformTestContext> hgFixture = hgPlatformContextFixture();

  private HgBranchReferenceValidator myValidator;
  private static final String BRANCH_NAME = "ABranch";
  private static final String UNCOMMITTED_BRANCH = "uncommitted new branch";

  @NotNull private final String myBranchName;
  private final boolean myExpected;

  @BeforeEach
  void before() {
    HgPlatformTestContext context = hgFixture.get();
    HgRepository hgRepository = HgRepositoryImpl.getInstance(context.getRepository(), context.getProject(), context.getProject());
    assertNotNull(hgRepository);
    myValidator = new HgBranchReferenceValidator(hgRepository);
    cd(context.getRepository());
    hg("branch '" + BRANCH_NAME + "'");
    String firstFile = "file.txt";
    echo(firstFile, BRANCH_NAME);
    hg("commit -m 'createdBranch " + BRANCH_NAME + "' ");
    hg("branch '" + UNCOMMITTED_BRANCH + "'");
    hgRepository.update();
  }

  @SuppressWarnings({"JUnitTestCaseWithNonTrivialConstructors"})
  public HgReferenceValidatorTest(@NotNull String name, @NotNull String branchName, boolean expected) {
    myBranchName = branchName;
    myExpected = expected;
  }


  public static Collection<Object[]> createData() {
    return List.of(new Object[][]{
      {"WORD", "branch", true},
      {"UNDERSCORED_WORD", "new_branch", true},
      {"HIERARCHY", "user/branch", true},
      {"HIERARCHY_2", "user/branch/sub_branch", true},
      {"BEGINS_WITH_SLASH", "/branch", true},
      {"WITH_DOTS", "complex.branch.name", true},
      {"WITH_WHITESPACES", "branch with whitespaces", true},
      {"WITH_SPECIAL_CHARS", "bra~nch-^%$", true},
      {"NOT_RESERVED", "TIP", true},
      {"CONTAINS_COLON", "bra:nch", false},
      {"ONLY_DIGITS", "876876", false},
      {"START_WITH_COLON", ":branch", false},
      {"ENDS_WITH_COLON", "branch:", false},
      {"RESERVED_WORD", "tip", false},
      {"BRANCH_CONFLICT", BRANCH_NAME, false},
      {"UNCOMMITTED_BRANCH_CONFLICT", UNCOMMITTED_BRANCH, false},
    });
  }

  @Test
  public void testValid() {
    assertEquals(myExpected, myValidator.checkInput(myBranchName), " Wrong validation for " + myBranchName);
    assertEquals(myExpected, myValidator.canClose(myBranchName), " Should be valid " + myBranchName);
  }
}
