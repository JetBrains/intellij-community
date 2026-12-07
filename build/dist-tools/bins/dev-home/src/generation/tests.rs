use std::fs;
use std::path::Path;
use std::thread;
use std::time::Duration;

use testkit::{read_text, write_file};

use crate::generation::{
    COMPLETE_FILE, GENERATIONS_DIR, TRASH_PREFIX, USED_FILE, WORKSPACE_FILE, check_path_length, generation_key, materialize_with_grace,
    parse_name,
};
use crate::store::{STORE_DIR, link_count, next_temporary_counter, temporary_name};
use crate::test_support::{Fixture, age, names};

/// A grace longer than any test, so a generation that a start used stays in place.
const LONG_GRACE: Duration = Duration::from_hours(1);

/// The names in the generation directory without the key locks and the trash.
fn generation_names(fixture: &Fixture) -> Vec<String> {
    names(&fixture.generations())
        .into_iter()
        .filter(|name| !name.ends_with(".lock") && !name.starts_with(TRASH_PREFIX))
        .collect()
}

#[test]
fn a_start_builds_a_generation_of_hard_links_into_the_store() {
    let fixture = Fixture::new("");
    let home = fixture.materialize().unwrap();
    assert!(home.built);
    assert_eq!(home.home, fixture.generation(0));
    assert_eq!(home.launcher, home.home.join("bin/idea"));
    assert_eq!(read_text(home.home.join("bin/idea")), "launcher");
    assert_eq!(read_text(home.home.join("jbr/bin/java")), "java");
    assert_eq!(read_text(home.home.join("fingerprint.txt")), "v5:first");
    assert_eq!(read_text(home.home.join("lib/link.jar")), "app");
    assert!(
        fs::symlink_metadata(home.home.join("lib/link.jar"))
            .unwrap()
            .file_type()
            .is_symlink()
    );
    assert_eq!(read_text(home.home.join(COMPLETE_FILE)), "v5:first");
    assert_eq!(
        read_text(home.home.join(WORKSPACE_FILE)),
        fixture.spec.workspace.display().to_string()
    );
    // The store and the generation share each file.
    assert_eq!(link_count(&home.home.join("lib/app.jar")).unwrap(), 2);
    // Two files with the same bytes share one blob.
    assert_eq!(link_count(&home.home.join("lib/same-1.jar")).unwrap(), 3);
    // 7 distinct files of the layout, and the fingerprint.
    assert_eq!(names(&fixture.root().join(STORE_DIR)).len(), 8);
}

#[cfg(unix)]
#[test]
fn a_blob_is_read_only_and_keeps_the_executable_bit() {
    use std::os::unix::fs::PermissionsExt as _;
    let fixture = Fixture::new("");
    let home = fixture.materialize().unwrap();
    let mode = |path: &str| fs::metadata(home.home.join(path)).unwrap().permissions().mode() & 0o777;
    assert_eq!(mode("bin/idea"), 0o555);
    assert_eq!(mode("jbr/bin/java"), 0o555);
    assert_eq!(mode("lib/app.jar"), 0o444);
}

#[test]
fn a_second_start_is_a_no_op() {
    let fixture = Fixture::new("");
    let first = fixture.materialize().unwrap();
    let second = fixture.materialize().unwrap();
    assert!(!second.built);
    assert_eq!(second.home, first.home);
    assert_eq!(second.vm_options_file, first.vm_options_file);
}

#[test]
fn a_contents_home_lies_below_its_generation() {
    let fixture = Fixture::new("Contents");
    let home = fixture.materialize().unwrap();
    assert_eq!(home.home, fixture.generation(0).join("Contents"));
    assert_eq!(home.launcher, home.home.join("bin/idea"));
    assert_eq!(read_text(home.home.join("lib/app.jar")), "app");
}

#[test]
fn a_build_with_a_change_keeps_the_home_path() {
    let fixture = Fixture::new("");
    let first = fixture.materialize().unwrap();
    fixture.change("app 2", "v5:second");
    let second = fixture.materialize().unwrap();
    assert!(second.built);
    assert_eq!(second.home, first.home);
    assert_eq!(read_text(second.home.join("lib/app.jar")), "app 2");
    assert_eq!(read_text(second.home.join(COMPLETE_FILE)), "v5:second");
    // The old content went to the trash, which the collection deletes.
    assert_eq!(generation_names(&fixture), [format!("{}-0", generation_key(&fixture.spec))]);
    let trash: Vec<_> = names(&fixture.generations())
        .into_iter()
        .filter(|name| name.starts_with(TRASH_PREFIX))
        .collect();
    assert_eq!(trash.len(), 1);
    assert_eq!(read_text(fixture.generations().join(&trash[0]).join("lib/app.jar")), "app");
    // The unchanged files of the new content and of the trash share their blobs.
    assert_eq!(link_count(&second.home.join("lib/util.jar")).unwrap(), 3);
}

