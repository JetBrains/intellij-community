//! The plan of a source path, an untagged path and a file name of the checkout.

use pretty_assertions::assert_eq;

use super::*;

/// Plans with a file lookup of the test's own instead of `git ls-files`.
fn plan_listing(repo: &Path, list_files: impl Fn(&Path, &str) -> Result<Vec<String>, Refusal> + 'static, inputs: Vec<Input>) -> PlanResult {
    let notes = BtNotes::default();
    let runtime = bt_runtime(repo, notes.clone());
    let selectors = ResolutionInputs::new(&runtime, air_areas());
    Planner::new(repo, &runtime, &selectors, notes, Box::new(list_files))
        .plan(inputs)
        .unwrap_or_else(|error| panic!("the planner refused: {error:#}"))
}

// --- source paths --------------------------------------------------------------------------------------------

/// A source path is joined the way `vm.cmd suites` joins it, and its answer is taken whole: every scenario of every
/// suite it reaches, its unmapped reasons verbatim, and one `run --changed` per lane with one flag per path.
#[test]
#[cfg_attr(
    windows,
    ignore = "the Windows CI host cannot fetch the jar of the suite documents (plan community/tools/vm/docs/a-windows-host-runs-the-controller-natively-plan.md)"
)]
fn a_source_path_is_joined_as_vm_suites_joins_it() {
    let documents = documents_or_skip!();
    let repo = fixture_repo(&documents);
    let raw = suite_documents(&documents);
    let flows = flows_of_documents(&raw);
    let tagged = "plugins/air/frontend/zz/src/Tagged.kt";
    repo.write(tagged, &format!("package air\n\n/**\n * @flow {}\n */\nclass Tagged\n", flows[0]));
    let plain = "plugins/air/frontend/zz/src/Plain.kt";
    repo.write(plain, "package air\n\nclass Plain\n");

    // The reference answer is `bt`'s own, asked directly.
    let runtime = bt_runtime(&repo.root, BtNotes::default());
    let affected = avl_affected::affected_suites(
        &runtime,
        avl_affected::air_catalog(),
        &[tagged.to_owned(), plain.to_owned()],
        avl_affected::Baseline::Upstream,
    )
    .expect("bt joins the paths");
    let mut want: Vec<String> = affected
        .suites
        .iter()
        .flat_map(|reached| raw.iter().filter(|document| document.suite == reached.suite))
        .flat_map(every_key)
        .collect();
    want.sort();

    let result = plan(&repo.root, vec![text(&format!("{tagged}\n{plain}"))]);
    assert_eq!(scenario_keys(&result), want);
    assert_eq!(result.unmapped.len(), affected.unmapped.len(), "{:?}", result.unmapped);
    assert_eq!(result.unmapped[0].path, plain);
    assert_eq!(result.unmapped[0].reason, affected.unmapped[0].reason);
    for lane in &affected.lanes {
        let vm = command_of(&result, CommandKind::Vm, lane);
        let changed: Vec<&String> = vm.lines.iter().filter(|line| line.contains(" run --changed ")).collect();
        assert_eq!(changed.len(), 1, "the {lane} sequence is {:?}", vm.lines);
        assert_eq!(changed[0].matches("--changed ").count(), 1, "{}", changed[0]);
        assert!(changed[0].contains(&format!("--changed {tagged}")), "{}", changed[0]);
        assert_eq!(
            changed[0].contains("--lane"),
            affected.lanes.len() > 1,
            "--lane is needed exactly when the paths reach several lanes ({:?}): {}",
            affected.lanes,
            changed[0]
        );
        for line in &vm.lines {
            assert!(!line.contains(" run Air"), "a class the changed run covers is run again: {line}");
        }
    }
}

/// A path with no tag reaches the suites whose routes walk its module, which is `bt`'s coarse relation, and those
/// are the documents whose `modules` name it.
#[test]
#[cfg_attr(
    windows,
    ignore = "the Windows CI host cannot fetch the jar of the suite documents (plan community/tools/vm/docs/a-windows-host-runs-the-controller-natively-plan.md)"
)]
fn an_untagged_path_reaches_the_suites_that_walk_its_module() {
    let documents = documents_or_skip!();
    let repo = fixture_repo(&documents);
    let raw = suite_documents(&documents);
    let Some(module) = raw.iter().find_map(|document| document.modules.first().cloned()) else {
        println!("skipped: no committed suite walks a module");
        return;
    };
    repo.write(&format!("plugins/air/zz/module/{module}.iml"), "<module />");
    let path = repo.write("plugins/air/zz/module/src/Untagged.kt", "package air\n\nclass Untagged\n");
    let mut want: Vec<String> = raw
        .iter()
        .filter(|document| {
            document
                .modules
                .iter()
                .any(|walked| *walked == module || module.starts_with(&format!("{walked}.")))
        })
        .flat_map(every_key)
        .collect();
    want.sort();
    let result = plan(&repo.root, vec![text(&path.to_string_lossy())]);
    assert_eq!(scenario_keys(&result), want, "the module {module}");
    assert_eq!(result.read[0].kind, Kind::Path);
    assert_eq!(result.read[0].detail, "plugins/air/zz/module/src/Untagged.kt");
}

