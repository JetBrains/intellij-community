use std::collections::VecDeque;

use notify::{Error, RecursiveMode, UpdatePathsError, Watcher, WatcherKind};
use pretty_assertions::assert_eq;

use super::*;

#[derive(Debug, PartialEq, Eq)]
enum Op {
    Watch(PathBuf),
    Unwatch(PathBuf),
}

impl Op {
    fn from_path_op(op: &PathOp) -> Self {
        match op {
            PathOp::Watch(path, _) => Self::Watch(path.clone()),
            PathOp::Unwatch(path) => Self::Unwatch(path.clone()),
            _ => panic!("unexpected PathOp variant: {op:?}"),
        }
    }
}

type BatchAnswer = Box<dyn FnMut(Vec<PathOp>) -> Option<UpdatePathsError> + Send>;

/// A watcher double that serves `update_paths` calls from a queue of scripted answers.
#[derive(Default)]
struct BatchWatcher {
    batches: Vec<Vec<Op>>,
    answers: VecDeque<BatchAnswer>,
}

impl BatchWatcher {
    fn push_ok(&mut self) {
        self.answers.push_back(Box::new(|_| None));
    }

    fn push_err(&mut self, mut answer: impl FnMut(Vec<PathOp>) -> UpdatePathsError + Send + 'static) {
        self.answers.push_back(Box::new(move |ops| Some(answer(ops))));
    }
}

impl Watcher for BatchWatcher {
    fn new<F: notify::EventHandler>(_: F, _: notify::Config) -> notify::Result<Self> {
        Err(Error::generic("a batch watcher is made by its test"))
    }

    fn watch(&mut self, _: &Path, _: RecursiveMode) -> notify::Result<()> {
        panic!("WatchedSet::apply must call update_paths, not watch");
    }

    fn unwatch(&mut self, _: &Path) -> notify::Result<()> {
        panic!("WatchedSet::apply must call update_paths, not unwatch");
    }

    fn update_paths(&mut self, ops: Vec<PathOp>) -> Result<(), UpdatePathsError> {
        self.batches.push(ops.iter().map(Op::from_path_op).collect());
        let mut answer = self.answers.pop_front().expect("an answer for every update_paths call");
        answer(ops).map_or(Ok(()), Err)
    }

    fn kind() -> WatcherKind {
        WatcherKind::NullWatcher
    }
}

fn path(name: &str) -> PathBuf {
    PathBuf::from(name)
}

/// A clean batch with removals and additions calls `update_paths` once and returns true.
#[test]
fn a_clean_batch_updates_the_watcher_in_one_call() {
    let mut set = WatchedSet::default();
    let mut initial = BatchWatcher::default();
    initial.push_ok();
    assert!(set.apply(&mut initial, &[path("old")], 10));

    let mut watcher = BatchWatcher::default();
    watcher.push_ok();
    assert!(set.apply(&mut watcher, &[path("a"), path("b")], 10));
    assert_eq!(watcher.batches.len(), 1);
    assert_eq!(watcher.batches[0].len(), 3);
    assert_eq!(watcher.batches[0][0], Op::Unwatch(path("old")));
    let added: HashSet<PathBuf> = watcher.batches[0][1..]
        .iter()
        .map(|op| match op {
            Op::Watch(dir) => dir.clone(),
            Op::Unwatch(dir) => panic!("expected watch, got unwatch {}", dir.display()),
        })
        .collect();
    assert_eq!(added, HashSet::from([path("a"), path("b")]));
    assert_eq!(set.watched, HashSet::from([path("a"), path("b")]));
    assert!(set.refused.is_empty());

    // A repeat with the same wanted set makes no watcher call and returns false.
    assert!(!set.apply(&mut watcher, &[path("a"), path("b")], 10));
    assert_eq!(watcher.batches.len(), 1);
}

/// A mid-batch watch failure records the applied prefix, refuses `origin`, retries `remaining`, and records the tail.
#[test]
fn a_mid_batch_watch_failure_records_prefix_refuses_origin_and_retries_tail() {
    let mut set = WatchedSet::default();
    let mut watcher = BatchWatcher::default();
    watcher.push_err(|ops| {
        let mut iter = ops.into_iter();
        let _applied = iter.next().expect("the prefix op");
        let failed = iter.next().expect("the failing op");
        let remaining: Vec<PathOp> = iter.collect();
        UpdatePathsError::new(Error::generic("refused"), Some(failed), remaining)
    });
    watcher.push_ok();

    assert!(set.apply(&mut watcher, &[path("a"), path("b"), path("c")], 10));
    assert_eq!(watcher.batches.len(), 2);
    let [Op::Watch(prefix), Op::Watch(refused), Op::Watch(tail)] = &watcher.batches[0][..] else {
        panic!("expected three watch ops in the first batch: {:?}", watcher.batches[0]);
    };
    assert_eq!(watcher.batches[1], vec![Op::Watch(tail.clone())]);
    assert_eq!(set.watched, HashSet::from([prefix.clone(), tail.clone()]));
    assert_eq!(set.refused, HashSet::from([refused.clone()]));

    // The refused path is not tried again while the scans still want it.
    assert!(!set.apply(&mut watcher, &[path("a"), path("b"), path("c")], 10));
    assert_eq!(watcher.batches.len(), 2);
}

