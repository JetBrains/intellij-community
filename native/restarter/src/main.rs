// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::{env, io, process};
use std::error::Error;
use std::io::ErrorKind;

#[cfg(target_os = "windows")]
use {
    windows::Win32::System::Threading::{OpenProcess, WaitForSingleObject, PROCESS_SYNCHRONIZE, INFINITE},
    windows::Win32::Foundation::{CloseHandle, WAIT_OBJECT_0, ERROR_INVALID_PARAMETER},
};

#[cfg(target_family = "unix")]
use std::os::unix::process::CommandExt;

mod logger;

type Result<T> = std::result::Result<T, Box<dyn Error>>;

fn main() {
    let args = env::args().collect::<Vec<String>>();
    if args.len() < 4 {
        println!("usage: {} <pid> (n_args args ...)+", args[0]);
        process::exit(1);
    }

    let mut log = logger::Logger::init();
    log.info(&format!("args: {:?}", args));
    log.info(&format!("CWD: {:?}", env::current_dir()));

    if let Err(e) = process_args(&args, &mut log) {
        log.error(&format!("{}", e));
        process::exit(1);
    }
}

fn process_args(args: &[String], log: &mut logger::Logger) -> Result<()> {
    let pid = args[1].parse::<i32>()?;
    if pid as u32 == process::id() {
        return Err(Box::new(io::Error::new(ErrorKind::InvalidInput, "Cannot wait for itself")));
    }

    let mut commands = Vec::<&[String]>::new();
    let mut arg_idx = 2;
    while arg_idx < args.len() {
        let arg_n = args[arg_idx].parse::<usize>()?;
        if arg_n == 0 || arg_idx + arg_n >= args.len() {
            return Err(Box::new(io::Error::new(ErrorKind::InvalidInput, format!("unexpected '{}' at {}", arg_n, arg_idx))));
        }
        arg_idx += 1;
        commands.push(&args[arg_idx .. arg_idx + arg_n]);
        arg_idx += arg_n;
    }

    log.info(&format!("waiting for {}", pid));
    wait_for_process_exit(pid)?;

    let last_idx = commands.len() - 1;
    for (i, command) in commands.iter().enumerate() {
        if i != last_idx {
            run_command(command, log)?;
        } else {
            exec_command(command, log)?;
        }
    }

    Ok(())
}

#[cfg(target_os = "windows")]
fn wait_for_process_exit(pid: i32) -> Result<()> {
    let result = unsafe { OpenProcess(PROCESS_SYNCHRONIZE, false, pid as u32) };
    if let Err(e) = &result {
        if e.code() == ERROR_INVALID_PARAMETER.into() {
            return Ok(());
        }
    }
    let handle = result?;
    let event = unsafe { WaitForSingleObject(handle, INFINITE) };
    unsafe { CloseHandle(handle) }?;
    if event != WAIT_OBJECT_0 {
        return Err(Box::new(io::Error::new(ErrorKind::Other, format!("WaitForSingleObject: {event:?}"))));
    }
    Ok(())
}

#[cfg(target_family = "unix")]
fn wait_for_process_exit(pid: i32) -> Result<()> {
    let delay = std::time::Duration::from_millis(100);
    while unsafe { libc::getppid() } == pid {
        std::thread::sleep(delay);
    }
    Ok(())
}

fn run_command(command: &[String], log: &mut logger::Logger) -> Result<()> {
    log.info(&format!("running: {:?}", command));
    let output = process::Command::new(&command[0]).args(&command[1..]).output()?;
    log.info(&format!("finished, {}", output.status));
    log.info(&format!("stdout: {}", format_output(&output.stdout)));
    log.info(&format!("stderr: {}", format_output(&output.stderr)));
    Ok(())
}

fn format_output(bytes: &[u8]) -> String {
    let full = String::from_utf8_lossy(bytes);
    let trimmed = full.trim();
    if trimmed.is_empty() { String::from("-") } else { String::from("\n") + trimmed }
}

#[cfg(target_os = "windows")]
fn exec_command(command: &[String], log: &mut logger::Logger) -> Result<()> {
    log.info(&format!("spawning: {:?}", command));
    let child = process::Command::new(&command[0]).args(&command[1..]).spawn()?;
    log.info(&format!("pid={}", child.id()));
    Ok(())
}

