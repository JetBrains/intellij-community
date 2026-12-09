// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.grazie.spellchecker.dictionary;

import com.intellij.spellchecker.dictionary.Dictionary;
import com.intellij.spellchecker.dictionary.ProjectDictionary;
import com.intellij.spellchecker.dictionary.UserDictionary;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.intellij.spellchecker.dictionary.Dictionary.LookupStatus.Alien;
import static com.intellij.spellchecker.dictionary.Dictionary.LookupStatus.Present;
import static java.util.Arrays.asList;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class ProjectDictionaryTest {
  private static final String AAAA = "AAAA";
  private static final String BBBB = "BBBB";
  private static final Collection<String> PROJECT_WORDS = asList(AAAA, BBBB);
  private static final ProjectDictionary myProjectDictionary = createProjectDictionary(PROJECT_WORDS);

  private static ProjectDictionary createProjectDictionary(Collection<String> projectWords) {
    String currentUser = System.getProperty("user.name");
    ProjectDictionary projectDictionary = new ProjectDictionary(Collections.singleton(new UserDictionary(currentUser)));
    projectDictionary.setActiveName(currentUser);
    projectDictionary.addToDictionary(projectWords);
    return projectDictionary;
  }

  private static void doContainTest(String wordToCheck) {
    doContainTest(wordToCheck, Present);
  }

  private static void doContainTest(String wordToCheck, @NotNull Dictionary.LookupStatus status) {
    assertEquals(status, myProjectDictionary.lookup(wordToCheck));
  }

  @Test
  public void testContainsProject() {
    doContainTest(BBBB);
  }

  @Test
  public void testContainsNeg() {
    doContainTest("eeeee", Alien);
  }

  @Test
  public void testWords() {
    Set<String> expected = ContainerUtil.newHashSet(AAAA, BBBB);
    assertEquals(expected, myProjectDictionary.getWords());
  }

  @Test
  public void testEditableWords() {
    Set<String> expected = new HashSet<>(PROJECT_WORDS);
    assertEquals(expected, myProjectDictionary.getEditableWords());
  }

  @Test
  public void testRemoveProjectWord() {
    ProjectDictionary projectDictionary = createProjectDictionary(PROJECT_WORDS);
    assertEquals(Present, projectDictionary.lookup(BBBB));
    projectDictionary.removeFromDictionary(BBBB);
    assertEquals(Alien, projectDictionary.lookup(BBBB));
  }

  @Test
  public void testRemoveNotPresented() {
    ProjectDictionary projectDictionary = createProjectDictionary(PROJECT_WORDS);
    String eeee = "eeee";
    assertEquals(Alien, projectDictionary.lookup(eeee));
    projectDictionary.removeFromDictionary(eeee);
    assertEquals(Alien, projectDictionary.lookup(eeee));
  }

  @Test
  public void testNoTyposInUpperCaseWords() {
    var dictionary = createProjectDictionary(Set.of("pghost"));
    assertEquals(Present, dictionary.lookup("PGHOST"));
    assertEquals(Present, dictionary.lookup("Pghost"));
    assertEquals(Alien, dictionary.lookup("pgHoSt"));
  }

  @Test
  public void testClear() {
    ProjectDictionary projectDictionary = createProjectDictionary(PROJECT_WORDS);
    projectDictionary.clear();

    // current behavior
    assert ContainerUtil.and(PROJECT_WORDS, w -> projectDictionary.lookup(w) == Alien);
  }

  @Test
  public void testAdd() {
    ProjectDictionary projectDictionary = createProjectDictionary(PROJECT_WORDS);
    projectDictionary.addToDictionary("EEEE");

    assert projectDictionary.lookup("EEEE") == Present;
  }

  @Test
  public void testAddCollection() {
    ProjectDictionary projectDictionary = createProjectDictionary(PROJECT_WORDS);
    List<String> wordsToAdd = asList("EEEE", "KKKK");
    projectDictionary.addToDictionary(wordsToAdd);

    assert ContainerUtil.and(wordsToAdd, word -> projectDictionary.lookup(word) == Present);
  }

  @Test
  public void testReplace() {
    ProjectDictionary projectDictionary = createProjectDictionary(PROJECT_WORDS);
    List<String> wordsToReplace = asList("EEEE", "KKKK");
    projectDictionary.replaceAll(wordsToReplace);

    assert ContainerUtil.and(wordsToReplace, word -> projectDictionary.lookup(word) == Present);
    assert ContainerUtil.and(PROJECT_WORDS, projectWord -> projectDictionary.lookup(projectWord) == Alien);
  }

  @Test
  public void testGetSuggestions() {
    List<String> suggestions = new ArrayList<>();
    myProjectDictionary.consumeSuggestions("AAAB", suggestions::add);
    assert suggestions.isEmpty(); // TODO: change current behavior
  }

  @Test
  public void testNoSuggestions() {
    List<String> suggestions = new ArrayList<>();
    myProjectDictionary.consumeSuggestions("EEEE", suggestions::add);
    assert suggestions.isEmpty();
  }
}