#[test]
fn a_recent_generation_stays_and_the_build_takes_the_next_index() {
    let fixture = Fixture::new("");
    let first = fixture.materialize().unwrap();
    fixture.change("app 2", "v5:second");
    let second = fixture.materialize_with_grace(LONG_GRACE).unwrap();
    assert!(second.built);
    assert_eq!(second.home, fixture.generation(1));
    assert_eq!(read_text(first.home.join("lib/app.jar")), "app");
    assert_eq!(read_text(second.home.join("lib/app.jar")), "app 2");

    // Each fingerprint finds its own index again.
    fixture.change("app", "v5:first");
    let again = fixture.materialize_with_grace(LONG_GRACE).unwrap();
    assert!(!again.built);
    assert_eq!(again.home, fixture.generation(0));
    fixture.change("app 2", "v5:second");
    let again = fixture.materialize_with_grace(LONG_GRACE).unwrap();
    assert!(!again.built);
    assert_eq!(again.home, fixture.generation(1));
}

#[cfg(unix)]
#[test]
fn a_held_generation_stays_and_the_build_takes_the_next_index() {
    let fixture = Fixture::new("");
    let first = fixture.materialize().unwrap();
    let jar = fs::File::open(first.home.join("lib/app.jar")).unwrap();
    fixture.change("app 2", "v5:second");
    let second = fixture.materialize().unwrap();
    drop(jar);
    assert_eq!(second.home, fixture.generation(1));
    assert_eq!(read_text(first.home.join("lib/app.jar")), "app");
    assert_eq!(read_text(second.home.join("lib/app.jar")), "app 2");
}

#[test]
fn a_failed_build_keeps_the_old_content() {
    let fixture = Fixture::new("");
    let first = fixture.materialize().unwrap();
    fixture.change("app 2", "v5:second");
    fixture.rebuild_source("lib/util.jar", "a rebuild after the layout");
    let error = format!("{:#}", fixture.materialize().unwrap_err());
    assert!(error.contains("changed while the launch copied it"), "{error}");
    assert_eq!(read_text(first.home.join("lib/app.jar")), "app");
    assert_eq!(read_text(first.home.join(COMPLETE_FILE)), "v5:first");
    assert_eq!(generation_names(&fixture), [format!("{}-0", generation_key(&fixture.spec))]);
}

#[test]
fn a_start_touches_the_used_file_again() {
    let fixture = Fixture::new("");
    let first = fixture.materialize().unwrap();
    let used = first.home.join(USED_FILE);
    age(&used, Duration::from_hours(2));
    fixture.materialize().unwrap();
    let modified = fs::metadata(&used).unwrap().modified().unwrap();
    assert!(modified.elapsed().unwrap() < Duration::from_hours(1));
}

#[test]
fn parallel_starts_with_two_fingerprints_take_two_indices() {
    let fixture = Fixture::new("");
    let specs: Vec<_> = ["v5:a", "v5:b"]
        .iter()
        .map(|fingerprint| {
            let mut spec = fixture.spec.clone();
            spec.fingerprint = fixture
                .directory
                .path()
                .join(format!("{}.fingerprint", fingerprint.replace(':', "-")));
            write_file(&spec.fingerprint, fingerprint);
            spec
        })
        .collect();
    let homes: Vec<_> = thread::scope(|scope| {
        #[expect(clippy::needless_collect, reason = "every start runs before the first join")]
        let starts: Vec<_> = specs
            .iter()
            .map(|spec| scope.spawn(|| materialize_with_grace(spec, fixture.root(), &fixture.store(), LONG_GRACE).unwrap()))
            .collect();
        starts.into_iter().map(|start| start.join().unwrap()).collect()
    });
    let mut places: Vec<_> = homes.iter().map(|home| home.home.clone()).collect();
    places.sort();
    assert_eq!(places, [fixture.generation(0), fixture.generation(1)]);
    assert_eq!(read_text(homes[0].home.join(COMPLETE_FILE)), "v5:a");
    assert_eq!(read_text(homes[1].home.join(COMPLETE_FILE)), "v5:b");
}

