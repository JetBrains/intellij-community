// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
use jetbrains_fswatcher::{Event, Scope, WatchSessionRx, WatchSessionTx, Watcher, WatcherApi};
use std::collections::{HashMap, HashSet, VecDeque};
use std::ffi::CStr;
use std::fs;
use std::os::raw::c_char;
use std::path::{Path, PathBuf};
use std::ptr;
use std::slice;
use std::sync::{Arc, Mutex, MutexGuard};

const EVENT_PATH_DIRTY: u8 = 1;
const EVENT_RESET: u8 = 2;
const EVENT_RESET_ALL: u8 = 3;
const EVENT_DIRTY_DIRECTORY: u8 = 4;

/// Holds one watcher session for the Java bridge.
pub struct NativeWatcher {
    watcher: Arc<Watcher>,
    tx: Mutex<Option<WatchSessionTx<'static>>>,
    rx: Mutex<Option<WatchSessionRx<'static>>>,
    roots: Mutex<HashMap<PathBuf, Scope>>,
    event_source_paths: Mutex<HashSet<PathBuf>>,
    pending_events: Mutex<VecDeque<(u8, Vec<u8>)>>,
}

/// Creates a watcher session for the Java bridge.
#[unsafe(no_mangle)]
pub extern "C" fn fsw_create() -> *mut NativeWatcher {
  guard(None, create_watcher).unwrap_or(ptr::null_mut())
}

/// Sets recursive and flat roots and marks roots that need manual refresh.
///
/// # Safety
/// The root arrays and output bitmaps must remain valid for the duration of this call.
/// Each bitmap must have at least `(root_count + 7) / 8` bytes.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn fsw_set_roots_bitmap(
  handle: *mut NativeWatcher,
  recursive: *const *const c_char,
  recursive_count: usize,
  flat: *const *const c_char,
  flat_count: usize,
  manual_recursive_roots: *mut u8,
  manual_flat_roots: *mut u8,
) -> isize {
  let Some(handle) = (unsafe { handle.as_ref() }) else {
    return -1;
  };
  if (recursive_count > 0 && recursive.is_null()) || (flat_count > 0 && flat.is_null()) {
    return -1;
  }
  let recursive = if recursive_count == 0 {
    &[]
  } else {
    unsafe { slice::from_raw_parts(recursive, recursive_count) }
  };
  let flat = if flat_count == 0 {
    &[]
  } else {
    unsafe { slice::from_raw_parts(flat, flat_count) }
  };
  let recursive_bitmap_size = recursive_count.div_ceil(8);
  let flat_bitmap_size = flat_count.div_ceil(8);
  if (recursive_bitmap_size > 0 && manual_recursive_roots.is_null()) || (flat_bitmap_size > 0 && manual_flat_roots.is_null()) {
    return -1;
  }
  unsafe {
    if recursive_bitmap_size > 0 {
      ptr::write_bytes(manual_recursive_roots, 0, recursive_bitmap_size);
    }
    if flat_bitmap_size > 0 {
      ptr::write_bytes(manual_flat_roots, 0, flat_bitmap_size);
    }
  }
  guard(-1, || unsafe {
    set_watch_roots(handle, recursive, flat, manual_recursive_roots, manual_flat_roots)
  })
}

/// Blocks until the next event and copies its UTF-8 path into the supplied buffer.
///
/// # Safety
/// The handle and output buffers must be valid, and the handle must not be destroyed during this call.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn fsw_next_event(
  handle: *mut NativeWatcher,
  event_type: *mut u8,
  event_path: *mut u8,
  event_path_capacity: usize,
) -> isize {
  let Some(handle) = (unsafe { handle.as_ref() }) else {
    return -1;
  };
  if event_type.is_null() || (event_path_capacity > 0 && event_path.is_null()) {
    return -1;
  }

  let Some((kind, path)) = guard(None, || next_event(handle)) else {
    return -1;
  };
  if path.len() > event_path_capacity {
    let path_length = path.len();
    lock(&handle.pending_events).push_front((kind, path));
    return path_length as isize;
  }

  unsafe {
    *event_type = kind;
    if !path.is_empty() {
      ptr::copy_nonoverlapping(path.as_ptr(), event_path, path.len());
    }
  }
  path.len() as isize
}