#[cfg(all(target_family = "unix", not(target_os = "macos")))]
fn exec_command(command: &[String], log: &mut logger::Logger) -> Result<()> {
    log.info(&format!("exec-ing: {:?}", command));
    Err(Box::new(
        process::Command::new(&command[0])
            .args(&command[1..])
            .exec(),
    ))
}

#[cfg(target_os = "macos")]
fn exec_command(command: &[String], log: &mut logger::Logger) -> Result<()> {
    log.info(&format!("exec-ing with disclaimed responsibility: {:?}", command));
    let err = match exec_disclaimed(command) {
        Err(e) => e,
        Ok(()) => io::Error::new(
            ErrorKind::Other,
            "posix_spawnp with POSIX_SPAWN_SETEXEC returned unexpectedly",
        ),
    };
    log.info(&format!("cannot exec with disclaimed responsibility ({}), falling back to exec: {:?}", err, command));
    Err(Box::new(
        process::Command::new(&command[0])
            .args(&command[1..])
            .exec(),
    ))
}

#[cfg(target_os = "macos")]
fn exec_disclaimed(command: &[String]) -> io::Result<()> {
    use std::ffi::CString;
    use std::os::unix::ffi::{OsStrExt, OsStringExt};
    use std::ptr;

    type SetDisclaim = unsafe extern "C" fn(*mut libc::posix_spawnattr_t, libc::c_int) -> libc::c_int;

    fn check(code: libc::c_int) -> io::Result<()> {
        if code == 0 {
            Ok(())
        } else {
            Err(io::Error::from_raw_os_error(code))
        }
    }

    // A private function of libSystem since macOS 10.14. A lookup at run time keeps the binary loadable without it.
    let symbol = unsafe {
        libc::dlsym(libc::RTLD_DEFAULT, b"responsibility_spawnattrs_setdisclaim\0".as_ptr().cast())
    };
    if symbol.is_null() {
        return Err(io::Error::new(ErrorKind::Unsupported, "responsibility_spawnattrs_setdisclaim is not available"));
    }
    let set_disclaim: SetDisclaim = unsafe { std::mem::transmute(symbol) };

    let mut argv = Vec::with_capacity(command.len() + 1);
    for arg in command {
        argv.push(CString::new(arg.as_bytes())?.into_raw());
    }
    argv.push(ptr::null_mut());

    let mut envp = Vec::new();
    for (name, value) in env::vars_os() {
        let mut entry = name.into_vec();
        entry.push(b'=');
        entry.extend_from_slice(value.as_bytes());
        envp.push(CString::new(entry)?.into_raw());
    }
    envp.push(ptr::null_mut());

    let mut attr: libc::posix_spawnattr_t = ptr::null_mut();
    check(unsafe { libc::posix_spawnattr_init(&mut attr) })?;
    let result = (|| -> io::Result<()> {
        // Like `std::process::Command`, the child gets the default action of `SIGPIPE` and an empty signal mask.
        let mut default_signals: libc::sigset_t = 0;
        let mut signal_mask: libc::sigset_t = 0;
        unsafe {
            libc::sigemptyset(&mut default_signals);
            libc::sigaddset(&mut default_signals, libc::SIGPIPE);
            libc::sigemptyset(&mut signal_mask);
        }
        check(unsafe { libc::posix_spawnattr_setsigdefault(&mut attr, &default_signals) })?;
        check(unsafe { libc::posix_spawnattr_setsigmask(&mut attr, &signal_mask) })?;
        let flags = (libc::POSIX_SPAWN_SETEXEC
            | libc::POSIX_SPAWN_SETSIGDEF
            | libc::POSIX_SPAWN_SETSIGMASK) as libc::c_short;
        check(unsafe { libc::posix_spawnattr_setflags(&mut attr, flags) })?;
        check(unsafe { set_disclaim(&mut attr, 1) })?;

        check(unsafe {
            libc::posix_spawnp(
                ptr::null_mut(),
                argv[0],
                ptr::null(),
                &attr,
                argv.as_ptr(),
                envp.as_ptr(),
            )
        })?;
        Ok(())
    })();
    unsafe { libc::posix_spawnattr_destroy(&mut attr) };
    result
}