#[test]
fn two_checkouts_have_their_own_generations_and_share_the_blobs() {
    let fixture = Fixture::new("");
    let first = fixture.materialize().unwrap();
    let mut other = fixture.spec.clone();
    other.workspace = fixture.directory.path().join("other-checkout");
    fs::create_dir_all(&other.workspace).unwrap();
    let second = materialize_with_grace(&other, fixture.root(), &fixture.store(), Duration::ZERO).unwrap();
    assert!(second.built);
    assert_ne!(second.home, first.home);
    assert_ne!(generation_key(&other), generation_key(&fixture.spec));
    assert_eq!(link_count(&second.home.join("lib/util.jar")).unwrap(), 3);
}

#[test]
fn a_key_is_short_base36_and_names_the_checkout_and_the_target() {
    let fixture = Fixture::new("");
    let key = generation_key(&fixture.spec);
    assert!(key.len() <= 13, "{key}");
    assert!(key.bytes().all(|byte| byte.is_ascii_lowercase() || byte.is_ascii_digit()), "{key}");
    let mut other = fixture.spec;
    other.target = "//build:idea2".to_owned();
    assert_ne!(generation_key(&other), key);
}

#[test]
fn a_generation_name_is_a_key_and_an_index() {
    assert_eq!(parse_name("1a2b-0"), Some(("1a2b", 0)));
    assert_eq!(parse_name("1a2b-12"), Some(("1a2b", 12)));
    assert_eq!(parse_name("v5-first-flat"), None);
    assert_eq!(parse_name("v5-first-Contents"), None);
    assert_eq!(parse_name(".trash-1-1"), None);
    assert_eq!(parse_name("1a2b.tmp-1-2"), None);
    assert_eq!(parse_name("1a2b.lock"), None);
}

#[test]
fn a_source_that_differs_from_its_hash_fails() {
    let fixture = Fixture::new("");
    fixture.rebuild_source("lib/app.jar", "a rebuild after the layout");
    let error = format!("{:#}", fixture.materialize().unwrap_err());
    assert!(error.contains("cannot place lib/app.jar"), "{error}");
    assert!(error.contains("changed while the launch copied it"), "{error}");
    assert!(!fixture.generation(0).exists());
    // The failed start leaves no staging directory.
    assert_eq!(generation_names(&fixture), Vec::<String>::new());
}

#[test]
fn a_layout_file_without_a_hash_fails() {
    let fixture = Fixture::new("");
    fixture.edit_layout(|layout| {
        layout.files.iter_mut().find(|file| file.path == "lib/util.jar").unwrap().hash = None;
    });
    let error = format!("{:#}", fixture.materialize().unwrap_err());
    assert!(error.contains("has no hash for lib/util.jar. Build the target again"), "{error}");
}

#[test]
fn parallel_starts_build_one_generation() {
    let fixture = Fixture::new("");
    let homes: Vec<_> = thread::scope(|scope| {
        #[expect(clippy::needless_collect, reason = "every start runs before the first join")]
        let starts: Vec<_> = (0..4).map(|_| scope.spawn(|| fixture.materialize().unwrap())).collect();
        starts.into_iter().map(|start| start.join().unwrap()).collect()
    });
    assert!(homes.iter().all(|home| home.home == homes[0].home));
    assert_eq!(generation_names(&fixture), [format!("{}-0", generation_key(&fixture.spec))]);
    assert_eq!(read_text(homes[0].home.join("lib/app.jar")), "app");
}

#[test]
fn the_vm_options_file_is_named_by_its_content_and_names_the_repository() {
    let fixture = Fixture::new("");
    let first = fixture.materialize().unwrap();
    let text = read_text(&first.vm_options_file);
    let repository = first.home.join("modules/module-descriptors.dat");
    assert_eq!(
        text,
        format!("-Xmx2g\n-Dintellij.platform.runtime.repository.path={}\n", repository.display())
    );

    // The same target with other flags keeps the generation and gets its own file on the no-op start.
    let mut other = fixture.spec.clone();
    other.vm_options = fixture.directory.path().join("other.vmoptions");
    write_file(&other.vm_options, "-Didea.config.path=/other/config");
    let second = materialize_with_grace(&other, fixture.root(), &fixture.store(), Duration::ZERO).unwrap();
    assert!(!second.built);
    assert_eq!(second.home, first.home);
    assert_ne!(second.vm_options_file, first.vm_options_file);
    assert!(read_text(&second.vm_options_file).starts_with("-Didea.config.path=/other/config\n-Dintellij"));
    assert_eq!(read_text(&first.vm_options_file), text);
}

