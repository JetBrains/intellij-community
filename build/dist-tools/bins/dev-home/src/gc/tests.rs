use std::fs;
use std::time::Duration;

use testkit::write_file;

use crate::gc::{Policy, STAMP_FILE, collect, is_due};
use crate::generation::{COMPLETE_FILE, GENERATIONS_DIR, Materialized, USED_FILE, generation_key};
use crate::lock::StoreLock;
use crate::store::STORE_DIR;
use crate::test_support::{Fixture, age, names};

const DAY: Duration = Duration::from_hours(24);
const HOUR: Duration = Duration::from_hours(1);

/// Ages a generation: its last use was `elapsed` ago.
fn age_generation(home: &Materialized, elapsed: Duration) {
    age(&home.home.join(USED_FILE), elapsed);
}

/// Builds the generations `v5:g0` to `v5:g<count - 1>` at the indices 0 to `count - 1`, each with another
/// `lib/app.jar`. Each start finds the earlier ones recent, so it takes the next index.
fn generations(fixture: &Fixture, count: usize) -> Vec<Materialized> {
    (0..count)
        .map(|index| {
            fixture.change(&format!("app {index}"), &format!("v5:g{index}"));
            fixture.materialize_with_grace(HOUR).unwrap()
        })
        .collect()
}

fn name(fixture: &Fixture, index: u32) -> String {
    format!("{}-{index}", generation_key(&fixture.spec))
}

#[test]
fn a_collection_deletes_old_generations_and_their_blobs() {
    let fixture = Fixture::new("");
    let homes = generations(&fixture, 3);
    // Index 0 was used 8 days ago, index 1 two days ago, index 2 an hour ago.
    for (home, elapsed) in homes.iter().zip([DAY * 8, DAY * 2, HOUR]) {
        age_generation(home, elapsed);
    }
    let blobs = names(&fixture.root().join(STORE_DIR)).len();
    let report = collect(fixture.root(), &Policy::DEFAULT).unwrap();
    let mut deleted = report.deleted_generations.clone();
    deleted.sort();
    assert_eq!(deleted, [name(&fixture, 0), name(&fixture, 1)]);
    assert!(!report.busy);
    assert_eq!(
        names(&fixture.generations()),
        [name(&fixture, 2), format!("{}.lock", generation_key(&fixture.spec))]
    );
    // `app 0`, `app 1` and the fingerprints `v5:g0` and `v5:g1` were in those generations alone.
    assert_eq!(report.deleted_blobs, 4);
    assert_eq!(names(&fixture.root().join(STORE_DIR)).len(), blobs - 4);
    assert!(fixture.root().join(STAMP_FILE).is_file());
}

#[test]
fn a_generation_at_index_0_stays_for_a_week_and_one_at_a_higher_index_for_a_day() {
    let fixture = Fixture::new("");
    let homes = generations(&fixture, 2);
    age_generation(&homes[0], DAY * 6);
    age_generation(&homes[1], HOUR * 12);
    let report = collect(fixture.root(), &Policy::DEFAULT).unwrap();
    assert_eq!(report.deleted_generations, Vec::<String>::new());
    assert!(homes[0].home.exists());
    assert!(homes[1].home.exists());
}

#[test]
fn a_collection_deletes_the_generations_of_a_checkout_that_is_gone_after_a_day() {
    let fixture = Fixture::new("");
    let homes = generations(&fixture, 2);
    fs::remove_dir_all(&fixture.spec.workspace).unwrap();
    // A checkout on a volume that is not mounted looks gone too, so a recent generation of it stays.
    let report = collect(fixture.root(), &Policy::DEFAULT).unwrap();
    assert_eq!(report.deleted_generations, Vec::<String>::new());

    for home in &homes {
        age_generation(home, DAY * 2);
    }
    let report = collect(fixture.root(), &Policy::DEFAULT).unwrap();
    assert_eq!(report.deleted_generations.len(), 2);
    // The key lock goes with the last generation of its key.
    assert_eq!(names(&fixture.generations()), Vec::<String>::new());
}

#[test]
fn a_collection_deletes_a_generation_of_the_old_form_after_a_day() {
    let fixture = Fixture::new("");
    let home = fixture.materialize().unwrap();
    let generations = fixture.root().join(GENERATIONS_DIR);
    let old = generations.join("v5-old-flat");
    write_file(old.join("lib/app.jar"), "old");
    write_file(old.join(COMPLETE_FILE), "");
    age(&old.join(COMPLETE_FILE), DAY * 2);
    // A checkout of an older writer can still use a recent one.
    let recent = generations.join("v5-recent-flat");
    write_file(recent.join(COMPLETE_FILE), "");
    let report = collect(fixture.root(), &Policy::DEFAULT).unwrap();
    assert_eq!(report.deleted_generations, ["v5-old-flat"]);
    assert!(!old.exists());
    assert!(recent.exists());
    assert!(home.home.exists());
}