/// Closes the event stream and wakes the event reader.
///
/// # Safety
/// The handle must come from `fsw_create` and must not be destroyed during this call.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn fsw_request_stop(handle: *mut NativeWatcher) {
  let Some(handle) = (unsafe { handle.as_ref() }) else {
    return;
  };
  guard((), || {
    let _roots = lock(&handle.roots);
    let tx = lock(&handle.tx).take();
    drop(tx);
    lock(&handle.pending_events).clear();
  });
}

/// Destroys the session after the Java event reader has stopped.
///
/// # Safety
/// The handle must come from `fsw_create`, and no watcher calls may remain in progress.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn fsw_destroy(handle: *mut NativeWatcher) {
  if handle.is_null() {
    return;
  }
  let handle = unsafe { Box::from_raw(handle) };
  guard((), move || {
    let NativeWatcher {
      watcher, tx, rx, ..
    } = *handle;
    drop(tx);
    drop(rx);
    if let Ok(watcher) = Arc::try_unwrap(watcher) {
      let _ = watcher.shutdown_and_join();
    }
  });
}

fn guard<T>(default: T, operation: impl FnOnce() -> T) -> T {
  std::panic::catch_unwind(std::panic::AssertUnwindSafe(operation)).unwrap_or_else(|payload| {
    std::mem::forget(payload);
    default
  })
}

fn create_watcher() -> Option<*mut NativeWatcher> {
    let watcher = Arc::new(Watcher::create_default().ok()?);
    watcher.set_event_source_paths(&[]).ok()?;
    let (tx, rx) = watcher.clone().session().split();
    let handle = NativeWatcher {
        watcher,
        tx: Mutex::new(Some(tx)),
        rx: Mutex::new(Some(rx)),
        roots: Mutex::new(HashMap::new()),
        event_source_paths: Mutex::new(HashSet::new()),
        pending_events: Mutex::new(VecDeque::new()),
    };
    Some(Box::into_raw(Box::new(handle)))
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
  mutex
    .lock()
    .unwrap_or_else(|poisoned| poisoned.into_inner())
}

unsafe fn set_watch_roots(
    handle: &NativeWatcher,
    recursive: &[*const c_char],
    flat: &[*const c_char],
    manual_recursive_roots: *mut u8,
    manual_flat_roots: *mut u8,
) -> isize {
    let recursive = copy_paths(recursive)
        .enumerate()
        .map(|(index, path)| (manual_recursive_roots, index, path, Scope::Recursive));
    let flat = copy_paths(flat)
        .enumerate()
        .map(|(index, path)| (manual_flat_roots, index, path, Scope::DirectChildren));
    let mut desired = HashMap::new();
    let mut event_source_paths_set = HashSet::new();
    for (bitmap, index, path, scope) in recursive.chain(flat) {
        let Some(path) = path else {
            unsafe { mark_manual_root(bitmap, index) };
            continue;
        };
        #[cfg(target_os = "linux")]
        if matches!(scope, Scope::Recursive) && path == Path::new("/") {
            unsafe { mark_manual_root(bitmap, index) };
            continue;
        }
        let Some(event_source_path) = event_source_path(&path) else {
            unsafe { mark_manual_root(bitmap, index) };
            continue;
        };
        event_source_paths_set.insert(event_source_path);
        match scope {
            Scope::Recursive => {
                desired.insert(path, scope);
            }
            Scope::DirectChildren => {
                desired.entry(path).or_insert(scope);
            }
        }
    }
    let mut event_source_paths = event_source_paths_set.iter().cloned().collect::<Vec<_>>();
    event_source_paths.sort();

    let mut roots = lock(&handle.roots);
    let mut current_event_source_paths = lock(&handle.event_source_paths);
    let tx = lock(&handle.tx);
    let Some(tx) = tx.as_ref() else {
        return -1;
    };

    if *current_event_source_paths != event_source_paths_set {
        if handle.watcher.set_event_source_paths(&event_source_paths).is_err() {
            return -1;
        }
        *current_event_source_paths = event_source_paths_set;
    }

    let roots_to_remove = roots
        .iter()
        .filter_map(|(path, scope)| (desired.get(path) != Some(scope)).then_some(path.clone()))
        .collect::<Vec<_>>();
    for path in &roots_to_remove {
        tx.remove_watches(path);
    }
    for (path, scope) in &desired {
        if roots.get(path) != Some(scope) || roots_to_remove.iter().any(|removed_path| path.starts_with(removed_path)) {
            tx.add_watch_root(path, *scope);
        }
    }
    *roots = desired;

    0
}