#[test]
fn a_target_without_the_repository_line_gets_the_flags_alone() {
    let mut fixture = Fixture::new("");
    fixture.spec.runtime_module_repository = false;
    let home = fixture.materialize().unwrap();
    assert_eq!(read_text(&home.vm_options_file), "-Xmx2g\n");
}

#[test]
fn a_target_that_asks_for_a_missing_repository_fails() {
    let mut fixture = Fixture::new("");
    fixture.spec.files.remove("modules/module-descriptors.dat");
    fixture.edit_layout(|layout| layout.files.retain(|file| !file.path.starts_with("modules")));
    let error = format!("{:#}", fixture.materialize().unwrap_err());
    assert!(error.contains("the home has no modules/module-descriptors.dat"), "{error}");
}

#[test]
fn a_path_longer_than_the_limit_fails() {
    let error = format!("{:#}", check_path_length(Path::new("C:/a/very/long/path"), Some(10)).unwrap_err());
    assert!(error.contains("has 19 characters, more than 10"), "{error}");
    assert!(error.contains("INTELLIJ_DEV_HOME_ROOT"), "{error}");
    check_path_length(Path::new("C:/a/very/long/path"), None).unwrap();
}

/// The names of the next `count` temporary entries of this process with `stem`. The other tests of the process take
/// counter values too, so a window of many names covers the entry that the next start creates.
fn next_temporary_names(stem: &str, count: u64) -> Vec<String> {
    let first = next_temporary_counter();
    (first..first + count).map(|counter| temporary_name(stem, counter)).collect()
}

/// A crashed start of a process with this process id linked its temporary vmoptions file to the published file and
/// left it. The next start with other flags writes a new file, and the published file keeps its text.
#[test]
fn a_leftover_vmoptions_temporary_does_not_change_a_published_file() {
    let fixture = Fixture::new("");
    let first = fixture.materialize().unwrap();
    let text = read_text(&first.vm_options_file);
    let generation = first.vm_options_file.parent().unwrap();
    let leftovers = next_temporary_names("vmoptions", 1024);
    for name in &leftovers {
        fs::hard_link(&first.vm_options_file, generation.join(name)).unwrap();
    }

    let mut other = fixture.spec.clone();
    other.vm_options = fixture.directory.path().join("other.vmoptions");
    write_file(&other.vm_options, "-Didea.config.path=/other/config");
    let second = materialize_with_grace(&other, fixture.root(), &fixture.store(), Duration::ZERO).unwrap();
    assert_ne!(second.vm_options_file, first.vm_options_file);
    assert!(read_text(&second.vm_options_file).starts_with("-Didea.config.path=/other/config\n"));
    assert_eq!(read_text(&first.vm_options_file), text);
    for name in &leftovers {
        assert_eq!(read_text(generation.join(name)), text, "{name}");
    }
}

/// A crashed start of a process with this process id left a temporary blob in the store. The next start copies its
/// blobs to other names and succeeds.
#[test]
fn a_leftover_store_temporary_does_not_fail_a_start() {
    let fixture = Fixture::new("");
    let store = fixture.root().join(STORE_DIR);
    let leftovers = next_temporary_names("", 1024);
    for name in &leftovers {
        write_file(store.join(name), "leftover");
    }

    let home = fixture.materialize().unwrap();
    assert_eq!(read_text(home.home.join("lib/app.jar")), "app");
    for name in &leftovers {
        assert_eq!(read_text(store.join(name)), "leftover", "{name}");
    }
}

/// A crashed start of a process with this process id left the staging directory of the generation. The next start
/// stages the generation in another directory and succeeds.
#[test]
fn a_leftover_staging_directory_does_not_fail_a_start() {
    let fixture = Fixture::new("");
    let generations = fixture.root().join(GENERATIONS_DIR);
    let leftovers = next_temporary_names(&generation_key(&fixture.spec), 1024);
    for name in &leftovers {
        write_file(generations.join(name).join("lib/app.jar"), "leftover");
    }

    let home = fixture.materialize().unwrap();
    assert_eq!(home.home, fixture.generation(0));
    assert_eq!(read_text(home.home.join("lib/app.jar")), "app");
    for name in &leftovers {
        assert_eq!(read_text(generations.join(name).join("lib/app.jar")), "leftover", "{name}");
    }
}
