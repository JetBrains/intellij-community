// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ide.actions.searcheverywhere;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.util.Processor;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import javax.swing.ListCellRenderer;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class SearchModelTest {

  private final static SearchEverywhereContributor<Object> STUB_CONTRIBUTOR_1 = createStubContributor(100);
  private final static SearchEverywhereContributor<Object> STUB_CONTRIBUTOR_2 = createStubContributor(200);
  private final static SearchEverywhereContributor<Object> STUB_CONTRIBUTOR_3 = createStubContributor(300);

  @Test
  public void testMixingModel() {
    SearchListModel model = new MixedSearchListModel();

    // adding to empty -----------------------------------------------------------------------
    model.addElements(Arrays.asList(
      new SearchEverywhereFoundElementInfo("item_300", 300, STUB_CONTRIBUTOR_2),
      new SearchEverywhereFoundElementInfo("item_340", 340, STUB_CONTRIBUTOR_3),
      new SearchEverywhereFoundElementInfo("item_160", 160, STUB_CONTRIBUTOR_1),
      new SearchEverywhereFoundElementInfo("item_130", 130, STUB_CONTRIBUTOR_3),
      new SearchEverywhereFoundElementInfo("item_280_2", 280, STUB_CONTRIBUTOR_2)
    ));

    List<Object> actualItems = model.getItems();
    List<Object> expectedItems = Arrays.asList("item_340", "item_300", "item_280_2", "item_160", "item_130");
    assertEquals(expectedItems, actualItems, "Adding elements to empty model");

    // adding before freeze -----------------------------------------------------------------------
    model.addElements(Arrays.asList(
      new SearchEverywhereFoundElementInfo("item_370", 370, STUB_CONTRIBUTOR_3),
      new SearchEverywhereFoundElementInfo("item_250", 250, STUB_CONTRIBUTOR_2),
      new SearchEverywhereFoundElementInfo("item_280_3", 280, STUB_CONTRIBUTOR_3),
      new SearchEverywhereFoundElementInfo("item_280_1", 280, STUB_CONTRIBUTOR_1)
    ));

    actualItems = model.getItems();
    expectedItems = Arrays.asList("item_370", "item_340", "item_300", "item_280_1", "item_280_2", "item_280_3",
                                  "item_250", "item_160", "item_130");
    assertEquals(expectedItems, actualItems, "Adding to existing items before freeze");

    // "more" elements -----------------------------------------------------------------------
    model.setHasMore(STUB_CONTRIBUTOR_1, true);
    model.setHasMore(STUB_CONTRIBUTOR_3, true);

    actualItems = model.getItems();
    expectedItems = Arrays.asList("item_370", "item_340", "item_300", "item_280_1", "item_280_2", "item_280_3",
                                  "item_250", "item_160", "item_130", SearchListModel.MORE_ELEMENT);
    assertEquals(expectedItems, actualItems, "Adding 'more' item");

    // adding after freeze -----------------------------------------------------------------------
    model.clearMoreItems();
    model.freezeElements();
    model.addElements(Arrays.asList(
      new SearchEverywhereFoundElementInfo("item_360", 300, STUB_CONTRIBUTOR_3),
      new SearchEverywhereFoundElementInfo("item_100", 100, STUB_CONTRIBUTOR_1),
      new SearchEverywhereFoundElementInfo("item_220", 220, STUB_CONTRIBUTOR_2)
    ));

    actualItems = model.getItems();
    expectedItems = Arrays.asList("item_370", "item_340", "item_300", "item_280_1", "item_280_2", "item_280_3", "item_250",
                                  "item_160", "item_130", "item_360", "item_220", "item_100");
    assertEquals(expectedItems, actualItems, "Adding to existing items after freeze");

    // expiring results -----------------------------------------------------------------------
    model.expireResults();
    model.addElements(Arrays.asList(
      new SearchEverywhereFoundElementInfo("item_310", 310, STUB_CONTRIBUTOR_1),
      new SearchEverywhereFoundElementInfo("item_130", 250, STUB_CONTRIBUTOR_3),
      new SearchEverywhereFoundElementInfo("item_270", 270, STUB_CONTRIBUTOR_2),
      new SearchEverywhereFoundElementInfo("item_330", 330, STUB_CONTRIBUTOR_3),
      new SearchEverywhereFoundElementInfo("item_100", 240, STUB_CONTRIBUTOR_2),
      new SearchEverywhereFoundElementInfo("item_210", 210, STUB_CONTRIBUTOR_1)
    ));

    actualItems = model.getItems();
    expectedItems = Arrays.asList("item_330", "item_310", "item_270", "item_130", "item_100", "item_210");
    assertEquals(expectedItems, actualItems, "Adding after expire");
  }

  @NotNull
  private static SearchEverywhereContributor<Object> createStubContributor(int weight) {
    String id = UUID.randomUUID().toString();
    return new SearchEverywhereContributor<>() {
      @NotNull
      @Override
      public String getSearchProviderId() {
        return id;
      }

      @NotNull
      @Override
      public String getGroupName() {
        return id;
      }

      @Override
      public int getSortWeight() {
        return weight;
      }

      @Override
      public boolean showInFindResults() {
        return false;
      }

      @Override
      public void fetchElements(@NotNull String pattern,
                                @NotNull ProgressIndicator progressIndicator,
                                @NotNull Processor<? super Object> consumer) {

      }

      @Override
      public boolean processSelectedItem(@NotNull Object selected, int modifiers, @NotNull String searchText) {
        return false;
      }

      @NotNull
      @Override
      public ListCellRenderer<? super Object> getElementsRenderer() {
        throw new UnsupportedOperationException();
      }
    };
  }
}