#[cfg(unix)]
#[test]
fn a_held_generation_of_a_checkout_that_is_gone_stays() {
    let fixture = Fixture::new("");
    let homes = generations(&fixture, 1);
    fs::remove_dir_all(&fixture.spec.workspace).unwrap();
    age_generation(&homes[0], DAY * 2);
    let jar = fs::File::open(homes[0].home.join("lib/app.jar")).unwrap();
    let report = collect(fixture.root(), &Policy::DEFAULT).unwrap();
    drop(jar);
    assert_eq!(report.held_generations, [name(&fixture, 0)]);
    assert!(homes[0].home.exists());
}

#[test]
fn a_materialize_and_then_its_collection_delete_an_old_generation() {
    let fixture = Fixture::new("");
    let homes = generations(&fixture, 2);
    age_generation(&homes[1], DAY * 2);
    // The start released its shared lock, so the collection gets the exclusive one at once.
    let policy = Policy {
        lock_wait: Duration::ZERO,
        ..Policy::DEFAULT
    };
    let report = collect(fixture.root(), &policy).unwrap();
    assert_eq!(report.deleted_generations, [name(&fixture, 1)]);
}

#[test]
fn a_collection_gives_up_while_a_materialize_holds_the_lock() {
    let fixture = Fixture::new("");
    let homes = generations(&fixture, 2);
    age_generation(&homes[1], DAY * 2);
    let lock = StoreLock::shared(fixture.root()).unwrap();
    let policy = Policy {
        lock_wait: Duration::from_millis(100),
        ..Policy::DEFAULT
    };
    let report = collect(fixture.root(), &policy).unwrap();
    drop(lock);
    assert!(report.busy);
    assert!(homes[1].home.exists());
}

#[test]
fn the_trash_of_an_interrupted_collection_goes() {
    let fixture = Fixture::new("");
    fixture.materialize().unwrap();
    let trash = fixture.root().join(GENERATIONS_DIR).join(".trash-1-1");
    write_file(trash.join("lib/app.jar"), "app");
    collect(fixture.root(), &Policy::DEFAULT).unwrap();
    assert!(!trash.exists());
}

#[test]
fn an_old_staging_directory_goes_and_a_new_one_stays() {
    let fixture = Fixture::new("");
    fixture.materialize().unwrap();
    let generations = fixture.root().join(GENERATIONS_DIR);
    let old = generations.join("1a2b.tmp-1-1");
    let new = generations.join("1a2b.tmp-2-2");
    fs::create_dir_all(&old).unwrap();
    fs::create_dir_all(&new).unwrap();
    let policy = Policy {
        temporary_age: Duration::from_secs(60),
        ..Policy::DEFAULT
    };
    let stamp = old.join("file");
    write_file(&stamp, "");
    // A directory takes the time of its last entry change, so age it after the write.
    filetime_directory(&old, Duration::from_secs(120));
    collect(fixture.root(), &policy).unwrap();
    assert!(!old.exists());
    assert!(new.exists());
}

fn filetime_directory(directory: &std::path::Path, age: Duration) {
    let mut options = fs::OpenOptions::new();
    #[cfg(windows)]
    {
        use std::os::windows::fs::OpenOptionsExt as _;
        // Windows opens a directory only with backup semantics, and a new time needs the right to write attributes.
        const FILE_WRITE_ATTRIBUTES: u32 = 0x100;
        const FILE_FLAG_BACKUP_SEMANTICS: u32 = 0x0200_0000;
        options.access_mode(FILE_WRITE_ATTRIBUTES).custom_flags(FILE_FLAG_BACKUP_SEMANTICS);
    }
    #[cfg(not(windows))]
    options.read(true);
    let handle = options.open(directory).unwrap();
    handle.set_modified(std::time::SystemTime::now() - age).unwrap();
}

#[test]
fn a_collection_is_due_after_a_new_generation_or_a_day() {
    let fixture = Fixture::new("");
    fs::create_dir_all(fixture.root()).unwrap();
    assert!(is_due(fixture.root(), false));
    write_file(fixture.root().join(STAMP_FILE), "");
    assert!(!is_due(fixture.root(), false));
    assert!(is_due(fixture.root(), true));
    age(&fixture.root().join(STAMP_FILE), DAY * 2);
    assert!(is_due(fixture.root(), false));
}
