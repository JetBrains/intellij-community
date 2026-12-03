/*
 * Copyright 2000-2017 JetBrains s.r.o.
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
package com.intellij.execution.filters;

import com.intellij.execution.impl.InlayProvider;
import com.intellij.mock.MockDumbService;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;

@TestApplication
public class CompositeFilterTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  private CompositeFilter myCompositeFilter;

  @BeforeEach
  void setUp() {
    myCompositeFilter = new CompositeFilter(new MockDumbService(projectFixture.get()));
    myCompositeFilter.setForceUseAllFilters(false);
  }

  @Test
  public void testApplyNextFilter() {
    Assertions.assertNull(applyFilter());

    myCompositeFilter.addFilter(returnNullFilter());
    Assertions.assertNull(applyFilter());

    myCompositeFilter.addFilter(returnContinuingResultFilter());
    notNullResultOfSize(applyFilter(), 1);

    myCompositeFilter.addFilter(returnNullFilter());
    myCompositeFilter.addFilter(returnContinuingResultFilter());
    notNullResultOfSize(applyFilter(), 2);

    myCompositeFilter.addFilter(returnNullFilter());
    notNullResultOfSize(applyFilter(), 2);

    myCompositeFilter.addFilter(returnResultFilter());
    notNullResultOfSize(applyFilter(), 3);

    myCompositeFilter.addFilter(returnResultFilter());
    notNullResultOfSize(applyFilter(), 3);

    myCompositeFilter.setForceUseAllFilters(true);
    notNullResultOfSize(applyFilter(), 4);

  }

  @Test
  public void testApplyBadFilter() {
    myCompositeFilter.addFilter(throwSOEFilter());
    try {
      Assertions.assertNull(applyFilter());
      Assertions.fail("Exception expected");
    }
    catch (Exception e) {
      Assertions.assertTrue(e.getMessage().contains("Error while applying com.intellij.execution.filters.CompositeFilterTest$"));
    }
  }

  @Test
  public void testLoneResultKeepsItsClass() {
    InlayResult inlayResult = new InlayResult();
    myCompositeFilter.addFilter((_, _) -> inlayResult);

    Assertions.assertSame(inlayResult, applyFilter());
  }

  @Test
  public void testMergedResultKeepsItemClass() {
    InlayResult inlayResult = new InlayResult();
    inlayResult.setNextAction(Filter.NextAction.CONTINUE_FILTERING);
    myCompositeFilter.addFilter((_, _) -> inlayResult);
    myCompositeFilter.addFilter(returnResultFilter());

    Filter.Result result = applyFilter();
    notNullResultOfSize(result, 2);
    Assertions.assertNotSame(inlayResult, result);
    Assertions.assertSame(inlayResult, result.getResultItems().getFirst());
  }

  private Filter.Result applyFilter() {
    return ReadAction.computeBlocking(() -> myCompositeFilter.applyFilter("foo\n", 10));
  }

  private static void notNullResultOfSize(Filter.Result object, int expected) {
    Assertions.assertNotNull(object);
    List<Filter.ResultItem> resultItems = object.getResultItems();
    Assertions.assertEquals(expected, resultItems.size());

    for (Filter.ResultItem resultItem : resultItems) {
      Assertions.assertNotNull(resultItem);
    }
  }

  private static Filter throwSOEFilter() {
    //noinspection InfiniteRecursion
    return new Filter() {
      @Nullable
      @Override
      public Result applyFilter(@NotNull String line, int entireLength) {
        return applyFilter(line, entireLength);
      }
    };
  }

  private static Filter returnNullFilter() {
    return (_, _) -> null;
  }

  private static Filter returnResultFilter() {
    return (_, _) -> createFilterResult();
  }

  private static Filter returnContinuingResultFilter() {
    return (_, _) -> {
      Filter.Result result = createFilterResult();
      result.setNextAction(Filter.NextAction.CONTINUE_FILTERING);
      return result;
    };
  }

  private static Filter.Result createFilterResult() {
    return new Filter.Result(1, 1, null, null);
  }

  private static final class InlayResult extends Filter.Result implements InlayProvider {
    private InlayResult() {
      super(1, 1, null, null);
    }
  }
}