fn copy_paths(paths: &[*const c_char]) -> impl Iterator<Item = Option<PathBuf>> + '_ {
  paths.iter().map(|path| {
    if path.is_null() {
      return None;
    }
    let path = unsafe { CStr::from_ptr(*path) }.to_str().ok()?;
    Some(PathBuf::from(path))
  })
}

unsafe fn mark_manual_root(bitmap: *mut u8, index: usize) {
    unsafe { *bitmap.add(index / 8) |= 1u8 << (index % 8) };
}

fn event_source_path(path: &Path) -> Option<PathBuf> {
  if !path.is_absolute() {
    return None;
  }

  let mut ancestor = path;
  loop {
    match fs::metadata(ancestor) {
      Ok(metadata) if metadata.is_dir() => return fs::canonicalize(ancestor).ok(),
      Ok(metadata) if ancestor == path && metadata.is_file() => {
        return fs::canonicalize(ancestor.parent()?).ok();
      }
      Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
        let parent = ancestor.parent()?;
        if parent == ancestor {
          return None;
        }
        ancestor = parent;
      }
      _ => return None,
    }
  }
}

fn next_event(handle: &NativeWatcher) -> Option<(u8, Vec<u8>)> {
  loop {
    if let Some(event) = lock(&handle.pending_events).pop_front() {
      return Some(event);
    }

    let event = {
      let mut rx = lock(&handle.rx);
      let rx = rx.as_mut()?;
      rx.next_event_blocking()?
    };
    let event = match event {
      Ok(Event::Dirty { path, .. }) => {
        let path = strip_trailing_separator(path);
        changed_event(handle, &path)
      }
      Ok(Event::Removed { path }) => {
        let path = strip_trailing_separator(path);
        changed_event(handle, &path)
      }
      Ok(Event::Rescan { path }) => {
        let path = strip_trailing_separator(path);
        let events = rescan_events(handle, &path);
        lock(&handle.pending_events).extend(events);
        None
      }
      Err(_) => Some((EVENT_RESET_ALL, Vec::new())),
    };
    if event.is_some() {
      return event;
    }
  }
}

// jetbrains-fswatcher reports an event on a watch root with a trailing separator
fn strip_trailing_separator(path: PathBuf) -> PathBuf {
  path.components().collect()
}

fn changed_event(handle: &NativeWatcher, path: &Path) -> Option<(u8, Vec<u8>)> {
  let roots = lock(&handle.roots);
  let is_watched = roots.iter().any(|(root, scope)| {
    if *scope == Scope::Recursive {
      path.starts_with(root)
    } else {
      path == root || path.parent() == Some(root)
    }
  });
  if is_watched {
    Some((EVENT_PATH_DIRTY, path.to_string_lossy().as_bytes().to_vec()))
  } else {
    None
  }
}

fn rescan_events(handle: &NativeWatcher, path: &Path) -> Vec<(u8, Vec<u8>)> {
  let roots = lock(&handle.roots);
  let mut events = HashSet::new();
  for (root, scope) in roots.iter() {
    if *scope == Scope::Recursive {
      if path.starts_with(root) {
        events.insert((EVENT_RESET, path.to_path_buf()));
      } else if root.starts_with(path) {
        events.insert((EVENT_RESET, root.clone()));
      }
    } else if root.starts_with(path) {
      events.insert((EVENT_DIRTY_DIRECTORY, root.clone()));
    } else if path.parent() == Some(root) {
      events.insert((EVENT_PATH_DIRTY, path.to_path_buf()));
    }
  }
  encode_events(events)
}

fn encode_events(events: HashSet<(u8, PathBuf)>) -> Vec<(u8, Vec<u8>)> {
  let mut events = events.into_iter().collect::<Vec<_>>();
  events.sort();
  events
    .into_iter()
    .map(|(event_type, path)| (event_type, path.to_string_lossy().as_bytes().to_vec()))
    .collect()
}
