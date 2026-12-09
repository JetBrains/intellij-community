// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tasks.vcs;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vcs.CheckinProjectPanel;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.ProjectLevelVcsManager;
import com.intellij.openapi.vcs.VcsDirectoryMapping;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ChangeListManager;
import com.intellij.openapi.vcs.changes.ChangeListManagerGate;
import com.intellij.openapi.vcs.changes.ChangeListManagerImpl;
import com.intellij.openapi.vcs.changes.ChangeProvider;
import com.intellij.openapi.vcs.changes.ChangelistBuilder;
import com.intellij.openapi.vcs.changes.CommitContext;
import com.intellij.openapi.vcs.changes.CurrentContentRevision;
import com.intellij.openapi.vcs.changes.LocalChangeList;
import com.intellij.openapi.vcs.changes.VcsDirtyScope;
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager;
import com.intellij.openapi.vcs.changes.committed.MockAbstractVcs;
import com.intellij.openapi.vcs.changes.shelf.ShelveChangesManager;
import com.intellij.openapi.vcs.changes.shelf.ShelvedChangeList;
import com.intellij.openapi.vcs.checkin.CheckinEnvironment;
import com.intellij.openapi.vcs.checkin.CheckinHandler;
import com.intellij.openapi.vcs.impl.ProjectLevelVcsManagerImpl;
import com.intellij.openapi.vcs.impl.projectlevelman.AllVcses;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.tasks.ChangeListInfo;
import com.intellij.tasks.Comment;
import com.intellij.tasks.LocalTask;
import com.intellij.tasks.Task;
import com.intellij.tasks.TaskManager;
import com.intellij.tasks.TaskRepository;
import com.intellij.tasks.TaskType;
import com.intellij.tasks.TestRepository;
import com.intellij.tasks.actions.OpenTaskDialog;
import com.intellij.tasks.impl.LocalTaskImpl;
import com.intellij.tasks.impl.TaskChangelistSupport;
import com.intellij.tasks.impl.TaskCheckinHandlerFactory;
import com.intellij.tasks.impl.TaskManagerImpl;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.RunAll;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.EDT;
import com.intellij.vcs.commit.ChangeListCommitState;
import com.intellij.vcs.commit.CheckinHandlersNotifier;
import com.intellij.vcs.commit.LocalChangesCommitter;
import com.intellij.vcs.commit.SingleChangeListCommitter;
import com.intellij.vcsUtil.VcsUtil;
import com.intellij.vfs.AsyncVfsEventsPostProcessorImpl;
import org.easymock.EasyMock;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.Icon;
import javax.swing.JPanel;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Set;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static java.util.Collections.singletonList;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class TaskVcsTest {
  private static final Logger LOG = Logger.getInstance(TaskVcsTest.class);

  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  private TestRepository myRepository;
  private MockAbstractVcs myVcs;
  private MyMockChangeProvider myChangeProvider;

  private ChangeListManagerImpl myChangeListManager;
  private TaskManagerImpl myTaskManager;
  private static final String TEST_FILE = "Test.txt";

  @Test
  public void testInitialState() {
    assertEquals(1, myTaskManager.getLocalTasks().size());
    final LocalTask defaultTask = myTaskManager.getLocalTasks().get(0);
    assertEquals(defaultTask, myTaskManager.getActiveTask());
    assertTrue(defaultTask.isDefault());

    assertEquals(1, myChangeListManager.getChangeLists().size());
    assertEquals(1, defaultTask.getChangeLists().size());

    assertEquals(defaultTask, myTaskManager.getAssociatedTask(myChangeListManager.getChangeLists().get(0)));
    assertEquals(defaultTask.getChangeLists().get(0).id, myChangeListManager.getChangeLists().get(0).getId());
    assertEquals(defaultTask.getChangeLists().get(0), new ChangeListInfo(myChangeListManager.getChangeLists().get(0)));
  }

  @Test
  public void testSwitchingTasks() {
    final LocalTask defaultTask = myTaskManager.getLocalTasks().get(0);

    Task task = myRepository.findTask("TEST-001");
    assertNotNull(task);
    runOpenTaskDialog(task);

    assertEquals(2, myTaskManager.getLocalTasks().size());

    LocalTask localTask = myTaskManager.getActiveTask();
    assertEquals(task, localTask);

    assertEquals(1, localTask.getChangeLists().size());
    assertEquals(1, defaultTask.getChangeLists().size());
    assertEquals(2, myChangeListManager.getChangeLists().size());
    assertEquals(localTask, myTaskManager.getAssociatedTask(myChangeListManager.getChangeLists().get(0)));

    myTaskManager.activateTask(defaultTask, false);

    assertEquals(1, localTask.getChangeLists().size());
    assertEquals(1, defaultTask.getChangeLists().size());
    assertEquals(2, myChangeListManager.getChangeLists().size());
    assertEquals(defaultTask, myTaskManager.getAssociatedTask(myChangeListManager.getChangeLists().get(0)));

    myTaskManager.activateTask(localTask, false);

    assertEquals(1, localTask.getChangeLists().size());
    assertEquals(1, defaultTask.getChangeLists().size());
    assertEquals(2, myChangeListManager.getChangeLists().size());

    LocalChangeList activeChangeList = myChangeListManager.getDefaultChangeList();
    LocalChangeList anotherChangeList = myChangeListManager.getChangeLists()
      .get(1 - myChangeListManager.getChangeLists().indexOf(activeChangeList));

    assertNotNull(activeChangeList);
    assertEquals(localTask, myTaskManager.getAssociatedTask(activeChangeList));
    assertEquals("TEST-001 Summary", activeChangeList.getName());

    assertEquals(defaultTask, myTaskManager.getAssociatedTask(anotherChangeList));
    assertEquals(LocalChangeList.getDefaultName(), anotherChangeList.getName());

    myTaskManager.activateTask(defaultTask, false);
    myChangeListManager.waitUntilRefreshed();

    assertEquals(1, localTask.getChangeLists().size());
    assertEquals(1, defaultTask.getChangeLists().size());
    assertEquals(2, myChangeListManager.getChangeLists().size());

    activeChangeList = myChangeListManager.getDefaultChangeList();
    anotherChangeList = myChangeListManager.getChangeLists().get(1 - myChangeListManager.getChangeLists().indexOf(activeChangeList));

    assertNotNull(activeChangeList);
    assertEquals(defaultTask, myTaskManager.getAssociatedTask(activeChangeList));
    assertEquals(LocalChangeList.getDefaultName(), activeChangeList.getName());

    assertEquals(localTask, myTaskManager.getAssociatedTask(anotherChangeList));
    assertEquals("TEST-001 Summary", anotherChangeList.getName());
  }

  @Test
  public void testAddChangeListViaCreateChangeListAction() {
    Task task = myRepository.findTask("TEST-001");
    assertNotNull(task);
    runOpenTaskDialog(task);
    myChangeListManager.waitUntilRefreshed();

    LocalTask defaultTask = myTaskManager.findTask(LocalTaskImpl.DEFAULT_TASK_ID);
    assertNotNull(defaultTask);
    myTaskManager.activateTask(defaultTask, false);
    myChangeListManager.waitUntilRefreshed();
    assertEquals(defaultTask, myTaskManager.getActiveTask());

    LocalTask anotherTask = myTaskManager.findTask("TEST-001");
    assertNotNull(anotherTask);
    myTaskManager.createChangeList(defaultTask, "Default (1)");
    myChangeListManager.waitUntilRefreshed();

    assertEquals(1, anotherTask.getChangeLists().size());
    assertEquals(2, defaultTask.getChangeLists().size());
    assertEquals(3, myChangeListManager.getChangeLists().size());

    LocalChangeList defaultChangeListActive = myChangeListManager.findChangeList("Default (1)");
    assertNotNull(defaultChangeListActive);
    assertTrue(defaultChangeListActive.isDefault());
    LocalChangeList defaultChangeListInactive = myChangeListManager.findChangeList(LocalChangeList.getDefaultName());
    assertNotNull(defaultChangeListInactive);
    LocalChangeList anotherChangeList = myChangeListManager.findChangeList("TEST-001 Summary");
    assertNotNull(anotherChangeList);

    assertEquals(defaultTask, myTaskManager.getAssociatedTask(defaultChangeListActive));
    assertEquals("Default (1)", defaultChangeListActive.getName());

    assertEquals(defaultTask, myTaskManager.getAssociatedTask(defaultChangeListInactive));
    assertEquals(LocalChangeList.getDefaultName(), defaultChangeListInactive.getName());

    assertEquals(anotherTask, myTaskManager.getAssociatedTask(anotherChangeList));
    assertEquals("TEST-001 Summary", anotherChangeList.getName());
  }

  @Test
  public void testRemoveChangelistViaVcsAction() {
    Task task = myRepository.findTask("TEST-001");
    assertNotNull(task);
    runOpenTaskDialog(task);
    myChangeListManager.waitUntilRefreshed();

    LocalTask defaultTask = myTaskManager.findTask(LocalTaskImpl.DEFAULT_TASK_ID);
    assertNotNull(defaultTask);
    myTaskManager.activateTask(defaultTask, false);
    myChangeListManager.waitUntilRefreshed();
    assertEquals(defaultTask, myTaskManager.getActiveTask());

    LocalTask anotherTask = myTaskManager.findTask("TEST-001");
    assertNotNull(anotherTask);

    LocalChangeList defaultChangeList = myChangeListManager.findChangeList(LocalChangeList.getDefaultName());
    assertNotNull(defaultChangeList);
    LocalChangeList anotherChangeList = myChangeListManager.findChangeList("TEST-001 Summary");
    assertNotNull(anotherChangeList);
    removeChangeList(anotherChangeList);

    assertEquals(1, anotherTask.getChangeLists().size());
    assertEquals(1, defaultTask.getChangeLists().size());
    assertEquals(1, myChangeListManager.getChangeLists().size());

    assertEquals(defaultTask, myTaskManager.getAssociatedTask(defaultChangeList));
    assertEquals(LocalChangeList.getDefaultName(), defaultChangeList.getName());
  }

  @Test
  public void testAddChangeListViaVcsAction() {
    Task task = myRepository.findTask("TEST-001");
    assertNotNull(task);
    runOpenTaskDialog(task);
    myChangeListManager.waitUntilRefreshed();

    LocalTask defaultTask = myTaskManager.findTask(LocalTaskImpl.DEFAULT_TASK_ID);
    assertNotNull(defaultTask);
    myTaskManager.activateTask(defaultTask, false);
    myChangeListManager.waitUntilRefreshed();
    assertEquals(defaultTask, myTaskManager.getActiveTask());

    LocalTask anotherTask = myTaskManager.findTask("TEST-001");
    assertNotNull(anotherTask);
    addChangeList("Default (1)");

    assertEquals(1, anotherTask.getChangeLists().size());
    assertEquals(2, defaultTask.getChangeLists().size());
    assertEquals(3, myChangeListManager.getChangeLists().size());

    LocalChangeList defaultChangeListActive = myChangeListManager.findChangeList(LocalChangeList.getDefaultName());
    assertNotNull(defaultChangeListActive);
    assertTrue(defaultChangeListActive.isDefault(), myChangeListManager.getDefaultListName());

    LocalChangeList defaultChangeListInactive = myChangeListManager.findChangeList("Default (1)");
    assertNotNull(defaultChangeListInactive);
    LocalChangeList anotherChangeList = myChangeListManager.findChangeList("TEST-001 Summary");
    assertNotNull(anotherChangeList);

    assertEquals(defaultTask, myTaskManager.getAssociatedTask(defaultChangeListActive));
    assertEquals(LocalChangeList.getDefaultName(), defaultChangeListActive.getName());

    assertEquals(defaultTask, myTaskManager.getAssociatedTask(defaultChangeListInactive));
    assertEquals("Default (1)", defaultChangeListInactive.getName());

    assertEquals(anotherTask, myTaskManager.getAssociatedTask(anotherChangeList));
    assertEquals("TEST-001 Summary", anotherChangeList.getName());
  }

  @Test
  public void testTrackContext() {
    myTaskManager.getState().trackContextForNewChangelist = true;

    addChangeList("New Changelist");
    assertEquals(2, myTaskManager.getLocalTasks().size());
    assertEquals(2, myChangeListManager.getChangeLists().size());
    LocalChangeList newChangeList = myChangeListManager.findChangeList("New Changelist");
    assertNotNull(newChangeList);
    LocalTask newTask = myTaskManager.getAssociatedTask(newChangeList);
    assertNotNull(newTask);
    assertEquals("New Changelist", newTask.getSummary());

    myTaskManager.getState().trackContextForNewChangelist = false;
  }

  @Test
  public void testCreateComment() {
    myRepository.setShouldFormatCommitMessage(true);
    myRepository.setCommitMessageFormat("{id} {summary} {number} {project}");
    Task task = myRepository.findTask("TEST-001");
    assertNotNull(task);
    runOpenTaskDialog(task);
    myChangeListManager.waitUntilRefreshed();
    LocalTask localTask = myTaskManager.getActiveTask();
    assertNotNull(localTask);
    assertEquals("TEST-001", localTask.getId());
    List<ChangeListInfo> lists = localTask.getChangeLists();
    assertEquals(1, lists.size());
    assertEquals("TEST-001 Summary 001 TEST", lists.get(0).comment);
  }

  @Test
  public void testSaveContextOnCommitForExistingTask() {
    myTaskManager.getState().saveContextOnCommit = true;

    assertEquals(1, myTaskManager.getLocalTasks().size());

    Task task = myRepository.findTask("TEST-001");
    assertNotNull(task);
    assertEquals(1, myChangeListManager.getChangeLists().size());  // default change list should be here
    runOpenTaskDialog(task);
    myChangeListManager.waitUntilRefreshed();

    assertEquals(2, myTaskManager.getLocalTasks().size());
    List<LocalChangeList> copy = myChangeListManager.getChangeLists();
    assertEquals(2, copy.size(), copy.toString());
    LocalTask localTask = myTaskManager.getActiveTask();
    List<ChangeListInfo> changelists = localTask.getChangeLists();
    ChangeListInfo info = changelists.get(0);
    LocalChangeList changeList = myChangeListManager.getChangeList(info.id);
    assertNotNull(changeList);

    List<Change> changes = addChanges(changeList);
    commitChanges(changeList, changes);

    assertEquals(2, myTaskManager.getLocalTasks().size()); // no extra task created
    assertEquals(2, myChangeListManager.getChangeLists().size());

    assertEquals(localTask, myTaskManager.getAssociatedTask(changeList)); // association should survive
  }

  @Test
  public void testSaveContextOnCommit() {
    myTaskManager.getState().saveContextOnCommit = true;

    assertEquals(1, myTaskManager.getLocalTasks().size());
    assertEquals(1, myChangeListManager.getChangeLists().size());

    LocalChangeList changeList = addChangeList("New Changelist");

    assertEquals(1, myTaskManager.getLocalTasks().size());
    assertEquals(2, myChangeListManager.getChangeLists().size());

    List<Change> changes = addChanges(changeList);
    commitChanges(changeList, changes);

    assertEquals(2, myTaskManager.getLocalTasks().size()); // extra task created
    assertEquals(2, myChangeListManager.getChangeLists().size());

    assertTrue(ContainerUtil.exists(myTaskManager.getLocalTasks(), task -> task.getSummary().equals("New Changelist")));
  }

  @Test
  public void testDoNotOverrideRealTasksOnCommit() {
    myTaskManager.getState().saveContextOnCommit = true;
    myTaskManager.getState().taskHistoryLength = 2;
    LocalTaskImpl first = myTaskManager.createLocalTask("First");
    myTaskManager.addTask(first);
    assertEquals(2, myTaskManager.getLocalTasks().size());

    LocalChangeList changeList = addChangeList("New Changelist");
    List<Change> changes = addChanges(changeList);
    commitChanges(changeList, changes);
    assertEquals(2, myTaskManager.getLocalTasks().size());
    assertTrue(ContainerUtil.exists(myTaskManager.getLocalTasks(), task -> task.getSummary().equals("First")));
  }

  private void commitChanges(LocalChangeList changeList, List<Change> changes) {
    String commitMessage = changeList.getName();

    CheckinProjectPanel panel = EasyMock.createMock(CheckinProjectPanel.class);
    EasyMock.expect(panel.getProject()).andReturn(getProject());
    EasyMock.expect(panel.getCommitMessage()).andReturn(commitMessage);
    EasyMock.replay(panel);

    CheckinHandler checkinHandler = new TaskCheckinHandlerFactory().createHandler(panel, new CommitContext());
    ChangeListCommitState commitState = new ChangeListCommitState(changeList, changes, commitMessage);
    LocalChangesCommitter committer =
      SingleChangeListCommitter.create(getProject(), commitState, new CommitContext(), "Commit");

    committer.addResultHandler(new CheckinHandlersNotifier(committer, singletonList(checkinHandler)));
    EdtTestUtil.runInEdtAndWait(() -> committer.runCommit("Commit", true));

    ChangeListManagerImpl.getInstanceImpl(getProject()).waitEverythingDoneInTestMode();
    EdtTestUtil.runInEdtAndWait(() -> EDT.dispatchAllInvocationEvents()); // wait com.intellij.vcs.commit.Committer.finishCommit
  }

  private LocalChangeList addChangeList(String title) {
    final LocalChangeList list = myChangeListManager.addChangeList(title, "");
    EdtTestUtil.runInEdtAndWait(() -> new TaskChangelistSupport(getProject()).addControls(new JPanel(), null).consume(list));
    return list;
  }

  private void removeChangeList(LocalChangeList changeList) {
    myChangeListManager.removeChangeList(changeList);
    myTaskManager.getChangeListListener().changeListRemoved(changeList);
  }

  @NotNull
  private List<Change> addChanges(@NotNull LocalChangeList list) {
    VirtualFile file = codeInsightFixture.get().getTempDirFixture().createFile(TEST_FILE);
    FilePath path = VcsUtil.getFilePath(file);
    Change change = new Change(null,
                               new CurrentContentRevision(path));

    List<Change> changes = singletonList(change);
    myChangeProvider.setChanges(changes);

    VcsDirtyScopeManager.getInstance(getProject()).markEverythingDirty();
    myChangeListManager.waitUntilRefreshed();

    myChangeListManager.moveChangesTo(list, change);
    myChangeListManager.waitUntilRefreshed();

    LOG.debug(dumpChangeListManager());

    return changes;
  }

  @Test
  public void testProjectWithDash() {
    LocalTaskImpl task = new LocalTaskImpl("foo-bar-001", "summary") {
      @Override
      public TaskRepository getRepository() {
        return myRepository;
      }

      @Override
      public boolean isIssue() {
        return true;
      }
    };
    assertEquals("foo-bar", task.getProject());
    assertEquals("001", task.getNumber());
    String name = myTaskManager.getChangelistName(task);
    assertEquals("foo-bar-001 summary", name);
  }

  @Test
  public void testIds() {
    LocalTaskImpl task = new LocalTaskImpl("", "");
    assertEquals("", task.getNumber());
    assertNull(task.getProject());

    task = new LocalTaskImpl("-", "");
    assertEquals("-", task.getNumber());
    assertNull(task.getProject());

    task = new LocalTaskImpl("foo", "");
    assertEquals("foo", task.getNumber());
    assertNull(task.getProject());

    task = new LocalTaskImpl("112", "");
    assertEquals("112", task.getNumber());
    assertNull(task.getProject());
  }

  @Test
  public void testRestoreChangelist() {
    final LocalTaskImpl task = new LocalTaskImpl("foo", "bar");
    runOpenTaskDialog(task);

    myChangeListManager.ensureUpToDate();
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()); // event from TaskManagerImpl.myChangeListListener

    runOpenTaskDialog(new LocalTaskImpl("next", ""));

    myChangeListManager.ensureUpToDate();
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()); // event from TaskManagerImpl.myChangeListListener

    final String changelistName = myTaskManager.getChangelistName(task);
    myChangeListManager.removeChangeList(changelistName);

    myChangeListManager.waitUntilRefreshed();
    assertTrue(myTaskManager.isLocallyClosed(task));
    myTaskManager.activateTask(task, false);
    assertNotNull(myChangeListManager.findChangeList(changelistName));
  }

  @Test
  public void testSuggestBranchName() {
    Task task = myRepository.findTask("TEST-001");
    assertNotNull(task);
    assertTrue(task.isIssue());
    assertEquals("TEST-001", myTaskManager.suggestBranchName(task));

    LocalTaskImpl simple = new LocalTaskImpl("1", "simple");
    assertEquals("simple", myTaskManager.suggestBranchName(simple));

    LocalTaskImpl strange = new LocalTaskImpl("1", "very long and strange summary");
    assertEquals("very-long", myTaskManager.suggestBranchName(strange));
    assertEquals("very_long", myTaskManager.suggestBranchName(strange, "_"));

    myTaskManager.getState().branchNameFormat = "{id} {summary}";

    LocalTaskImpl withIllegalSymbolsInIssue = new LocalTaskImpl("1", "contains Illegal$Symbols");
    withIllegalSymbolsInIssue.setIssue(true);
    assertEquals("1-contains-Illegal$Symbols", myTaskManager.suggestBranchName(withIllegalSymbolsInIssue));
  }

  @Test
  public void testShelveChanges() {
    LocalTask activeTask = myTaskManager.getActiveTask();
    addChanges(myChangeListManager.getDefaultChangeList());

    myTaskManager.getState().shelveChanges = true;
    LocalTaskImpl task = new LocalTaskImpl("id", "summary");
    runOpenTaskDialog(task);

    assertEquals(activeTask.getSummary(), activeTask.getShelfName(), dumpChangeListManager());

    List<ShelvedChangeList> lists = ShelveChangesManager.getInstance(getProject()).getShelvedChangeLists();
    assertTrue(lists.stream().anyMatch(list -> list.getDescription().equals(activeTask.getShelfName())));

    assertThat(myChangeListManager.getDefaultChangeList().getChanges()).isEmpty();
    //avoid overwrite file conflict
    VirtualFile virtualFile = codeInsightFixture.get().getTempDirFixture().getFile(TEST_FILE);
    if (virtualFile.exists()) {
      VfsTestUtil.deleteFile(virtualFile);
    }
    myTaskManager.activateTask(activeTask, true);
    Collection<Change> changes = myChangeListManager.getDefaultChangeList().getChanges();
    assertThat(changes).isNotEmpty();
  }

  @Test
  public void testAssociatedChangelist() {
    LocalChangeList changeList = myChangeListManager.getDefaultChangeList();
    assertNotNull(changeList);
    assertEquals(myTaskManager.getActiveTask(), myTaskManager.getAssociatedTask(changeList));
    LocalTaskImpl bond = new LocalTaskImpl("007", "Bond");
    bond.setIssue(true);
    TestRepository repository = new TestRepository();
    repository.setShouldFormatCommitMessage(true);
    bond.setRepository(repository);

    myTaskManager.getState().createChangelist = false;
    runOpenTaskDialog(bond);
    assertEquals(1, bond.getChangeLists().size());
    assertEquals(changeList.getId(), bond.getChangeLists().get(0).id);
    assertEquals("007 Bond", myChangeListManager.getDefaultChangeList().getComment());
  }

  @Test
  public void testOpenTask() {
    LocalTaskImpl task = new LocalTaskImpl("id", "summary");
    runOpenTaskDialog(task);
    List<ChangeListInfo> lists = task.getChangeLists();
    assertEquals(1, lists.size());
  }

  private void runOpenTaskDialog(Task task) {
    EdtTestUtil.runInEdtAndWait(() -> {
      OpenTaskDialog dialog = new OpenTaskDialog(getProject(), task);
      try {
        dialog.createTask();
      }
      finally {
        dialog.close(DialogWrapper.OK_EXIT_CODE);
      }
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    });
  }

  @Test
  public void testChangelistNameWithoutId() {
    LocalTaskImpl task = new LocalTaskImpl("", "foo");
    assertEquals("foo", myTaskManager.getChangelistName(task));
  }

  @BeforeEach
  void setUp() {
    myVcs = new MockAbstractVcs(getProject());
    myChangeProvider = new MyMockChangeProvider();
    myVcs.setChangeProvider(myChangeProvider);
    myVcs.setCheckinEnvironment(new MyMockCheckinEnvironment());
    myChangeListManager = (ChangeListManagerImpl)ChangeListManager.getInstance(getProject());

    ProjectLevelVcsManagerImpl vcsManager = (ProjectLevelVcsManagerImpl)ProjectLevelVcsManager.getInstance(getProject());
    vcsManager.registerVcs(myVcs);
    vcsManager.waitForInitialized();

    String tempDirPath = codeInsightFixture.get().getTempDirFixture().getTempDirPath();
    vcsManager.setDirectoryMappings(singletonList(new VcsDirectoryMapping(tempDirPath, myVcs.getName())));
    assertTrue(vcsManager.hasActiveVcss());

    myTaskManager = (TaskManagerImpl)TaskManager.getManager(getProject());
    myRepository = new TestRepository();
    myRepository.setTasks(new MyTask());
    myTaskManager.setRepositories(singletonList(myRepository));
    PlatformTestUtil.saveProject(getProject());
  }

  @AfterEach
  void tearDown() {
    new RunAll(
      () -> AsyncVfsEventsPostProcessorImpl.waitEventsProcessed(),
      () -> {
        myTaskManager.setRepositories(Collections.emptyList());
        myTaskManager.getState().taskHistoryLength = 50;
      },
      () -> AllVcses.getInstance(getProject()).unregisterManually(myVcs),
      () -> {
        myTaskManager = null;
        myVcs = null;
        myChangeListManager = null;
      }
    ).run();
  }

  private Project getProject() {
    return projectFixture.get();
  }

  @NotNull
  private String dumpChangeListManager() {
    return StringUtil.join(myChangeListManager.getChangeLists(), list -> String
      .format("list: %s (%s) changes: %s", list.getName(), list.getId(), StringUtil.join(list.getChanges(), ", ")), "\n");
  }

  private static class MyMockChangeProvider implements ChangeProvider {
    private List<Change> myChanges = Collections.emptyList();

    public void setChanges(List<Change> changes) {
      myChanges = changes;
    }

    @Override
    public void getChanges(@NotNull VcsDirtyScope dirtyScope,
                           @NotNull final ChangelistBuilder builder,
                           @NotNull ProgressIndicator progress,
                           @NotNull ChangeListManagerGate addGate) {
      for (Change change : myChanges) {
        builder.processChange(change, MockAbstractVcs.getKey());
      }
    }

    @Override
    public boolean isModifiedDocumentTrackingRequired() {
      return false;
    }
  }

  private static class MyMockCheckinEnvironment implements CheckinEnvironment {
    @Override
    public @Nullable String getHelpId() {
      return null;
    }

    @Nls(capitalization = Nls.Capitalization.Title)
    @Override
    public String getCheckinOperationName() {
      return "Commit";
    }

    @Override
    public @Nullable List<VcsException> scheduleMissingFileForDeletion(@NotNull List<? extends FilePath> files) {
      return null;
    }

    @Override
    public @Nullable List<VcsException> scheduleUnversionedFilesForAddition(@NotNull List<? extends VirtualFile> files) {
      return null;
    }

    @Override
    public boolean isRefreshAfterCommitNeeded() {
      return false;
    }

    @Nullable
    @Override
    public List<VcsException> commit(@NotNull List<? extends Change> changes,
                                     @NotNull @NlsSafe String commitMessage,
                                     @NotNull CommitContext commitContext,
                                     @NotNull Set<? super @NlsContexts.DetailedDescription String> feedback) {
      LOG.info("Commit for " + changes);
      return null;
    }
  }

  private class MyTask extends Task {
    @NotNull
    @Override
    public String getId() {
      return "TEST-001";
    }

    @NotNull
    @Override
    public String getSummary() {
      return "Summary";
    }

    @Override
    public String getDescription() {
      return null;
    }

    @Override
    public Comment @NotNull [] getComments() {
      return Comment.EMPTY_ARRAY;
    }

    @NotNull
    @Override
    public Icon getIcon() {
      return AllIcons.FileTypes.Unknown;
    }

    @NotNull
    @Override
    public TaskType getType() {
      return TaskType.BUG;
    }

    @Override
    public Date getUpdated() {
      return null;
    }

    @Override
    public Date getCreated() {
      return null;
    }

    @Override
    public boolean isClosed() {
      return false;
    }

    @Override
    public boolean isIssue() {
      return true;
    }

    @Override
    public String getIssueUrl() {
      return null;
    }

    @Override
    public TaskRepository getRepository() {
      return myRepository;
    }
  }
}