/// A bare file name is looked up among the checkout's tracked files, and a dropped file's bytes pick among several
/// of that name.
#[test]
#[cfg_attr(
    windows,
    ignore = "the Windows CI host cannot fetch the jar of the suite documents (plan community/tools/vm/docs/a-windows-host-runs-the-controller-natively-plan.md)"
)]
fn a_file_name_is_looked_up_in_the_checkout() {
    let documents = documents_or_skip!();
    let repo = fixture_repo(&documents);
    let flow = flows_of_documents(&suite_documents(&documents))[0].clone();
    let first = "plugins/air/zz/one/Same.kt";
    let second = "plugins/air/zz/two/Same.kt";
    let first_path = repo.write(first, &format!("package one\n\n/**\n * @flow {flow}\n */\nclass Same\n"));
    repo.write(second, "package two\n\nclass Same\n");
    let asked = std::rc::Rc::new(std::cell::RefCell::new(Vec::new()));
    let listing = {
        let asked = std::rc::Rc::clone(&asked);
        move |_: &Path, name: &str| {
            asked.borrow_mut().push(name.to_owned());
            Ok(if name == "Same.kt" {
                vec![first.to_owned(), second.to_owned()]
            } else {
                Vec::new()
            })
        }
    };
    let content = std::fs::read(&first_path).expect("read the tagged file");
    let result = plan_listing(&repo.root, listing.clone(), vec![dropped("Same.kt", &content)]);
    assert_eq!(*asked.borrow(), vec!["Same.kt".to_owned()]);
    assert_eq!(result.read.len(), 1, "{:?}", result.read);
    assert_eq!(result.read[0].detail, first);
    assert!(!result.scenarios.is_empty(), "the tagged file planned nothing");

    let both = plan_listing(&repo.root, listing.clone(), vec![text("Same.kt")]);
    assert_eq!(both.read.len(), 2, "{:?}", both.read);
    assert!(notes_of(&both).contains("names 2 files"), "{:?}", both.notes);

    let none = plan_listing(&repo.root, listing.clone(), vec![text("Nowhere.kt")]);
    assert_eq!(none.unmapped.len(), 1, "{none:?}");
    assert_eq!(none.unmapped[0].reason, reason::NO_SUCH_FILE);

    // A path the checkout no longer has is the join's to answer, and is never looked up by its base name: that
    // would plan whichever other file happens to be called `Same.kt`.
    let gone = plan_listing(&repo.root, listing, vec![text("plugins/air/zz/deleted/Same.kt")]);
    assert!(gone.scenarios.is_empty(), "{:?}", scenario_keys(&gone));
    assert_eq!(gone.unmapped.len(), 1, "{:?}", gone.unmapped);
    assert_eq!(gone.unmapped[0].reason, avl_affected::reason::PATH_UNREADABLE);
}

/// `git ls-files` is what answers a file name, literally: a name with pattern characters matches only itself.
#[test]
fn git_lists_files_by_their_literal_name() {
    let repo = tempfile::TempDir::new().expect("a temporary checkout");
    for (relative, content) in [("a/b/Wanted.kt", "x"), ("a/Wanted.kt.bak", "x"), ("c/W*nted.kt", "x")] {
        fixture::write_bytes(repo.path(), relative, content.as_bytes());
    }
    for argv in [&["init", "-q"][..], &["add", "-A"][..]] {
        match run_git(repo.path(), argv) {
            Ok(output) if output.status.success() => {}
            other => {
                println!("skipped: git {argv:?} failed here: {other:?}");
                return;
            }
        }
    }
    assert_eq!(git_list_files(repo.path(), "Wanted.kt"), Ok(vec!["a/b/Wanted.kt".to_owned()]));
    assert_eq!(git_list_files(repo.path(), "W*nted.kt"), Ok(vec!["c/W*nted.kt".to_owned()]));
}