/// A batch that refuses every watch without applying any op records the refusal and returns false.
#[test]
fn a_sole_refused_watch_records_the_refusal_and_returns_false() {
    let mut set = WatchedSet::default();
    let mut watcher = BatchWatcher::default();
    watcher.push_err(|ops| {
        let failed = ops.into_iter().next().expect("the single watch op");
        UpdatePathsError::new(Error::generic("refused"), Some(failed), Vec::new())
    });

    assert!(!set.apply(&mut watcher, &[path("bad")], 10));
    assert_eq!(watcher.batches, vec![vec![Op::Watch(path("bad"))]]);
    assert!(set.watched.is_empty());
    assert_eq!(set.refused, HashSet::from([path("bad")]));
}

/// A failing unwatch removes the directory from `watched` and continues with `remaining`.
#[test]
fn a_failing_unwatch_drops_the_path_and_continues_with_remaining() {
    let mut set = WatchedSet::default();
    let mut initial = BatchWatcher::default();
    initial.push_ok();
    assert!(set.apply(&mut initial, &[path("stale")], 10));

    let mut watcher = BatchWatcher::default();
    watcher.push_err(|ops| {
        let mut iter = ops.into_iter();
        let failed = iter.next().expect("the unwatch op");
        let remaining: Vec<PathOp> = iter.collect();
        UpdatePathsError::new(Error::watch_not_found(), Some(failed), remaining)
    });
    watcher.push_ok();

    assert!(set.apply(&mut watcher, &[path("fresh")], 10));
    assert_eq!(
        watcher.batches,
        vec![
            vec![Op::Unwatch(path("stale")), Op::Watch(path("fresh"))],
            vec![Op::Watch(path("fresh"))],
        ]
    );
    assert_eq!(set.watched, HashSet::from([path("fresh")]));
    assert!(set.refused.is_empty());

    // A standalone failing unwatch forgets the path without claiming the watcher changed.
    let mut standalone = BatchWatcher::default();
    standalone.push_err(|ops| {
        let failed = ops.into_iter().next().expect("the unwatch op");
        UpdatePathsError::new(Error::watch_not_found(), Some(failed), Vec::new())
    });
    assert!(!set.apply(&mut standalone, &[], 10));
    assert_eq!(standalone.batches, vec![vec![Op::Unwatch(path("fresh"))]]);
    assert!(set.watched.is_empty());
}

/// A batch error with `origin: None` and non-empty `remaining` stops immediately and returns false.
#[test]
fn a_batch_error_without_origin_and_with_remaining_stops_and_returns_false() {
    let mut set = WatchedSet::default();
    let mut watcher = BatchWatcher::default();
    watcher.push_err(|ops| UpdatePathsError::new(Error::generic("channel closed"), None, ops));

    assert!(!set.apply(&mut watcher, &[path("a"), path("b")], 10));
    assert_eq!(watcher.batches.len(), 1);
    assert!(set.watched.is_empty());
    assert!(set.refused.is_empty());
}

/// A batch error with `origin: None` and empty `remaining` records the applied ops and stops cleanly.
#[test]
fn a_batch_error_without_origin_and_empty_remaining_records_applied_ops() {
    let mut set = WatchedSet::default();
    let mut watcher = BatchWatcher::default();
    watcher.push_err(|_| UpdatePathsError::new(Error::generic("stream restart failed"), None, Vec::new()));

    assert!(set.apply(&mut watcher, &[path("a"), path("b")], 10));
    assert_eq!(watcher.batches.len(), 1);
    assert_eq!(set.watched, HashSet::from([path("a"), path("b")]));
    assert!(set.refused.is_empty());
}

/// A buggy watcher that returns non-shrinking `remaining` with `origin: Some` terminates without looping or underflow.
#[test]
fn non_shrinking_remaining_terminates_without_looping() {
    // Case 1: remaining.len() == planned.len().
    let mut equal = WatchedSet::default();
    let mut watcher = BatchWatcher::default();
    watcher.push_err(|ops| {
        let failed = PathOp::watch_non_recursive(ops[0].as_path().to_path_buf());
        UpdatePathsError::new(Error::generic("stalled"), Some(failed), ops)
    });

    assert!(!equal.apply(&mut watcher, &[path("a"), path("b")], 10));
    assert_eq!(watcher.batches.len(), 1);
    let Op::Watch(first) = &watcher.batches[0][0] else {
        panic!("expected a watch op");
    };
    assert!(equal.watched.is_empty());
    assert_eq!(equal.refused, HashSet::from([first.clone()]));

    // Case 2: remaining.len() > planned.len().
    let mut larger = WatchedSet::default();
    let mut growing = BatchWatcher::default();
    growing.push_err(|ops| {
        let failed = PathOp::watch_non_recursive(ops[0].as_path().to_path_buf());
        let mut remaining = ops;
        remaining.push(PathOp::watch_non_recursive(path("extra")));
        UpdatePathsError::new(Error::generic("grew"), Some(failed), remaining)
    });

    assert!(!larger.apply(&mut growing, &[path("x")], 10));
    assert_eq!(growing.batches.len(), 1);
    assert!(larger.watched.is_empty());
    assert_eq!(larger.refused, HashSet::from([path("x")]));
}
