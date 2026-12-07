package com.intellij.codeInsight;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.XmlElementFactory;
import com.intellij.psi.xml.XmlTag;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.IncorrectOperationException;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * author: lesya
 */
@TestApplication
public class SearchingInXmlTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  @Test
  public void test() throws IncorrectOperationException {
    ReadAction.runBlocking(() -> {
      XmlTag xmlTag = XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<root>" +
                                                       "<tag1><name>name1</name><value>1</value></tag1>" +
                                                       "<tag1><name>name2</name><value>2</value></tag1>" +
                                                       "<tag1><name>name3</name><value>3</value></tag1>" +
                                                       "<tag1><name>name4</name><value>4</value></tag1>" +
                                                       "<tag1><name>name5</name><value>5</value></tag1>" +
                                                       "<tag1><name>name6</name><value>6</value></tag1>" +
                                                       "<tag1><name>name7</name><value>7</value></tag1>" +
                                                       "</root>");
      XmlTag found = find("name", "name4", "tag1", xmlTag);

      assertEquals("4", found.findFirstSubTag("value").getValue().getText());
    });
  }

  // Read the function name and parameter names to find out what this function does... :-)
  @Nullable
  private static XmlTag find(String subTag, String withValue, String forTag, XmlTag insideRoot) {
    final XmlTag[] forTags = insideRoot.findSubTags(forTag);

    for (XmlTag tag : forTags) {
      final XmlTag[] allTags = tag.findSubTags(subTag);

      for (XmlTag curTag : allTags) {
        if (curTag.getName().equals(subTag) && curTag.getValue().getTrimmedText().equalsIgnoreCase(withValue)) {
          return tag;
        }
      }
    }

    return null;
  }
}
