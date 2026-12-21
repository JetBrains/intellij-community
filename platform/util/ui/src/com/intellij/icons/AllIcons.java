// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.icons;

import com.intellij.ui.IconManager;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;

import org.jetbrains.annotations.ApiStatus.ScheduledForRemoval;

/**
 * NOTE THIS FILE IS AUTO-GENERATED
 * DO NOT EDIT IT BY HAND, run "Generate icon classes" configuration instead
 */
public class AllIcons {
  private static @NotNull Icon load(@NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, AllIcons.class.getClassLoader(), cacheKey, flags);
  }
  private static @NotNull Icon load(@NotNull String expUIPath, @NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, expUIPath, AllIcons.class.getClassLoader(), cacheKey, flags);
  }
  private static @NotNull Icon load(@NotNull String expUIPath, int expUICacheKey, int expUIFlags, @NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, expUIPath, AllIcons.class.getClassLoader(), cacheKey, flags, expUICacheKey, expUIFlags);
  }

  public static final class Actions {
    /** 16x16 */ public static final @NotNull Icon AddDirectory = load("expui/actions/addDirectory.svg", 1001061326, 66);
    /** 16x16 */ public static final @NotNull Icon AddFile = load("expui/actions/addFile.svg", 796641725, 66, "actions/addFile.svg", -401992031, 66);
    /** 16x16 */ public static final @NotNull Icon AddList = load("expui/bookmarks/addBookmarksList.svg", 2097388423, 66, "actions/addList.svg", 687312006, 66);
    /** 16x16 */ public static final @NotNull Icon AddMulticaret = load("expui/general/add.svg", 1362728652, 450, "actions/AddMulticaret.svg", 14246848, 66);
    /** 16x16 */ public static final @NotNull Icon AddToDictionary = load("expui/actions/addToDictionary.svg", -1372567181, 66, "actions/addToDictionary.svg", -854911886, 66);
    /** 16x16 */ public static final @NotNull Icon AiIntentionBulb = load("expui/actions/aiIntentionBulb.svg", -2142579745, 66);
    /** 16x16 */ public static final @NotNull Icon Annotate = load("expui/general/listFiles.svg", 1446717573, 66, "actions/annotate.svg", -264543398, 66);
    /** 16x16 */ public static final @NotNull Icon ArrowCollapse = load("expui/general/chevronLeft.svg", 1151303525, 66, "actions/arrowCollapse.svg", -296923721, 66);
    /** 16x16 */ public static final @NotNull Icon ArrowExpand = load("expui/general/chevronRight.svg", -2142141466, 66, "actions/arrowExpand.svg", 2111993468, 66);
    /** 16x16 */ public static final @NotNull Icon Attach = load("expui/actions/attach.svg", 312051375, 66);
    /** 16x16 */ public static final @NotNull Icon Back = load("expui/general/left.svg", -1406674628, 66, "actions/back.svg", 1990199139, 66);
    /** 16x16 */ public static final @NotNull Icon BuildAutoReloadChanges = load("expui/actions/buildAutoReloadChanges.svg", -1677381169, 66, "actions/buildAutoReloadChanges.svg", 1799776131, 66);
    /** 16x16 */ public static final @NotNull Icon BuildLoadChanges = load("expui/actions/buildLoadChanges.svg", 251290645, 66, "actions/buildLoadChanges.svg", -2056072706, 66);
    /** 16x16 */ public static final @NotNull Icon Cancel = load("expui/general/close.svg", -540869824, 66, "actions/cancel.svg", -263776084, 66);
    /** 16x16 */ public static final @NotNull Icon ChangeView = load("expui/actions/changeView.svg", 1716304482, 66, "actions/changeView.svg", -598441630, 66);
    /** 12x12 */ public static final @NotNull Icon Checked = load("expui/actions/checked.svg", -628299474, 66, "actions/checked.svg", -988548294, 64);
    /** 12x12 */ public static final @NotNull Icon Checked_selected = load("actions/checked_selected.svg", -434989657, 64);
    /** 16x16 */ public static final @NotNull Icon CheckMulticaret = load("actions/CheckMulticaret.svg", 164939994, 66);
    /** 16x16 */ public static final @NotNull Icon CheckOut = load("expui/vcs/update.svg", -127818827, 450, "actions/checkOut.svg", 464330888, 66);
    /** 16x16 */ public static final @NotNull Icon ClearCash = load("expui/actions/clearCash.svg", 1918690860, 66);
    /** 16x16 */ public static final @NotNull Icon Close = load("expui/general/closeSmall.svg", 1113795489, 66, "actions/close.svg", 340159074, 64);
    /** 16x16 */ public static final @NotNull Icon CloseDarkGrey = load("actions/closeDarkGrey.svg", -770212526, 66);
    /** 16x16 */ public static final @NotNull Icon CloseHovered = load("expui/general/closeSmallHovered.svg", -1502078120, 66, "actions/closeHovered.svg", 874802347, 64);
    /** 16x16 */ public static final @NotNull Icon Collapseall = load("expui/general/collapseAll.svg", 497603787, 66, "actions/collapseall.svg", 49808704, 66);
    /** 16x16 */ public static final @NotNull Icon Colors = load("actions/colors.svg", 1344876210, 66);
    /** 16x16 */ public static final @NotNull Icon Commit = load("expui/vcs/commit.svg", -441038154, 66, "actions/commit.svg", 1634981977, 66);
    /** 16x16 */ public static final @NotNull Icon Compile = load("expui/build/build.svg", 1953165688, 66, "actions/compile.svg", -74779340, 66);
    /** 16x16 */ public static final @NotNull Icon Copy = load("expui/general/copy.svg", -960424066, 66, "actions/copy.svg", 472024350, 66);
    /** 16x16 */ public static final @NotNull Icon DeleteTag = load("actions/deleteTag.svg", -206512106, 66);
    /** 16x16 */ public static final @NotNull Icon DeleteTagHover = load("actions/deleteTagHover.svg", -1791200756, 66);
    /** 16x16 */ public static final @NotNull Icon DependencyAnalyzer = load("expui/build/dependencyAnalyzer.svg", -674999446, 66, "actions/dependencyAnalyzer.svg", -456221722, 66);
    /** 16x16 */ public static final @NotNull Icon DiagramDiff = load("expui/actions/diagramDiff.svg", 1667322407, 66, "actions/diagramDiff.svg", 1592610798, 66);
    /** 16x16 */ public static final @NotNull Icon Diff = load("expui/vcs/diff.svg", -1088936383, 66, "actions/diff.svg", 585433782, 66);
    /** 16x17 */ public static final @NotNull Icon DiffWithClipboard = load("expui/actions/diffWithClipboard.svg", 204552007, 66, "actions/diffWithClipboard.svg", 2000090926, 66);
    /** 16x16 */ public static final @NotNull Icon Download = load("expui/general/download.svg", 1773838891, 66, "actions/download.svg", 107885055, 66);
    /** 16x16 */ public static final @NotNull Icon Dump = load("expui/run/dumpThreads.svg", 237480988, 66, "actions/dump.svg", -846856013, 66);
    /** 16x16 */ public static final @NotNull Icon DynamicUsages = load("actions/dynamicUsages.svg", -522036272, 66);
    /** 16x16 */ public static final @NotNull Icon Edit = load("expui/general/edit.svg", -1146382909, 66, "actions/edit.svg", -483863471, 66);
    /** 16x16 */ public static final @NotNull Icon EditScheme = load("expui/general/edit.svg", -1146382909, 66, "actions/editScheme.svg", -2140024882, 66);
    /** 16x16 */ public static final @NotNull Icon EditSource = load("expui/general/edit.svg", -1146382909, 66, "actions/editSource.svg", 1733514533, 66);
    /** 16x16 */ public static final @NotNull Icon Execute = load("expui/run/run.svg", 1270534912, 74, "actions/execute.svg", 917793291, 74);
    /** 16x16 */ public static final @NotNull Icon Exit = load("expui/general/exit.svg", 1345528853, 66, "actions/exit.svg", -83756038, 66);
    /** 16x16 */ public static final @NotNull Icon Expandall = load("expui/general/expandAll.svg", 442629236, 66, "actions/expandall.svg", 879771216, 66);
    /** 16x16 */ public static final @NotNull Icon Find = load("expui/general/search.svg", 738314444, 450, "actions/find.svg", 1275373899, 66);
    /** 16x16 */ public static final @NotNull Icon FindAndShowNextMatches = load("expui/general/chevronDown.svg", -1999979087, 66, "actions/findAndShowNextMatches.svg", -1547028108, 66);
    /** 16x16 */ public static final @NotNull Icon FindAndShowNextMatchesSmall = load("expui/general/chevronDown.svg", -1999979087, 66, "actions/findAndShowNextMatchesSmall.svg", 1412713913, 66);
    /** 16x16 */ public static final @NotNull Icon FindAndShowPrevMatches = load("expui/general/chevronUp.svg", 1555393262, 66, "actions/findAndShowPrevMatches.svg", 1577129294, 66);
    /** 16x16 */ public static final @NotNull Icon FindAndShowPrevMatchesSmall = load("expui/general/chevronUp.svg", 1555393262, 66, "actions/findAndShowPrevMatchesSmall.svg", -641725766, 66);
    /** 16x16 */ public static final @NotNull Icon FindBackward = load("expui/actions/findBackward.svg", 1342859400, 66, "actions/findBackward.svg", 1373712790, 66);
    /** 16x16 */ public static final @NotNull Icon FindEntireFile = load("expui/actions/findEntireFile.svg", -1349683541, 66, "actions/findEntireFile.svg", -875287273, 66);
    /** 16x16 */ public static final @NotNull Icon FindForward = load("expui/actions/findForward.svg", 1600256598, 66, "actions/findForward.svg", -2015650359, 66);
    /** 16x16 */ public static final @NotNull Icon ForceRefresh = load("expui/actions/forceRefresh.svg", -949104205, 66, "actions/forceRefresh.svg", 1506719599, 66);
    /** 16x16 */ public static final @NotNull Icon Forward = load("expui/general/right.svg", -962756891, 66, "actions/forward.svg", 625314766, 66);
    /** 16x16 */ public static final @NotNull Icon GC = load("expui/general/delete.svg", -262115518, 66, "actions/gc.svg", -382610359, 66);
    /** 16x16 */ public static final @NotNull Icon GeneratedFolder = load("expui/actions/generated.svg", -505251911, 66, "actions/generatedFolder.svg", -1188638644, 66);
    /** 16x16 */ public static final @NotNull Icon GroupBy = load("expui/general/show.svg", 1378226210, 66, "actions/groupBy.svg", 73174374, 66);
    /** 16x16 */ public static final @NotNull Icon GroupByClass = load("expui/actions/groupByClass.svg", -78543826, 66, "actions/GroupByClass.svg", 833211609, 66);
    /** 16x16 */ public static final @NotNull Icon GroupByFile = load("expui/actions/groupByFile.svg", -271612899, 66, "actions/GroupByFile.svg", -1739369473, 66);
    /** 16x16 */ public static final @NotNull Icon GroupByMethod = load("expui/actions/groupByMethod.svg", 300139270, 66, "actions/groupByMethod.svg", -172508434, 66);
    /** 16x16 */ public static final @NotNull Icon GroupByModule = load("expui/actions/groupByModule.svg", 798805301, 66, "actions/GroupByModule.svg", 762451994, 66);
    /** 16x16 */ public static final @NotNull Icon GroupByModuleGroup = load("expui/actions/groupByModuleGroup.svg", -1051041897, 66, "actions/GroupByModuleGroup.svg", -1876724743, 66);
    /** 16x16 */ public static final @NotNull Icon GroupByPackage = load("expui/actions/groupByPackage.svg", -694917992, 66, "actions/GroupByPackage.svg", -2005050728, 66);
    /** 16x16 */ public static final @NotNull Icon GroupByPrefix = load("actions/GroupByPrefix.svg", -1453880873, 66);
    /** 16x16 */ public static final @NotNull Icon GroupByTestProduction = load("expui/actions/groupByTestProduction.svg", -1476362419, 66, "actions/groupByTestProduction.svg", -1535893700, 66);
    /** 16x16 */ public static final @NotNull Icon Help = load("expui/general/help.svg", -1074340654, 66, "actions/help.svg", 1634111868, 66);
    /** 16x16 */ public static final @NotNull Icon Highlighting = load("expui/actions/highlighting.svg", 2065356995, 66, "actions/highlighting.svg", -207354251, 66);
    /** 9x5 */ public static final @NotNull Icon InlayDropTriangle = load("actions/inlayDropTriangle.svg", -995758888, 64);
    /** 12x12 */ public static final @NotNull Icon InlayGear = load("expui/codeInsight/inlaySettings.svg", 681598369, 66, "actions/inlayGear.svg", 1238199129, 64);
    /** 12x12 */ public static final @NotNull Icon InlayGlobe = load("expui/codeInsight/inlayGlobe.svg", 1536948055, 66, "actions/inlayGlobe.svg", 2099234919, 64);
    /** 12x12 */ public static final @NotNull Icon InlayRenameInComments = load("expui/codeInsight/inlayRenameInComments.svg", 514503166, 66, "actions/inlayRenameInComments.svg", 1405010969, 64);
    /** 12x12 */ public static final @NotNull Icon InlayRenameInCommentsActive = load("expui/codeInsight/inlayRenameInCommentsActive.svg", 1405437941, 66, "actions/inlayRenameInCommentsActive.svg", 1577110730, 66);
    /** 12x12 */ public static final @NotNull Icon InlayRenameInNoCodeFiles = load("expui/codeInsight/inlayRenameInNoCodeFiles.svg", -1983946882, 66, "actions/inlayRenameInNoCodeFiles.svg", 457631883, 64);
    /** 12x12 */ public static final @NotNull Icon InlayRenameInNoCodeFilesActive = load("expui/codeInsight/inlayRenameInNoCodeFilesActive.svg", -1065560628, 66, "actions/inlayRenameInNoCodeFilesActive.svg", -471103115, 66);
    /** 12x12 */ public static final @NotNull Icon InlaySecuredShield = load("expui/codeInsight/inlaySecuredShield.svg", 1768593830, 66, "actions/inlaySecuredShield.svg", -658413079, 64);
    /** 12x12 */ public static final @NotNull Icon InlineDropFrame = load("actions/inlineDropFrame.svg", -1741854760, 66);
    /** 12x12 */ public static final @NotNull Icon InlineDropFrameSelected = load("actions/inlineDropFrameSelected.svg", 600697658, 66);
    /** 16x16 */ public static final @NotNull Icon InSelection = load("expui/actions/inSelection.svg", 1295049655, 66, "actions/inSelection.svg", 1095183570, 66);
    /** 16x16 */ public static final @NotNull Icon Install = load("expui/actions/install.svg", -592256627, 66, "actions/install.svg", -1205666017, 66);
    /** 16x16 */ public static final @NotNull Icon IntentionBulb = load("expui/codeInsight/intentionBulb.svg", -169640950, 66, "actions/intentionBulb.svg", -42443329, 66);
    /** 16x16 */ public static final @NotNull Icon IntentionBulbGrey = load("expui/codeInsight/intentionBulbGrey.svg", -1895429769, 66, "actions/intentionBulbGrey.svg", 738364044, 66);
    /** 16x16 */ public static final @NotNull Icon Learn = load("expui/actions/learn.svg", -668289808, 66, "actions/learn.svg", -1694136226, 66);
    /** 16x16 */ public static final @NotNull Icon Lightning = load("expui/actions/lightning.svg", 1162720263, 66, "actions/lightning.svg", 1372299981, 66);
    /** 16x16 */ public static final @NotNull Icon ListChanges = load("expui/vcs/changes.svg", -1671898712, 66, "actions/listChanges.svg", -1946328934, 66);
    /** 16x16 */ public static final @NotNull Icon ListFiles = load("expui/general/listFiles.svg", 1446717573, 66, "actions/listFiles.svg", -1292692624, 66);
    /** 16x16 */ public static final @NotNull Icon MatchCase = load("expui/inline/matchCase.svg", -179162256, 66, "actions/matchCase.svg", 669255855, 64);
    /** 16x16 */ public static final @NotNull Icon MatchCaseHovered = load("expui/inline/matchCase.svg", -179162256, 66, "actions/matchCaseHovered.svg", -484151390, 64);
    /** 16x16 */ public static final @NotNull Icon MatchCaseSelected = load("expui/inline/matchCase.svg", -179162256, 66, "actions/matchCaseSelected.svg", -1865066843, 64);
    /** 16x16 */ public static final @NotNull Icon MenuCut = load("expui/general/cut.svg", 469658744, 66, "actions/menu-cut.svg", 246355046, 66);
    /** 16x16 */ public static final @NotNull Icon MenuOpen = load("expui/general/open.svg", -97739367, 66, "actions/menu-open.svg", 736641834, 66);
    /** 16x16 */ public static final @NotNull Icon MenuPaste = load("expui/general/paste.svg", 1488162082, 66, "actions/menu-paste.svg", -1575072734, 66);
    /** 16x16 */ public static final @NotNull Icon MenuSaveall = load("expui/general/save.svg", -962738244, 66, "actions/menu-saveall.svg", 63691479, 66);
    /** 16x16 */ public static final @NotNull Icon Minimap = load("expui/actions/minimap.svg", -2103719781, 66, "actions/minimap.svg", -319068080, 66);
    /** 16x16 */ public static final @NotNull Icon ModuleDirectory = load("expui/nodes/module.svg", -1769090483, 66, "actions/moduleDirectory.svg", -1320924233, 66);
    /** 16x16 */ public static final @NotNull Icon More = load("expui/general/moreVertical.svg", -812234653, 74, "actions/more.svg", 2111376411, 74);
    /** 16x16 */ public static final @NotNull Icon MoreHorizontal = load("expui/general/moreHorizontal.svg", -2021766870, 450, "actions/moreHorizontal.svg", -2048319791, 66);
    /** 12x12 */ public static final @NotNull Icon MoveToButton = load("expui/actions/moveToButton.svg", 745092343, 66, "actions/move-to-button.svg", -118707213, 66);
    /** 16x16 */ public static final @NotNull Icon MoveDown = load("expui/general/moveDown.svg", -1058986331, 66, "actions/moveDown.svg", -2118323295, 66);
    /** 16x16 */ public static final @NotNull Icon MoveTo2 = load("expui/actions/moveToWindow.svg", 1153158659, 66, "actions/MoveTo2.svg", 1643543562, 66);
    /** 16x16 */ public static final @NotNull Icon MoveToBottomLeft = load("expui/actions/moveToBottomLeft.svg", -2057691145, 66, "actions/moveToBottomLeft.svg", -571630777, 66);
    /** 16x16 */ public static final @NotNull Icon MoveToBottomRight = load("expui/actions/moveToBottomRight.svg", 1300949392, 66, "actions/moveToBottomRight.svg", 1506844169, 66);
    /** 16x16 */ public static final @NotNull Icon MoveToLeft = load("expui/actions/moveToLeft.svg", 358177339, 66);
    /** 16x16 */ public static final @NotNull Icon MoveToLeftBottom = load("expui/actions/moveToLeftBottom.svg", 348572426, 66, "actions/moveToLeftBottom.svg", -1888615188, 66);
    /** 16x16 */ public static final @NotNull Icon MoveToLeftSideBySide = load("expui/actions/moveToLeftSideBySide.svg", 702015993, 66);
    /** 16x16 */ public static final @NotNull Icon MoveToLeftTop = load("expui/actions/moveToLeftTop.svg", 2057247072, 66, "actions/moveToLeftTop.svg", 1131863880, 66);
    /** 16x16 */ public static final @NotNull Icon MoveToRight = load("expui/actions/moveToRight.svg", -1778696656, 66);
    /** 16x16 */ public static final @NotNull Icon MoveToRightBottom = load("expui/actions/moveToRightBottom.svg", -1140346573, 66, "actions/moveToRightBottom.svg", 2029282363, 66);
    /** 16x16 */ public static final @NotNull Icon MoveToRightSideBySide = load("expui/actions/moveToRightSideBySide.svg", 2109229586, 66);
    /** 16x16 */ public static final @NotNull Icon MoveToRightTop = load("expui/actions/moveToRightTop.svg", 1056249847, 66, "actions/moveToRightTop.svg", 2034850953, 66);
    /** 16x16 */ public static final @NotNull Icon MoveToTopLeft = load("expui/actions/moveToTopLeft.svg", 268566241, 66, "actions/moveToTopLeft.svg", 1557541143, 66);
    /** 16x16 */ public static final @NotNull Icon MoveToTopRight = load("expui/actions/moveToTopRight.svg", -326959518, 66, "actions/moveToTopRight.svg", 1602400676, 66);
    /** 16x16 */ public static final @NotNull Icon MoveToWindow = load("expui/actions/moveToWindow.svg", 1153158659, 66, "actions/moveToWindow.svg", 434637226, 66);
    /** 16x16 */ public static final @NotNull Icon MoveUp = load("expui/general/moveUp.svg", -1418164878, 66, "actions/moveUp.svg", 462475104, 66);
    /** 16x16 */ public static final @NotNull Icon New = load("actions/new.svg", 418266197, 66);
    /** 16x16 */ public static final @NotNull Icon NewFolder = load("expui/actions/newFolder.svg", -585965468, 66, "actions/newFolder.svg", 1755918051, 66);
    /** 16x16 */ public static final @NotNull Icon NextOccurence = load("expui/general/down.svg", 992595664, 66, "actions/nextOccurence.svg", -462515105, 66);
    /** 16x16 */ public static final @NotNull Icon NotificationsBottomLeft = load("expui/actions/notificationsBottomLeft.svg", 1888532719, 66);
    /** 16x16 */ public static final @NotNull Icon NotificationsBottomRight = load("expui/actions/notificationsBottomRight.svg", -1870397831, 66);
    /** 16x16 */ public static final @NotNull Icon NotificationsTopLeft = load("expui/actions/notificationsTopLeft.svg", 1675530741, 66);
    /** 16x16 */ public static final @NotNull Icon NotificationsTopRight = load("expui/actions/notificationsTopRight.svg", 178859998, 66);
    /** 16x16 */ public static final @NotNull Icon OfflineMode = load("expui/build/toggleOfflineMode.svg", 2076508086, 66, "actions/offlineMode.svg", 1767884287, 66);
    /** 16x16 */ public static final @NotNull Icon OpenNewTab = load("expui/general/openNewTab.svg", -937530309, 66, "actions/openNewTab.svg", 1663264499, 66);
    /** 16x16 */ public static final @NotNull Icon Pause = load("expui/run/pause.svg", 573845351, 66, "actions/pause.svg", -1885569410, 66);
    /** 16x16 */ public static final @NotNull Icon PinTab = load("expui/general/pin.svg", -1207779727, 66, "actions/pinTab.svg", -1265255697, 64);
    /** 16x16 */ public static final @NotNull Icon Play_back = load("expui/actions/playBack.svg", 870822206, 66, "actions/play_back.svg", -1317377797, 66);
    /** 16x16 */ public static final @NotNull Icon Play_first = load("expui/actions/playFirst.svg", -1624411616, 66, "actions/play_first.svg", -987505166, 66);
    /** 16x16 */ public static final @NotNull Icon Play_forward = load("expui/actions/playForward.svg", 929979108, 66, "actions/play_forward.svg", 84808551, 66);
    /** 16x16 */ public static final @NotNull Icon Play_last = load("expui/actions/playLast.svg", 1279252835, 66, "actions/play_last.svg", 1200003259, 66);
    /** 16x16 */ public static final @NotNull Icon PlaySound = load("expui/actions/playSound.svg", 2005648454, 66);
    /** 16x16 */ public static final @NotNull Icon PopFrame = load("expui/actions/popFrame.svg", -1146737999, 66, "actions/popFrame.svg", -2061379356, 66);
    /** 26x26 */ public static final @NotNull Icon PresentationAssistantSettings = load("actions/presentationAssistantSettings.svg", -1777013294, 64);
    /** 16x16 */ public static final @NotNull Icon PreserveCase = load("expui/inline/preserveCase.svg", -1853864770, 66, "actions/preserveCase.svg", 1309462994, 64);
    /** 16x16 */ public static final @NotNull Icon PreserveCaseHover = load("expui/inline/preserveCase.svg", -1853864770, 66, "actions/preserveCaseHover.svg", 819147333, 64);
    /** 16x16 */ public static final @NotNull Icon PreserveCaseSelected = load("expui/inline/preserveCase.svg", -1853864770, 66, "actions/preserveCaseSelected.svg", 456685590, 64);
    /** 16x16 */ public static final @NotNull Icon PrettyPrint = load("expui/json/object.svg", 1446161812, 66, "actions/prettyPrint.svg", -1796124934, 66);
    /** 16x16 */ public static final @NotNull Icon Preview = load("expui/actions/preview.svg", 216908392, 66, "actions/preview.svg", -611174879, 66);
    /** 16x16 */ public static final @NotNull Icon PreviewDetails = load("expui/general/previewVertically.svg", -1158915095, 66, "actions/previewDetails.svg", -784397614, 66);
    /** 16x16 */ public static final @NotNull Icon PreviewDetailsVertically = load("expui/general/previewHorizontally.svg", 470930964, 66, "actions/previewDetailsVertically.svg", -2143150468, 66);
    /** 16x16 */ public static final @NotNull Icon PreviousOccurence = load("expui/general/up.svg", 210553663, 66, "actions/previousOccurence.svg", -753321803, 66);
    /** 16x16 */ public static final @NotNull Icon Profile = load("expui/run/profile.svg", 1479796878, 66, "actions/profile.svg", 296104332, 66);
    /** 16x16 */ public static final @NotNull Icon ProfileBlue = load("expui/actions/profileBlue.svg", 965997336, 66, "actions/profileBlue.svg", 1511636999, 66);
    /** 16x16 */ public static final @NotNull Icon ProfileCPU = load("expui/actions/profileCPU.svg", -2066399037, 66, "actions/profileCPU.svg", 343461760, 66);
    /** 16x16 */ public static final @NotNull Icon ProfileMemory = load("expui/actions/profileMemory.svg", -340841991, 66, "actions/profileMemory.svg", -744762259, 66);
    /** 16x16 */ public static final @NotNull Icon ProfileRed = load("expui/actions/profileRed.svg", 406132239, 66, "actions/profileRed.svg", 1685012249, 66);
    /** 16x16 */ public static final @NotNull Icon ProfileYellow = load("expui/actions/profileYellow.svg", 967908856, 66, "actions/profileYellow.svg", -1080286067, 66);
    /** 16x16 */ public static final @NotNull Icon ProjectDirectory = load("expui/actions/projectDirectory.svg", 910306733, 66, "actions/projectDirectory.svg", 2070345485, 66);
    /** 16x16 */ public static final @NotNull Icon ProjectWideAnalysisOff = load("expui/general/projectWideAnalysisOff.svg", 1505013057, 66, "actions/projectWideAnalysisOff.svg", 1724481315, 66);
    /** 16x16 */ public static final @NotNull Icon ProjectWideAnalysisOn = load("expui/general/projectWideAnalysisOn.svg", 103110158, 66, "actions/projectWideAnalysisOn.svg", -1997754020, 66);
    /** 16x16 */ public static final @NotNull Icon Properties = load("expui/actions/properties.svg", 2076461143, 66, "actions/properties.svg", -2069838629, 66);
    /** 16x16 */ public static final @NotNull Icon QuickfixBulb = load("expui/codeInsight/quickfixBulb.svg", 228909852, 66, "actions/quickfixBulb.svg", 504966466, 66);
    /** 16x16 */ public static final @NotNull Icon QuickfixOffBulb = load("expui/codeInsight/quickfixOffBulb.svg", -12333408, 66, "actions/quickfixOffBulb.svg", 1578042208, 66);
    /** 16x16 */ public static final @NotNull Icon RealIntentionBulb = load("expui/actions/realIntentionBulb.svg", -62881100, 66, "actions/realIntentionBulb.svg", -278510297, 66);
    /** 16x16 */ public static final @NotNull Icon Rebuild = load("expui/build/rebuild.svg", 772458791, 66, "actions/rebuild.svg", 1344326415, 66);
    /** 16x16 */ public static final @NotNull Icon Redo = load("expui/general/redo.svg", -765720439, 66, "actions/redo.svg", 570708211, 66);
    /** 16x16 */ public static final @NotNull Icon RefactoringBulb = load("expui/actions/refactoringBulb.svg", 1256092549, 66, "actions/refactoringBulb.svg", 1311756364, 66);
    /** 16x16 */ public static final @NotNull Icon ReformatCode = load("expui/actions/reformatCode.svg", 1980487789, 66, "actions/reformatCode.svg", 1951359266, 66);
    /** 16x16 */ public static final @NotNull Icon Refresh = load("expui/general/refresh.svg", 323445437, 66, "actions/refresh.svg", -1006736095, 66);
    /** 16x16 */ public static final @NotNull Icon Regex = load("expui/inline/regex.svg", -1970074023, 66, "actions/regex.svg", -427608526, 64);
    /** 16x16 */ public static final @NotNull Icon RegexHovered = load("expui/inline/regex.svg", -1970074023, 66, "actions/regexHovered.svg", 277788380, 64);
    /** 16x16 */ public static final @NotNull Icon RegexSelected = load("expui/inline/regex.svg", -1970074023, 66, "actions/regexSelected.svg", -1236895115, 64);
    /** 16x16 */ public static final @NotNull Icon RemoveMulticaret = load("expui/general/remove.svg", 288478484, 66, "actions/RemoveMulticaret.svg", -1355504116, 66);
    /** 16x16 */ public static final @NotNull Icon Replace = load("expui/actions/replace.svg", 1272796380, 66, "actions/replace.svg", -1345158078, 66);
    /** 14x14 */ public static final @NotNull Icon Report = load("expui/actions/report.svg", -808282148, 66, "actions/report.svg", -500605036, 66);
    /** 16x16 */ public static final @NotNull Icon Rerun = load("expui/run/rerun.svg", -1131481866, 74, "actions/rerun.svg", 1211368783, 74);
    /** 16x16 */ public static final @NotNull Icon RerunAutomatically = load("expui/actions/rerunAutomatically.svg", -443206832, 66, "actions/rerunAutomatically.svg", -404420348, 66);
    /** 16x16 */ public static final @NotNull Icon Restart = load("expui/run/restart.svg", -275136128, 66, "actions/restart.svg", -1074337097, 66);
    /** 16x16 */ public static final @NotNull Icon RestartDebugger = load("expui/run/restartDebug.svg", 1954235545, 74, "actions/restartDebugger.svg", 893306448, 74);
    /** 16x16 */ public static final @NotNull Icon RestartFrame = load("expui/run/restartFrame.svg", 1278639005, 66, "actions/restartFrame.svg", 251948842, 66);
    /** 16x16 */ public static final @NotNull Icon RestartStop = load("expui/actions/restartStop.svg", 1857418841, 66);
    /** 16x16 */ public static final @NotNull Icon Resume = load("expui/run/resume.svg", 1234183830, 74, "actions/resume.svg", 1214638615, 74);
    /** 16x16 */ public static final @NotNull Icon Rollback = load("expui/vcs/revert.svg", 1003761112, 66, "actions/rollback.svg", 2087548212, 66);
    /** 16x16 */ public static final @NotNull Icon RunAll = load("expui/actions/runAll.svg", 553449736, 66, "actions/runAll.svg", -398248691, 66);
    /** 16x16 */ public static final @NotNull Icon RunAnything = load("expui/general/runAnything.svg", 764291640, 66, "actions/runAnything.svg", -1866617388, 66);
    /** 16x16 */ public static final @NotNull Icon RunToCursor = load("expui/run/runToCursor.svg", -554992983, 66, "actions/runToCursor.svg", -378582672, 66);
    /** 16x16 */ public static final @NotNull Icon Scratch = load("expui/fileTypes/scratch.svg", 1402804019, 66, "actions/scratch.svg", -459337085, 66);
    /** 16x16 */ public static final @NotNull Icon Search = load("expui/general/search.svg", 738314444, 450, "actions/search.svg", -2085119439, 64);
    /** 16x16 */ public static final @NotNull Icon SearchNewLine = load("expui/inline/newLine.svg", 196739052, 66, "actions/searchNewLine.svg", 1127889338, 64);
    /** 16x16 */ public static final @NotNull Icon SearchNewLineHover = load("expui/inline/newLine.svg", 196739052, 66, "actions/searchNewLineHover.svg", 988702348, 64);
    /** 16x16 */ public static final @NotNull Icon SearchWithHistory = load("expui/inline/searchHistory.svg", -95431207, 66, "actions/searchWithHistory.svg", 1432525015, 64);
    /** 16x16 */ public static final @NotNull Icon Selectall = load("expui/actions/selectAll.svg", -350943005, 66, "actions/selectall.svg", -42839868, 66);
    /** 16x16 */ public static final @NotNull Icon SetDefault = load("expui/actions/checked.svg", -628299474, 66, "actions/setDefault.svg", -1583117311, 66);
    /** 14x14 */ public static final @NotNull Icon Share = load("expui/general/show.svg", 1378226210, 66, "actions/share.png", 0, 1);
    /** 16x16 */ public static final @NotNull Icon ShortcutFilter = load("expui/actions/shortcutFilter.svg", 1857730243, 66, "actions/shortcutFilter.svg", -1865443324, 66);
    /** 16x16 */ public static final @NotNull Icon Show = load("expui/general/show.svg", 1378226210, 66, "actions/show.svg", 106880337, 66);
    /** 16x16 */ public static final @NotNull Icon ShowAsTree = load("expui/general/showAsTree.svg", 2039592688, 66, "actions/showAsTree.svg", -1651129437, 66);
    /** 16x16 */ public static final @NotNull Icon ShowCode = load("expui/actions/toggleVisibility.svg", 943747548, 66, "actions/showCode.svg", 960964407, 66);
    /** 16x16 */ public static final @NotNull Icon ShowImportStatements = load("expui/actions/showImportStatements.svg", 701158559, 66, "actions/showImportStatements.svg", 703949292, 66);
    /** 16x16 */ public static final @NotNull Icon ShowReadAccess = load("expui/actions/showReadAccess.svg", -659006968, 66, "actions/showReadAccess.svg", -1565481823, 66);
    /** 16x16 */ public static final @NotNull Icon ShowWriteAccess = load("expui/actions/showWriteAccess.svg", 48135364, 66, "actions/showWriteAccess.svg", 13731892, 66);
    /** 16x16 */ public static final @NotNull Icon SplitHorizontally = load("expui/general/splitHorizontally.svg", -79366107, 66, "actions/splitHorizontally.svg", 1504815794, 66);
    /** 16x16 */ public static final @NotNull Icon SplitVertically = load("expui/general/splitVertically.svg", -61631069, 66, "actions/splitVertically.svg", 438630781, 66);
    /** 16x16 */ public static final @NotNull Icon StartDebugger = load("expui/run/debug.svg", 1036688950, 74, "actions/startDebugger.svg", 1950427196, 74);
    /** 16x16 */ public static final @NotNull Icon StartMemoryProfile = load("expui/actions/startMemoryProfile.svg", 1939692711, 66, "actions/startMemoryProfile.svg", -1333802318, 66);
    /** 16x16 */ public static final @NotNull Icon StepOut = load("expui/run/stepOut.svg", 1764224585, 66, "actions/stepOut.svg", -525700232, 66);
    /** 16x16 */ public static final @NotNull Icon StepOutCodeBlock = load("expui/run/stepOutCodeBlock.svg", -1947716133, 66, "actions/stepOutCodeBlock.svg", 1629750131, 66);
    /** 16x16 */ public static final @NotNull Icon StopAndRestart = load("actions/stopAndRestart.svg", 1639589680, 66);
    /** 16x16 */ public static final @NotNull Icon StopRefresh = load("expui/actions/stopRefresh.svg", -1880356069, 66, "actions/stopRefresh.svg", -1056556267, 66);
    /** 16x16 */ public static final @NotNull Icon StopWatch = load("expui/actions/stopWatch.svg", 898671361, 66, "actions/stopWatch.svg", -1197416482, 64);
    /** 16x16 */ public static final @NotNull Icon Stub = load("actions/stub.svg", -953319628, 66);
    /** 16x16 */ public static final @NotNull Icon SuggestedRefactoringBulb = load("expui/actions/suggestedRefactoringBulb.svg", -1109100444, 66, "actions/suggestedRefactoringBulb.svg", 1703386418, 66);
    /** 16x16 */ public static final @NotNull Icon Suspend = load("expui/run/stop.svg", 1749021823, 74, "actions/suspend.svg", 43249293, 74);
    /** 16x16 */ public static final @NotNull Icon SwapPanels = load("expui/actions/swapPanels.svg", 496326212, 66, "actions/swapPanels.svg", -1733374780, 66);
    /** 16x16 */ public static final @NotNull Icon SynchronizeScrolling = load("expui/actions/synchronizeScrolling.svg", 1854114394, 66, "actions/synchronizeScrolling.svg", 1717611130, 66);
    /** 16x16 */ public static final @NotNull Icon SyncPanels = load("actions/syncPanels.svg", 1293631191, 66);
    /** 16x16 */ public static final @NotNull Icon ToggleSoftWrap = load("expui/general/softWrap.svg", 1261736010, 66, "actions/toggleSoftWrap.svg", 605284848, 66);
    /** 16x16 */ public static final @NotNull Icon ToggleVisibility = load("expui/actions/toggleVisibility.svg", 943747548, 66, "actions/toggleVisibility.svg", 374335214, 66);
    /** 16x16 */ public static final @NotNull Icon TraceInto = load("expui/run/stepInto.svg", -2037715536, 66, "actions/traceInto.svg", -402354793, 66);
    /** 16x16 */ public static final @NotNull Icon TraceOver = load("expui/run/stepOver.svg", -1962436714, 66, "actions/traceOver.svg", 1371545688, 66);
    /** 16x16 */ public static final @NotNull Icon Undo = load("expui/general/undo.svg", 1388909186, 66, "actions/undo.svg", -1189463185, 66);
    /** 16x16 */ public static final @NotNull Icon Uninstall = load("expui/actions/uninstall.svg", 578375948, 66, "actions/uninstall.svg", -536173621, 66);
    /** 16x16 */ public static final @NotNull Icon Unselectall = load("expui/actions/unselectAll.svg", 122328663, 66, "actions/unselectall.svg", 1710075134, 66);
    /** 14x14 */ public static final @NotNull Icon Unshare = load("expui/actions/unshare.svg", -1087750562, 66, "actions/unshare.png", 0, 1);
    /** 16x16 */ public static final @NotNull Icon Upload = load("expui/general/upload.svg", 600163934, 66, "actions/upload.svg", -1680651230, 66);
    /** 16x16 */ public static final @NotNull Icon ViewAsImage = load("expui/actions/viewAsImage.svg", -384883859, 66);
    /** 16x16 */ public static final @NotNull Icon Words = load("expui/inline/exactWords.svg", -859140130, 66, "actions/words.svg", -2038279531, 64);
    /** 16x16 */ public static final @NotNull Icon WordsHovered = load("expui/inline/exactWords.svg", -859140130, 66, "actions/wordsHovered.svg", 1488302022, 64);
    /** 16x16 */ public static final @NotNull Icon WordsSelected = load("expui/inline/exactWords.svg", -859140130, 66, "actions/wordsSelected.svg", 128086410, 64);

    /** @deprecated to be removed without replacement */
    @SuppressWarnings("unused")
    @Deprecated
    @ScheduledForRemoval
    /** 16x16 */ public static final @NotNull Icon EnableNewUi = load("actions/enableNewUi.svg", 944382817, 64);
  }

  public static final class Breakpoints {
    /** 14x14 */ public static final @NotNull Icon BreakpointFieldUnsuspendentDisabled = load("expui/breakpoints/breakpointFieldUnsuspendentDisabled.svg", -1363984560, 66);
    /** 14x14 */ public static final @NotNull Icon BreakpointMethodUnsuspendentDisabled = load("expui/breakpoints/breakpointMethodUnsuspendentDisabled.svg", -1861354223, 66);
    /** 14x14 */ public static final @NotNull Icon BreakpointUnsuspendentDisabled = load("expui/breakpoints/breakpointUnsuspendentDisabled.svg", 2023505582, 66);
    /** 14x14 */ public static final @NotNull Icon ConditionalInstrumentation = load("expui/breakpoints/conditionalInstrumentation.svg", 992498060, 66);
    /** 14x14 */ public static final @NotNull Icon LoggingInstrumentation = load("expui/breakpoints/loggingInstrumentation.svg", -158798346, 66);
    /** 14x14 */ public static final @NotNull Icon MultipleBreakpointsDisabled = load("expui/breakpoints/multipleBreakpointsDisabled.svg", 1747749220, 66);
    /** 14x14 */ public static final @NotNull Icon MultipleBreakpointsMuted = load("expui/breakpoints/multipleBreakpointsMuted.svg", -1709398389, 66);
  }

  public static final class Build {
    /** 16x16 */ public static final @NotNull Icon CompletionCloud = load("expui/build/completionCloud.svg", -722637788, 66);
    /** 16x16 */ public static final @NotNull Icon CompletionLocalCache = load("expui/build/completionLocalCache.svg", 1442858469, 66);
  }

  public static final class Chooser {
    /** 16x16 */ public static final @NotNull Icon Bottom = load("expui/general/down.svg", 992595664, 66, "chooser/bottom.svg", -411920834, 66);
    /** 16x16 */ public static final @NotNull Icon Left = load("expui/general/left.svg", -1406674628, 66, "chooser/left.svg", 277946192, 66);
    /** 16x16 */ public static final @NotNull Icon Right = load("expui/general/right.svg", -962756891, 66, "chooser/right.svg", 51906324, 66);
    /** 16x16 */ public static final @NotNull Icon Top = load("expui/general/up.svg", 210553663, 66, "chooser/top.svg", -1137586550, 66);
  }

  public static final class CodeStyle {
    /** 16x16 */ public static final @NotNull Icon AddNewSectionRule = load("codeStyle/AddNewSectionRule.svg", -370510395, 66);
  }

  public static final class CodeWithMe {
    /** 16x16 */ public static final @NotNull Icon CwmAccess = load("expui/codeWithMe/cwmAccess.svg", -1521879530, 450, "codeWithMe/cwmAccess.svg", -49419993, 66);
    /** 12x16 */ public static final @NotNull Icon CwmAccessDotOff = load("codeWithMe/cwmAccessDotOff.svg", -914994633, 66);
    /** 12x16 */ public static final @NotNull Icon CwmAccessDotOn = load("codeWithMe/cwmAccessDotOn.svg", -1553449755, 66);
    /** 16x16 */ public static final @NotNull Icon CwmAccessOff = load("codeWithMe/cwmAccessOff.svg", 1653401446, 66);
    /** 16x16 */ public static final @NotNull Icon CwmAccessOn = load("codeWithMe/cwmAccessOn.svg", 1998726206, 66);
    /** 11x11 */ public static final @NotNull Icon CwmCamAvatarOff = load("expui/codeWithMe/cwmCamAvatarOff.svg", -758721341, 66, "codeWithMe/cwmCamAvatarOff.svg", -1026282674, 66);
    /** 11x11 */ public static final @NotNull Icon CwmCamAvatarOn = load("expui/codeWithMe/cwmCamAvatarOn.svg", 1159622037, 66, "codeWithMe/cwmCamAvatarOn.svg", -1040341363, 66);
    /** 16x16 */ public static final @NotNull Icon CwmCamOff = load("expui/codeWithMe/cwmCamOff.svg", 414342721, 66, "codeWithMe/cwmCamOff.svg", -539405379, 66);
    /** 16x16 */ public static final @NotNull Icon CwmCamOn = load("expui/codeWithMe/cwmCamOn.svg", 1922687100, 66, "codeWithMe/cwmCamOn.svg", 1600186319, 66);
    /** 16x16 */ public static final @NotNull Icon CwmDisableCall = load("expui/codeWithMe/cwmDisableCall.svg", -1412356211, 66, "codeWithMe/cwmDisableCall.svg", -1089173198, 66);
    /** 16x16 */ public static final @NotNull Icon CwmEnableCall = load("expui/codeWithMe/cwmEnableCall.svg", 1826092367, 66, "codeWithMe/cwmEnableCall.svg", 493078410, 66);
    /** 16x16 */ public static final @NotNull Icon CwmFollow = load("codeWithMe/cwmFollow.svg", 32250033, 66);
    /** 16x16 */ public static final @NotNull Icon CwmFollowMe = load("codeWithMe/cwmFollowMe.svg", 469126743, 66);
    /** 16x16 */ public static final @NotNull Icon CwmForceFollowMe = load("codeWithMe/cwmForceFollowMe.svg", -674675027, 66);
    /** 16x16 */ public static final @NotNull Icon CwmFullSync = load("codeWithMe/cwmFullSync.svg", -669424970, 66);
    /** 17x17 */ public static final @NotNull Icon CwmIconModificator = load("expui/codeWithMe/cwmIconModificator.svg", -457325122, 1986, "codeWithMe/cwmIconModificator.svg", 327722312, 66);
    /** 16x16 */ public static final @NotNull Icon CwmIconModificatorMenu = load("expui/codeWithMe/cwmIconModificatorMenu.svg", 91482355, 66, "codeWithMe/cwmIconModificatorMenu.svg", 1065499989, 66);
    /** 16x16 */ public static final @NotNull Icon CwmInvite = load("expui/codeWithMe/cwmInvite.svg", 1273298697, 66, "codeWithMe/cwmInvite.svg", -728953088, 66);
    /** 16x16 */ public static final @NotNull Icon CwmJoin = load("codeWithMe/cwmJoin.svg", 161649229, 66);
    /** 16x16 */ public static final @NotNull Icon CwmJump = load("codeWithMe/cwmJump.svg", 1649603449, 66);
    /** 16x16 */ public static final @NotNull Icon CwmKick = load("codeWithMe/cwmKick.svg", -671665416, 66);
    /** 16x16 */ public static final @NotNull Icon CwmLeaveCall = load("codeWithMe/cwmLeaveCall.svg", -1767616763, 66);
    /** 16x16 */ public static final @NotNull Icon CwmLogoToolbar = load("codeWithMe/cwmLogoToolbar.svg", 438915304, 64);
    /** 11x11 */ public static final @NotNull Icon CwmMicAvatarOff = load("expui/codeWithMe/cwmMicAvatarOff.svg", 315044670, 66, "codeWithMe/cwmMicAvatarOff.svg", -1210484612, 66);
    /** 11x11 */ public static final @NotNull Icon CwmMicAvatarOn = load("expui/codeWithMe/cwmMicAvatarOn.svg", 1688701741, 66, "codeWithMe/cwmMicAvatarOn.svg", 1985059266, 66);
    /** 16x16 */ public static final @NotNull Icon CwmMicOff = load("expui/codeWithMe/cwmMicOff.svg", 1109794268, 66, "codeWithMe/cwmMicOff.svg", 1631410875, 66);
    /** 16x16 */ public static final @NotNull Icon CwmMicOn = load("expui/codeWithMe/cwmMicOn.svg", -1957203887, 66, "codeWithMe/cwmMicOn.svg", 467840411, 66);
    /** 16x16 */ public static final @NotNull Icon CwmPermissionEdit = load("expui/codeWithMe/cwmPermissionEdit.svg", 607632437, 66, "codeWithMe/cwmPermissionEdit.svg", 1394955003, 66);
    /** 16x16 */ public static final @NotNull Icon CwmPermissionFull = load("expui/codeWithMe/cwmPermissionFull.svg", 1383807042, 66, "codeWithMe/cwmPermissionFull.svg", -507224064, 66);
    /** 16x16 */ public static final @NotNull Icon CwmPermissions = load("expui/codeWithMe/cwmPermissions.svg", 1536220397, 66, "codeWithMe/cwmPermissions.svg", -739028255, 66);
    /** 16x16 */ public static final @NotNull Icon CwmPermissionsDenied = load("expui/codeWithMe/cwmPermissionsDenied.svg", 1036264651, 66, "codeWithMe/cwmPermissionsDenied.svg", 741643246, 66);
    /** 16x16 */ public static final @NotNull Icon CwmPermissionsGranted = load("expui/codeWithMe/cwmPermissionsGranted.svg", 236039752, 66, "codeWithMe/cwmPermissionsGranted.svg", 89346274, 66);
    /** 16x16 */ public static final @NotNull Icon CwmPermissionView = load("expui/codeWithMe/cwmPermissionView.svg", 1023310169, 66, "codeWithMe/cwmPermissionView.svg", 355418495, 66);
    /** 16x16 */ public static final @NotNull Icon CwmScreenInBrowserOff = load("expui/codeWithMe/cwmScreenInBrowserOff.svg", 887362509, 66, "codeWithMe/cwmScreenInBrowserOff.svg", -345267809, 66);
    /** 16x16 */ public static final @NotNull Icon CwmScreenInBrowserOn = load("expui/codeWithMe/cwmScreenInBrowserOn.svg", 522769420, 66, "codeWithMe/cwmScreenInBrowserOn.svg", -1399166947, 66);
    /** 16x16 */ public static final @NotNull Icon CwmScreenOff = load("expui/codeWithMe/cwmScreenOff.svg", 1209105362, 66, "codeWithMe/cwmScreenOff.svg", -1526254437, 66);
    /** 16x16 */ public static final @NotNull Icon CwmScreenOn = load("expui/codeWithMe/cwmScreenOn.svg", 2032381401, 66, "codeWithMe/cwmScreenOn.svg", -1799304670, 66);
    /** 16x16 */ public static final @NotNull Icon CwmShared = load("expui/codeWithMe/cwmShare.svg", -1525682652, 66, "codeWithMe/cwmShared.svg", -2035204589, 66);
    /** 11x11 */ public static final @NotNull Icon CwmSharingAvatarOn = load("expui/codeWithMe/cwmSharingAvatarOn.svg", 104822006, 66);
    /** 16x16 */ public static final @NotNull Icon CwmTerminate = load("expui/general/close.svg", -540869824, 66, "codeWithMe/cwmTerminate.svg", -1812972690, 66);
    /** 14x14 */ public static final @NotNull Icon CwmVerified = load("expui/codeWithMe/cwmVerified.svg", -1152626587, 66, "codeWithMe/cwmVerified.svg", 1403626713, 66);
    /** 16x16 */ public static final @NotNull Icon Users = load("expui/codeWithMe/cwmUsers.svg", 374429727, 450, "codeWithMe/users.svg", 479861302, 66);
  }

  public static final class Debugger {
    /** 16x16 */ public static final @NotNull Icon AddToWatch = load("expui/debugger/addToWatch.svg", -2091134385, 66, "debugger/addToWatch.svg", 409901811, 66);
    /** 16x16 */ public static final @NotNull Icon AttachToProcess = load("expui/run/attachToProcess.svg", 1317947927, 66, "debugger/attachToProcess.svg", 1092374815, 66);
    /** 16x16 */ public static final @NotNull Icon ClassLevelWatch = load("expui/debugger/classLevelWatch.svg", 1502514487, 66, "debugger/classLevelWatch.svg", -270615083, 66);
    /** 16x16 */ public static final @NotNull Icon Console = load("expui/fileTypes/shell.svg", -1504974999, 66, "debugger/console.svg", -1395573079, 66);
    /** 16x16 */ public static final @NotNull Icon Db_array = load("expui/debugger/dbArray.svg", 479204252, 66, "debugger/db_array.svg", -929290955, 66);
    /** 16x16 */ public static final @NotNull Icon Db_db_object = load("expui/debugger/dbObject.svg", 1011204283, 66, "debugger/db_db_object.svg", -1037510563, 64);
    /** 12x12 */ public static final @NotNull Icon Db_dep_field_breakpoint = load("expui/breakpoints/breakpointFieldDependent.svg", -1482960742, 66, "debugger/db_dep_field_breakpoint.svg", -729657692, 66);
    /** 12x12 */ public static final @NotNull Icon Db_dep_line_breakpoint = load("expui/breakpoints/breakpointDependent.svg", -177683433, 66, "debugger/db_dep_line_breakpoint.svg", -692069594, 66);
    /** 12x12 */ public static final @NotNull Icon Db_dep_method_breakpoint = load("expui/breakpoints/breakpointMethodDependent.svg", -1860931891, 66, "debugger/db_dep_method_breakpoint.svg", -1761959681, 66);
    /** 12x12 */ public static final @NotNull Icon Db_disabled_breakpoint = load("expui/breakpoints/breakpointDisabled.svg", -1267494525, 66, "debugger/db_disabled_breakpoint.svg", 957231502, 66);
    /** 16x16 */ public static final @NotNull Icon Db_disabled_breakpoint_process = load("debugger/db_disabled_breakpoint_process.svg", 1726672811, 66);
    /** 12x12 */ public static final @NotNull Icon Db_disabled_exception_breakpoint = load("expui/breakpoints/breakpointExceptionDisabled.svg", 1941633304, 66, "debugger/db_disabled_exception_breakpoint.svg", 347218996, 66);
    /** 12x12 */ public static final @NotNull Icon Db_disabled_field_breakpoint = load("expui/breakpoints/breakpointFieldDisabled.svg", -186466412, 66, "debugger/db_disabled_field_breakpoint.svg", 855700018, 66);
    /** 12x12 */ public static final @NotNull Icon Db_disabled_method_breakpoint = load("expui/breakpoints/breakpointMethodDisabled.svg", 367485990, 66, "debugger/db_disabled_method_breakpoint.svg", -2102319101, 66);
    /** 16x16 */ public static final @NotNull Icon Db_evaluateNode = load("expui/run/evaluateExpression.svg", 1799902307, 66, "debugger/db_evaluateNode.svg", 825992965, 64);
    /** 12x12 */ public static final @NotNull Icon Db_exception_breakpoint = load("expui/breakpoints/breakpointException.svg", 364387978, 66, "debugger/db_exception_breakpoint.svg", 1464164799, 66);
    /** 12x12 */ public static final @NotNull Icon Db_field_breakpoint = load("expui/breakpoints/breakpointField.svg", 439249023, 66, "debugger/db_field_breakpoint.svg", 33099766, 66);
    /** 12x12 */ public static final @NotNull Icon Db_invalid_breakpoint = load("expui/breakpoints/breakpointInvalid.svg", 1575755026, 66, "debugger/db_invalid_breakpoint.svg", 1226767521, 66);
    /** 12x12 */ public static final @NotNull Icon Db_method_breakpoint = load("expui/breakpoints/breakpointMethod.svg", -39370476, 66, "debugger/db_method_breakpoint.svg", 2086010053, 66);
    /** 12x12 */ public static final @NotNull Icon Db_muted_breakpoint = load("expui/breakpoints/breakpointMuted.svg", -475241213, 66, "debugger/db_muted_breakpoint.svg", 837968042, 66);
    /** 12x12 */ public static final @NotNull Icon Db_muted_dep_field_breakpoint = load("expui/breakpoints/breakpointFieldMutedDependent.svg", 233605723, 66, "debugger/db_muted_dep_field_breakpoint.svg", -1794532402, 66);
    /** 12x12 */ public static final @NotNull Icon Db_muted_dep_line_breakpoint = load("expui/breakpoints/breakpointMutedDependent.svg", 53271851, 66, "debugger/db_muted_dep_line_breakpoint.svg", 114287810, 66);
    /** 12x12 */ public static final @NotNull Icon Db_muted_dep_method_breakpoint = load("expui/breakpoints/breakpointMethodMutedDependent.svg", -283357903, 66, "debugger/db_muted_dep_method_breakpoint.svg", -1185397526, 66);
    /** 12x12 */ public static final @NotNull Icon Db_muted_disabled_breakpoint = load("expui/breakpoints/breakpointMutedDisabled.svg", -1860466634, 66, "debugger/db_muted_disabled_breakpoint.svg", 265327728, 66);
    /** 12x12 */ public static final @NotNull Icon Db_muted_disabled_field_breakpoint = load("expui/breakpoints/breakpointFieldMutedDisabled.svg", -843601689, 66, "debugger/db_muted_disabled_field_breakpoint.svg", -1868522351, 66);
    /** 12x12 */ public static final @NotNull Icon Db_muted_disabled_method_breakpoint = load("expui/breakpoints/breakpointMethodMutedDisabled.svg", -1405557587, 66, "debugger/db_muted_disabled_method_breakpoint.svg", -1055846849, 66);
    /** 12x12 */ public static final @NotNull Icon Db_muted_field_breakpoint = load("expui/breakpoints/breakpointFieldMuted.svg", -739945821, 66, "debugger/db_muted_field_breakpoint.svg", -416319835, 66);
    /** 12x12 */ public static final @NotNull Icon Db_muted_method_breakpoint = load("expui/breakpoints/breakpointMethodMuted.svg", 1213515716, 66, "debugger/db_muted_method_breakpoint.svg", -155879651, 66);
    /** 12x12 */ public static final @NotNull Icon Db_no_suspend_breakpoint = load("expui/breakpoints/breakpointUnsuspendent.svg", 1567424308, 66, "debugger/db_no_suspend_breakpoint.svg", -1486058223, 66);
    /** 12x12 */ public static final @NotNull Icon Db_no_suspend_field_breakpoint = load("expui/breakpoints/breakpointFieldUnsuspendent.svg", 2143379773, 66, "debugger/db_no_suspend_field_breakpoint.svg", 1406642810, 66);
    /** 12x12 */ public static final @NotNull Icon Db_no_suspend_method_breakpoint = load("expui/breakpoints/breakpointMethodUnsuspendent.svg", 1252438506, 66, "debugger/db_no_suspend_method_breakpoint.svg", 434900251, 66);
    /** 12x12 */ public static final @NotNull Icon Db_obsolete = load("expui/breakpoints/breakpointObsolete.svg", -2014614788, 66, "debugger/db_obsolete.svg", 892802114, 66);
    /** 16x16 */ public static final @NotNull Icon Db_primitive = load("expui/debugger/dbPrimitive.svg", 1281239460, 66, "debugger/db_primitive.svg", -1494955799, 64);
    /** 12x12 */ public static final @NotNull Icon Db_set_breakpoint = load("expui/breakpoints/breakpoint.svg", -1837980124, 66, "debugger/db_set_breakpoint.svg", 40000634, 66);
    /** 12x12 */ public static final @NotNull Icon Db_verified_breakpoint = load("expui/breakpoints/breakpointValid.svg", -449640989, 66, "debugger/db_verified_breakpoint.svg", -82047563, 66);
    /** 12x12 */ public static final @NotNull Icon Db_verified_field_breakpoint = load("expui/breakpoints/breakpointFieldValid.svg", 588814653, 66, "debugger/db_verified_field_breakpoint.svg", 341339981, 66);
    /** 12x12 */ public static final @NotNull Icon Db_verified_method_breakpoint = load("expui/breakpoints/breakpointMethodValid.svg", 841820323, 66, "debugger/db_verified_method_breakpoint.svg", -1402274643, 66);
    /** 12x12 */ public static final @NotNull Icon Db_verified_no_suspend_breakpoint = load("expui/breakpoints/breakpointUnsuspendentValid.svg", 86842967, 66, "debugger/db_verified_no_suspend_breakpoint.svg", -1107478585, 66);
    /** 12x12 */ public static final @NotNull Icon Db_verified_no_suspend_field_breakpoint = load("expui/breakpoints/breakpointFieldUnsuspendentValid.svg", 1879284082, 66, "debugger/db_verified_no_suspend_field_breakpoint.svg", 668596864, 66);
    /** 12x12 */ public static final @NotNull Icon Db_verified_no_suspend_method_breakpoint = load("expui/breakpoints/breakpointMethodUnsuspendentValid.svg", -1523167083, 66, "debugger/db_verified_no_suspend_method_breakpoint.svg", 1053525169, 66);
    /** 16x16 */ public static final @NotNull Icon Db_watch = load("expui/debugger/watch.svg", -1357974552, 66, "debugger/db_watch.svg", -1666860072, 64);
    /** 16x16 */ public static final @NotNull Icon DebuggerSync = load("expui/debugger/debuggerSync.svg", -370007676, 66);
    /** 16x16 */ public static final @NotNull Icon EvaluateExpression = load("expui/run/evaluateExpression.svg", 1799902307, 66, "debugger/evaluateExpression.svg", -1762455063, 66);
    /** 16x16 */ public static final @NotNull Icon EvaluationResult = load("expui/debugger/evaluationResult.svg", 1422179747, 66, "debugger/evaluationResult.svg", 1466088690, 66);
    /** 16x16 */ public static final @NotNull Icon ExecuteCurrentStatement = load("expui/debugger/executeCurrentStatement.svg", 1602361572, 66, "debugger/executeCurrentStatement.svg", -43244894, 66);
    /** 16x16 */ public static final @NotNull Icon ForceRunToCursor = load("expui/run/forceRunToCursor.svg", -180106702, 66, "debugger/forceRunToCursor.svg", 1765887966, 66);
    /** 16x16 */ public static final @NotNull Icon ForceStepInto = load("expui/run/forceStepInto.svg", 1159944545, 66, "debugger/forceStepInto.svg", -897444087, 66);
    /** 16x16 */ public static final @NotNull Icon ForceStepOver = load("expui/run/forceStepOver.svg", 1517782167, 66, "debugger/forceStepOver.svg", 1412423475, 66);
    /** 16x16 */ public static final @NotNull Icon Frame = load("expui/debugger/frame.svg", 1802453349, 66, "debugger/frame.svg", -388104166, 66);
    /** 16x16 */ public static final @NotNull Icon Freeze = load("expui/debugger/freeze.svg", -2080764661, 66, "debugger/freeze.svg", 754396711, 66);
    /** 16x16 */ public static final @NotNull Icon FreezeAll = load("expui/debugger/freezeAll.svg", 114394555, 66, "debugger/freezeAll.svg", 1588999303, 66);
    /** 16x16 */ public static final @NotNull Icon InspectionSeverity = load("expui/debugger/inspectionSeverity.svg", -492644959, 64);
    /** 16x16 */ public static final @NotNull Icon KillProcess = load("expui/run/killProcess.svg", -109709371, 66, "debugger/killProcess.svg", 1100470732, 66);
    /** 12x12 */ public static final @NotNull Icon LambdaBreakpoint = load("expui/breakpoints/breakpointLambda.svg", -1982763436, 66, "debugger/LambdaBreakpoint.svg", -2130747183, 66);
    /** 12x12 */ public static final @NotNull Icon MultipleBreakpoints = load("expui/breakpoints/multipleBreakpoints.svg", 310572075, 66, "debugger/MultipleBreakpoints.svg", -1140485658, 66);
    /** 14x14 */ public static final @NotNull Icon MultipleBreakpointsDisabled = load("debugger/multipleBreakpointsDisabled.svg", -358532645, 66);
    /** 14x14 */ public static final @NotNull Icon MultipleBreakpointsMuted = load("debugger/multipleBreakpointsMuted.svg", -1544664600, 66);
    /** 16x16 */ public static final @NotNull Icon MuteBreakpoints = load("expui/run/muteBreakpoints.svg", -1282641247, 66, "debugger/muteBreakpoints.svg", 896463102, 66);
    /** 12x12 */ public static final @NotNull Icon NextStatement = load("expui/debugger/nextStatement.svg", 2132971982, 66, "debugger/nextStatement.svg", -1096276944, 66);
    /** 16x16 */ public static final @NotNull Icon Overhead = load("expui/debugger/overhead.svg", -107861359, 66, "debugger/overhead.svg", -837590875, 66);

    public static final class PinToTop {
      /** 16x16 */ public static final @NotNull Icon PinnedItem = load("expui/debugger/pinToTop/pinnedItem.svg", -570469980, 64);
      /** 16x16 */ public static final @NotNull Icon UnpinnedItem = load("expui/debugger/pinToTop/unpinnedItem.svg", -531132107, 64);
    }

    /** 16x16 */ public static final @NotNull Icon PromptInput = load("expui/debugger/promptInput.svg", -465731897, 66, "debugger/promptInput.svg", -1485755492, 66);
    /** 16x16 */ public static final @NotNull Icon PromptInputHistory = load("expui/debugger/promptInputHistory.svg", 1766573776, 66, "debugger/promptInputHistory.svg", -526772481, 66);
    /** 7x9 */ public static final @NotNull Icon Question_badge = load("expui/breakpoints/questionBadge.svg", -1949828496, 66, "debugger/question_badge.svg", -1174769014, 66);
    /** 16x16 */ public static final @NotNull Icon RestoreLayout = load("expui/general/layout.svg", 1425337863, 66, "debugger/restoreLayout.svg", 2034206966, 66);
    /** 16x16 */ public static final @NotNull Icon Selfreference = load("expui/debugger/selfReference.svg", -911584651, 66, "debugger/selfreference.svg", 1895404117, 66);
    /** 16x16 */ public static final @NotNull Icon ShowCurrentFrame = load("expui/run/showCurrentFrame.svg", 162757555, 66, "debugger/showCurrentFrame.svg", 1735060707, 66);
    /** 16x16 */ public static final @NotNull Icon SmartStepInto = load("expui/run/smartStepInto.svg", 33275352, 66, "debugger/smartStepInto.svg", 1962394045, 66);
    /** 16x16 */ public static final @NotNull Icon SpecialVar = load("expui/debugger/specialVar.svg", 167333018, 66, "debugger/specialVar.svg", 670495800, 64);
    /** 16x16 */ public static final @NotNull Icon StepIntoMyCode = load("expui/debugger/stepIntoMyCode.svg", -1200422941, 66, "debugger/stepIntoMyCode.svg", -1224060921, 66);
    /** 16x16 */ public static final @NotNull Icon Thaw = load("expui/debugger/thaw.svg", 173618329, 66, "debugger/thaw.svg", 858407095, 64);
    /** 16x16 */ public static final @NotNull Icon ThawAll = load("expui/debugger/thawAll.svg", 1264727846, 66, "debugger/thawAll.svg", -247611348, 64);
    /** 16x16 */ public static final @NotNull Icon ThreadAtBreakpoint = load("expui/debugger/threadAtBreakpoint.svg", 1093206772, 66, "debugger/threadAtBreakpoint.svg", -2130465671, 64);
    /** 16x16 */ public static final @NotNull Icon ThreadCurrent = load("expui/debugger/threadCurrent.svg", -359451044, 66, "debugger/threadCurrent.svg", -580743407, 64);
    /** 16x16 */ public static final @NotNull Icon ThreadDaemon = load("expui/debugger/threadDaemon.svg", -783029600, 66);
    /** 16x16 */ public static final @NotNull Icon ThreadFrozen = load("expui/debugger/threadFrozen.svg", 1471392621, 66, "debugger/threadFrozen.svg", 579300096, 64);
    /** 16x16 */ public static final @NotNull Icon ThreadGroup = load("expui/debugger/threads.svg", -1974167083, 66, "debugger/threadGroup.svg", 1735881944, 64);
    /** 16x16 */ public static final @NotNull Icon ThreadGroupCurrent = load("expui/debugger/threadGroupCurrent.svg", -2070879504, 66, "debugger/threadGroupCurrent.svg", -46476841, 64);
    /** 16x16 */ public static final @NotNull Icon ThreadRunning = load("expui/debugger/threadRunning.svg", -1842973527, 66, "debugger/threadRunning.svg", 1288287186, 64);
    /** 16x16 */ public static final @NotNull Icon Threads = load("expui/debugger/threads.svg", -1974167083, 66, "debugger/threads.svg", 49928727, 66);

    public static final class ThreadStates {
      /** 16x16 */ public static final @NotNull Icon Idle = load("expui/status/success.svg", 282847188, 66, "debugger/threadStates/idle.svg", -623903127, 66);
      /** 16x16 */ public static final @NotNull Icon Socket = load("debugger/threadStates/socket.svg", 1241843581, 66);
    }

    /** 16x16 */ public static final @NotNull Icon ThreadSuspended = load("expui/debugger/threads.svg", -1974167083, 66, "debugger/threadSuspended.svg", 1956118369, 64);
    /** 16x16 */ public static final @NotNull Icon ThreadVirtual = load("expui/debugger/threadVirtual.svg", 706712162, 66);
    /** 16x16 */ public static final @NotNull Icon Value = load("expui/debugger/value.svg", 2049638841, 66, "debugger/value.svg", 2139427402, 64);
    /** 16x16 */ public static final @NotNull Icon VariablesTab = load("expui/debugger/variablesTab.svg", 957073175, 66, "debugger/variablesTab.svg", -2045357702, 66);
    /** 16x16 */ public static final @NotNull Icon ViewBreakpoints = load("expui/run/viewBreakpoints.svg", -924866217, 66, "debugger/viewBreakpoints.svg", -1788984126, 66);
    /** 16x16 */ public static final @NotNull Icon Watch = load("expui/debugger/watch.svg", -1357974552, 66, "debugger/watch.svg", 366548176, 66);
    /** 16x16 */ public static final @NotNull Icon WatchLastReturnValue = load("expui/debugger/watchLastReturnValue.svg", -244794678, 66, "debugger/watchLastReturnValue.svg", 1692442305, 66);
  }

  public static final class Diff {
    /** 14x14 */ public static final @NotNull Icon AddComment_14x14 = load("diff/addComment@14x14.svg", -467598878, 66);
    /** 16x16 */ public static final @NotNull Icon ApplyNotConflicts = load("expui/diff/applyNotConflicts.svg", -219106991, 66, "diff/applyNotConflicts.svg", 2046764338, 66);
    /** 16x16 */ public static final @NotNull Icon ApplyNotConflictsLeft = load("expui/diff/applyNotConflictsLeft.svg", -1689671502, 66, "diff/applyNotConflictsLeft.svg", -1820078354, 66);
    /** 16x16 */ public static final @NotNull Icon ApplyNotConflictsRight = load("expui/diff/applyNotConflictsRight.svg", -648296610, 66, "diff/applyNotConflictsRight.svg", 1493717263, 66);
    /** 12x12 */ public static final @NotNull Icon Arrow = load("expui/diff/arrow@14x14.svg", "diff/arrow.svg", 18637087, 66);
    /** 12x12 */ public static final @NotNull Icon ArrowLeftDown = load("expui/diff/arrowLeftDown@14x14.svg", "diff/arrowLeftDown.svg", -542232582, 66);
    /** 16x16 */ public static final @NotNull Icon ArrowLeftRight = load("expui/diff/arrowLeftRight.svg", -1313540048, 66, "diff/arrowLeftRight.svg", 531104972, 66);
    /** 12x12 */ public static final @NotNull Icon ArrowRight = load("expui/diff/arrowRight@14x14.svg", "diff/arrowRight.svg", 159038091, 66);
    /** 12x12 */ public static final @NotNull Icon ArrowRightDown = load("expui/diff/arrowRightDown@14x14.svg", "diff/arrowRightDown.svg", 1918722830, 66);
    /** 16x16 */ public static final @NotNull Icon Compare3LeftMiddle = load("expui/diff/compare3LeftMiddle.svg", 609491398, 66, "diff/compare3LeftMiddle.svg", -1106456972, 66);
    /** 16x16 */ public static final @NotNull Icon Compare3LeftRight = load("expui/diff/compare3LeftRight.svg", -742152890, 66, "diff/compare3LeftRight.svg", 1173322498, 66);
    /** 16x16 */ public static final @NotNull Icon Compare3MiddleRight = load("expui/diff/compare3MiddleRight.svg", 2037517763, 66, "diff/compare3MiddleRight.svg", -481544731, 66);
    /** 16x16 */ public static final @NotNull Icon Compare4LeftBottom = load("expui/diff/compare4LeftBottom.svg", 298786013, 66, "diff/compare4LeftBottom.svg", -1414732150, 66);
    /** 16x16 */ public static final @NotNull Icon Compare4LeftMiddle = load("expui/diff/compare4LeftMiddle.svg", -1817952224, 66, "diff/compare4LeftMiddle.svg", 1134934754, 66);
    /** 16x16 */ public static final @NotNull Icon Compare4LeftRight = load("expui/diff/compare4LeftRight.svg", -634219897, 66, "diff/compare4LeftRight.svg", -820874572, 66);
    /** 16x16 */ public static final @NotNull Icon Compare4MiddleBottom = load("expui/diff/compare4MiddleBottom.svg", 487359901, 66, "diff/compare4MiddleBottom.svg", 1839574208, 66);
    /** 16x16 */ public static final @NotNull Icon Compare4MiddleRight = load("expui/diff/compare4MiddleRight.svg", -1492212009, 66, "diff/compare4MiddleRight.svg", 1406454663, 66);
    /** 16x16 */ public static final @NotNull Icon Compare4RightBottom = load("expui/diff/compare4RightBottom.svg", 1300861150, 66, "diff/compare4RightBottom.svg", -838729167, 66);
    /** 12x12 */ public static final @NotNull Icon GutterCheckBox = load("expui/diff/gutterCheckBox@14x14.svg", "diff/gutterCheckBox.svg", 1404993646, 66);
    /** 12x12 */ public static final @NotNull Icon GutterCheckBoxIndeterminate = load("expui/diff/gutterCheckBoxIndeterminate@14x14.svg", "diff/gutterCheckBoxIndeterminate.svg", 463858440, 66);
    /** 12x12 */ public static final @NotNull Icon GutterCheckBoxSelected = load("expui/diff/gutterCheckBoxSelected@14x14.svg", "diff/gutterCheckBoxSelected.svg", 514644427, 66);
    /** 14x14 */ public static final @NotNull Icon HiddenComment_14x14 = load("diff/hiddenComment@14x14.svg", 964058965, 66);
    /** 16x16 */ public static final @NotNull Icon Lock = load("expui/diff/disableEditing.svg", 1225117675, 66, "diff/lock.svg", 1074340224, 66);
    /** 12x12 */ public static final @NotNull Icon MagicResolve = load("expui/diff/magicResolve@14x14.svg", "diff/magicResolve.svg", 1858456010, 66);
    /** 16x16 */ public static final @NotNull Icon MagicResolveToolbar = load("expui/diff/magicResolveToolbar.svg", -159439395, 66, "diff/magicResolveToolbar.svg", 485340428, 66);
    /** 12x12 */ public static final @NotNull Icon Remove = load("expui/diff/remove@14x14.svg", "diff/remove.svg", 1317117219, 66);
    /** 12x12 */ public static final @NotNull Icon Revert = load("expui/diff/revert@14x14.svg", "diff/revert.svg", -889517433, 66);
    /** 16x16 */ public static final @NotNull Icon SideBySide = load("expui/diff/sideBySide.svg", 1504631767, 66);
    /** 16x16 */ public static final @NotNull Icon Unified = load("expui/diff/unified.svg", -1042572781, 66);
  }

  public static final class Duplicates {
    /** 16x16 */ public static final @NotNull Icon SendToTheLeft = load("expui/duplicates/sendToTheLeft.svg", 1862502601, 66, "duplicates/sendToTheLeft.png", 0, 1);
    /** 16x16 */ public static final @NotNull Icon SendToTheLeftGrayed = load("expui/duplicates/sendToTheLeftGrayed.svg", -997226602, 66, "duplicates/sendToTheLeftGrayed.png", 0, 7);
    /** 16x16 */ public static final @NotNull Icon SendToTheRight = load("expui/duplicates/sendToTheRight.svg", -1196221886, 66, "duplicates/sendToTheRight.png", 0, 1);
    /** 16x16 */ public static final @NotNull Icon SendToTheRightGrayed = load("expui/duplicates/sendToTheRightGrayed.svg", 1555813864, 66, "duplicates/sendToTheRightGrayed.png", 0, 7);
  }

  /** 16x16 */ public static final @NotNull Icon Empty = load("expui/empty.svg", -1490989631, 64);

  public static final class FileTypes {
    /** 16x16 */ public static final @NotNull Icon AddAny = load("expui/fileTypes/addAny.svg", 598669348, 66, "fileTypes/addAny.svg", 978449674, 64);
    /** 16x16 */ public static final @NotNull Icon Any_type = load("expui/fileTypes/anyType.svg", 292179966, 66, "fileTypes/any_type.svg", 1453411109, 64);
    /** 16x16 */ public static final @NotNull Icon Archive = load("expui/fileTypes/archive.svg", 501192247, 66, "fileTypes/archive.svg", 2114774615, 64);
    /** 16x16 */ public static final @NotNull Icon AS = load("expui/fileTypes/actionScript.svg", -1621716255, 66, "fileTypes/as.svg", -1805543846, 64);
    /** 16x16 */ public static final @NotNull Icon Aspectj = load("expui/fileTypes/aspectJ.svg", -957652952, 66, "fileTypes/aspectj.svg", 469536666, 64);
    /** 16x16 */ public static final @NotNull Icon Bazel = load("expui/fileTypes/bazel.svg", 1576337156, 66);
    /** 16x16 */ public static final @NotNull Icon BinaryData = load("expui/fileTypes/binaryData.svg", -671524303, 66, "fileTypes/binaryData.svg", -208960886, 66);
    /** 16x16 */ public static final @NotNull Icon C = load("expui/fileTypes/c.svg", -2057335255, 66);
    /** 16x16 */ public static final @NotNull Icon Config = load("expui/fileTypes/config.svg", 704244194, 66, "fileTypes/config.svg", 416412449, 64);
    /** 16x16 */ public static final @NotNull Icon Contexts = load("expui/fileTypes/contexts.svg", -1483416902, 66, "fileTypes/contexts.svg", 589986144, 64);
    /** 16x16 */ public static final @NotNull Icon ContextsModifier = load("expui/fileTypes/contextsModifier.svg", 1650636336, 66, "fileTypes/contextsModifier.svg", 11227132, 64);
    /** 16x16 */ public static final @NotNull Icon Cpp = load("expui/fileTypes/cpp.svg", -1598952131, 66);
    /** 16x16 */ public static final @NotNull Icon Csharp = load("expui/fileTypes/Csharp.svg", 436254445, 66, "fileTypes/Csharp.svg", 1076828298, 66);
    /** 16x16 */ public static final @NotNull Icon Css = load("expui/fileTypes/css.svg", -864649160, 64, "fileTypes/css.svg", -1827987051, 64);
    /** 16x16 */ public static final @NotNull Icon Csv = load("expui/fileTypes/csv.svg", -1498141192, 66);
    /** 16x16 */ public static final @NotNull Icon Custom = load("expui/fileTypes/text.svg", -1823461360, 66, "fileTypes/custom.svg", 1692794144, 64);
    /** 16x16 */ public static final @NotNull Icon Diagram = load("expui/fileTypes/diagram.svg", 273722886, 66, "fileTypes/diagram.svg", 692669001, 64);
    /** 16x16 */ public static final @NotNull Icon Docker = load("expui/fileTypes/docker.svg", 700977658, 66);
    /** 16x16 */ public static final @NotNull Icon Dtd = load("expui/fileTypes/xml.svg", -896811195, 66, "fileTypes/dtd.svg", -1804958231, 64);
    /** 16x16 */ public static final @NotNull Icon Font = load("expui/fileTypes/font.svg", -1762443308, 66);
    /** 16x16 */ public static final @NotNull Icon Gitignore = load("expui/fileTypes/gitignore.svg", -264194071, 64);
    /** 16x16 */ public static final @NotNull Icon Gradle = load("expui/fileTypes/gradle.svg", 946095880, 66);
    /** 16x16 */ public static final @NotNull Icon Graphql = load("expui/fileTypes/graphql.svg", -1758121902, 66);
    /** 16x16 */ public static final @NotNull Icon Groovy = load("expui/fileTypes/groovy.svg", -23328191, 66);
    /** 16x16 */ public static final @NotNull Icon H = load("expui/fileTypes/h.svg", -1697779296, 66);
    /** 16x16 */ public static final @NotNull Icon Hprof = load("expui/fileTypes/hprof.svg", 1880553456, 66, "fileTypes/hprof.svg", 2107471584, 64);
    /** 16x16 */ public static final @NotNull Icon Htaccess = load("fileTypes/htaccess.svg", -1026396371, 64);
    /** 16x16 */ public static final @NotNull Icon Html = load("expui/fileTypes/html.svg", 1437371508, 66, "fileTypes/html.svg", 944305592, 64);
    /** 16x16 */ public static final @NotNull Icon Http = load("expui/fileTypes/http.svg", -990310078, 64, "fileTypes/http.svg", -990310078, 64);
    /** 16x16 */ public static final @NotNull Icon I18n = load("expui/fileTypes/i18n.svg", -1168395725, 66, "fileTypes/i18n.svg", 1594775427, 64);
    /** 16x16 */ public static final @NotNull Icon Idl = load("expui/fileTypes/idl.svg", -1126918808, 66, "fileTypes/idl.svg", 1130770662, 64);
    /** 16x16 */ public static final @NotNull Icon Image = load("expui/fileTypes/image.svg", -1862108914, 66, "fileTypes/image.svg", -266191706, 64);
    /** 16x16 */ public static final @NotNull Icon Java = load("expui/fileTypes/java.svg", 438548512, 66, "fileTypes/java.svg", 1296658493, 64);
    /** 16x16 */ public static final @NotNull Icon JavaClass = load("expui/fileTypes/javaClass.svg", -642637346, 66, "fileTypes/javaClass.svg", -776048542, 64);
    /** 16x16 */ public static final @NotNull Icon JavaOutsideSource = load("expui/fileTypes/java.svg", 438548512, 66, "fileTypes/javaOutsideSource.svg", 192400757, 64);
    /** 16x16 */ public static final @NotNull Icon JavaScript = load("expui/fileTypes/javaScript.svg", 498233014, 66, "fileTypes/javaScript.svg", -605773144, 64);
    /** 16x16 */ public static final @NotNull Icon Jenkins = load("expui/fileTypes/jenkins.svg", -1502763703, 64);
    /** 16x16 */ public static final @NotNull Icon Jfr = load("expui/fileTypes/jfr.svg", -1075040843, 66, "fileTypes/jfr.svg", 243156876, 64);
    /** 16x16 */ public static final @NotNull Icon Json = load("expui/fileTypes/json.svg", -787056142, 66, "fileTypes/json.svg", -1463584567, 66);
    /** 16x16 */ public static final @NotNull Icon JsonSchema = load("expui/fileTypes/jsonSchema.svg", -1274461401, 66, "fileTypes/jsonSchema.svg", -2026062432, 66);
    /** 16x16 */ public static final @NotNull Icon Jsp = load("expui/fileTypes/jsp.svg", -992608378, 66, "fileTypes/jsp.svg", -476790980, 64);
    /** 16x16 */ public static final @NotNull Icon Jspx = load("expui/fileTypes/jspx.svg", 1854565558, 66, "fileTypes/jspx.svg", -576899393, 64);
    /** 16x16 */ public static final @NotNull Icon Jupyter = load("expui/fileTypes/jupyter.svg", 216238156, 66, "fileTypes/jupyter.svg", -1078981909, 64);
    /** 16x16 */ public static final @NotNull Icon Manifest = load("expui/fileTypes/manifest.svg", 273592604, 66, "fileTypes/manifest.svg", -119717710, 64);
    /** 16x16 */ public static final @NotNull Icon Markdown = load("expui/fileTypes/markdown.svg", -856702461, 66);
    /** 16x16 */ public static final @NotNull Icon MicrosoftWindows = load("expui/fileTypes/microsoftWindows.svg", 1538659393, 66, "fileTypes/microsoftWindows.svg", 10953923, 64);
    /** 16x16 */ public static final @NotNull Icon Perl = load("expui/fileTypes/perl.svg", -895068164, 66);
    /** 16x16 */ public static final @NotNull Icon Properties = load("expui/fileTypes/properties.svg", -1004739146, 66, "fileTypes/properties.svg", -1983560201, 64);
    /** 16x16 */ public static final @NotNull Icon Regexp = load("expui/fileTypes/regexp.svg", -2023532257, 66, "fileTypes/regexp.svg", -1788323989, 64);
    /** 16x16 */ public static final @NotNull Icon Rst = load("expui/fileTypes/rst.svg", 1703404962, 66);
    /** 16x16 */ public static final @NotNull Icon SourceMap = load("expui/fileTypes/sourceMap.svg", -252663656, 66);
    /** 16x16 */ public static final @NotNull Icon Sql = load("expui/fileTypes/sql.svg", 649447332, 66);
    /** 16x16 */ public static final @NotNull Icon SwiftLang = load("expui/fileTypes/swiftLang.svg", 286491144, 66);
    /** 16x16 */ public static final @NotNull Icon Terraform = load("expui/fileTypes/terraform.svg", 15103612, 66);
    /** 16x16 */ public static final @NotNull Icon Text = load("expui/fileTypes/text.svg", -1823461360, 66, "fileTypes/text.svg", -444897274, 64);
    /** 16x16 */ public static final @NotNull Icon Toml = load("expui/fileTypes/toml.svg", 1967853425, 66);
    /** 16x16 */ public static final @NotNull Icon TypeScript = load("expui/fileTypes/typeScript.svg", 2024070316, 66);
    /** 16x16 */ public static final @NotNull Icon UiForm = load("expui/fileTypes/uiForm.svg", -1692508459, 66, "fileTypes/uiForm.svg", -734581860, 64);
    /** 16x16 */ public static final @NotNull Icon Unknown = load("expui/fileTypes/unknown.svg", -700318756, 66, "fileTypes/unknown.svg", 1094896438, 64);
    /** 16x16 */ public static final @NotNull Icon Vue = load("expui/fileTypes/vue.svg", 1065828359, 64);
    /** 16x16 */ public static final @NotNull Icon WsdlFile = load("expui/fileTypes/wsdl.svg", 1048571800, 66, "fileTypes/wsdlFile.svg", 85447754, 64);
    /** 16x16 */ public static final @NotNull Icon Xhtml = load("expui/fileTypes/xhtml.svg", 2021073146, 66, "fileTypes/xhtml.svg", -2145170158, 64);
    /** 16x16 */ public static final @NotNull Icon Xml = load("expui/fileTypes/xml.svg", -896811195, 66, "fileTypes/xml.svg", 280641247, 64);
    /** 16x16 */ public static final @NotNull Icon XsdFile = load("expui/fileTypes/xsd.svg", 21640022, 66, "fileTypes/xsdFile.svg", -786038641, 64);
    /** 16x16 */ public static final @NotNull Icon Yaml = load("expui/fileTypes/yaml.svg", -1755535915, 66, "fileTypes/yaml.svg", 118579768, 64);
  }

  public static final class General {
    /** 16x16 */ public static final @NotNull Icon ActualZoom = load("expui/image/actualZoom.svg", 1674044369, 66, "general/actualZoom.svg", -749904846, 66);
    /** 16x16 */ public static final @NotNull Icon Add = load("expui/general/add.svg", 1362728652, 450, "general/add.svg", -906460278, 66);
    /** 20x20 */ public static final @NotNull Icon Add_20x20 = load("expui/general/add@20x20.svg", 1639986855, 66);
    /** 16x16 */ public static final @NotNull Icon AddJdk = load("general/addJdk.svg", 1591845252, 66);
    /** 16x16 */ public static final @NotNull Icon ArrowDown = load("expui/general/chevronDown.svg", -1999979087, 66, "general/arrowDown.svg", 2097510840, 66);
    /** 9x5 */ public static final @NotNull Icon ArrowDownSmall = load("general/arrowDownSmall.svg", -53159950, 66);
    /** 16x16 */ public static final @NotNull Icon ArrowLeft = load("expui/general/chevronLeft.svg", 1151303525, 66, "general/arrowLeft.svg", -1023615143, 66);
    /** 16x16 */ public static final @NotNull Icon ArrowRight = load("expui/general/chevronRight.svg", -2142141466, 66, "general/arrowRight.svg", -1701680638, 66);
    /** 16x16 */ public static final @NotNull Icon ArrowSplitCenterH = load("general/arrowSplitCenterH.svg", 181912966, 66);
    /** 16x16 */ public static final @NotNull Icon ArrowSplitCenterV = load("general/arrowSplitCenterV.svg", -26894177, 66);
    /** 16x16 */ public static final @NotNull Icon ArrowUp = load("expui/general/chevronUp.svg", 1555393262, 66, "general/arrowUp.svg", 927591433, 66);
    /** 16x16 */ public static final @NotNull Icon AutoscrollFromSource = load("expui/general/autoscrollFromSource.svg", -1678394272, 66, "general/autoscrollFromSource.svg", -169479441, 66);
    /** 16x16 */ public static final @NotNull Icon AutoscrollToSource = load("expui/general/autoscrollToSource.svg", -111011106, 66, "general/autoscrollToSource.svg", -114858249, 66);
    /** 16x16 */ public static final @NotNull Icon Balloon = load("expui/general/balloon.svg", 114849167, 66, "general/balloon.svg", -1411993183, 66);
    /** 16x16 */ public static final @NotNull Icon BalloonError = load("expui/status/error.svg", -143235814, 66, "general/balloonError.svg", 1753843976, 66);
    /** 16x16 */ public static final @NotNull Icon BalloonInformation = load("expui/status/info.svg", 370358095, 66, "general/balloonInformation.svg", -271775484, 66);
    /** 16x16 */ public static final @NotNull Icon BalloonWarning = load("expui/status/warning.svg", -2099948057, 66, "general/balloonWarning.svg", -1328195733, 66);
    /** 12x12 */ public static final @NotNull Icon BalloonWarning12 = load("general/balloonWarning12.svg", -1427088229, 66);
    /** 8x4 */ public static final @NotNull Icon ButtonDropTriangle = load("general/buttonDropTriangle.svg", -1607029215, 66);
    /** 16x16 */ public static final @NotNull Icon ChevronDown = load("expui/general/chevronDown.svg", -1999979087, 66, "general/chevron-down.svg", -2068897744, 64);
    /** 16x16 */ public static final @NotNull Icon ChevronLeft = load("expui/general/chevronLeft.svg", 1151303525, 66, "general/chevron-left.svg", -1889245888, 64);
    /** 16x16 */ public static final @NotNull Icon ChevronRight = load("expui/general/chevronRight.svg", -2142141466, 66, "general/chevron-right.svg", 1620488986, 64);
    /** 16x16 */ public static final @NotNull Icon ChevronUp = load("expui/general/chevronUp.svg", 1555393262, 66, "general/chevron-up.svg", -1865839854, 64);
    /** 16x16 */ public static final @NotNull Icon ChevronDownLargeWhite = load("expui/general/chevronDownLargeWhite.svg", -508498087, 64);
    /** 16x16 */ public static final @NotNull Icon Close = load("expui/general/close.svg", -540869824, 66);
    /** 16x16 */ public static final @NotNull Icon CloseSmall = load("expui/general/closeSmall.svg", 1113795489, 66);
    /** 16x16 */ public static final @NotNull Icon CloseSmallHovered = load("expui/general/closeSmallHovered.svg", -1502078120, 66);
    /** 16x16 */ public static final @NotNull Icon CodeBrackets = load("expui/general/codeBrackets.svg", 1381311414, 66);
    /** 16x16 */ public static final @NotNull Icon CollapseComponent = load("expui/inline/collapse.svg", 2063843762, 66, "general/collapseComponent.svg", -223599744, 64);
    /** 16x16 */ public static final @NotNull Icon CollapseComponentHover = load("expui/inline/collapse.svg", 2063843762, 66, "general/collapseComponentHover.svg", 304417159, 64);
    /** 16x16 */ public static final @NotNull Icon ContextHelp = load("expui/general/questionMark.svg", 111881760, 66, "general/contextHelp.svg", -495733641, 64);
    /** 16x16 */ public static final @NotNull Icon Copy = load("expui/general/copy.svg", -960424066, 66);
    /** 16x16 */ public static final @NotNull Icon CopyHovered = load("expui/general/copy.svg", -960424066, 66, "general/copyHovered.svg", 1241014029, 64);
    /** 16x16 */ public static final @NotNull Icon DebugDisabled = load("expui/general/debugDisabled.svg", -397109848, 66, "general/debugDisabled.svg", -800655499, 66);
    /** 16x16 */ public static final @NotNull Icon Delete = load("expui/general/delete.svg", -262115518, 66);
    /** 2x19 */ public static final @NotNull Icon Divider = load("general/divider.svg", 1530070674, 66);
    /** 16x16 */ public static final @NotNull Icon Drag = load("expui/general/drag.svg", -654487658, 66, "general/drag.svg", -2025384894, 64);
    /** 16x16 */ public static final @NotNull Icon Dropdown = load("expui/general/dropdown.svg", -1543337746, 66, "general/dropdown.svg", -533882060, 66);
    /** 13x13 */ public static final @NotNull Icon DropdownGutter = load("expui/general/dropdownGutter.svg", 1563216643, 66, "general/dropdownGutter.svg", 1280408843, 66);
    /** 2x20 */ public static final @NotNull Icon DropPlace = load("general/dropPlace.svg", 1169886511, 66);
    /** 16x16 */ public static final @NotNull Icon EditorPreviewVertical = load("expui/general/editorPreviewVertical.svg", 1066008888, 66);
    /** 9x9 */ public static final @NotNull Icon Ellipsis = load("general/ellipsis.svg", 1368119836, 66);
    /** 16x16 */ public static final @NotNull Icon Error = load("expui/status/error.svg", -143235814, 66, "general/error.svg", 549099408, 64);
    /** 32x32 */ public static final @NotNull Icon ErrorDialog = load("expui/general/errorDialog.svg", 1022280318, 66, "general/errorDialog.svg", 1980950697, 64);
    /** 16x16 */ public static final @NotNull Icon ExclMark = load("general/exclMark.svg", 62835047, 66);
    /** 16x16 */ public static final @NotNull Icon ExpandComponent = load("expui/inline/expand.svg", 1515001360, 66, "general/expandComponent.svg", -1669702338, 64);
    /** 16x16 */ public static final @NotNull Icon ExpandComponentHover = load("expui/inline/expand.svg", 1515001360, 66, "general/expandComponentHover.svg", 526423086, 64);
    /** 16x16 */ public static final @NotNull Icon Export = load("expui/general/export.svg", -737835750, 66);
    /** 16x16 */ public static final @NotNull Icon ExternalTools = load("expui/general/externalTools.svg", -1065294472, 66, "general/externalTools.svg", -1590890409, 66);
    /** 16x16 */ public static final @NotNull Icon Filter = load("expui/general/filter.svg", 1413384446, 66, "general/filter.svg", 1693457313, 66);
    /** 16x16 */ public static final @NotNull Icon FitContent = load("expui/image/fitContent.svg", -1656487628, 66, "general/fitContent.svg", 1016654152, 66);
    /** 16x16 */ public static final @NotNull Icon Gear = load("expui/inline/inlineSettings.svg", 484464615, 66, "general/gear.svg", 1176080624, 64);
    /** 16x16 */ public static final @NotNull Icon GearHover = load("expui/inline/inlineSettings.svg", 484464615, 66, "general/gearHover.svg", -142737575, 64);
    /** 16x16 */ public static final @NotNull Icon GearPlain = load("expui/general/settings.svg", 1543078128, 450, "general/gearPlain.svg", -595181203, 66);
    /** 16x16 */ public static final @NotNull Icon GreenCheckmark = load("expui/general/greenCheckmark.svg", -1355882469, 66, "general/greenCheckmark.svg", 1355926933, 66);
    /** 16x16 */ public static final @NotNull Icon Groups = load("expui/general/groups.svg", -2073085413, 66);
    /** 16x16 */ public static final @NotNull Icon Hashtag = load("expui/general/hashtag.svg", 859350157, 66);
    /** 16x16 */ public static final @NotNull Icon HideToolWindow = load("expui/general/hide.svg", 1047937051, 66, "general/hideToolWindow.svg", -24888126, 66);
    /** 16x16 */ public static final @NotNull Icon History = load("expui/general/history.svg", -1313586434, 66);
    /** 16x16 */ public static final @NotNull Icon Home = load("expui/general/home.svg", -1189425360, 66);
    /** 16x16 */ public static final @NotNull Icon ImplementingMethod = load("expui/general/showToImplement.svg", -1699774622, 66, "general/implementingMethod.svg", -286814761, 65);
    /** 16x16 */ public static final @NotNull Icon IndentDetected = load("expui/general/indentDetected.svg", 1513743707, 66);
    /** 16x16 */ public static final @NotNull Icon Information = load("expui/status/info.svg", 370358095, 66, "general/information.svg", 45152184, 64);
    /** 32x32 */ public static final @NotNull Icon InformationDialog = load("expui/general/informationDialog.svg", -452195602, 66, "general/informationDialog.svg", -143059635, 64);
    /** 16x16 */ public static final @NotNull Icon InheritedMethod = load("expui/hierarchy/classHierarchy.svg", -2076359177, 66, "general/inheritedMethod.svg", 2120980341, 64);
    /** 16x16 */ public static final @NotNull Icon Inline_edit = load("expui/inline/inlineEdit.svg", 950536644, 66, "general/inline_edit.svg", -1009519585, 64);
    /** 16x16 */ public static final @NotNull Icon Inline_edit_hovered = load("expui/inline/inlineEdit.svg", 950536644, 66, "general/inline_edit_hovered.svg", -499944757, 64);
    /** 16x16 */ public static final @NotNull Icon InlineAdd = load("expui/inline/inlineAdd.svg", 1786557696, 66, "general/inlineAdd.svg", -1067637940, 64);
    /** 16x16 */ public static final @NotNull Icon InlineAddHover = load("expui/inline/inlineAdd.svg", 1786557696, 66, "general/inlineAddHover.svg", 784751211, 64);
    /** 16x16 */ public static final @NotNull Icon InlineClose = load("expui/inline/inlineClose.svg", 821747408, 66, "general/inlineClose.svg", 774702438, 64);
    /** 16x16 */ public static final @NotNull Icon InlineCloseHover = load("expui/inline/inlineClose.svg", 821747408, 66, "general/inlineCloseHover.svg", -77817716, 64);
    /** 16x16 */ public static final @NotNull Icon InlineCopy = load("expui/inline/copy.svg", -1321917677, 66, "general/inlineCopy.svg", 782384917, 64);
    /** 16x16 */ public static final @NotNull Icon InlineCopyHover = load("expui/inline/copy.svg", -1321917677, 66, "general/inlineCopyHover.svg", -467328403, 64);
    /** 16x16 */ public static final @NotNull Icon InlineRefresh = load("expui/inline/refresh.svg", -525019809, 66, "general/inlineRefresh.svg", -425729140, 64);
    /** 16x16 */ public static final @NotNull Icon InlineRefreshHover = load("expui/inline/refresh.svg", -525019809, 66, "general/inlineRefreshHover.svg", -1094217311, 64);
    /** 16x16 */ public static final @NotNull Icon InlineVariables = load("expui/inline/variables.svg", 1369092674, 66, "general/inlineVariables.svg", -1649990655, 64);
    /** 16x16 */ public static final @NotNull Icon InlineVariablesHover = load("expui/inline/variables.svg", 1369092674, 66, "general/inlineVariablesHover.svg", 1790736450, 64);
    /** 16x16 */ public static final @NotNull Icon InspectionsError = load("expui/general/inspections/inspectionsError.svg", 1576466233, 64, "general/inspectionsError.svg", -1536825243, 64);
    /** 16x16 */ public static final @NotNull Icon InspectionsErrorEmpty = load("expui/general/inspections/inspectionsErrorEmpty.svg", -641361387, 64, "general/inspectionsErrorEmpty.svg", -1306194391, 64);
    /** 16x16 */ public static final @NotNull Icon InspectionsEye = load("expui/general/inspections/inspectionsEye.svg", -1922526067, 66, "general/inspectionsEye.svg", 1945529681, 66);
    /** 16x16 */ public static final @NotNull Icon InspectionsGrammar = load("expui/general/inspections/inspectionsGrammar.svg", 442514653, 66, "general/inspectionsGrammar.svg", -2001714586, 66);
    /** 16x16 */ public static final @NotNull Icon InspectionsMixed = load("expui/general/inspections/inspectionsMixed.svg", -1700862393, 66, "general/inspectionsMixed.svg", -1563908295, 66);
    /** 16x16 */ public static final @NotNull Icon InspectionsOK = load("expui/general/inspections/inspectionsOK.svg", 1832549894, 66, "general/inspectionsOK.svg", 2050720021, 66);
    /** 16x16 */ public static final @NotNull Icon InspectionsOKEmpty = load("expui/general/inspections/inspectionsOKEmpty.svg", -926905296, 66, "general/inspectionsOKEmpty.svg", -147695886, 66);
    /** 16x16 */ public static final @NotNull Icon InspectionsPause = load("expui/general/inspections/inspectionsPause.svg", -1097867678, 66, "general/inspectionsPause.svg", 1426069888, 66);
    /** 16x16 */ public static final @NotNull Icon InspectionsPowerSaveMode = load("expui/general/inspections/inspectionsPowerSaveMode.svg", -1084191665, 66, "general/inspectionsPowerSaveMode.svg", -1738215750, 64);
    /** 16x16 */ public static final @NotNull Icon InspectionsTrafficOff = load("expui/general/inspections/inspectionsTrafficOff.svg", 23383921, 66, "general/inspectionsTrafficOff.svg", -1141682828, 66);
    /** 16x16 */ public static final @NotNull Icon InspectionsTypos = load("expui/general/inspections/inspectionsTypos.svg", -312735021, 66, "general/inspectionsTypos.svg", 1930719485, 66);
    /** 16x16 */ public static final @NotNull Icon InspectionsWarning = load("expui/general/inspections/inspectionsWarning.svg", 1436857947, 64, "general/inspectionsWarning.svg", 1067540192, 64);
    /** 16x16 */ public static final @NotNull Icon InspectionsWarningEmpty = load("expui/general/inspections/inspectionsWarningEmpty.svg", 57350527, 64, "general/inspectionsWarningEmpty.svg", -845558838, 64);
    /** 16x16 */ public static final @NotNull Icon Keyboard = load("expui/general/keyboard.svg", 1621148328, 66);
    /** 16x16 */ public static final @NotNull Icon Language = load("expui/general/language.svg", 642093226, 66, "general/language.svg", -447457469, 64);
    /** 16x16 */ public static final @NotNull Icon Layout = load("expui/general/related.svg", 3505289, 66, "general/layout.svg", -1749612722, 66);
    /** 16x16 */ public static final @NotNull Icon LayoutEditorOnly = load("expui/general/editorOnly.svg", 664284995, 66, "general/layoutEditorOnly.svg", -570440550, 66);
    /** 16x16 */ public static final @NotNull Icon LayoutEditorPreview = load("expui/general/editorPreview.svg", 1092233625, 66, "general/layoutEditorPreview.svg", 1995065496, 66);
    /** 16x16 */ public static final @NotNull Icon LayoutPreviewOnly = load("expui/general/previewOnly.svg", 784372708, 66, "general/layoutPreviewOnly.svg", 1323537588, 66);
    /** 16x16 */ public static final @NotNull Icon Learn = load("expui/general/learn.svg", 735868097, 66);
    /** 14x14 */ public static final @NotNull Icon LinkDropTriangle = load("expui/general/chevronDown.svg", -1999979087, 66, "general/linkDropTriangle.svg", -2144062286, 66);
    /** 16x16 */ public static final @NotNull Icon Locate = load("expui/general/locate.svg", 1253763563, 66, "general/locate.svg", 1990903521, 66);
    /** 16x16 */ public static final @NotNull Icon LockedUltimate = load("expui/general/lockedUltimate.svg", 1559721955, 66);
    /** 16x16 */ public static final @NotNull Icon Menu = load("expui/general/menu.svg", -687974999, 66);
    /** 13x13 */ public static final @NotNull Icon Modified = load("expui/fileTypes/modified.svg", 1796473277, 66, "general/modified.svg", 1281377481, 66);
    /** 13x13 */ public static final @NotNull Icon ModifiedSelected = load("general/modifiedSelected.svg", 251018616, 64);
    /** 16x16 */ public static final @NotNull Icon MoreTabs = load("general/moreTabs.svg", -82809530, 66);
    /** 16x16 */ public static final @NotNull Icon Mouse = load("general/mouse.svg", 1719479873, 66);
    /** 16x16 */ public static final @NotNull Icon Note = load("expui/status/infoOutline.svg", -1701696200, 66, "general/note.svg", -2137204668, 64);
    /** 24x24 */ public static final @NotNull Icon NotificationError = load("general/notificationError.svg", -172459168, 66);
    /** 24x24 */ public static final @NotNull Icon NotificationInfo = load("general/notificationInfo.svg", -1956337174, 66);
    /** 24x24 */ public static final @NotNull Icon NotificationWarning = load("general/notificationWarning.svg", -2071056609, 66);
    /** 16x16 */ public static final @NotNull Icon OpenDisk = load("expui/inline/browse.svg", -17255536, 66, "general/openDisk.svg", -1791475405, 64);
    /** 16x16 */ public static final @NotNull Icon OpenDiskHover = load("expui/inline/browse.svg", -17255536, 66, "general/openDiskHover.svg", -1393284946, 64);
    /** 16x16 */ public static final @NotNull Icon OpenInToolWindow = load("expui/general/openInToolWindow.svg", -523447725, 66, "general/openInToolWindow.svg", -523447725, 66);
    /** 16x16 */ public static final @NotNull Icon OverridenMethod = load("expui/general/overriddenMethod.svg", 223893178, 66, "general/overridenMethod.svg", -669366949, 64);
    /** 16x16 */ public static final @NotNull Icon OverridingMethod = load("expui/general/overridingMethod.svg", 651177322, 66, "general/overridingMethod.svg", -1929631314, 64);
    /** 16x16 */ public static final @NotNull Icon Pin = load("expui/general/pin.svg", -1207779727, 66);
    /** 16x16 */ public static final @NotNull Icon Pin_tab = load("expui/general/pin.svg", -1207779727, 66, "general/pin_tab.svg", -1317540920, 66);
    /** 16x16 */ public static final @NotNull Icon PinHovered = load("expui/general/pinHovered.svg", -906336284, 66);
    /** 16x16 */ public static final @NotNull Icon PinSelected = load("expui/general/pinSelected.svg", -301810349, 66);
    /** 16x16 */ public static final @NotNull Icon PinSelectedHovered = load("expui/general/pinSelectedHovered.svg", -1799036301, 66);
    /** 16x16 */ public static final @NotNull Icon PreviewHorizontally = load("expui/general/previewHorizontally.svg", 470930964, 66);
    /** 16x16 */ public static final @NotNull Icon Print = load("expui/general/print.svg", -1069373447, 66, "general/print.svg", 1255099068, 66);
    /** 9x9 */ public static final @NotNull Icon ProjectConfigurable = load("expui/general/projectConfigurable.svg", -370113591, 66, "general/projectConfigurable.svg", -225972190, 64);
    /** 16x16 */ public static final @NotNull Icon ProjectStructure = load("expui/general/projectStructure.svg", -87958812, 66, "general/projectStructure.svg", 42198412, 66);
    /** 16x16 */ public static final @NotNull Icon ProjectTab = load("expui/runConfigurations/application.svg", 78355938, 66, "general/projectTab.svg", 1853358628, 64);
    /** 32x32 */ public static final @NotNull Icon QuestionDialog = load("expui/general/questionDialog.svg", 2033181276, 66, "general/questionDialog.svg", -1957202168, 64);
    /** 16x16 */ public static final @NotNull Icon ReaderMode = load("expui/general/readerMode.svg", 502859390, 66, "general/readerMode.svg", -808241020, 66);
    /** 16x16 */ public static final @NotNull Icon Refresh = load("expui/general/refresh.svg", 323445437, 66);
    /** 16x16 */ public static final @NotNull Icon RefreshAuto = load("expui/general/refreshAuto.svg", -1813763351, 66);
    /** 16x16 */ public static final @NotNull Icon Remove = load("expui/general/remove.svg", 288478484, 66, "general/remove.svg", 1967957495, 66);
    /** 16x16 */ public static final @NotNull Icon Reset = load("expui/general/reset.svg", -668183523, 66, "general/reset.svg", 505829495, 66);
    /** 16x16 */ public static final @NotNull Icon RunWithCoverage = load("expui/run/runWithCoverage.svg", 80321006, 66, "general/runWithCoverage.svg", 259168745, 66);
    /** 16x16 */ public static final @NotNull Icon SelectIn = load("expui/general/selectIn.svg", -1402413017, 66);
    /** 16x16 */ public static final @NotNull Icon SeparatorH = load("expui/general/separatorHorizontal.svg", 1773833362, 66, "general/separatorH.svg", 89692098, 66);
    /** 16x16 */ public static final @NotNull Icon Settings = load("expui/general/settings.svg", 1543078128, 450, "general/settings.svg", -2083563258, 66);
    /** 16x16 */ public static final @NotNull Icon Show = load("expui/general/show.svg", 1378226210, 66);
    /** 16x16 */ public static final @NotNull Icon Show_to_implement = load("expui/general/showToImplement.svg", -1699774622, 66, "general/show_to_implement.svg", -590429028, 71);
    /** 16x16 */ public static final @NotNull Icon ShowInfos = load("expui/status/infoOutline.svg", -1701696200, 66, "general/showInfos.svg", 1114268817, 66);
    /** 16x16 */ public static final @NotNull Icon ShowWarning = load("expui/status/warningOutline.svg", -235105415, 66, "general/showWarning.svg", -496649249, 66);
    /** 16x16 */ public static final @NotNull Icon SortBy = load("expui/general/sortBy.svg", 354555314, 66);
    /** 32x32 */ public static final @NotNull Icon SuccessDialog = load("expui/general/successDialog.svg", -703647226, 66, "general/successDialog.svg", -1746944171, 64);
    /** 48x48 */ public static final @NotNull Icon SuccessLogin = load("expui/general/successLogin.svg", -1600608774, 66, "general/successLogin.svg", 1387742290, 64);
    /** 16x16 */ public static final @NotNull Icon TbHidden = load("general/tbHidden.svg", -1372883698, 66);
    /** 16x16 */ public static final @NotNull Icon TbShown = load("general/tbShown.svg", 2114435265, 66);
    /** 32x32 */ public static final @NotNull Icon Tip = load("general/tip.svg", 347466127, 66);
    /** 16x16 */ public static final @NotNull Icon TodoDefault = load("general/todoDefault.svg", -1889168094, 64);
    /** 16x16 */ public static final @NotNull Icon TodoImportant = load("general/todoImportant.svg", -1313768031, 64);
    /** 16x16 */ public static final @NotNull Icon TodoQuestion = load("general/todoQuestion.svg", 1766217913, 64);
    /** 16x16 */ public static final @NotNull Icon Tree = load("expui/general/tree.svg", 709662221, 66, "general/tree.svg", 699730744, 64);
    /** 16x16 */ public static final @NotNull Icon TreeHovered = load("expui/general/treeHovered.svg", -1081636898, 66, "general/treeHovered.svg", -805484505, 64);
    /** 16x16 */ public static final @NotNull Icon TreeSelected = load("expui/general/treeSelected.svg", -1711802622, 66, "general/treeSelected.svg", -1128936978, 64);
    /** 16x16 */ public static final @NotNull Icon User = load("expui/general/user.svg", 1868835079, 66, "general/user.svg", 100112941, 64);
    /** 16x16 */ public static final @NotNull Icon Vcs = load("expui/general/vcs.svg", 1023462254, 66);
    /** 16x16 */ public static final @NotNull Icon Warning = load("expui/status/warning.svg", -2099948057, 66, "general/warning.svg", 748587837, 66);
    /** 16x16 */ public static final @NotNull Icon WarningDecorator = load("general/warningDecorator.svg", 382605295, 66);
    /** 32x32 */ public static final @NotNull Icon WarningDialog = load("expui/general/warningDialog.svg", 1404992157, 66, "general/warningDialog.svg", 1499563703, 64);
    /** 16x16 */ public static final @NotNull Icon Web = load("expui/toolwindows/web.svg", -1923536194, 450, "general/web.svg", -530155959, 66);
    /** 20x20 */ public static final @NotNull Icon WindowsMenu_20x20 = load("expui/general/windowsMenu@20x20.svg", 2146328371, 66);
    /** 16x16 */ public static final @NotNull Icon ZoomIn = load("general/zoomIn.svg", -997549918, 66);
    /** 16x16 */ public static final @NotNull Icon ZoomOut = load("general/zoomOut.svg", -2077385866, 66);

    /** @deprecated to be removed, use Badge.beta instead */
    @SuppressWarnings("unused")
    @Deprecated
    @ScheduledForRemoval
    /** 32x15 */ public static final @NotNull Icon Beta = load("general/beta.svg", -226198495, 66);

    /** @deprecated to be removed, use Badge.new/Badge.newBadge instead */
    @SuppressWarnings("unused")
    @Deprecated
    @ScheduledForRemoval
    /** 38x16 */ public static final @NotNull Icon New_badge = load("general/new_badge.svg", 394698412, 66);
  }

  public static final class Graph {
    /** 16x16 */ public static final @NotNull Icon ActualZoom = load("expui/image/actualZoom.svg", 1674044369, 66, "graph/actualZoom.svg", -749904846, 66);
    /** 16x16 */ public static final @NotNull Icon Grid = load("expui/image/grid.svg", 666660256, 66, "graph/grid.svg", -1237582463, 66);
    /** 16x16 */ public static final @NotNull Icon Layout = load("expui/graph/graphLayout.svg", 1156497787, 66, "graph/layout.svg", -1749612722, 66);
    /** 16x16 */ public static final @NotNull Icon NodeSelectionMode = load("graph/nodeSelectionMode.svg", 1917705211, 66);
    /** 16x16 */ public static final @NotNull Icon SnapToGrid = load("graph/snapToGrid.svg", 9684427, 66);
    /** 16x16 */ public static final @NotNull Icon ZoomIn = load("expui/image/zoomIn.svg", 842303793, 66, "graph/zoomIn.svg", -997549918, 66);
    /** 16x16 */ public static final @NotNull Icon ZoomOut = load("expui/image/zoomOut.svg", -791281728, 66, "graph/zoomOut.svg", -2077385866, 66);
  }

  public static final class Gutter {
    /** 12x12 */ public static final @NotNull Icon Bookmark = load("expui/gutter/bookmark.svg", -2048190700, 66, "gutter/bookmark.svg", -1199562302, 66);
    /** 12x12 */ public static final @NotNull Icon Colors = load("expui/gutter/colors.svg", 1413871551, 66, "gutter/colors.svg", 1484944411, 66);
    /** 12x12 */ public static final @NotNull Icon DataSchema = load("expui/gutter/dataSchema.svg", -1412862270, 66, "gutter/dataSchema.svg", 1208855961, 64);
    /** 12x12 */ public static final @NotNull Icon ExtAnnotation = load("expui/gutter/extAnnotation.svg", 144057105, 66, "gutter/extAnnotation.svg", -445411767, 66);
    /** 9x9 */ public static final @NotNull Icon Fold = load("expui/gutter/fold.svg", -900984947, 66);
    /** 9x9 */ public static final @NotNull Icon FoldBottom = load("expui/gutter/foldBottom.svg", 1021558638, 66);
    /** 12x12 */ public static final @NotNull Icon ImplementedMethod = load("expui/gutter/implementedMethod.svg", -1079012580, 66, "gutter/implementedMethod.svg", -130645494, 71);
    /** 12x12 */ public static final @NotNull Icon ImplementingFunctionalInterface = load("expui/gutter/implementingFunctionalInterface.svg", 1599725471, 66, "gutter/implementingFunctionalInterface.svg", 88310694, 66);
    /** 12x12 */ public static final @NotNull Icon ImplementingMethod = load("expui/gutter/implementingMethod.svg", -403547437, 66, "gutter/implementingMethod.svg", 329611273, 71);
    /** 12x12 */ public static final @NotNull Icon Java9Service = load("gutter/java9Service.svg", -1643500109, 66);
    /** 12x12 */ public static final @NotNull Icon JavadocEdit = load("expui/gutter/javadocEdit.svg", -1752829052, 66, "gutter/javadocEdit.svg", -206870149, 64);
    /** 12x12 */ public static final @NotNull Icon JavadocRead = load("expui/gutter/javadocRead.svg", -1544810962, 66, "gutter/javadocRead.svg", -1066074866, 64);
    /** 12x12 */ public static final @NotNull Icon Mnemonic = load("expui/gutter/mnemonic.svg", 392540379, 66, "gutter/mnemonic.svg", -1479293770, 66);
    /** 12x12 */ public static final @NotNull Icon OverridenMethod = load("expui/gutter/overridenMethod.svg", -413510831, 66, "gutter/overridenMethod.svg", -1850381458, 66);
    /** 12x12 */ public static final @NotNull Icon OverridingMethod = load("expui/gutter/overridingMethod.svg", -1741238568, 66, "gutter/overridingMethod.svg", 2079881534, 66);
    /** 12x12 */ public static final @NotNull Icon ReadAccess = load("expui/gutter/readAccess.svg", -349490085, 66, "gutter/readAccess.svg", 1716318348, 66);
    /** 12x12 */ public static final @NotNull Icon RecursiveMethod = load("expui/gutter/recursiveMethod.svg", 2091161189, 66, "gutter/recursiveMethod.svg", 30131460, 66);
    /** 14x14 */ public static final @NotNull Icon RunInQueue = load("expui/gutter/runInQueue.svg", -134130707, 66);
    /** 12x12 */ public static final @NotNull Icon SiblingInheritedMethod = load("expui/gutter/siblingInheritedMethod.svg", -363224684, 66, "gutter/siblingInheritedMethod.svg", 829470965, 71);
    /** 12x12 */ public static final @NotNull Icon SuggestedRefactoringBulb = load("expui/gutter/suggestedRefactoring.svg", 675845873, 66, "gutter/suggestedRefactoringBulb.svg", -1399925877, 66);
    /** 13x12 */ public static final @NotNull Icon SuggestedRefactoringBulbDisabled = load("expui/gutter/suggestedRefactoringDisabled.svg", 1316228066, 66, "gutter/suggestedRefactoringBulbDisabled.svg", 1536207532, 66);
    /** 9x9 */ public static final @NotNull Icon Unfold = load("expui/gutter/unfold.svg", 1115053017, 66);
    /** 8x8 */ public static final @NotNull Icon Unique = load("gutter/unique.svg", -1736716054, 66);
    /** 12x12 */ public static final @NotNull Icon Web = load("expui/gutter/web.svg", 205653791, 66, "gutter/web.svg", 2053425302, 64);
    /** 12x12 */ public static final @NotNull Icon WriteAccess = load("expui/gutter/writeAccess.svg", -954036815, 66, "gutter/writeAccess.svg", 167078343, 66);
  }

  public static final class Hierarchy {
    /** 16x16 */ public static final @NotNull Icon Class = load("expui/hierarchy/classHierarchy.svg", -2076359177, 66, "hierarchy/class.svg", -1713004025, 66);
    /** 8x8 */ public static final @NotNull Icon MethodDefined = load("hierarchy/methodDefined.svg", -1395173220, 66);
    /** 8x8 */ public static final @NotNull Icon MethodNotDefined = load("hierarchy/methodNotDefined.svg", -94139299, 66);
    /** 8x8 */ public static final @NotNull Icon ShouldDefineMethod = load("hierarchy/shouldDefineMethod.svg", -1917914362, 66);
    /** 16x16 */ public static final @NotNull Icon Subtypes = load("expui/hierarchy/subtypes.svg", -1158046965, 66, "hierarchy/subtypes.svg", -748976261, 66);
    /** 16x16 */ public static final @NotNull Icon Supertypes = load("expui/hierarchy/supertypes.svg", 916048497, 66, "hierarchy/supertypes.svg", 1982793890, 66);
  }

  public static final class Icons {
    public static final class Ide {
      /** 12x12 */ public static final @NotNull Icon MenuArrow = load("expui/general/chevronRight.svg", -2142141466, 66, "icons/ide/menuArrow.svg", -1268083604, 66);
      /** 12x12 */ public static final @NotNull Icon MenuArrowSelected = load("expui/general/chevronRight.svg", -2142141466, 66, "icons/ide/menuArrowSelected.svg", -772233447, 66);
      /** 12x12 */ public static final @NotNull Icon NextStep = load("icons/ide/nextStep.svg", 314473918, 66);
      /** 12x12 */ public static final @NotNull Icon NextStepInverted = load("icons/ide/nextStepInverted.svg", 799136074, 64);
    }
  }

  public static final class Ide {
    /** 16x16 */ public static final @NotNull Icon ConfigFile = load("expui/ide/configFile.svg", -314971684, 66, "ide/configFile.svg", -796008080, 66);
    /** 20x20 */ public static final @NotNull Icon Dislike = load("ide/dislike.svg", -695373408, 66);
    /** 20x20 */ public static final @NotNull Icon DislikeDimmed = load("ide/dislikeDimmed.svg", 1288357052, 66);
    /** 20x20 */ public static final @NotNull Icon DislikeSelected = load("ide/dislikeSelected.svg", 843594024, 66);
    /** 6x6 */ public static final @NotNull Icon ErrorPoint = load("ide/errorPoint.svg", 1599629614, 66);
    /** 14x14 */ public static final @NotNull Icon External_link_arrow = load("expui/ide/externalLink.svg", -155326683, 66, "ide/external_link_arrow.svg", -1698491733, 64);
    /** 14x14 */ public static final @NotNull Icon ExternalLinkArrowWhite = load("expui/ide/externalLinkWhite.svg", 1778158336, 64, "ide/externalLinkArrowWhite.svg", 555726287, 64);
    /** 16x16 */ public static final @NotNull Icon FatalErrorRead = load("expui/status/errorOutline.svg", -281923861, 66, "ide/fatalError-read.svg", -2061937514, 66);
    /** 16x16 */ public static final @NotNull Icon FatalError = load("expui/status/error.svg", -143235814, 66, "ide/fatalError.svg", -1290263519, 66);
    /** 16x16 */ public static final @NotNull Icon Feedback = load("ide/feedback.svg", -1579460810, 66);
    /** 32x32 */ public static final @NotNull Icon FeedbackRating = load("expui/ide/feedbackRating.svg", -510323601, 66, "ide/feedbackRating.svg", 2100656760, 66);
    /** 32x32 */ public static final @NotNull Icon FeedbackRatingFocused = load("expui/ide/feedbackRatingFocused.svg", -695408414, 66, "ide/feedbackRatingFocused.svg", -49762505, 66);
    /** 32x32 */ public static final @NotNull Icon FeedbackRatingFocusedOn = load("expui/ide/feedbackRatingFocusedOn.svg", -1501133017, 66, "ide/feedbackRatingFocusedOn.svg", 1557121691, 66);
    /** 32x32 */ public static final @NotNull Icon FeedbackRatingOn = load("expui/ide/feedbackRatingOn.svg", 1976409227, 66, "ide/feedbackRatingOn.svg", 1102075748, 64);
    /** 32x32 */ public static final @NotNull Icon FeedbackRatingOnFocused = load("ide/feedbackRatingOnFocused.svg", -1692491005, 64);
    /** 16x16 */ public static final @NotNull Icon Gift = load("expui/ide/gift.svg", -128503749, 66, "ide/gift.svg", -1423934596, 66);
    /** 16x16 */ public static final @NotNull Icon GrayDot = load("ide/grayDot.svg", -408879099, 66);
    /** 16x16 */ public static final @NotNull Icon HectorOff = load("ide/hectorOff.svg", 756397077, 66);
    /** 16x16 */ public static final @NotNull Icon HectorOn = load("ide/hectorOn.svg", 1387966645, 66);
    /** 16x16 */ public static final @NotNull Icon HectorSyntax = load("ide/hectorSyntax.svg", -415840178, 66);
    /** 16x16 */ public static final @NotNull Icon IncomingChangesOn = load("expui/vcs/shelve.svg", 1680277903, 66, "ide/incomingChangesOn.svg", -1613666636, 66);
    /** 20x20 */ public static final @NotNull Icon Like = load("ide/like.svg", 1499648038, 66);
    /** 20x20 */ public static final @NotNull Icon LikeDimmed = load("ide/likeDimmed.svg", 449955239, 66);
    /** 20x20 */ public static final @NotNull Icon LikeSelected = load("ide/likeSelected.svg", 1058551001, 66);
    /** 12x12 */ public static final @NotNull Icon Link = load("expui/general/chevronRight.svg", -2142141466, 66, "ide/link.svg", 941220318, 66);
    /** 16x16 */ public static final @NotNull Icon LocalScope = load("expui/ide/localScope.svg", 229148872, 66, "ide/localScope.svg", -204717233, 64);
    /** 16x16 */ public static final @NotNull Icon LocalScopeAction = load("expui/ide/localScope.svg", 229148872, 66, "ide/localScopeAction.svg", 1217252486, 66);

    public static final class Macro {
      /** 16x16 */ public static final @NotNull Icon Recording_1 = load("ide/macro/recording_1.svg", -1059376498, 66);
      /** 16x16 */ public static final @NotNull Icon Recording_2 = load("ide/macro/recording_2.svg", 1778470624, 66);
      /** 16x16 */ public static final @NotNull Icon Recording_3 = load("ide/macro/recording_3.svg", 837328046, 66);
      /** 16x16 */ public static final @NotNull Icon Recording_4 = load("ide/macro/recording_4.svg", 1660145659, 66);
    }

    /** 5x15 */ public static final @NotNull Icon NavBarSeparator = load("ide/NavBarSeparator.svg", -1162104101, 64);

    public static final class Notification {
      /** 16x16 */ public static final @NotNull Icon Close = load("expui/general/close.svg", -540869824, 66, "ide/notification/close.svg", 1584784857, 64);
      /** 16x16 */ public static final @NotNull Icon CloseHover = load("expui/general/close.svg", -540869824, 66, "ide/notification/closeHover.svg", 1527044621, 64);
      /** 16x16 */ public static final @NotNull Icon Collapse = load("expui/general/chevronUp.svg", 1555393262, 66, "ide/notification/collapse.svg", -1861195698, 64);
      /** 16x16 */ public static final @NotNull Icon CollapseHover = load("expui/general/chevronUp.svg", 1555393262, 66, "ide/notification/collapseHover.svg", 927244540, 64);
      /** 16x16 */ public static final @NotNull Icon DropTriangle = load("ide/notification/dropTriangle.svg", 940690666, 64);
      /** 16x16 */ public static final @NotNull Icon ErrorEvents = load("ide/notification/errorEvents.svg", -1286535741, 66);
      /** 16x16 */ public static final @NotNull Icon Expand = load("expui/general/chevronDown.svg", -1999979087, 66, "ide/notification/expand.svg", 1653669363, 64);
      /** 16x16 */ public static final @NotNull Icon ExpandHover = load("expui/general/chevronDown.svg", -1999979087, 66, "ide/notification/expandHover.svg", -721297507, 64);
      /** 16x16 */ public static final @NotNull Icon Gear = load("expui/general/moreVertical.svg", -812234653, 74, "ide/notification/gear.svg", -1024063089, 64);
      /** 16x16 */ public static final @NotNull Icon GearHover = load("expui/general/moreVertical.svg", -812234653, 74, "ide/notification/gearHover.svg", 892988590, 64);
      /** 16x16 */ public static final @NotNull Icon IdeUpdate = load("expui/general/ideUpdate.svg", 1391532876, 66, "ide/notification/ideUpdate.svg", 1292803931, 66);
      /** 16x16 */ public static final @NotNull Icon InfoEvents = load("ide/notification/infoEvents.svg", -2030964812, 66);
      /** 16x16 */ public static final @NotNull Icon NoEvents = load("ide/notification/noEvents.svg", -1171205959, 66);
      /** 16x16 */ public static final @NotNull Icon PluginUpdate = load("expui/general/pluginUpdate.svg", -253083456, 66, "ide/notification/pluginUpdate.svg", -1031760915, 66);
      /** 16x16 */ public static final @NotNull Icon WarningEvents = load("ide/notification/warningEvents.svg", 115050516, 66);
    }

    /** 16x16 */ public static final @NotNull Icon OutgoingChangesOn = load("expui/vcs/unshelve.svg", 2111312416, 66, "ide/outgoingChangesOn.svg", 1711755766, 66);
    /** 16x16 */ public static final @NotNull Icon Pipette = load("expui/image/colorPicker.svg", 1318404405, 66, "ide/pipette.svg", 721447979, 66);
    /** 16x16 */ public static final @NotNull Icon PipetteRollover = load("expui/image/colorPickerRollover.svg", -734865643, 66, "ide/pipetteRollover.svg", -1988890684, 66);
    /** 16x16 */ public static final @NotNull Icon PowerSaveMode = load("expui/general/inspections/inspectionsPowerSaveMode.svg", -1084191665, 66, "ide/powerSaveMode.svg", 2079928345, 66);
    /** 11x11 */ public static final @NotNull Icon Rating = load("ide/rating.svg", -1336366891, 66);
    /** 11x11 */ public static final @NotNull Icon Rating1 = load("ide/rating1.svg", 482124723, 66);
    /** 11x11 */ public static final @NotNull Icon Rating2 = load("ide/rating2.svg", 1573976644, 66);
    /** 11x11 */ public static final @NotNull Icon Rating3 = load("ide/rating3.svg", 792801940, 66);
    /** 11x11 */ public static final @NotNull Icon Rating4 = load("ide/rating4.svg", 2056312954, 66);
    /** 16x16 */ public static final @NotNull Icon Readonly = load("expui/general/locked.svg", -1037344680, 66, "ide/readonly.svg", -856016362, 66);
    /** 16x16 */ public static final @NotNull Icon Readwrite = load("expui/general/unlocked.svg", -1889256406, 66, "ide/readwrite.svg", 124199055, 66);

    public static final class RoundShadow {
      /** 4x14 */ public static final @NotNull Icon Bottom = load("ide/roundShadow/bottom.svg", -1917828898, 64);
      /** 18x22 */ public static final @NotNull Icon BottomLeft = load("ide/roundShadow/bottomLeft.svg", -840209443, 64);
      /** 18x22 */ public static final @NotNull Icon BottomRight = load("ide/roundShadow/bottomRight.svg", -1924172356, 64);
      /** 10x4 */ public static final @NotNull Icon Left = load("ide/roundShadow/left.svg", 255627543, 64);
      /** 10x4 */ public static final @NotNull Icon Right = load("ide/roundShadow/right.svg", -1007162035, 64);
      /** 4x6 */ public static final @NotNull Icon Top = load("ide/roundShadow/top.svg", -1418501693, 64);
      /** 18x14 */ public static final @NotNull Icon TopLeft = load("ide/roundShadow/topLeft.svg", -1970444543, 64);
      /** 18x14 */ public static final @NotNull Icon TopRight = load("ide/roundShadow/topRight.svg", 2056222615, 64);
    }

    public static final class Shadow {
      /** 4x14 */ public static final @NotNull Icon Bottom = load("ide/shadow/bottom.svg", 840768513, 64);
      /** 18x22 */ public static final @NotNull Icon BottomLeft = load("ide/shadow/bottomLeft.svg", -1321651824, 64);
      /** 18x22 */ public static final @NotNull Icon BottomRight = load("ide/shadow/bottomRight.svg", -1422492136, 64);
      /** 10x4 */ public static final @NotNull Icon Left = load("ide/shadow/left.svg", 520335762, 64);
      /** 10x4 */ public static final @NotNull Icon Right = load("ide/shadow/right.svg", -1918848779, 64);
      /** 4x6 */ public static final @NotNull Icon Top = load("ide/shadow/top.svg", 1747780384, 64);
      /** 18x14 */ public static final @NotNull Icon TopLeft = load("ide/shadow/topLeft.svg", -1319076940, 64);
      /** 18x14 */ public static final @NotNull Icon TopRight = load("ide/shadow/topRight.svg", -1876858180, 64);
    }

    /** 16x16 */ public static final @NotNull Icon SharedScope = load("expui/ide/sharedScope.svg", 1730249074, 66);
    /** 7x10 */ public static final @NotNull Icon Statusbar_arrows = load("ide/statusbar_arrows.svg", -1346411249, 66);
    /** 16x16 */ public static final @NotNull Icon UpDown = load("ide/upDown.svg", 1037605312, 66);
  }

  /** 100x100 */ public static final @NotNull Icon Idea_logo_welcome = load("idea_logo_welcome.png", 0, 0);

  public static final class Javaee {
    /** 16x16 */ public static final @NotNull Icon Home = load("expui/javaee/home.svg", -1865161770, 66, "javaee/home.svg", -1237867469, 64);
    /** 16x16 */ public static final @NotNull Icon PersistenceEntity = load("expui/javaee/persistenceEntity.svg", 1086153529, 66, "javaee/persistenceEntity.svg", -1760169920, 64);
    /** 16x16 */ public static final @NotNull Icon UpdateRunningApplication = load("expui/javaee/updateRunningApplication.svg", -387686070, 66, "javaee/updateRunningApplication.svg", -1226692740, 66);
    /** 16x16 */ public static final @NotNull Icon WebModuleGroup = load("expui/javaee/webModuleGroup.svg", -896496312, 66, "javaee/webModuleGroup.svg", -1530207639, 64);
    /** 16x16 */ public static final @NotNull Icon WebService = load("expui/javaee/webService.svg", 519876848, 66, "javaee/WebService.svg", 835251380, 64);
    /** 16x16 */ public static final @NotNull Icon WebServiceClient = load("expui/javaee/webServiceClient.svg", 37295085, 66, "javaee/WebServiceClient.svg", -251783954, 64);
  }

  public static final class Json {
    /** 16x16 */ public static final @NotNull Icon Array = load("expui/json/array.svg", -761428379, 66, "json/array.svg", 1494844844, 66);
    /** 16x16 */ public static final @NotNull Icon Object = load("expui/json/object.svg", 1446161812, 66, "json/object.svg", -1268113296, 66);
  }

  public static final class Language {
    /** 16x16 */ public static final @NotNull Icon GO = load("language/go.svg", -1894540570, 66);
    /** 16x16 */ public static final @NotNull Icon Kotlin = load("language/kotlin.svg", -412084699, 66);
    /** 16x16 */ public static final @NotNull Icon Php = load("expui/language/php.svg", 1115780116, 66, "language/php.svg", 185644961, 64);
    /** 16x16 */ public static final @NotNull Icon Python = load("language/python.svg", -543505712, 66);
    /** 16x16 */ public static final @NotNull Icon Ruby = load("language/ruby.svg", -1736610380, 66);
    /** 16x16 */ public static final @NotNull Icon Rust = load("language/rust.svg", 1109219129, 66);
    /** 16x16 */ public static final @NotNull Icon Scala = load("expui/language/scala.svg", -745330940, 66, "language/scala.svg", -2014474853, 66);
  }

  public static final class Linux {
    /** 16x16 */ public static final @NotNull Icon Linux = load("linux/linux.svg", 122737916, 66);

    public static final class Theme {
      public static final class Gnome {
        /** 24x24 */ public static final @NotNull Icon Close = load("linux/theme/gnome/close.svg", 1041465849, 66);
        /** 24x24 */ public static final @NotNull Icon CloseHover = load("linux/theme/gnome/closeHover.svg", 1128310649, 66);
        /** 24x24 */ public static final @NotNull Icon CloseInactive = load("linux/theme/gnome/closeInactive.svg", -235239049, 66);
        /** 24x24 */ public static final @NotNull Icon ClosePressed = load("linux/theme/gnome/closePressed.svg", 1451669122, 66);
        /** 24x24 */ public static final @NotNull Icon Maximize = load("linux/theme/gnome/maximize.svg", -621030100, 66);
        /** 24x24 */ public static final @NotNull Icon MaximizeHover = load("linux/theme/gnome/maximizeHover.svg", 1326518692, 66);
        /** 24x24 */ public static final @NotNull Icon MaximizeInactive = load("linux/theme/gnome/maximizeInactive.svg", -28016208, 66);
        /** 24x24 */ public static final @NotNull Icon MaximizePressed = load("linux/theme/gnome/maximizePressed.svg", -420670284, 66);
        /** 24x24 */ public static final @NotNull Icon Minimize = load("linux/theme/gnome/minimize.svg", 2127745494, 66);
        /** 24x24 */ public static final @NotNull Icon MinimizeHover = load("linux/theme/gnome/minimizeHover.svg", -162281172, 66);
        /** 24x24 */ public static final @NotNull Icon MinimizeInactive = load("linux/theme/gnome/minimizeInactive.svg", -593078237, 66);
        /** 24x24 */ public static final @NotNull Icon MinimizePressed = load("linux/theme/gnome/minimizePressed.svg", 206506381, 66);
        /** 24x24 */ public static final @NotNull Icon Restore = load("linux/theme/gnome/restore.svg", 1668500755, 66);
        /** 24x24 */ public static final @NotNull Icon RestoreHover = load("linux/theme/gnome/restoreHover.svg", 801105303, 66);
        /** 24x24 */ public static final @NotNull Icon RestoreInactive = load("linux/theme/gnome/restoreInactive.svg", -1904649367, 66);
        /** 24x24 */ public static final @NotNull Icon RestorePressed = load("linux/theme/gnome/restorePressed.svg", -304033883, 66);
      }

      public static final class Kde {
        /** 20x20 */ public static final @NotNull Icon Close = load("linux/theme/kde/close.svg", -446927126, 66);
        /** 20x20 */ public static final @NotNull Icon CloseHover = load("linux/theme/kde/closeHover.svg", -206211498, 66);
        /** 20x20 */ public static final @NotNull Icon CloseInactive = load("linux/theme/kde/closeInactive.svg", 1668092313, 66);
        /** 20x20 */ public static final @NotNull Icon ClosePressed = load("linux/theme/kde/closePressed.svg", 1743614163, 66);
        /** 20x20 */ public static final @NotNull Icon Maximize = load("linux/theme/kde/maximize.svg", -553937177, 66);
        /** 20x20 */ public static final @NotNull Icon MaximizeHover = load("linux/theme/kde/maximizeHover.svg", 1967476149, 66);
        /** 20x20 */ public static final @NotNull Icon MaximizeInactive = load("linux/theme/kde/maximizeInactive.svg", 2057692852, 66);
        /** 20x20 */ public static final @NotNull Icon MaximizePressed = load("linux/theme/kde/maximizePressed.svg", -903581244, 66);
        /** 20x20 */ public static final @NotNull Icon Minimize = load("linux/theme/kde/minimize.svg", 1785825068, 66);
        /** 20x20 */ public static final @NotNull Icon MinimizeHover = load("linux/theme/kde/minimizeHover.svg", 174163678, 66);
        /** 20x20 */ public static final @NotNull Icon MinimizeInactive = load("linux/theme/kde/minimizeInactive.svg", -2124271439, 66);
        /** 20x20 */ public static final @NotNull Icon MinimizePressed = load("linux/theme/kde/minimizePressed.svg", -1544125646, 66);
        /** 20x20 */ public static final @NotNull Icon Restore = load("linux/theme/kde/restore.svg", -746065059, 66);
        /** 20x20 */ public static final @NotNull Icon RestoreHover = load("linux/theme/kde/restoreHover.svg", -812531410, 66);
        /** 20x20 */ public static final @NotNull Icon RestoreInactive = load("linux/theme/kde/restoreInactive.svg", 1544088754, 66);
        /** 20x20 */ public static final @NotNull Icon RestorePressed = load("linux/theme/kde/restorePressed.svg", 1276612883, 66);
      }
    }
  }

  public static final class Mac {
    /** 55x55 */ public static final @NotNull Icon AppIconOk512 = load("mac/appIconOk512.png", 0, 0);

    public static final class Touchbar {
      /** 16x16 */ public static final @NotNull Icon PopoverArrow = load("mac/touchbar/popoverArrow.svg", -92240585, 64);
      /** 24x24 */ public static final @NotNull Icon PopoverClose = load("mac/touchbar/popoverClose.svg", 2008917722, 64);
    }
  }

  public static final class MeetNewUi {
    /** 16x16 */ public static final @NotNull Icon DarkTheme = load("expui/meetNewUi/darkTheme.svg", -1512620599, 66);
    /** 16x16 */ public static final @NotNull Icon LightTheme = load("expui/meetNewUi/lightTheme.svg", -1581474989, 66);
  }

  public static final class Modifiers {
    /** 16x16 */ public static final @NotNull Icon Arrow = load("modifiers/arrow.svg", -1724660572, 98);
    /** 16x16 */ public static final @NotNull Icon Arrowright = load("modifiers/arrowright.svg", 1517062810, 98);
    /** 16x16 */ public static final @NotNull Icon Asterisk = load("modifiers/asterisk.svg", -972653781, 98);
    /** 16x16 */ public static final @NotNull Icon Bean = load("modifiers/bean.svg", -1719259569, 98);
    /** 16x16 */ public static final @NotNull Icon Bench = load("modifiers/bench.svg", -1341459629, 98);
    /** 16x16 */ public static final @NotNull Icon Blocked = load("modifiers/blocked.svg", 706889420, 98);
    /** 16x16 */ public static final @NotNull Icon Braces = load("modifiers/braces.svg", -1863491651, 98);
    /** 16x16 */ public static final @NotNull Icon Build = load("modifiers/build.svg", 1245494508, 98);
    /** 16x16 */ public static final @NotNull Icon Chat = load("modifiers/chat.svg", 75011180, 98);
    /** 16x16 */ public static final @NotNull Icon Check = load("modifiers/check.svg", 963292917, 98);
    /** 16x16 */ public static final @NotNull Icon Client = load("modifiers/client.svg", -1117023012, 98);
    /** 16x16 */ public static final @NotNull Icon Clock = load("modifiers/clock.svg", 1201729479, 98);
    /** 16x16 */ public static final @NotNull Icon Cloud = load("modifiers/cloud.svg", -17944503, 98);
    /** 16x16 */ public static final @NotNull Icon Code = load("modifiers/code.svg", -193169841, 98);
    /** 16x16 */ public static final @NotNull Icon Config = load("modifiers/config.svg", -1593301622, 98);
    /** 16x16 */ public static final @NotNull Icon Console = load("modifiers/console.svg", -1096370104, 98);
    /** 16x16 */ public static final @NotNull Icon Contexts = load("modifiers/contexts.svg", 568487556, 98);
    /** 16x16 */ public static final @NotNull Icon Cross = load("modifiers/cross.svg", 944546133, 98);
    /** 16x16 */ public static final @NotNull Icon Cup = load("modifiers/cup.svg", 1125393820, 98);
    /** 16x16 */ public static final @NotNull Icon Data = load("modifiers/data.svg", -884960446, 98);
    /** 16x16 */ public static final @NotNull Icon DB = load("modifiers/db.svg", 2023225943, 98);
    /** 16x16 */ public static final @NotNull Icon Debug = load("modifiers/debug.svg", 2113623696, 98);
    /** 16x16 */ public static final @NotNull Icon Dot = load("modifiers/dot.svg", -1033360599, 98);
    /** 16x16 */ public static final @NotNull Icon Down = load("modifiers/down.svg", 1707522811, 98);
    /** 16x16 */ public static final @NotNull Icon Edit = load("modifiers/edit.svg", -1378626795, 98);
    /** 16x16 */ public static final @NotNull Icon Embeddable = load("modifiers/embeddable.svg", -1244912393, 98);
    /** 16x16 */ public static final @NotNull Icon Factory = load("modifiers/factory.svg", 517951646, 98);
    /** 16x16 */ public static final @NotNull Icon Failed = load("modifiers/failed.svg", 373110829, 98);
    /** 16x16 */ public static final @NotNull Icon Flow = load("modifiers/flow.svg", -2022555303, 98);
    /** 16x16 */ public static final @NotNull Icon Gear = load("modifiers/gear.svg", 808585032, 98);
    /** 16x16 */ public static final @NotNull Icon Generated = load("modifiers/generated.svg", -515277938, 98);
    /** 16x16 */ public static final @NotNull Icon Git = load("modifiers/git.svg", -394470606, 98);
    /** 16x16 */ public static final @NotNull Icon Github = load("modifiers/github.svg", -478324603, 98);
    /** 16x16 */ public static final @NotNull Icon GoTo = load("modifiers/goTo.svg", -1684157657, 98);
    /** 16x16 */ public static final @NotNull Icon Group = load("modifiers/group.svg", 461382813, 98);
    /** 16x16 */ public static final @NotNull Icon Inside = load("modifiers/inside.svg", 1974590400, 98);
    /** 16x16 */ public static final @NotNull Icon Items = load("modifiers/items.svg", -1722544712, 98);
    /** 16x16 */ public static final @NotNull Icon Jetbrains = load("modifiers/jetbrains.svg", -15644252, 98);
    /** 16x16 */ public static final @NotNull Icon JS = load("modifiers/js.svg", -312414672, 98);
    /** 16x16 */ public static final @NotNull Icon Key = load("modifiers/key.svg", -284959742, 98);
    /** 16x16 */ public static final @NotNull Icon Kotlin = load("modifiers/kotlin.svg", -2106770311, 98);
    /** 16x16 */ public static final @NotNull Icon Library = load("modifiers/library.svg", -1714302109, 98);
    /** 16x16 */ public static final @NotNull Icon List = load("modifiers/list.svg", 1570716992, 98);
    /** 16x16 */ public static final @NotNull Icon Locked = load("modifiers/locked.svg", -1124175291, 98);
    /** 16x16 */ public static final @NotNull Icon Memory = load("modifiers/memory.svg", -221040715, 98);
    /** 16x16 */ public static final @NotNull Icon Module = load("modifiers/module.svg", 791794700, 98);
    /** 16x16 */ public static final @NotNull Icon Package = load("modifiers/package.svg", 592713707, 98);
    /** 16x16 */ public static final @NotNull Icon Plug = load("modifiers/plug.svg", -469723751, 98);
    /** 16x16 */ public static final @NotNull Icon Plus = load("modifiers/plus.svg", 1360689053, 98);
    /** 16x16 */ public static final @NotNull Icon Record = load("modifiers/record.svg", -1846949740, 98);
    /** 16x16 */ public static final @NotNull Icon Ref = load("modifiers/ref.svg", 1747340569, 98);
    /** 16x16 */ public static final @NotNull Icon Refresh = load("modifiers/refresh.svg", 464557069, 98);
    /** 16x16 */ public static final @NotNull Icon Replay = load("modifiers/replay.svg", 606866311, 98);
    /** 16x16 */ public static final @NotNull Icon Resources = load("modifiers/resources.svg", 348207701, 98);
    /** 16x16 */ public static final @NotNull Icon Run = load("modifiers/run.svg", -1547979066, 98);
    /** 16x16 */ public static final @NotNull Icon Save = load("modifiers/save.svg", -636937452, 98);
    /** 16x16 */ public static final @NotNull Icon Schema = load("modifiers/schema.svg", -1974476204, 98);
    /** 16x16 */ public static final @NotNull Icon Search = load("modifiers/search.svg", -1691997692, 98);
    /** 16x16 */ public static final @NotNull Icon Share = load("modifiers/share.svg", -1853138124, 98);
    /** 16x16 */ public static final @NotNull Icon Snapshot = load("modifiers/snapshot.svg", 767587477, 98);
    /** 16x16 */ public static final @NotNull Icon Spring = load("modifiers/spring.svg", 102173213, 98);
    /** 16x16 */ public static final @NotNull Icon Star = load("modifiers/star.svg", 933992292, 98);
    /** 16x16 */ public static final @NotNull Icon Stop = load("modifiers/stop.svg", 182908412, 98);
    /** 16x16 */ public static final @NotNull Icon Suspend = load("modifiers/suspend.svg", -830217374, 98);
    /** 16x16 */ public static final @NotNull Icon Table = load("modifiers/table.svg", 638951623, 98);
    /** 16x16 */ public static final @NotNull Icon Test = load("modifiers/test.svg", -1796711325, 98);
    /** 16x16 */ public static final @NotNull Icon Watch = load("modifiers/watch.svg", 254111690, 98);
    /** 16x16 */ public static final @NotNull Icon Web = load("modifiers/web.svg", 1807824157, 98);
    /** 16x16 */ public static final @NotNull Icon Zip = load("modifiers/zip.svg", 1450552458, 98);
  }

  public static final class Modules {
    /** 16x16 */ public static final @NotNull Icon AddExcludedRoot = load("expui/actions/addExcludedRoot.svg", 127466476, 66, "modules/addExcludedRoot.svg", -551171712, 66);
    /** 16x16 */ public static final @NotNull Icon Annotation = load("expui/nodes/annotationFolder.svg", -1736489656, 66, "modules/annotation.svg", 394273456, 64);
    /** 16x16 */ public static final @NotNull Icon EditFolder = load("expui/nodes/editFolder.svg", -1715842178, 66, "modules/editFolder.svg", -260654478, 64);
    /** 16x16 */ public static final @NotNull Icon ExcludedGeneratedRoot = load("expui/nodes/excludedGenerated.svg", -1741171970, 66, "modules/excludedGeneratedRoot.svg", -1551632995, 64);
    /** 16x16 */ public static final @NotNull Icon ExcludeRoot = load("expui/nodes/excludeRoot.svg", -1337025191, 66, "modules/excludeRoot.svg", -875115505, 64);
    /** 16x16 */ public static final @NotNull Icon GeneratedFolder = load("expui/nodes/generated.svg", -505251911, 66, "modules/generatedFolder.svg", -874293965, 64);
    /** 16x16 */ public static final @NotNull Icon GeneratedSourceRoot = load("expui/nodes/generatedSource.svg", 768137625, 66, "modules/generatedSourceRoot.svg", -1921810842, 64);
    /** 16x16 */ public static final @NotNull Icon GeneratedTestRoot = load("expui/nodes/generatedTestRoot.svg", 1737300978, 66, "modules/generatedTestRoot.svg", -1234922153, 64);
    /** 16x16 */ public static final @NotNull Icon ResourcesRoot = load("expui/nodes/resourcesRoot.svg", -99603043, 66, "modules/resourcesRoot.svg", -1812051386, 64);
    /** 16x16 */ public static final @NotNull Icon SourceRoot = load("expui/nodes/sourceRoot.svg", 140473031, 66, "modules/sourceRoot.svg", 1687981214, 64);
    /** 16x16 */ public static final @NotNull Icon SourceRootFileLayer = load("expui/nodes/sourceRootFileLayer.svg", 1223317335, 66, "modules/sourceRootFileLayer.svg", 241453801, 64);
    /** 16x16 */ public static final @NotNull Icon Split = load("expui/actions/split.svg", -2090554966, 66, "modules/split.svg", 2103687526, 66);
    /** 16x16 */ public static final @NotNull Icon TestResourcesRoot = load("expui/nodes/testResourcesRoot.svg", 699485097, 66, "modules/testResourcesRoot.svg", 779023858, 64);
    /** 16x16 */ public static final @NotNull Icon TestRoot = load("expui/nodes/testRoot.svg", -1552246201, 66, "modules/testRoot.svg", -1260358372, 64);
    /** 16x16 */ public static final @NotNull Icon UnloadedModule = load("expui/nodes/unloadedModule.svg", 1077503419, 66, "modules/unloadedModule.svg", 1516131730, 64);
    /** 16x16 */ public static final @NotNull Icon UnmarkWebroot = load("expui/nodes/unmarkWebRoot.svg", -1204998092, 66, "modules/unmarkWebroot.svg", -501724615, 64);
  }

  public static final class Nodes {
    /** 16x16 */ public static final @NotNull Icon AbstractClass = load("expui/nodes/classAbstract.svg", 1923218692, 66, "nodes/abstractClass.svg", 1529379927, 64);
    /** 16x16 */ public static final @NotNull Icon AbstractException = load("expui/nodes/abstractException.svg", 1473228068, 66, "nodes/abstractException.svg", 123181811, 64);
    /** 16x16 */ public static final @NotNull Icon AbstractMethod = load("expui/nodes/methodAbstract.svg", -1550749111, 66, "nodes/abstractMethod.svg", -368983524, 65);
    /** 16x16 */ public static final @NotNull Icon Alias = load("expui/nodes/alias.svg", 1470484632, 66, "nodes/alias.svg", -1977759261, 64);
    /** 16x16 */ public static final @NotNull Icon Annotationtype = load("expui/nodes/annotation.svg", -1910019441, 66, "nodes/annotationtype.svg", 155742257, 64);
    /** 16x16 */ public static final @NotNull Icon AnonymousClass = load("expui/nodes/classAnonymous.svg", -1406118097, 66, "nodes/anonymousClass.svg", -1373375692, 64);
    /** 16x16 */ public static final @NotNull Icon Artifact = load("expui/nodes/artifact.svg", -980723726, 66, "nodes/artifact.svg", 1929766435, 64);
    /** 16x16 */ public static final @NotNull Icon Aspect = load("nodes/aspect.svg", 1476698583, 64);
    /** 16x16 */ public static final @NotNull Icon Bookmark = load("expui/bookmarks/bookmark.svg", 111716952, 66, "nodes/bookmark.svg", 2046286300, 66);
    /** 16x16 */ public static final @NotNull Icon BookmarkGroup = load("expui/bookmarks/bookmarksList.svg", -1786256161, 66, "nodes/bookmarkGroup.svg", -1602832368, 64);
    /** 16x16 */ public static final @NotNull Icon C_plocal = load("expui/nodes/accessLocal.svg", -1034596711, 66, "nodes/c_plocal.svg", -633055103, 64);
    /** 16x16 */ public static final @NotNull Icon C_private = load("expui/nodes/accessPrivate.svg", 1833439018, 66, "nodes/c_private.svg", 1641390720, 64);
    /** 16x16 */ public static final @NotNull Icon C_protected = load("expui/nodes/accessProtected.svg", -493043417, 66, "nodes/c_protected.svg", 1689517295, 64);
    /** 16x16 */ public static final @NotNull Icon C_public = load("expui/nodes/accessPublic.svg", 1093710900, 66, "nodes/c_public.svg", -440432317, 64);
    /** 16x16 */ public static final @NotNull Icon Class = load("expui/nodes/class.svg", 897174385, 66, "nodes/class.svg", 1223421377, 64);
    /** 16x16 */ public static final @NotNull Icon ClassInitializer = load("expui/nodes/classInitializer.svg", -1632195361, 66, "nodes/classInitializer.svg", -65487192, 64);
    /** 16x16 */ public static final @NotNull Icon CompiledClassesFolder = load("expui/nodes/compiledClassesFolder.svg", -1627435729, 66, "nodes/compiledClassesFolder.svg", -698597684, 64);
    /** 16x16 */ public static final @NotNull Icon ConfigFolder = load("expui/build/taskGroup.svg", 2031908318, 66, "nodes/configFolder.svg", -1322890185, 64);
    /** 16x16 */ public static final @NotNull Icon Console = load("expui/fileTypes/shell.svg", -1504974999, 66, "nodes/console.svg", 1497553448, 64);
    /** 16x16 */ public static final @NotNull Icon Constant = load("expui/nodes/constant.svg", -1742143046, 66, "nodes/constant.svg", -1342227936, 64);
    /** 16x16 */ public static final @NotNull Icon Constructor = load("expui/nodes/constructor.svg", -162360121, 66, "nodes/constructor.svg", 1815954927, 64);
    /** 16x16 */ public static final @NotNull Icon Controller = load("expui/nodes/controller.svg", -1987593847, 66, "nodes/controller.svg", 1122138685, 64);
    /** 16x16 */ public static final @NotNull Icon CopyOfFolder = load("expui/nodes/copyOfFolder.svg", 528986606, 66, "nodes/copyOfFolder.svg", 992788029, 64);
    /** 16x16 */ public static final @NotNull Icon CustomRegion = load("nodes/customRegion.svg", 254535518, 64);
    /** 16x16 */ public static final @NotNull Icon DataColumn = load("expui/nodes/dataColumn.svg", -1110790107, 66, "nodes/dataColumn.svg", 691664730, 64);
    /** 16x16 */ public static final @NotNull Icon DataSchema = load("expui/nodes/dataSchema.svg", 90877918, 66, "nodes/dataSchema.svg", 2036274303, 64);
    /** 16x16 */ public static final @NotNull Icon DataTables = load("expui/nodes/dataTables.svg", -1920718805, 66, "nodes/DataTables.svg", 1993063626, 64);
    /** 16x16 */ public static final @NotNull Icon Deploy = load("expui/actions/deploy.svg", -1442797042, 66, "nodes/deploy.svg", 1429101484, 64);
    /** 16x16 */ public static final @NotNull Icon Desktop = load("expui/nodes/desktop.svg", -1879263839, 66, "nodes/desktop.svg", 1826699477, 66);
    /** 16x16 */ public static final @NotNull Icon DoneMark = load("nodes/doneMark.svg", -259465383, 66);
    /** 16x16 */ public static final @NotNull Icon Editorconfig = load("expui/fileTypes/editorConfig.svg", 2046523467, 66, "nodes/editorconfig.svg", 1192785032, 64);
    /** 16x16 */ public static final @NotNull Icon EmptyNode = load("nodes/emptyNode.svg", 671336322, 64);
    /** 16x16 */ public static final @NotNull Icon EnterpriseProject = load("expui/nodes/ideaProject.svg", 858954962, 66, "nodes/enterpriseProject.svg", -1455672461, 64);
    /** 16x16 */ public static final @NotNull Icon EntryPoints = load("expui/nodes/entryPoints.svg", -1279116408, 66, "nodes/entryPoints.svg", 2109113074, 64);
    /** 16x16 */ public static final @NotNull Icon Enum = load("expui/nodes/enum.svg", -1736290823, 66, "nodes/enum.svg", 1074876923, 65);
    /** 16x16 */ public static final @NotNull Icon ErrorIntroduction = load("expui/nodes/errorIntroduction.svg", 1066814848, 66, "nodes/errorIntroduction.svg", -1789951081, 65);
    /** 16x16 */ public static final @NotNull Icon ErrorMark = load("nodes/errorMark.svg", -2007730075, 66);
    /** 16x16 */ public static final @NotNull Icon ExceptionClass = load("expui/nodes/exception.svg", 1989999435, 66, "nodes/exceptionClass.svg", 995470706, 64);
    /** 16x16 */ public static final @NotNull Icon ExcludedFromCompile = load("nodes/excludedFromCompile.svg", 1557593468, 64);
    /** 16x16 */ public static final @NotNull Icon ExtractedFolder = load("expui/nodes/extractedFolder.svg", -622445027, 66, "nodes/extractedFolder.svg", -198727752, 64);
    /** 16x16 */ public static final @NotNull Icon Favorite = load("expui/nodes/star.svg", -2119848323, 66, "nodes/favorite.svg", -98407992, 64);
    /** 16x16 */ public static final @NotNull Icon Field = load("expui/nodes/field.svg", 2024455730, 66, "nodes/field.svg", 1506095758, 64);
    /** 16x16 */ public static final @NotNull Icon FieldPK = load("nodes/fieldPK.svg", 583823163, 64);
    /** 16x16 */ public static final @NotNull Icon FilePrivate = load("nodes/filePrivate.svg", 260959244, 64);
    /** 16x16 */ public static final @NotNull Icon FinalMark = load("expui/nodes/finalMark.svg", 290170931, 66, "nodes/finalMark.svg", -993330370, 64);
    /** 16x16 */ public static final @NotNull Icon Folder = load("expui/nodes/folder.svg", -1894701151, 66, "nodes/folder.svg", -298158278, 64);
    /** 16x16 */ public static final @NotNull Icon FolderGithub = load("expui/nodes/folderGithub.svg", 117108111, 66);
    /** 16x16 */ public static final @NotNull Icon FolderOpened = load("expui/nodes/folderOpened.svg", 936168045, 66);
    /** 16x16 */ public static final @NotNull Icon Function = load("expui/nodes/function.svg", 1485886068, 66, "nodes/function.svg", 1027695397, 64);
    /** 16x16 */ public static final @NotNull Icon Gvariable = load("expui/nodes/gvariable.svg", -217778493, 66, "nodes/gvariable.svg", 1184723774, 64);
    /** 16x16 */ public static final @NotNull Icon HomeFolder = load("expui/nodes/homeFolder.svg", -1666825732, 66, "nodes/homeFolder.svg", 898285507, 66);
    /** 16x16 */ public static final @NotNull Icon IdeaModule = load("expui/fileTypes/ideaModule.svg", -1013126994, 66, "nodes/ideaModule.svg", 2092323770, 64);
    /** 16x16 */ public static final @NotNull Icon IdeaProject = load("expui/nodes/ideaProject.svg", 858954962, 66, "nodes/ideaProject.svg", -1164546981, 64);
    /** 16x16 */ public static final @NotNull Icon Include = load("expui/nodes/include.svg", 452381438, 66, "nodes/include.svg", -1043076621, 64);
    /** 16x16 */ public static final @NotNull Icon Interface = load("expui/nodes/interface.svg", 445648430, 66, "nodes/interface.svg", -371611298, 65);
    /** 16x16 */ public static final @NotNull Icon JarDirectory = load("expui/nodes/jarDirectory.svg", 481870825, 66, "nodes/jarDirectory.svg", -692661187, 64);
    /** 16x16 */ public static final @NotNull Icon JavaDocFolder = load("expui/nodes/javaDocFolder.svg", -318970844, 66, "nodes/javaDocFolder.svg", 135532303, 64);
    /** 16x16 */ public static final @NotNull Icon JavaModule = load("expui/nodes/moduleJava.svg", 2128200128, 66, "nodes/javaModule.svg", 2003423238, 64);
    /** 16x16 */ public static final @NotNull Icon JunitTestMark = load("expui/nodes/junitTestMark.svg", 443577354, 66, "nodes/junitTestMark.svg", -1344036663, 64);
    /** 16x16 */ public static final @NotNull Icon KeymapAnt = load("expui/nodes/folder.svg", -1894701151, 66, "nodes/keymapAnt.svg", 1301975081, 64);
    /** 16x16 */ public static final @NotNull Icon KeymapEditor = load("expui/nodes/folder.svg", -1894701151, 66, "nodes/keymapEditor.svg", 1477064864, 64);
    /** 16x16 */ public static final @NotNull Icon KeymapMainMenu = load("expui/nodes/folder.svg", -1894701151, 66, "nodes/keymapMainMenu.svg", 797253808, 64);
    /** 16x16 */ public static final @NotNull Icon KeymapOther = load("expui/nodes/folder.svg", -1894701151, 66, "nodes/keymapOther.svg", 1894798752, 64);
    /** 16x16 */ public static final @NotNull Icon KeymapTools = load("expui/nodes/folder.svg", -1894701151, 66, "nodes/keymapTools.svg", 1353039843, 64);
    /** 16x16 */ public static final @NotNull Icon Lambda = load("expui/nodes/lambda.svg", -1150440797, 66, "nodes/lambda.svg", 1626830622, 64);
    /** 16x16 */ public static final @NotNull Icon Library = load("expui/nodes/library.svg", 954949276, 66);
    /** 16x16 */ public static final @NotNull Icon Locked = load("expui/nodes/locked.svg", 1559525914, 66, "nodes/locked.svg", 1553434086, 64);
    /** 16x16 */ public static final @NotNull Icon LogFolder = load("expui/nodes/logFolder.svg", 232357465, 66, "nodes/logFolder.svg", 1356256727, 66);
    /** 16x16 */ public static final @NotNull Icon McpServer = load("expui/nodes/mcpServer.svg", -688113088, 66);
    /** 16x16 */ public static final @NotNull Icon McpServerWidget = load("expui/nodes/mcpServerWidget.svg", -794320158, 66);
    /** 16x16 */ public static final @NotNull Icon Method = load("expui/nodes/method.svg", 149575205, 66, "nodes/method.svg", 769751382, 65);
    /** 16x16 */ public static final @NotNull Icon MethodReference = load("expui/nodes/methodReference.svg", 19220638, 66, "nodes/methodReference.svg", -1852540687, 65);
    /** 16x16 */ public static final @NotNull Icon Mnemonic = load("expui/bookmarks/mnemonic.svg", 361331410, 66, "nodes/mnemonic.svg", 421519755, 66);
    /** 16x16 */ public static final @NotNull Icon ModelClass = load("expui/nodes/modelClass.svg", -1479020992, 66, "nodes/modelClass.svg", 555452729, 64);
    /** 16x16 */ public static final @NotNull Icon Models = load("expui/nodes/models.svg", 1342999581, 66, "nodes/models.svg", 1624215709, 64);
    /** 16x16 */ public static final @NotNull Icon Module = load("expui/nodes/module.svg", -1769090483, 66, "nodes/Module.svg", -1084587309, 64);
    /** 8x8 */ public static final @NotNull Icon Module8x8 = load("expui/nodes/module8x8.svg", -887506793, 66);
    /** 16x16 */ public static final @NotNull Icon ModuleGroup = load("expui/nodes/moduleGroup.svg", 791893491, 66, "nodes/moduleGroup.svg", 612825130, 64);
    /** 16x16 */ public static final @NotNull Icon MultipleTypeDefinitions = load("expui/nodes/multipleTypeDefinitions.svg", 1024732618, 66, "nodes/multipleTypeDefinitions.svg", 255042021, 64);
    /** 16x16 */ public static final @NotNull Icon NativeLibrariesFolder = load("expui/nodes/nativeLibrariesFolder.svg", -73167308, 66, "nodes/nativeLibrariesFolder.svg", -934491736, 64);
    /** 16x16 */ public static final @NotNull Icon NewParameter = load("expui/nodes/parameter.svg", 1186759011, 66, "nodes/newParameter.svg", 812802746, 64);
    /** 16x16 */ public static final @NotNull Icon NodePlaceholder = load("nodes/nodePlaceholder.svg", 1483179468, 64);
    /** 16x16 */ public static final @NotNull Icon NotFavoriteOnHover = load("expui/nodes/starEmpty.svg", -1796649415, 66, "nodes/notFavoriteOnHover.svg", -694542628, 64);
    /** 16x16 */ public static final @NotNull Icon ObjectTypeAttribute = load("expui/nodes/attribute.svg", 1294870192, 66, "nodes/objectTypeAttribute.svg", -868289358, 64);
    /** 16x16 */ public static final @NotNull Icon Package = load("expui/nodes/package.svg", 950742526, 66, "nodes/package.svg", 1437619971, 64);
    /** 16x16 */ public static final @NotNull Icon PackageLocal = load("expui/nodes/accessLocal.svg", -1034596711, 66, "nodes/packageLocal.svg", -1819537581, 64);
    /** 16x16 */ public static final @NotNull Icon Padlock = load("expui/diff/disableEditing.svg", 1225117675, 66, "nodes/padlock.svg", -179511723, 64);
    /** 16x16 */ public static final @NotNull Icon Parameter = load("expui/nodes/parameter.svg", 1186759011, 66, "nodes/parameter.svg", -2136427129, 64);
    /** 16x16 */ public static final @NotNull Icon Plugin = load("expui/nodes/plugin.svg", -555712881, 66, "nodes/plugin.svg", 1733633283, 64);
    /** 16x16 */ public static final @NotNull Icon PluginJB = load("expui/nodes/pluginJB.svg", -763261027, 66, "nodes/pluginJB.svg", -1193894334, 64);
    /** 16x16 */ public static final @NotNull Icon Pluginnotinstalled = load("expui/nodes/plugin.svg", -555712881, 66, "nodes/pluginnotinstalled.svg", -75865196, 64);
    /** 16x16 */ public static final @NotNull Icon Pluginobsolete = load("expui/nodes/plugin.svg", -555712881, 66, "nodes/pluginobsolete.svg", -1473078649, 64);
    /** 16x16 */ public static final @NotNull Icon PluginRestart = load("expui/nodes/plugin.svg", -555712881, 66, "nodes/pluginRestart.svg", -60848417, 64);
    /** 16x16 */ public static final @NotNull Icon PpInvalid = load("expui/nodes/ppInvalid.svg", -1971382173, 66, "nodes/ppInvalid.svg", -908667763, 64);
    /** 16x16 */ public static final @NotNull Icon PpJar = load("expui/fileTypes/archive.svg", 501192247, 66, "nodes/ppJar.svg", 571724618, 64);
    /** 16x16 */ public static final @NotNull Icon PpJdk = load("expui/nodes/jdk.svg", -1177299579, 66, "nodes/ppJdk.svg", 436331905, 64);
    /** 16x16 */ public static final @NotNull Icon PpLib = load("expui/nodes/library.svg", 954949276, 66, "nodes/ppLib.svg", 1687530585, 64);
    /** 16x16 */ public static final @NotNull Icon PpLibFolder = load("expui/nodes/libraryFolder.svg", 1002617791, 66, "nodes/ppLibFolder.svg", 1117226175, 64);
    /** 16x16 */ public static final @NotNull Icon PpWeb = load("expui/nodes/ppWeb.svg", 470868208, 66, "nodes/ppWeb.svg", -1732456971, 64);
    /** 16x16 */ public static final @NotNull Icon Private = load("expui/nodes/accessPrivate.svg", 1833439018, 66, "nodes/private.svg", -1342521175, 64);
    /** 16x16 */ public static final @NotNull Icon ProcessMark = load("expui/nodes/processMark.svg", 446056536, 66, "nodes/processMark.svg", -1538708812, 66);
    /** 16x16 */ public static final @NotNull Icon Project = load("expui/runConfigurations/application.svg", 78355938, 66, "nodes/project.svg", -1691051087, 64);
    /** 16x16 */ public static final @NotNull Icon Property = load("expui/nodes/property.svg", -1833703694, 66, "nodes/property.svg", 2074391394, 64);
    /** 16x16 */ public static final @NotNull Icon PropertyRead = load("expui/nodes/property.svg", -1833703694, 66, "nodes/propertyRead.svg", -1755987461, 64);
    /** 16x16 */ public static final @NotNull Icon PropertyReadStatic = load("expui/nodes/property.svg", -1833703694, 66, "nodes/propertyReadStatic.svg", 505197717, 64);
    /** 16x16 */ public static final @NotNull Icon PropertyReadWrite = load("expui/nodes/property.svg", -1833703694, 66, "nodes/propertyReadWrite.svg", -1794806549, 64);
    /** 16x16 */ public static final @NotNull Icon PropertyReadWriteStatic = load("expui/nodes/property.svg", -1833703694, 66, "nodes/propertyReadWriteStatic.svg", 1819982940, 64);
    /** 16x16 */ public static final @NotNull Icon PropertyWrite = load("expui/nodes/property.svg", -1833703694, 66, "nodes/propertyWrite.svg", 1460565487, 64);
    /** 16x16 */ public static final @NotNull Icon PropertyWriteStatic = load("expui/nodes/property.svg", -1833703694, 66, "nodes/propertyWriteStatic.svg", 2120003686, 64);
    /** 16x16 */ public static final @NotNull Icon Protected = load("expui/nodes/accessProtected.svg", -493043417, 66, "nodes/protected.svg", 2076038344, 64);
    /** 16x16 */ public static final @NotNull Icon Public = load("expui/nodes/accessPublic.svg", 1093710900, 66, "nodes/public.svg", 1720533817, 64);
    /** 16x16 */ public static final @NotNull Icon ReadAccess = load("expui/actions/showReadAccess.svg", -659006968, 66, "nodes/read-access.svg", 1692583040, 64);
    /** 16x16 */ public static final @NotNull Icon Record = load("expui/nodes/record.svg", -1128300247, 66, "nodes/record.svg", -1827827309, 64);
    /** 16x16 */ public static final @NotNull Icon Related = load("expui/nodes/related.svg", -916542822, 66, "nodes/related.svg", 1655583391, 64);
    /** 16x16 */ public static final @NotNull Icon ResourceBundle = load("expui/nodes/resourceBundle.svg", 153861806, 66, "nodes/resourceBundle.svg", -157836139, 64);
    /** 16x16 */ public static final @NotNull Icon RunnableMark = load("expui/nodes/runnableMark.svg", -1345269063, 66, "nodes/runnableMark.svg", 8747712, 64);
    /** 16x16 */ public static final @NotNull Icon RwAccess = load("nodes/rw-access.svg", -2056540925, 64);
    /** 16x16 */ public static final @NotNull Icon SecurityRole = load("expui/nodes/securityRole.svg", -54652698, 66, "nodes/securityRole.svg", -963350414, 64);
    /** 16x16 */ public static final @NotNull Icon Services = load("expui/nodes/services.svg", -103462423, 66, "nodes/services.svg", -74459343, 64);
    /** 16x16 */ public static final @NotNull Icon Servlet = load("expui/nodes/servlet.svg", -1080030827, 66, "nodes/servlet.svg", -1451210760, 64);
    /** 16x16 */ public static final @NotNull Icon Shared = load("expui/nodes/shared.svg", 1387582651, 66, "nodes/shared.svg", -700350789, 64);
    /** 16x16 */ public static final @NotNull Icon SortBySeverity = load("expui/nodes/sortBySeverity.svg", 104778569, 66, "nodes/sortBySeverity.svg", -1406088260, 66);
    /** 16x16 */ public static final @NotNull Icon Ssh = load("expui/nodes/ssh.svg", 1515004695, 66, "nodes/ssh.svg", 1941773502, 64);
    /** 16x16 */ public static final @NotNull Icon Static = load("expui/nodes/static.svg", 971730591, 66, "nodes/static.svg", 2117384057, 64);
    /** 16x16 */ public static final @NotNull Icon StaticMark = load("expui/nodes/staticMark.svg", 2101836011, 66, "nodes/staticMark.svg", -1188889986, 64);
    /** 16x16 */ public static final @NotNull Icon Symlink = load("expui/nodes/symlink.svg", 705716960, 66, "nodes/symlink.svg", 806877714, 64);
    /** 16x16 */ public static final @NotNull Icon TabAlert = load("expui/nodes/tabAlert.svg", -2125332156, 66, "nodes/tabAlert.svg", 1341232361, 64);
    /** 16x16 */ public static final @NotNull Icon TabPin = load("nodes/tabPin.svg", 524417993, 64);
    /** 16x16 */ public static final @NotNull Icon Tag = load("expui/nodes/tag.svg", -1683180916, 66, "nodes/tag.svg", -650679793, 64);
    /** 16x16 */ public static final @NotNull Icon Target = load("nodes/target.svg", 1367051030, 64);
    /** 16x16 */ public static final @NotNull Icon Template = load("expui/nodes/template.svg", 465461991, 66, "nodes/template.svg", 734446626, 64);
    /** 16x16 */ public static final @NotNull Icon TemplateRoot = load("expui/nodes/templateRoot.svg", -1626577342, 66, "nodes/templateRoot.svg", 6261950, 64);
    /** 16x16 */ public static final @NotNull Icon Test = load("expui/nodes/test.svg", 1551321580, 66, "nodes/test.svg", 744303023, 64);
    /** 16x16 */ public static final @NotNull Icon TestGroup = load("expui/nodes/testGroup.svg", 736538508, 66, "nodes/testGroup.svg", -1600035187, 64);
    /** 16x16 */ public static final @NotNull Icon TestIgnored = load("expui/nodes/testIgnored.svg", -1593019685, 66, "nodes/testIgnored.svg", 723241848, 64);
    /** 16x16 */ public static final @NotNull Icon TestSourceFolder = load("expui/nodes/testSourceFolder.svg", -120791502, 66, "nodes/testSourceFolder.svg", -12513982, 64);
    /** 16x16 */ public static final @NotNull Icon TextArea = load("expui/nodes/textArea.svg", 1912524370, 66, "nodes/textArea.svg", -342431394, 64);
    /** 16x16 */ public static final @NotNull Icon Toolbox = load("nodes/toolbox.svg", -388073839, 64);
    /** 16x16 */ public static final @NotNull Icon Type = load("expui/nodes/type.svg", -33440273, 66, "nodes/type.svg", 1771437316, 64);
    /** 16x16 */ public static final @NotNull Icon Undeploy = load("expui/actions/undeploy.svg", 1498300099, 66, "nodes/undeploy.svg", -1692132469, 64);
    /** 16x16 */ public static final @NotNull Icon Unknown = load("expui/nodes/unknown.svg", 548356442, 66, "nodes/unknown.svg", 1061055855, 64);
    /** 16x16 */ public static final @NotNull Icon UnknownJdk = load("expui/nodes/ppInvalid.svg", -1971382173, 66, "nodes/unknownJdk.svg", 1986945606, 64);
    /** 16x16 */ public static final @NotNull Icon UnloadedProject = load("expui/nodes/unloadedProject.svg", 793315583, 66);
    /** 16x16 */ public static final @NotNull Icon UpFolder = load("expui/nodes/upFolder.svg", -1882147307, 66, "nodes/upFolder.svg", -98764899, 64);
    /** 16x16 */ public static final @NotNull Icon UpLevel = load("expui/nodes/upLevel.svg", 2112664910, 66, "nodes/upLevel.svg", -1993017141, 64);
    /** 16x16 */ public static final @NotNull Icon Variable = load("expui/nodes/variable.svg", -1087516698, 66, "nodes/variable.svg", 1782176763, 64);
    /** 16x16 */ public static final @NotNull Icon WarningIntroduction = load("expui/nodes/warningIntroduction.svg", 2093509580, 66, "nodes/warningIntroduction.svg", 1012205954, 65);
    /** 16x16 */ public static final @NotNull Icon WarningMark = load("nodes/warningMark.svg", 1474957887, 66);
    /** 16x16 */ public static final @NotNull Icon WebFolder = load("expui/nodes/webFolder.svg", 1933155443, 66, "nodes/webFolder.svg", 701791527, 64);
    /** 16x16 */ public static final @NotNull Icon Word = load("expui/nodes/word.svg", 1431232239, 66, "nodes/word.svg", -820267638, 64);
    /** 16x16 */ public static final @NotNull Icon Workspace = load("expui/nodes/workspace.svg", -251479768, 66);
    /** 16x16 */ public static final @NotNull Icon WriteAccess = load("expui/actions/showWriteAccess.svg", 48135364, 66, "nodes/write-access.svg", 735088822, 64);
  }

  public static final class ObjectBrowser {
    /** 16x16 */ public static final @NotNull Icon AbbreviatePackageNames = load("expui/objectBrowser/abbreviatePackageNames.svg", -727713063, 66, "objectBrowser/abbreviatePackageNames.svg", -2101913433, 66);
    /** 16x16 */ public static final @NotNull Icon CompactEmptyPackages = load("expui/objectBrowser/compactEmptyPackages.svg", -819710475, 66, "objectBrowser/compactEmptyPackages.svg", 1381890836, 66);
    /** 16x16 */ public static final @NotNull Icon FlattenModules = load("expui/objectBrowser/flattenModules.svg", 207312142, 66, "objectBrowser/flattenModules.svg", 995079473, 66);
    /** 16x16 */ public static final @NotNull Icon FlattenPackages = load("expui/objectBrowser/flattenPackages.svg", 1726439431, 66, "objectBrowser/flattenPackages.svg", 1534482841, 66);
    /** 16x16 */ public static final @NotNull Icon ShowLibraryContents = load("expui/objectBrowser/showLibraryContents.svg", 302078377, 66, "objectBrowser/showLibraryContents.svg", -194817890, 66);
    /** 16x16 */ public static final @NotNull Icon ShowMembers = load("expui/objectBrowser/showMembers.svg", -1183235564, 66, "objectBrowser/showMembers.svg", 1639707486, 64);
    /** 16x16 */ public static final @NotNull Icon SortByType = load("expui/objectBrowser/sortByType.svg", 1288233260, 66, "objectBrowser/sortByType.svg", 46592963, 66);
    /** 16x16 */ public static final @NotNull Icon Sorted = load("expui/objectBrowser/sortAlphabetically.svg", 171652336, 66, "objectBrowser/sorted.svg", -103346577, 66);
    /** 16x16 */ public static final @NotNull Icon SortedByUsage = load("expui/objectBrowser/sortByUsage.svg", 1799257890, 66, "objectBrowser/sortedByUsage.svg", 918667062, 66);
    /** 16x16 */ public static final @NotNull Icon VisibilitySort = load("expui/objectBrowser/sortByVisibility.svg", 132092672, 66, "objectBrowser/visibilitySort.svg", -240414377, 66);
  }

  public static final class Plugins {
    /** 16x16 */ public static final @NotNull Icon Disabled = load("plugins/disabled.svg", 819830524, 64);
    /** 12x12 */ public static final @NotNull Icon Downloads = load("plugins/downloads.svg", -1752016306, 66);
    /** 15x15 */ public static final @NotNull Icon ModifierInvalid = load("plugins/modifierInvalid.svg", 2038910854, 66);
    /** 40x40 */ public static final @NotNull Icon PluginLogo = load("expui/nodes/pluginLogo.svg", 1992685123, 66, "plugins/pluginLogo.svg", 899855946, 64);
    /** 40x40 */ public static final @NotNull Icon PluginLogoDisabled = load("expui/nodes/pluginLogoDisabled.svg", 2058571004, 66, "plugins/pluginLogoDisabled.svg", 1569910218, 64);
    /** 12x12 */ public static final @NotNull Icon Rating = load("plugins/rating.svg", 1714785539, 66);
    /** 12x12 */ public static final @NotNull Icon Refresh = load("plugins/refresh.svg", -649384412, 66);
    /** 12x12 */ public static final @NotNull Icon Updated = load("plugins/updated.svg", -191512259, 66);
  }

  public static final class Process {
    public static final class Big {
      /** 32x32 */ public static final @NotNull Icon Step_1 = load("process/big/step_1.svg", 1950965259, 64);
      /** 32x32 */ public static final @NotNull Icon Step_2 = load("process/big/step_2.svg", 686467090, 64);
      /** 32x32 */ public static final @NotNull Icon Step_3 = load("process/big/step_3.svg", -59514177, 64);
      /** 32x32 */ public static final @NotNull Icon Step_4 = load("process/big/step_4.svg", 2074387692, 64);
      /** 32x32 */ public static final @NotNull Icon Step_5 = load("process/big/step_5.svg", -1914367921, 64);
      /** 32x32 */ public static final @NotNull Icon Step_6 = load("process/big/step_6.svg", 1195148056, 64);
      /** 32x32 */ public static final @NotNull Icon Step_7 = load("process/big/step_7.svg", -1874870684, 64);
      /** 32x32 */ public static final @NotNull Icon Step_8 = load("process/big/step_8.svg", 1634972671, 64);
      /** 32x32 */ public static final @NotNull Icon Step_passive = load("process/big/step_passive.svg", 1533666781, 64);
    }

    public static final class FS {
      /** 16x16 */ public static final @NotNull Icon Step_1 = load("process/fs/step_1.png", 0, 7);
      /** 16x16 */ public static final @NotNull Icon Step_10 = load("process/fs/step_10.png", 0, 7);
      /** 16x16 */ public static final @NotNull Icon Step_11 = load("process/fs/step_11.png", 0, 7);
      /** 16x16 */ public static final @NotNull Icon Step_12 = load("process/fs/step_12.png", 0, 7);
      /** 16x16 */ public static final @NotNull Icon Step_13 = load("process/fs/step_13.png", 0, 7);
      /** 16x16 */ public static final @NotNull Icon Step_14 = load("process/fs/step_14.png", 0, 7);
      /** 16x16 */ public static final @NotNull Icon Step_15 = load("process/fs/step_15.png", 0, 7);
      /** 16x16 */ public static final @NotNull Icon Step_16 = load("process/fs/step_16.png", 0, 7);
      /** 16x16 */ public static final @NotNull Icon Step_17 = load("process/fs/step_17.png", 0, 7);
      /** 16x16 */ public static final @NotNull Icon Step_18 = load("process/fs/step_18.png", 0, 7);
      /** 16x16 */ public static final @NotNull Icon Step_2 = load("process/fs/step_2.png", 0, 7);
      /** 16x16 */ public static final @NotNull Icon Step_3 = load("process/fs/step_3.png", 0, 7);
      /** 16x16 */ public static final @NotNull Icon Step_4 = load("process/fs/step_4.png", 0, 7);
      /** 16x16 */ public static final @NotNull Icon Step_5 = load("process/fs/step_5.png", 0, 7);
      /** 16x16 */ public static final @NotNull Icon Step_6 = load("process/fs/step_6.png", 0, 7);
      /** 16x16 */ public static final @NotNull Icon Step_7 = load("process/fs/step_7.png", 0, 7);
      /** 16x16 */ public static final @NotNull Icon Step_8 = load("process/fs/step_8.png", 0, 7);
      /** 16x16 */ public static final @NotNull Icon Step_9 = load("process/fs/step_9.png", 0, 7);
      /** 16x16 */ public static final @NotNull Icon Step_mask = load("process/fs/step_mask.png", 0, 1);
      /** 16x16 */ public static final @NotNull Icon Step_passive = load("process/fs/step_passive.png", 0, 7);
    }

    /** 14x14 */ public static final @NotNull Icon ProgressPause = load("expui/progress/pause.svg", 1905470768, 66, "process/progressPause.svg", 393051057, 64);
    /** 14x14 */ public static final @NotNull Icon ProgressPauseHover = load("expui/progress/pauseHovered.svg", -856338469, 66, "process/progressPauseHover.svg", 1673158723, 64);
    /** 12x12 */ public static final @NotNull Icon ProgressPauseSmall = load("expui/progress/pause.svg", 1905470768, 66, "process/progressPauseSmall.svg", -25151793, 64);
    /** 12x12 */ public static final @NotNull Icon ProgressPauseSmallHover = load("expui/progress/pauseHovered.svg", -856338469, 66, "process/progressPauseSmallHover.svg", -572608376, 64);
    /** 14x14 */ public static final @NotNull Icon ProgressResume = load("expui/progress/resume.svg", -1844057366, 66, "process/progressResume.svg", -1530155965, 64);
    /** 14x14 */ public static final @NotNull Icon ProgressResumeHover = load("expui/progress/resumeHovered.svg", 246756168, 66, "process/progressResumeHover.svg", -494663563, 64);
    /** 12x12 */ public static final @NotNull Icon ProgressResumeSmall = load("expui/progress/resume.svg", -1844057366, 66, "process/progressResumeSmall.svg", 2056201369, 64);
    /** 12x12 */ public static final @NotNull Icon ProgressResumeSmallHover = load("expui/progress/resumeHovered.svg", 246756168, 66, "process/progressResumeSmallHover.svg", 2010567265, 64);
    /** 16x16 */ public static final @NotNull Icon Step_1 = load("process/step_1.svg", 801053044, 64);
    /** 16x16 */ public static final @NotNull Icon Step_2 = load("process/step_2.svg", 1356365142, 64);
    /** 16x16 */ public static final @NotNull Icon Step_3 = load("process/step_3.svg", -86893478, 64);
    /** 16x16 */ public static final @NotNull Icon Step_4 = load("process/step_4.svg", -715393837, 64);
    /** 16x16 */ public static final @NotNull Icon Step_5 = load("process/step_5.svg", 1297771707, 64);
    /** 16x16 */ public static final @NotNull Icon Step_6 = load("process/step_6.svg", -371106068, 64);
    /** 16x16 */ public static final @NotNull Icon Step_7 = load("process/step_7.svg", -887860406, 64);
    /** 16x16 */ public static final @NotNull Icon Step_8 = load("process/step_8.svg", -1324285093, 64);
    /** 16x16 */ public static final @NotNull Icon Step_mask = load("process/step_mask.svg", 541198891, 64);
    /** 16x16 */ public static final @NotNull Icon Step_passive = load("process/step_passive.svg", 850739805, 64);
    /** 14x14 */ public static final @NotNull Icon Stop = load("expui/progress/stop.svg", -85032348, 66, "process/stop.svg", 252291276, 64);
    /** 14x14 */ public static final @NotNull Icon StopHovered = load("expui/progress/stopHovered.svg", 416162253, 66, "process/stopHovered.svg", 1512682765, 64);
    /** 12x12 */ public static final @NotNull Icon StopSmall = load("expui/progress/stop.svg", -85032348, 66, "process/stopSmall.svg", -917305084, 64);
    /** 12x12 */ public static final @NotNull Icon StopSmallHovered = load("expui/progress/stopHovered.svg", 416162253, 66, "process/stopSmallHovered.svg", 1491267815, 64);
  }

  public static final class Profiler {
    /** 9x9 */ public static final @NotNull Icon CollapseNode = load("expui/profiler/collapseNode.svg", 819100328, 66, "profiler/collapseNode.svg", -1951001089, 66);
    /** 9x9 */ public static final @NotNull Icon ExpandNode = load("expui/profiler/expandNode.svg", 106255424, 66, "profiler/expandNode.svg", -934605771, 66);
    /** 12x12 */ public static final @NotNull Icon Rec = load("expui/profiler/rec.svg", -1988292373, 66, "profiler/rec.svg", 204716318, 66);
  }

  public static final class Providers {
    /** 16x16 */ public static final @NotNull Icon ActiveMQ = load("providers/activeMQ.svg", -1202590345, 64);
    /** 16x16 */ public static final @NotNull Icon AmazonWebServices = load("providers/amazonWebServices.svg", -1722782738, 66);
    /** 16x16 */ public static final @NotNull Icon Apache = load("providers/apache.svg", 1920166272, 66);
    /** 16x16 */ public static final @NotNull Icon ApacheDerby = load("providers/apacheDerby.svg", -1039281205, 66);
    /** 16x16 */ public static final @NotNull Icon ApacheIgnite = load("providers/apacheIgnite.svg", 550257054, 66);
    /** 16x16 */ public static final @NotNull Icon ApachePhoenix = load("providers/apachePhoenix.svg", 426659470, 64);
    /** 16x16 */ public static final @NotNull Icon Athena = load("providers/athena.svg", 1959048894, 64);
    /** 16x16 */ public static final @NotNull Icon Azure = load("providers/azure.svg", 2141980648, 64);
    /** 16x16 */ public static final @NotNull Icon BigQuery = load("providers/bigQuery.svg", 1138709532, 64);
    /** 16x16 */ public static final @NotNull Icon Cassandra = load("providers/cassandra.svg", -819208447, 66);
    /** 16x16 */ public static final @NotNull Icon ClickHouse = load("providers/clickHouse.svg", -519696265, 64);
    /** 16x16 */ public static final @NotNull Icon CockroachDB = load("providers/cockroachDB.svg", -430761369, 64);
    /** 16x16 */ public static final @NotNull Icon Couchbase = load("providers/couchbase.svg", 125110449, 64);
    /** 16x16 */ public static final @NotNull Icon Databricks = load("providers/databricks.svg", 1206450250, 66);
    /** 16x16 */ public static final @NotNull Icon DB2 = load("providers/DB2.svg", -700958296, 66);
    /** 16x16 */ public static final @NotNull Icon Denodo = load("providers/denodo.svg", -1481188209, 66);
    /** 16x16 */ public static final @NotNull Icon DocumentDB = load("providers/documentDB.svg", -1286984491, 66);
    /** 16x16 */ public static final @NotNull Icon DuckDB = load("providers/duckDB.svg", -590062592, 66);
    /** 16x16 */ public static final @NotNull Icon DynamoDB = load("providers/dynamoDB.svg", 820880886, 64);
    /** 16x16 */ public static final @NotNull Icon Eclipse = load("expui/fileTypes/eclipse.svg", -909981555, 64, "providers/eclipse.svg", -614086709, 66);
    /** 16x16 */ public static final @NotNull Icon Elasticsearch = load("providers/elasticsearch.svg", -407419806, 64);
    /** 16x16 */ public static final @NotNull Icon Exasol = load("providers/exasol.svg", 1285797270, 66);
    /** 16x16 */ public static final @NotNull Icon Firebird = load("providers/firebird.svg", 1881709539, 64);
    /** 16x16 */ public static final @NotNull Icon GaussDB = load("providers/gaussDB.svg", -650009525, 66);
    /** 16x16 */ public static final @NotNull Icon GeminiDb = load("providers/geminiDb.svg", 1146970231, 66);
    /** 16x16 */ public static final @NotNull Icon GoogleCloud = load("providers/googleCloud.svg", -1785343781, 64);
    /** 16x16 */ public static final @NotNull Icon GoogleCloudSpanner = load("providers/googleCloudSpanner.svg", 2080603813, 64);
    /** 16x16 */ public static final @NotNull Icon Greenplum = load("providers/greenplum.svg", -2098154949, 64);
    /** 16x16 */ public static final @NotNull Icon H2 = load("providers/h2.svg", 1284289147, 66);
    /** 16x16 */ public static final @NotNull Icon HANA = load("providers/HANA.svg", 132046000, 64);
    /** 16x16 */ public static final @NotNull Icon Hive = load("providers/hive.svg", 24592390, 66);
    /** 16x16 */ public static final @NotNull Icon Hsqldb = load("providers/hsqldb.svg", -1331653091, 64);
    /** 16x16 */ public static final @NotNull Icon Ibm = load("providers/ibm.svg", 84455348, 66);
    /** 16x16 */ public static final @NotNull Icon Impala = load("providers/impala.svg", -1453615062, 66);
    /** 16x16 */ public static final @NotNull Icon InfluxDB = load("providers/influxDB.svg", -51988850, 66);
    /** 16x16 */ public static final @NotNull Icon Informix = load("providers/informix.svg", -751153930, 64);
    /** 16x16 */ public static final @NotNull Icon IntersystemCache = load("providers/intersystemCache.svg", 836219844, 66);
    /** 16x16 */ public static final @NotNull Icon Kafka = load("providers/kafka.svg", 185527233, 66);
    /** 16x16 */ public static final @NotNull Icon Liquibase = load("providers/liquibase.svg", -1061466874, 64);
    /** 16x16 */ public static final @NotNull Icon Mariadb = load("providers/mariadb.svg", -66597132, 66);
    /** 16x16 */ public static final @NotNull Icon Microsoft = load("providers/microsoft.svg", 1693855115, 64);
    /** 16x16 */ public static final @NotNull Icon MimerSQL = load("providers/mimerSQL.svg", -1251881855, 64);
    /** 16x16 */ public static final @NotNull Icon MongoDB = load("providers/mongoDB.svg", -1469680525, 64);
    /** 16x16 */ public static final @NotNull Icon Mysql = load("providers/mysql.svg", -717100114, 66);
    /** 16x16 */ public static final @NotNull Icon Netezza = load("providers/netezza.svg", 1267154425, 66);
    /** 16x16 */ public static final @NotNull Icon Openedge = load("providers/openedge.svg", 101561569, 64);
    /** 16x16 */ public static final @NotNull Icon Oracle = load("providers/oracle.svg", -2123432217, 64);
    /** 16x16 */ public static final @NotNull Icon Postgresql = load("providers/postgresql.svg", 2080604372, 66);
    /** 16x16 */ public static final @NotNull Icon Presto = load("providers/presto.svg", -452330035, 66);
    /** 16x16 */ public static final @NotNull Icon RabbitMQ = load("providers/rabbitMQ.svg", -1667525054, 64);
    /** 16x16 */ public static final @NotNull Icon Redis = load("providers/redis.svg", 1275648116, 66);
    /** 16x16 */ public static final @NotNull Icon Redshift = load("providers/redshift.svg", -1692420973, 64);
    /** 16x16 */ public static final @NotNull Icon Singlestore = load("providers/singlestore.svg", -981783807, 64);
    /** 16x16 */ public static final @NotNull Icon Snowflake = load("providers/snowflake.svg", -900289909, 64);
    /** 16x16 */ public static final @NotNull Icon Spark = load("providers/spark.svg", 505740135, 64);
    /** 16x16 */ public static final @NotNull Icon Sqlite = load("providers/sqlite.svg", -469619323, 66);
    /** 16x16 */ public static final @NotNull Icon SqlServer = load("providers/sqlServer.svg", 487839144, 66);
    /** 16x16 */ public static final @NotNull Icon Sun = load("providers/sun.svg", -210021560, 66);
    /** 16x16 */ public static final @NotNull Icon Sybase = load("providers/sybase.svg", 174932757, 64);
    /** 16x16 */ public static final @NotNull Icon Tair = load("providers/tair.svg", 1322700262, 66);
    /** 16x16 */ public static final @NotNull Icon Tarantool = load("providers/tarantool.svg", 1122877793, 64);
    /** 16x16 */ public static final @NotNull Icon TaurusDB = load("providers/taurusDB.svg", -445140387, 66);
    /** 16x16 */ public static final @NotNull Icon TensorFlow = load("providers/tensorFlow.svg", 1673568687, 66);
    /** 16x16 */ public static final @NotNull Icon Teradata = load("providers/teradata.svg", 2088926461, 64);
    /** 16x16 */ public static final @NotNull Icon Tibero = load("providers/tibero.svg", 1044999302, 66);
    /** 16x16 */ public static final @NotNull Icon Tidb = load("providers/tidb.svg", 32027773, 64);
    /** 16x16 */ public static final @NotNull Icon Trino = load("providers/trino.svg", 1032883598, 66);
    /** 16x16 */ public static final @NotNull Icon Turso = load("providers/turso.svg", -988781978, 66);
    /** 16x16 */ public static final @NotNull Icon Vertica = load("providers/vertica.svg", 237190308, 66);
    /** 16x16 */ public static final @NotNull Icon Yugabyte = load("providers/yugabyte.svg", -644567085, 66);
  }

  public static final class RemoteServers {
    /** 16x16 */ public static final @NotNull Icon ResumeScaled = load("expui/remoteServers/resumeScaled.svg", 2134617173, 66);
    /** 16x16 */ public static final @NotNull Icon SuspendScaled = load("expui/remoteServers/suspendScaled.svg", 1605620848, 66);
  }

  public static final class Run {
    /** 16x16 */ public static final @NotNull Icon Restart = load("expui/run/restart.svg", -275136128, 66);
    /** 16x16 */ public static final @NotNull Icon ShowIgnored = load("expui/run/showIgnored.svg", 766664095, 66);
    /** 16x16 */ public static final @NotNull Icon Stop = load("expui/run/stop.svg", 1749021823, 74);

    public static final class Widget {
      /** 16x16 */ public static final @NotNull Icon Build = load("expui/run/widget/build.svg", 744666306, 66);
      /** 16x16 */ public static final @NotNull Icon Restart = load("expui/run/widget/restart.svg", -509572269, 66);
    }
  }

  public static final class RunConfigurations {
    /** 16x16 */ public static final @NotNull Icon Applet = load("expui/runConfigurations/application.svg", 78355938, 66, "runConfigurations/applet.svg", 874112802, 64);
    /** 16x16 */ public static final @NotNull Icon Application = load("expui/runConfigurations/application.svg", 78355938, 66, "runConfigurations/application.svg", -259432056, 64);
    /** 16x16 */ public static final @NotNull Icon Compound = load("expui/runConfigurations/compound.svg", 865718018, 66, "runConfigurations/compound.svg", 1897924291, 64);
    /** 16x16 */ public static final @NotNull Icon HidePassed = load("runConfigurations/hidePassed.svg", -705568960, 66);
    /** 16x16 */ public static final @NotNull Icon IgnoredTest = load("expui/runConfigurations/ignoredTest.svg", -2035507634, 66, "runConfigurations/ignoredTest.svg", -668295495, 66);
    /** 16x16 */ public static final @NotNull Icon InvalidConfigurationLayer = load("expui/runConfigurations/invalidConfigurationLayer.svg", 388730648, 66, "runConfigurations/invalidConfigurationLayer.svg", -1278168787, 64);
    /** 16x16 */ public static final @NotNull Icon Junit = load("expui/runConfigurations/junit.svg", 1991312793, 66, "runConfigurations/junit.svg", 1196565689, 64);
    /** 16x16 */ public static final @NotNull Icon MultiLaunch = load("expui/runConfigurations/multiLaunch.svg", -1391441897, 66, "runConfigurations/multiLaunch.svg", 295730941, 64);
    /** 16x16 */ public static final @NotNull Icon Remote = load("expui/runConfigurations/applicationRemote.svg", -1635441753, 66, "runConfigurations/remote.svg", -1946031837, 66);
    /** 16x16 */ public static final @NotNull Icon RemoteDebug = load("expui/runConfigurations/remoteDebug.svg", 732875060, 66, "runConfigurations/remoteDebug.svg", 1740316749, 66);
    /** 16x16 */ public static final @NotNull Icon RerunFailedTests = load("expui/run/restartFailedTests.svg", -1908166063, 66, "runConfigurations/rerunFailedTests.svg", 1872352548, 66);
    /** 16x16 */ public static final @NotNull Icon Scroll_down = load("expui/general/scrollDown.svg", -884040526, 66, "runConfigurations/scroll_down.svg", 213387752, 66);
    /** 16x16 */ public static final @NotNull Icon Scroll_up = load("expui/general/scrollUp.svg", -1930702766, 66, "runConfigurations/scroll_up.svg", 111249550, 66);
    /** 16x16 */ public static final @NotNull Icon ShowIgnored = load("expui/run/showIgnored.svg", 766664095, 66, "runConfigurations/showIgnored.svg", 1286017757, 66);
    /** 16x16 */ public static final @NotNull Icon ShowPassed = load("expui/run/showPassed.svg", 1620819193, 66, "runConfigurations/showPassed.svg", 1372966511, 66);
    /** 16x16 */ public static final @NotNull Icon SortbyDuration = load("expui/runConfigurations/sortByDuration.svg", 1598664663, 66, "runConfigurations/sortbyDuration.svg", 531119958, 66);
    /** 16x16 */ public static final @NotNull Icon TestCustom = load("expui/run/testCustom.svg", -1282705019, 66, "runConfigurations/testCustom.svg", 347487674, 64);
    /** 16x16 */ public static final @NotNull Icon TestError = load("expui/run/testError.svg", 1371661315, 66, "runConfigurations/testError.svg", -562983033, 64);
    /** 16x16 */ public static final @NotNull Icon TestFailed = load("expui/run/testFailed.svg", -343958905, 66, "runConfigurations/testFailed.svg", -1391614819, 64);
    /** 16x16 */ public static final @NotNull Icon TestIgnored = load("expui/run/testIgnored.svg", 1363493756, 66, "runConfigurations/testIgnored.svg", -1607647077, 64);
    /** 16x16 */ public static final @NotNull Icon TestMark = load("expui/runConfigurations/junitTestMark.svg", 443577354, 66, "runConfigurations/testMark.svg", 434758191, 64);
    /** 16x16 */ public static final @NotNull Icon TestNotRan = load("expui/run/testNotRunYet.svg", 328670944, 66, "runConfigurations/testNotRan.svg", 964136050, 64);
    /** 16x16 */ public static final @NotNull Icon TestPassed = load("expui/run/testPassed.svg", -1947435834, 66, "runConfigurations/testPassed.svg", -2108716583, 64);
    /** 16x16 */ public static final @NotNull Icon TestPassedIgnored = load("expui/run/testPassedIgnored.svg", -291968708, 66, "runConfigurations/testPassedIgnored.svg", -1755561418, 64);
    /** 16x16 */ public static final @NotNull Icon TestPaused = load("expui/run/testPaused.svg", 820702611, 66, "runConfigurations/testPaused.svg", -961367707, 64);
    /** 16x16 */ public static final @NotNull Icon TestSkipped = load("expui/run/testSkipped.svg", 1242536403, 66, "runConfigurations/testSkipped.svg", -2138701849, 64);

    public static final class TestState {
      /** 12x12 */ public static final @NotNull Icon Green2 = load("expui/gutter/runSuccess.svg", 585292059, 66, "runConfigurations/testState/green2.svg", 109781931, 66);
      /** 12x12 */ public static final @NotNull Icon Red2 = load("expui/gutter/runError.svg", -1953625448, 66, "runConfigurations/testState/red2.svg", 1932966851, 66);
      /** 12x12 */ public static final @NotNull Icon Run = load("expui/gutter/run.svg", -417213894, 66, "runConfigurations/testState/run.svg", 748579226, 66);
      /** 12x12 */ public static final @NotNull Icon Run_run = load("expui/gutter/rerun.svg", -623906526, 66, "runConfigurations/testState/run_run.svg", -57574424, 66);
      /** 12x12 */ public static final @NotNull Icon Yellow2 = load("expui/gutter/runFailed.svg", -1267567456, 66, "runConfigurations/testState/yellow2.svg", -1665495764, 66);
    }

    /** 16x16 */ public static final @NotNull Icon TestTerminated = load("expui/run/testTerminated.svg", -2033175435, 66, "runConfigurations/testTerminated.svg", -1944001504, 64);
    /** 16x16 */ public static final @NotNull Icon TestUnknown = load("expui/run/testUnknown.svg", -611982271, 66, "runConfigurations/testUnknown.svg", 1336916766, 64);
    /** 16x16 */ public static final @NotNull Icon Tomcat = load("runConfigurations/tomcat.svg", -114924250, 64);
    /** 16x16 */ public static final @NotNull Icon ToolbarError = load("expui/run/testError.svg", 1371661315, 66, "runConfigurations/toolbarError.svg", 1417200473, 66);
    /** 16x16 */ public static final @NotNull Icon ToolbarFailed = load("expui/run/testFailed.svg", -343958905, 66, "runConfigurations/toolbarFailed.svg", -888465246, 66);
    /** 16x16 */ public static final @NotNull Icon ToolbarPassed = load("expui/run/testPassed.svg", -1947435834, 66, "runConfigurations/toolbarPassed.svg", 580563909, 66);
    /** 16x16 */ public static final @NotNull Icon ToolbarPassedIgnored = load("expui/run/testPassedIgnored.svg", -291968708, 66, "runConfigurations/toolbarPassedIgnored.svg", 1250729951, 66);
    /** 16x16 */ public static final @NotNull Icon ToolbarSkipped = load("expui/run/testSkipped.svg", 1242536403, 66, "runConfigurations/toolbarSkipped.svg", 1127324350, 66);
    /** 16x16 */ public static final @NotNull Icon ToolbarTerminated = load("expui/run/testTerminated.svg", -2033175435, 66, "runConfigurations/toolbarTerminated.svg", -765547949, 66);
    /** 16x16 */ public static final @NotNull Icon TrackCoverage = load("expui/runConfigurations/coverage.svg", 211150817, 66, "runConfigurations/trackCoverage.svg", -1007935976, 66);
    /** 16x16 */ public static final @NotNull Icon Web_app = load("expui/runConfigurations/webApp.svg", 1312982107, 66, "runConfigurations/web_app.svg", 1992356407, 64);
    /** 16x16 */ public static final @NotNull Icon Wsl = load("runConfigurations/wsl.svg", 1026762617, 66);
  }

  public static final class Scope {
    /** 16x16 */ public static final @NotNull Icon ChangedFiles = load("expui/fileTypes/changedFile.svg", -726198123, 66, "scope/changedFiles.svg", -306418948, 64);
    /** 16x16 */ public static final @NotNull Icon ChangedFilesAll = load("expui/fileTypes/changedFiles.svg", -1385878907, 66, "scope/changedFilesAll.svg", 1640590064, 64);
    /** 16x16 */ public static final @NotNull Icon Problems = load("expui/status/warning.svg", -2099948057, 66, "scope/problems.svg", -750835831, 64);
    /** 16x16 */ public static final @NotNull Icon Production = load("expui/build/taskGroup.svg", 2031908318, 66, "scope/production.svg", 199506138, 64);
    /** 16x16 */ public static final @NotNull Icon Scratches = load("expui/fileTypes/scratches.svg", 819987947, 66, "scope/scratches.svg", 1463983811, 64);
    /** 16x16 */ public static final @NotNull Icon Tests = load("expui/runConfigurations/junit.svg", 1991312793, 66, "scope/tests.svg", 1447982844, 64);
  }

  public static final class Status {
    /** 16x16 */ public static final @NotNull Icon FailedInProgress = load("expui/status/failedInProgress.svg", -821599555, 66, "status/failedInProgress.svg", -1537622035, 64);
    /** 16x16 */ public static final @NotNull Icon Success = load("expui/status/success.svg", 282847188, 66, "status/success.svg", 654373984, 64);
  }

  /** 16x16 */ public static final @NotNull Icon Stub = load("expui/stub.svg", -784127213, 450);

  public static final class Survey {
    /** 20x20 */ public static final @NotNull Icon Dissatisfied = load("expui/survey/dissatisfied.svg", 814615320, 66);
    /** 20x20 */ public static final @NotNull Icon Neutral = load("expui/survey/neutral.svg", -768478795, 66);
    /** 20x20 */ public static final @NotNull Icon Satisfied = load("expui/survey/satisfied.svg", -1133994044, 66);
    /** 20x20 */ public static final @NotNull Icon VeryDissatisfied = load("expui/survey/veryDissatisfied.svg", -614260991, 66);
    /** 20x20 */ public static final @NotNull Icon VerySatisfied = load("expui/survey/verySatisfied.svg", 641677345, 66);
  }

  public static final class Table {
    /** 16x16 */ public static final @NotNull Icon Pagination = load("expui/table/pagination.svg", 753249729, 66, "table/pagination.svg", -773531095, 66);
  }

  public static final class Toolbar {
    /** 16x16 */ public static final @NotNull Icon AddSlot = load("toolbar/addSlot.svg", -1835020141, 66);
    /** 16x16 */ public static final @NotNull Icon Collapse = load("expui/general/chevronUpLarge.svg", 1337709151, 66, "toolbar/collapse.svg", -855515710, 66);
    /** 16x16 */ public static final @NotNull Icon Expand = load("expui/general/chevronDownLarge.svg", -779349370, 66, "toolbar/expand.svg", -807850555, 66);
    /** 16x16 */ public static final @NotNull Icon Filterdups = load("expui/actions/filterdups.svg", -360208726, 66, "toolbar/filterdups.svg", -659728011, 66);
    /** 16x16 */ public static final @NotNull Icon Locale = load("expui/general/language.svg", 642093226, 66, "toolbar/locale.svg", 908326804, 66);
    /** 16x16 */ public static final @NotNull Icon Pin = load("expui/general/pin.svg", -1207779727, 66, "toolbar/pin.svg", 1681368704, 66);
    /** 16x16 */ public static final @NotNull Icon RemoveSlot = load("expui/general/remove.svg", 288478484, 66, "toolbar/removeSlot.svg", -315928612, 66);
    /** 16x16 */ public static final @NotNull Icon Unknown = load("expui/toolbar/unknown.svg", 1755851732, 450, "toolbar/unknown.svg", 1954017666, 66);
    /** 16x16 */ public static final @NotNull Icon Xcode = load("toolbar/Xcode.svg", -1022017223, 66);
  }

  public static final class ToolbarDecorator {
    /** 16x16 */ public static final @NotNull Icon AddBlankLine = load("toolbarDecorator/addBlankLine.svg", 1622563551, 66);
    /** 16x16 */ public static final @NotNull Icon AddClass = load("toolbarDecorator/addClass.svg", 955762711, 66);
    /** 16x16 */ public static final @NotNull Icon AddFolder = load("toolbarDecorator/addFolder.svg", 395130952, 66);
    /** 16x16 */ public static final @NotNull Icon AddIcon = load("toolbarDecorator/addIcon.svg", 928060610, 66);
    /** 16x16 */ public static final @NotNull Icon AddJira = load("toolbarDecorator/addJira.svg", -1559078405, 66);
    /** 16x16 */ public static final @NotNull Icon AddLink = load("expui/actions/addLink.svg", 625941903, 66, "toolbarDecorator/addLink.svg", 740343788, 66);
    /** 16x16 */ public static final @NotNull Icon AddPattern = load("toolbarDecorator/addPattern.svg", 1133058713, 66);
    /** 16x16 */ public static final @NotNull Icon AddRemoteDatasource = load("toolbarDecorator/addRemoteDatasource.svg", -1532941571, 66);
    /** 16x16 */ public static final @NotNull Icon AddYouTrack = load("toolbarDecorator/addYouTrack.svg", -1383628266, 66);
    /** 16x16 */ public static final @NotNull Icon Export = load("expui/general/export.svg", -737835750, 66, "toolbarDecorator/export.svg", -983607867, 66);
    /** 16x16 */ public static final @NotNull Icon ExportSmall = load("toolbarDecorator/exportSmall.svg", -953801334, 66);
    /** 16x16 */ public static final @NotNull Icon Import = load("expui/general/import.svg", 100114017, 66, "toolbarDecorator/import.svg", 1355728855, 66);
  }

  public static final class Toolwindows {
    /** 16x16 */ public static final @NotNull Icon Changes = load("expui/toolwindows/changes.svg", -848826910, 450);
    /** 16x16 */ public static final @NotNull Icon Dependencies = load("expui/toolwindows/dependencies.svg", -2145342262, 450);
    /** 13x13 */ public static final @NotNull Icon Documentation = load("expui/toolwindows/documentation.svg", 437151648, 450, "toolwindows/documentation.svg", -994176348, 66);
    /** 13x13 */ public static final @NotNull Icon ErrorEvents = load("toolwindows/errorEvents.svg", 544961938, 66);
    /** 13x13 */ public static final @NotNull Icon InfoEvents = load("toolwindows/infoEvents.svg", 2005038383, 66);
    /** 13x13 */ public static final @NotNull Icon Learn = load("expui/toolwindows/learn.svg", -668289808, 450, "toolwindows/learn.svg", 1964715395, 66);
    /** 13x13 */ public static final @NotNull Icon NoEvents = load("toolwindows/noEvents.svg", 1510437398, 66);
    /** 13x13 */ public static final @NotNull Icon Notifications = load("expui/toolwindows/notifications.svg", 1659497496, 450, "toolwindows/notifications.svg", 158984276, 66);
    /** 13x13 */ public static final @NotNull Icon NotificationsNew = load("toolwindows/notificationsNew.svg", -1220587603, 66);
    /** 13x13 */ public static final @NotNull Icon NotificationsNewImportant = load("toolwindows/notificationsNewImportant.svg", 1735290634, 66);
    /** 13x13 */ public static final @NotNull Icon Problems = load("toolwindows/problems.svg", -1934296403, 66);
    /** 13x13 */ public static final @NotNull Icon ProblemsEmpty = load("toolwindows/problemsEmpty.svg", -1481960925, 66);
    /** 16x16 */ public static final @NotNull Icon Repositories = load("expui/toolwindows/repositories.svg", 974555029, 450);
    /** 13x13 */ public static final @NotNull Icon SettingSync = load("expui/toolwindows/settingSync.svg", -1431755117, 450, "toolwindows/settingSync.svg", -1037362170, 66);
    /** 16x16 */ public static final @NotNull Icon Task = load("expui/toolwindows/task.svg", -1024942290, 450);
    /** 13x13 */ public static final @NotNull Icon ToolWindowAnalyzeDataflow = load("expui/toolwindows/dataflow.svg", 2095411235, 450, "toolwindows/toolWindowAnalyzeDataflow.svg", -1971803045, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowAnt = load("expui/toolwindows/ant.svg", -2032180723, 450, "toolwindows/toolWindowAnt.svg", -835486132, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowAskAI = load("expui/toolwindows/toolWindowAskAI.svg", -231689307, 450, "toolwindows/toolWindowAskAI.svg", -1185265807, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowBookmarks = load("expui/toolwindows/bookmarks.svg", 1176042049, 450, "toolwindows/toolWindowBookmarks.svg", 1090576904, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowBuild = load("expui/toolwindows/build.svg", 1953165688, 450, "toolwindows/toolWindowBuild.svg", -477872521, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowChanges = load("expui/toolwindows/vcs.svg", 1023462254, 450, "toolwindows/toolWindowChanges.svg", 644395758, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowCommander = load("toolwindows/toolWindowCommander.svg", -572791393, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowCommit = load("expui/toolwindows/commit.svg", -441038154, 450, "toolwindows/toolWindowCommit.svg", -1809755118, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowComponents = load("expui/toolwindows/toolWindowComponents.svg", -308502541, 450, "toolwindows/toolWindowComponents.svg", -886250892, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowCoverage = load("expui/toolwindows/coverage.svg", 211150817, 450, "toolwindows/toolWindowCoverage.svg", -43772594, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowDataView = load("expui/toolwindows/toolWindowDataView.svg", 938491536, 450, "toolwindows/toolWindowDataView.svg", 929762492, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowDebugger = load("expui/toolwindows/debug.svg", -1538863538, 450, "toolwindows/toolWindowDebugger.svg", 332521029, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowDevMode = load("expui/toolwindows/toolWindowDevMode.svg", -261791004, 450, "toolwindows/toolWindowDevMode.svg", 1168318923, 66);
    /** 16x16 */ public static final @NotNull Icon ToolWindowDuplicates = load("expui/toolwindows/toolWindowDuplicates.svg", 282855334, 450);
    /** 13x13 */ public static final @NotNull Icon ToolWindowFind = load("expui/toolwindows/find.svg", -1278313573, 450, "toolwindows/toolWindowFind.svg", -2111567640, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowHierarchy = load("expui/toolwindows/hierarchy.svg", -1571546389, 450, "toolwindows/toolWindowHierarchy.svg", -2047586995, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowInspection = load("expui/toolwindows/toolWindowInspection.svg", -2046539757, 450, "toolwindows/toolWindowInspection.svg", 298386539, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowInternal = load("expui/toolwindows/toolWindowInternal.svg", -743960037, 450, "toolwindows/toolWindowInternal.svg", -985241158, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowJsonPath = load("expui/toolwindows/toolWindowJsonPath.svg", -522669516, 450, "toolwindows/toolWindowJsonPath.svg", -156327706, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowMessages = load("expui/toolwindows/messages.svg", 1778050989, 450, "toolwindows/toolWindowMessages.svg", -1474002272, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowModuleDependencies = load("toolwindows/toolWindowModuleDependencies.svg", -1086444002, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowOverflow = load("expui/toolwindows/toolWindowOverflow.svg", 2032284372, 450, "toolwindows/toolWindowOverflow.svg", 2128111837, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowPalette = load("expui/toolwindows/palette.svg", 1278804653, 450, "toolwindows/toolWindowPalette.svg", -1095449744, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowProblems = load("expui/toolwindows/problems.svg", -1115086494, 450, "toolwindows/toolWindowProblems.svg", 1795380210, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowProblemsEmpty = load("expui/toolwindows/problems.svg", -1115086494, 450, "toolwindows/toolWindowProblemsEmpty.svg", -1113987786, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowProfiler = load("expui/toolwindows/profiler.svg", -2026725006, 450, "toolwindows/toolWindowProfiler.svg", 840495627, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowProfilerAndroid = load("expui/toolwindows/profilerAndroid.svg", -926134973, 450, "toolwindows/toolWindowProfilerAndroid.svg", 252204624, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowProject = load("expui/toolwindows/project.svg", 566177333, 450, "toolwindows/toolWindowProject.svg", 373456992, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowRun = load("expui/toolwindows/run.svg", -1785538715, 450, "toolwindows/toolWindowRun.svg", 562367487, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowRunWithCoverage = load("expui/toolwindows/toolWindowRunWithCoverage.svg", 1004559629, 450, "toolwindows/toolWindowRunWithCoverage.svg", -2005199929, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowServer = load("expui/toolwindows/webServer.svg", 980033878, 450, "toolwindows/toolWindowServer.svg", 79377911, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowServices = load("expui/toolwindows/services.svg", -103462423, 450, "toolwindows/toolWindowServices.svg", 116892796, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowStructure = load("expui/toolwindows/structure.svg", 1405335548, 450, "toolwindows/toolWindowStructure.svg", -1465620418, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowTodo = load("expui/toolwindows/todo.svg", -312286457, 450, "toolwindows/toolWindowTodo.svg", -2027082181, 66);
    /** 13x13 */ public static final @NotNull Icon ToolWindowVariableView = load("expui/toolwindows/toolWindowVariableView.svg", 1470017129, 450, "toolwindows/toolWindowVariableView.svg", 684149723, 66);
    /** 13x13 */ public static final @NotNull Icon WarningEvents = load("toolwindows/warningEvents.svg", 249706562, 66);
    /** 13x13 */ public static final @NotNull Icon WebToolWindow = load("expui/toolwindows/web.svg", -1923536194, 450, "toolwindows/webToolWindow.svg", -1935851554, 66);
  }

  public static final class TransferSettings {
    /** 40x40 */ public static final @NotNull Icon Keymap = load("transferSettings/keymap.svg", 863112917, 64);
    /** 40x40 */ public static final @NotNull Icon PluginsAndFeatures = load("transferSettings/pluginsAndFeatures.svg", 1153695742, 64);
    /** 40x40 */ public static final @NotNull Icon RecentProjects = load("transferSettings/recentProjects.svg", 1477886211, 64);
    /** 20x20 */ public static final @NotNull Icon Resharper = load("transferSettings/resharper.svg", -784648925, 64);
    /** 40x40 */ public static final @NotNull Icon Settings = load("transferSettings/settings.svg", 1520723510, 64);
    /** 40x40 */ public static final @NotNull Icon VS = load("transferSettings/vs.svg", -1461702622, 64);
    /** 40x40 */ public static final @NotNull Icon Vscode = load("transferSettings/vscode.svg", 908743772, 64);
    /** 40x40 */ public static final @NotNull Icon Vsmac = load("transferSettings/vsmac.svg", -492319955, 64);
    /** 40x40 */ public static final @NotNull Icon Xcode = load("transferSettings/xcode.svg", -748587332, 64);
  }

  public static final class Ultimate {
    /** 16x16 */ public static final @NotNull Icon IdeaUltimatePromo = load("ultimate/ideaUltimatePromo.svg", -1332958664, 64);
    /** 16x16 */ public static final @NotNull Icon Lock = load("expui/ultimate/lock.svg", 1192688760, 66, "ultimate/lock.svg", 2079176291, 66);
    /** 16x16 */ public static final @NotNull Icon LockWhite = load("ultimate/lockWhite.svg", -1891265957, 64);
    /** 16x16 */ public static final @NotNull Icon PycharmLock = load("ultimate/pycharmLock.svg", 1729774235, 66);
    /** 16x16 */ public static final @NotNull Icon PycharmPromo = load("ultimate/pycharmPromo.svg", 663371893, 64);
  }

  public static final class Vcs {
    /** 16x16 */ public static final @NotNull Icon Abort = load("expui/vcs/abort.svg", 655634747, 74);
    /** 16x16 */ public static final @NotNull Icon Arrow_left = load("expui/vcs/arrowLeft.svg", 2119443057, 66, "vcs/arrow_left.svg", 305884335, 66);
    /** 16x16 */ public static final @NotNull Icon Arrow_right = load("expui/vcs/arrowRight.svg", -192327189, 66, "vcs/arrow_right.svg", 1390379041, 66);
    /** 16x16 */ public static final @NotNull Icon Author = load("expui/general/user.svg", 1868835079, 66, "vcs/author.svg", 313414126, 64);
    /** 16x16 */ public static final @NotNull Icon Branch = load("expui/general/vcs.svg", 1023462254, 66, "vcs/branch.svg", -1419137718, 66);
    /** 16x16 */ public static final @NotNull Icon BranchNode = load("expui/general/vcs.svg", 1023462254, 66, "vcs/branchNode.svg", -1691291258, 64);
    /** 16x16 */ public static final @NotNull Icon Changelist = load("expui/vcs/changelist.svg", -1628126378, 66, "vcs/changelist.svg", -676612903, 66);
    /** 16x16 */ public static final @NotNull Icon Clone = load("expui/vcs/update.svg", -127818827, 450, "vcs/clone.svg", 1374345994, 66);
    /** 16x16 */ public static final @NotNull Icon CommitNode = load("expui/vcs/commit.svg", -441038154, 66, "vcs/commitNode.svg", 334394479, 64);
    /** 16x16 */ public static final @NotNull Icon Equal = load("vcs/equal.svg", -1196383288, 66);
    /** 16x16 */ public static final @NotNull Icon Fetch = load("expui/vcs/fetch.svg", -731710935, 450, "vcs/fetch.svg", -1252692037, 66);
    /** 20x20 */ public static final @NotNull Icon Fetch_20x20 = load("expui/vcs/fetch@20x20.svg", -1632890854, 66);
    /** 16x16 */ public static final @NotNull Icon Folders = load("expui/nodes/copyOfFolder.svg", 528986606, 66, "vcs/folders.svg", 1810604817, 66);
    /** 24x24 */ public static final @NotNull Icon FromVCSDialog = load("vcs/fromVCSDialog.svg", -500633666, 66);
    /** 16x16 */ public static final @NotNull Icon History = load("expui/general/history.svg", -1313586434, 66, "vcs/history.svg", 995622878, 66);
    /** 16x16 */ public static final @NotNull Icon HistoryInline = load("expui/general/history.svg", -1313586434, 66, "vcs/historyInline.svg", 317383723, 64);
    /** 16x16 */ public static final @NotNull Icon HistoryInlineHovered = load("expui/general/history.svg", -1313586434, 66, "vcs/historyInlineHovered.svg", -1552579046, 64);
    /** 16x16 */ public static final @NotNull Icon Ignore_file = load("expui/fileTypes/ignored.svg", -1285200501, 66, "vcs/ignore_file.svg", -1839679605, 66);
    /** 16x16 */ public static final @NotNull Icon Merge = load("expui/vcs/merge.svg", 666256058, 66, "vcs/merge.svg", -1946954229, 66);
    /** 16x16 */ public static final @NotNull Icon Not_equal = load("vcs/not_equal.svg", -1511694081, 66);
    /** 16x16 */ public static final @NotNull Icon Patch = load("expui/vcs/patch.svg", -1862136134, 66, "vcs/patch.svg", 829304727, 66);
    /** 16x16 */ public static final @NotNull Icon Patch_applied = load("expui/vcs/patchApplied.svg", 823693492, 66, "vcs/patch_applied.svg", -2166485, 66);
    /** 16x16 */ public static final @NotNull Icon Patch_file = load("expui/fileTypes/patch.svg", -1862136134, 66, "vcs/patch_file.svg", -1991117101, 64);
    /** 16x16 */ public static final @NotNull Icon Push = load("expui/vcs/push.svg", 310167329, 450, "vcs/push.svg", 1768616645, 66);
    /** 20x20 */ public static final @NotNull Icon Push_20x20 = load("expui/vcs/push@20x20.svg", 1083651890, 66);
    /** 16x16 */ public static final @NotNull Icon Remove = load("expui/vcs/remove.svg", -768005978, 66, "vcs/remove.svg", -930385649, 66);
    /** 16x16 */ public static final @NotNull Icon ShelveSilent = load("expui/vcs/shelve.svg", 1680277903, 66, "vcs/shelveSilent.svg", -370626475, 66);
    /** 16x16 */ public static final @NotNull Icon ShowUnversionedFiles = load("expui/vcs/showUnversionedFiles.svg", -1008420855, 66, "vcs/ShowUnversionedFiles.svg", -1565476650, 66);
    /** 16x16 */ public static final @NotNull Icon Unshelve = load("expui/vcs/unshelve.svg", 2111312416, 66, "vcs/Unshelve.svg", -81545320, 66);
    /** 16x16 */ public static final @NotNull Icon UnshelveSilent = load("expui/vcs/unshelve.svg", 2111312416, 66, "vcs/unshelveSilent.svg", -20176584, 66);
    /** 20x20 */ public static final @NotNull Icon Update_20x20 = load("expui/vcs/update@20x20.svg", 518676462, 66);

    public static final class Vendors {
      /** 16x16 */ public static final @NotNull Icon Github = load("vcs/vendors/github.svg", 588882631, 66);
    }
  }

  public static final class Webreferences {
    /** 16x16 */ public static final @NotNull Icon MessageQueue = load("expui/webReferences/messageQueue.svg", -82619389, 66, "webreferences/messageQueue.svg", 697724752, 64);
    /** 16x16 */ public static final @NotNull Icon Openapi = load("expui/webReferences/openApi.svg", 1957919001, 66, "webreferences/openapi.svg", -1218656258, 66);
    /** 16x16 */ public static final @NotNull Icon Server = load("expui/webReferences/server.svg", -1839438212, 66, "webreferences/server.svg", -1538667407, 66);
    /** 16x16 */ public static final @NotNull Icon WebSocket = load("expui/webReferences/webSocket.svg", -210361923, 66, "webreferences/webSocket.svg", -144898297, 64);
  }

  public static final class Welcome {
    /** 24x24 */ public static final @NotNull Icon CreateNewProjectTab = load("expui/welcome/createNewProjectTab.svg", 1468544418, 66, "welcome/createNewProjectTab.svg", 518832698, 66);
    /** 24x24 */ public static final @NotNull Icon CreateNewProjectTabSelected = load("welcome/createNewProjectTabSelected.svg", 2094921405, 64);
    /** 24x24 */ public static final @NotNull Icon FromVCSTab = load("expui/welcome/fromVCSTab.svg", 1139795756, 66, "welcome/fromVCSTab.svg", -2033924706, 66);
    /** 24x24 */ public static final @NotNull Icon FromVCSTabSelected = load("welcome/fromVCSTabSelected.svg", 821127730, 64);

    public static final class LearnTab {
      /** 16x16 */ public static final @NotNull Icon JetBrainsAcademy = load("welcome/learnTab/jetBrainsAcademy.svg", 1579449473, 64);
    }

    /** 24x24 */ public static final @NotNull Icon Open = load("expui/welcome/open.svg", -331992063, 66, "welcome/open.svg", -1032470701, 66);
    /** 24x24 */ public static final @NotNull Icon OpenSelected = load("welcome/openSelected.svg", -720655450, 64);

    public static final class RecentProjects {
      /** 16x16 */ public static final @NotNull Icon RemoteProject = load("welcome/recentProjects/remoteProject.svg", 1948055625, 66);
      /** 10x10 */ public static final @NotNull Icon RemoveHover = load("welcome/recentProjects/remove-hover.svg", -1249716707, 66);
      /** 10x10 */ public static final @NotNull Icon Remove = load("welcome/recentProjects/remove.svg", -1427151265, 66);
      /** 10x10 */ public static final @NotNull Icon RemoveDisabledHover = load("welcome/recentProjects/removeDisabled-hover.svg", -1439591680, 66);
      /** 10x10 */ public static final @NotNull Icon RemoveDisabled = load("welcome/recentProjects/removeDisabled.svg", -760582353, 66);
    }
  }

  public static final class Windows {
    /** 16x16 */ public static final @NotNull Icon Close = load("expui/windows/close.svg", 167822176, 66);
    /** 16x16 */ public static final @NotNull Icon CloseActive = load("expui/windows/closeActive.svg", 69765054, 64, "windows/closeActive.svg", -932066645, 66);
    /** 16x16 */ public static final @NotNull Icon CloseHover = load("windows/closeHover.svg", 137236279, 64);
    /** 16x16 */ public static final @NotNull Icon CloseInactive = load("expui/windows/closeInactive.svg", -1760413471, 66, "windows/closeInactive.svg", -10007288, 66);
    /** 16x16 */ public static final @NotNull Icon CloseSmall = load("expui/windows/closeSmall.svg", -472822252, 66, "windows/closeSmall.svg", 2039555918, 66);
    /** 16x16 */ public static final @NotNull Icon Collapse = load("expui/windows/collapse.svg", -1002636336, 66);
    /** 16x16 */ public static final @NotNull Icon Help = load("expui/windows/help.svg", -1154478583, 66, "windows/help.svg", -339937393, 66);
    /** 16x16 */ public static final @NotNull Icon HelpButton = load("windows/helpButton.svg", 1283295210, 66);
    /** 16x16 */ public static final @NotNull Icon HelpButtonInactive = load("windows/helpButtonInactive.svg", -631513058, 66);
    /** 16x16 */ public static final @NotNull Icon HelpInactive = load("expui/windows/helpInactive.svg", 550116602, 66, "windows/helpInactive.svg", -1162931473, 66);
    /** 16x16 */ public static final @NotNull Icon Maximize = load("expui/windows/maximize.svg", 510444771, 66, "windows/maximize.svg", 794554909, 66);
    /** 16x16 */ public static final @NotNull Icon MaximizeInactive = load("expui/windows/maximizeInactive.svg", 264541080, 66, "windows/maximizeInactive.svg", 520981781, 66);
    /** 16x16 */ public static final @NotNull Icon MaximizeSmall = load("expui/windows/maximizeSmall.svg", 459329736, 66, "windows/maximizeSmall.svg", -233791604, 66);
    /** 16x16 */ public static final @NotNull Icon Minimize = load("expui/windows/minimize.svg", -750694298, 66, "windows/minimize.svg", -1640245376, 66);
    /** 16x16 */ public static final @NotNull Icon MinimizeInactive = load("expui/windows/minimizeInactive.svg", -535323471, 66, "windows/minimizeInactive.svg", -319650745, 66);
    /** 16x16 */ public static final @NotNull Icon MinimizeSmall = load("expui/windows/minimizeSmall.svg", 1727003085, 66, "windows/minimizeSmall.svg", -168323289, 66);

    public static final class Mouse {
      /** 16x16 */ public static final @NotNull Icon CursorPointingHand = load("expui/windows/mouse/cursorPointingHand.svg", 1179133742, 64);
      /** 16x16 */ public static final @NotNull Icon CursorText = load("expui/windows/mouse/cursorText.svg", 679255143, 64);
    }

    /** 16x16 */ public static final @NotNull Icon Restore = load("expui/windows/restore.svg", -711140807, 66, "windows/restore.svg", 11845937, 66);
    /** 16x16 */ public static final @NotNull Icon RestoreInactive = load("expui/windows/restoreInactive.svg", -433207052, 66, "windows/restoreInactive.svg", 191870325, 66);
    /** 16x16 */ public static final @NotNull Icon RestoreSmall = load("expui/windows/restoreSmall.svg", 2082487128, 66, "windows/restoreSmall.svg", 1984923907, 66);
  }

  public static final class Xml {
    public static final class Browsers {
      /** 16x16 */ public static final @NotNull Icon Brave = load("xml/browsers/brave.svg", -2140257375, 64);
      /** 16x16 */ public static final @NotNull Icon Canary = load("xml/browsers/canary.svg", 1155643146, 64);
      /** 16x16 */ public static final @NotNull Icon Chrome = load("xml/browsers/chrome.svg", -1254806517, 64);
      /** 16x16 */ public static final @NotNull Icon Chromium = load("xml/browsers/chromium.svg", -1696650918, 64);
      /** 16x16 */ public static final @NotNull Icon Edge = load("xml/browsers/edge.svg", 1590404949, 64);
      /** 16x16 */ public static final @NotNull Icon Explorer = load("xml/browsers/explorer.svg", -737513654, 64);
      /** 16x16 */ public static final @NotNull Icon Firefox = load("xml/browsers/firefox.svg", -1170112055, 64);
      /** 16x16 */ public static final @NotNull Icon FirefoxDeveloper = load("xml/browsers/firefoxDeveloper.svg", 11858477, 64);
      /** 16x16 */ public static final @NotNull Icon Nwjs = load("xml/browsers/nwjs.svg", -953920925, 64);
      /** 16x16 */ public static final @NotNull Icon Opera = load("xml/browsers/opera.svg", -120244371, 64);
      /** 16x16 */ public static final @NotNull Icon Safari = load("xml/browsers/safari.svg", -1238351338, 64);
      /** 16x16 */ public static final @NotNull Icon Vivaldi = load("xml/browsers/vivaldi.svg", 1640214623, 64);
      /** 16x16 */ public static final @NotNull Icon Yandex = load("xml/browsers/yandex.svg", 1087269231, 64);
    }

    /** 16x16 */ public static final @NotNull Icon Css_class = load("expui/xml/cssClass.svg", -214199731, 66, "xml/css_class.svg", -1719682561, 64);
    /** 16x16 */ public static final @NotNull Icon Html5 = load("xml/html5.svg", -770233754, 64);
    /** 16x16 */ public static final @NotNull Icon Html_id = load("expui/xml/id.svg", 872676022, 66, "xml/html_id.svg", 86602159, 64);
  }

  /** @deprecated use ProductIcons.getInstance().getProductIcon() instead */
  @SuppressWarnings("unused")
  @Deprecated
  public static final @NotNull Icon Icon = load("icon.png", 0, 0);
}
