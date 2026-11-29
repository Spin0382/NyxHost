//! serverbox_core: spawns game servers into their own process group and stops the
//! whole group with killpg, replacing the shell-wrapper + /proc walk the Kotlin
//! ProcessHost needed because Android does not expose Process.pid().
//!
//! The JVM side (com.serverbox.engine.Core) loads this as libserverbox_core.so.

use std::collections::HashMap;
use std::io::{BufRead, BufReader, Read, Write};
use std::os::unix::process::CommandExt;
use std::process::{Child, ChildStdin, Command, Stdio};
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::mpsc::Sender;
use std::sync::{Arc, Condvar, LazyLock, Mutex, OnceLock};
use std::sync::PoisonError;
use std::thread;
use std::path::Path;
use std::time::Duration;

pub mod model;
pub mod repo;
pub mod http;
pub mod deb;
pub mod playit;
pub mod import;

use repo::Repository;

use jni::objects::{JClass, JObject, JObjectArray, JString, JValue};
use jni::{JNIEnv, JavaVM};

/// One live server process. The reaper thread stores the exit code here and wakes
/// `stop_process`; stdin is kept so commands can be written after spawn.
struct Proc {
    stdin: Mutex<ChildStdin>,
    reaped: Mutex<Option<i32>>,
    cond: Condvar,
}

static PROCS: LazyLock<Mutex<HashMap<i32, Arc<Proc>>>> = LazyLock::new(|| Mutex::new(HashMap::new()));
static JVM: OnceLock<JavaVM> = OnceLock::new();
static SHUTTING_DOWN: AtomicBool = AtomicBool::new(false);

// --- server index repositories (opaque handles for the Kotlin facade) --------

static REPOS: LazyLock<Mutex<HashMap<i64, Arc<Mutex<Repository>>>>> =
    LazyLock::new(|| Mutex::new(HashMap::new()));
static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);

fn repo(handle: i64) -> Option<Arc<Mutex<Repository>>> {
    REPOS.lock().unwrap_or_else(PoisonError::into_inner).get(&handle).cloned()
}

pub struct SpawnSpec {
    pub argv: Vec<String>,
    pub work_dir: String,
    pub env: Vec<(String, String)>,
}

/// Spawns [spec] as a group leader (`process_group(0)`), so the whole tree dies
/// with one `killpg`. Output lines arrive on [lines] (is_error, batch); exit once
/// on [exit] (pid, code). Returns the pid.
pub fn spawn_process(
    spec: SpawnSpec,
    lines: Sender<(bool, Vec<String>)>,
    exit: Sender<(i32, i32)>,
) -> std::io::Result<i32> {
    let mut command = Command::new(&spec.argv[0]);
    command
        .args(&spec.argv[1..])
        .current_dir(&spec.work_dir)
        .envs(spec.env)
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .stdin(Stdio::piped())
        .process_group(0);
    let mut child: Child = command.spawn()?;
    let pid = child.id() as i32;

    let proc = Arc::new(Proc {
        stdin: Mutex::new(child.stdin.take().expect("stdin piped")),
        reaped: Mutex::new(None),
        cond: Condvar::new(),
    });
    PROCS.lock().unwrap().insert(pid, proc.clone());

    let mut pumps = Vec::new();
    for (stream, is_error) in [
        (child.stdout.take().map(|s| Box::new(s) as Box<dyn Read + Send>), false),
        (child.stderr.take().map(|s| Box::new(s) as Box<dyn Read + Send>), true),
    ] {
        let reader = BufReader::new(stream.expect("stream piped"));
        let lines = lines.clone();
        pumps.push(
            thread::Builder::new()
                .name(format!("serverbox-pump-{pid}"))
                .spawn(move || pump_lines(reader, is_error, lines))
                .expect("spawn pumper"),
        );
    }

    // Reaper: exactly one blocking waitpid per process; everyone else waits on the condvar.
    // It joins the pumpers first, so every line precedes the exit notification.
    thread::Builder::new()
        .name(format!("serverbox-reap-{pid}"))
        .spawn(move || {
            let code = waitpid_blocking(pid);
            for handle in pumps {
                let _ = handle.join();
            }
            let entry = PROCS.lock().unwrap().remove(&pid);
            if let Some(proc) = entry {
                *proc.reaped.lock().unwrap() = Some(code);
                proc.cond.notify_all();
            }
            exit.send((pid, code)).ok();
        })
        .expect("spawn reaper");

    Ok(pid)
}

/// Writes one command line to the server's stdin. False when the pipe is gone.
pub fn write_stdin(pid: i32, line: &str) -> bool {
    let proc = {
        let map = PROCS.lock().unwrap();
        map.get(&pid).cloned()
    };
    let Some(proc) = proc else { return false };
    let mut stdin = proc.stdin.lock().unwrap();
    stdin.write_all(line.as_bytes()).is_ok()
        && stdin.write_all(b"\n").is_ok()
        && stdin.flush().is_ok()
}

/// TERM to the whole group, 5 s grace, then KILL. Returns once the process is reaped.
pub fn stop_process(pid: i32) {
    let proc = {
        let map = PROCS.lock().unwrap();
        map.get(&pid).cloned()
    };
    let Some(proc) = proc else { return };

    unsafe { libc::killpg(pid, libc::SIGTERM) };
    let (reaped, _) = proc
        .cond
        .wait_timeout_while(
            proc.reaped.lock().unwrap(),
            Duration::from_secs(5),
            |code| code.is_none(),
        )
        .unwrap();
    if reaped.is_none() {
        unsafe { libc::killpg(pid, libc::SIGKILL) };
        let reaped = proc
            .cond
            .wait_while(proc.reaped.lock().unwrap(), |code| code.is_none())
            .unwrap();
        // The reaper always stores a code before notifying; this cannot stay None.
        assert!(reaped.is_some());
    }
}

fn waitpid_blocking(pid: i32) -> i32 {
    loop {
        let mut status = 0;
        let ret = unsafe { libc::waitpid(pid, &mut status, 0) };
        if ret == pid {
            if libc::WIFEXITED(status) {
                return libc::WEXITSTATUS(status);
            }
            if libc::WIFSIGNALED(status) {
                return 128 + libc::WTERMSIG(status);
            }
            return -1;
        }
        if ret < 0 && errno() == libc::EINTR {
            continue;
        }
        return -1;
    }
}

fn errno() -> i32 {
    std::io::Error::last_os_error().raw_os_error().unwrap_or(0)
}

/// Mirrors the old Kotlin pump: emit one line at once, hold a burst until it ends
/// (a read that blocked) or reaches 64 lines.
fn pump_lines(
    mut reader: BufReader<Box<dyn Read + Send>>,
    is_error: bool,
    lines: Sender<(bool, Vec<String>)>,
) {
    let mut batch: Vec<String> = Vec::new();
    loop {
        let mut line = String::new();
        match reader.read_line(&mut line) {
            Ok(0) => break, // EOF
            Ok(_) => {}
            Err(_) => break, // stream closed when the process died
        }
        if line.ends_with('\n') {
            line.pop();
            if line.ends_with('\r') {
                line.pop();
            }
        }
        batch.push(line);
        // Java's Reader.ready(): a burst keeps bytes in the reader buffer; once it
        // drains, flush what we hold so a lone line shows up at once.
        if batch.len() >= 64 || reader.buffer().is_empty() {
            lines.send((is_error, std::mem::take(&mut batch))).ok();
        }
    }
    if !batch.is_empty() {
        lines.send((is_error, batch)).ok();
    }
}

// --- JNI ---------------------------------------------------------------------

/// # Safety
/// Called by the JVM; `env` and the references are valid for the call.
#[no_mangle]
pub extern "system" fn Java_com_serverbox_engine_Core_nativeStart<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    argv: JObjectArray<'local>,
    work_dir: JString<'local>,
    env_keys: JObjectArray<'local>,
    env_values: JObjectArray<'local>,
    listener: JObject<'local>,
) -> i32 {
    catch_unwind_jni(&mut env, |env| {
        let vm = env.get_java_vm()?;
        let _ = JVM.set(vm);

        let work_dir: String = env.get_string(&work_dir)?.into();
        let argv = string_array(env, &argv)?;
        if argv.is_empty() {
            env.throw_new("java/lang/IllegalArgumentException", "Comando vacío")?;
            return Ok(-1);
        }
        let keys = string_array(env, &env_keys)?;
        let values = string_array(env, &env_values)?;
        let env_pairs: Vec<(String, String)> = keys.into_iter().zip(values.into_iter()).collect();

        let listener = env.new_global_ref(listener)?;

        let (lines_tx, lines_rx) = std::sync::mpsc::channel::<(bool, Vec<String>)>();
        let lines_listener = listener.clone();
        thread::Builder::new()
            .name("serverbox-jni-lines".to_string())
            .spawn(move || {
                let Ok(guard) = JVM.get().expect("jvm set").attach_current_thread() else {
                    return;
                };
                let mut env = guard;
                while let Ok((is_error, batch)) = lines_rx.recv() {
                    if SHUTTING_DOWN.load(Ordering::Relaxed) {
                        break;
                    }
                    // One failed callback (a Java exception, a full ref table) used to kill
                    // this thread, and then no console line or exit ever reached the app again.
                    if call_on_lines(&mut env, &lines_listener, is_error, batch).is_err() {
                        let _ = env.exception_clear();
                    }
                }
            })
            .expect("spawn jni lines");

        let (exit_tx, exit_rx) = std::sync::mpsc::channel::<(i32, i32)>();
        thread::Builder::new()
            .name("serverbox-jni-exit".to_string())
            .spawn(move || {
                let Ok(guard) = JVM.get().expect("jvm set").attach_current_thread() else {
                    return;
                };
                let mut env = guard;
                while let Ok((pid, code)) = exit_rx.recv() {
                    if SHUTTING_DOWN.load(Ordering::Relaxed) {
                        break;
                    }
                    // Same as the lines thread: a single failure must not silence exits
                    // for good, because the UI would keep showing the server as running.
                    if call_on_exit(&mut env, &listener, pid, code).is_err() {
                        let _ = env.exception_clear();
                    }
                }
            })
            .expect("spawn jni exit");

        match spawn_process(
            SpawnSpec { argv, work_dir, env: env_pairs },
            lines_tx,
            exit_tx,
        ) {
            Ok(pid) => Ok(pid),
            Err(err) => {
                env.throw_new("java/lang/RuntimeException", &err.to_string())?;
                Ok(-1)
            }
        }
    })
    .unwrap_or(-1)
}

/// # Safety
/// Called by the JVM; `env` is valid for the call.
#[no_mangle]
pub extern "system" fn Java_com_serverbox_engine_Core_nativeWriteStdin<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    pid: i32,
    line: JString<'local>,
) -> bool {
    catch_unwind_jni(&mut env, |env| {
        let line: String = env.get_string(&line)?.into();
        Ok(write_stdin(pid, &line))
    })
    .unwrap_or(false)
}

/// # Safety
/// Called by the JVM; `env` is valid for the call.
#[no_mangle]
pub extern "system" fn Java_com_serverbox_engine_Core_nativeStop<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    pid: i32,
) {
    let _: Option<()> = catch_unwind_jni(&mut env, |_env| {
        stop_process(pid);
        Ok(())
    });
}

fn string_array(env: &mut JNIEnv, array: &JObjectArray) -> jni::errors::Result<Vec<String>> {
    let len = env.get_array_length(array)?;
    let mut out = Vec::with_capacity(len as usize);
    for i in 0..len {
        let element = env.get_object_array_element(array, i)?;
        let element: JString = element.into();
        out.push(env.get_string(&element)?.into());
    }
    Ok(out)
}

fn call_on_lines(
    env: &mut JNIEnv,
    listener: &JObject,
    is_error: bool,
    batch: Vec<String>,
) -> jni::errors::Result<()> {
    let array: JObjectArray = env.new_object_array(
        batch.len() as i32,
        "java/lang/String",
        JObject::null(),
    )?;
    for (index, line) in batch.iter().enumerate() {
        let element: JObject = env.new_string(line)?.into();
        env.set_object_array_element(&array, index as i32, element)?;
    }
    let array: JObject = array.into();
    env.call_method(
        listener,
        "onLines",
        "(Z[Ljava/lang/String;)V",
        &[JValue::Bool(is_error as u8), JValue::Object(&array)],
    )?;
    Ok(())
}

fn call_on_exit(env: &mut JNIEnv, listener: &JObject, pid: i32, code: i32) -> jni::errors::Result<()> {
    env.call_method(
        listener,
        "onExit",
        "(II)V",
        &[JValue::Int(pid), JValue::Int(code)],
    )?;
    Ok(())
}

fn catch_unwind_jni<T>(
    env: &mut JNIEnv,
    body: impl FnOnce(&mut JNIEnv) -> jni::errors::Result<T>,
) -> Option<T> {
    let result =
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| body(env))).ok()?;
    result.ok()
}

// --- repository JNI ---------------------------------------------------------

fn throw(env: &mut JNIEnv, msg: &str) -> jni::errors::Result<()> {
    env.throw_new("java/lang/RuntimeException", msg)
}

/// A panic (or a JNI failure) surfaced as a catchable exception when none is pending.
fn fail_without_jni(env: &mut JNIEnv) {
    if !env.exception_check().unwrap_or(true) {
        let _ = throw(env, "Fallo interno en el núcleo nativo");
    }
}

/// # Safety
/// Called by the JVM; `env` is valid for the call.
#[no_mangle]
pub extern "system" fn Java_com_serverbox_engine_Core_nativeRepoOpen<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
) -> i64 {
    catch_unwind_jni(&mut env, |env| {
        let path: String = env.get_string(&path)?.into();
        let repository = match Repository::open(Path::new(&path)) {
            Ok(r) => r,
            Err(e) => {
                throw(env, &format!("No se pudo abrir {path}: {e}"))?;
                return Ok(0i64);
            }
        };
        let handle = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        REPOS
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .insert(handle, Arc::new(Mutex::new(repository)));
        Ok(handle)
    })
    .unwrap_or(0)
}

/// # Safety
/// Called by the JVM; `env` is valid for the call.
#[no_mangle]
pub extern "system" fn Java_com_serverbox_engine_Core_nativeRepoList<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: i64,
) -> JString<'local> {
    let json = catch_unwind_jni(&mut env, |env| {
        let Some(repository) = repo(handle) else {
            throw(env, "Repositorio cerrado")?;
            return Ok(String::new());
        };
        let list = repository.lock().unwrap_or_else(PoisonError::into_inner).list();
        match serde_json::to_string(&list) {
            Ok(j) => Ok(j),
            Err(e) => {
                throw(env, &e.to_string())?;
                Ok(String::new())
            }
        }
    })
    .unwrap_or_default();
    return env.new_string(&json).expect("repo list");
}

/// # Safety
/// Called by the JVM; `env` is valid for the call.
#[no_mangle]
pub extern "system" fn Java_com_serverbox_engine_Core_nativeRepoStageSave<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: i64,
    config_json: JString<'local>,
) {
    catch_unwind_jni(&mut env, |env| {
        let config_json: String = env.get_string(&config_json)?.into();
        let Some(repository) = repo(handle) else {
            throw(env, "Repositorio cerrado")?;
            return Ok(());
        };
        let config = match serde_json::from_str::<model::ServerConfig>(&config_json) {
            Ok(c) => c,
            Err(e) => {
                throw(env, &format!("Configuración inválida: {e}"))?;
                return Ok(());
            }
        };
        if let Err(e) = repository.lock().unwrap_or_else(PoisonError::into_inner).stage_save(config) {
            throw(env, &e)?;
        }
        Ok(())
    });
}

/// # Safety
/// Called by the JVM; `env` is valid for the call.
#[no_mangle]
pub extern "system" fn Java_com_serverbox_engine_Core_nativeRepoFlush<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: i64,
) {
    catch_unwind_jni(&mut env, |env| {
        let Some(repository) = repo(handle) else {
            throw(env, "Repositorio cerrado")?;
            return Ok(());
        };
        if let Err(e) = repository.lock().unwrap_or_else(PoisonError::into_inner).flush() {
            throw(env, &e)?;
        }
        Ok(())
    });
}

/// # Safety
/// Called by the JVM; `env` is valid for the call.
#[no_mangle]
pub extern "system" fn Java_com_serverbox_engine_Core_nativeRepoDelete<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: i64,
    id: JString<'local>,
) {
    catch_unwind_jni(&mut env, |env| {
        let id: String = env.get_string(&id)?.into();
        let Some(repository) = repo(handle) else {
            throw(env, "Repositorio cerrado")?;
            return Ok(());
        };
        if let Err(e) = repository.lock().unwrap_or_else(PoisonError::into_inner).delete(&id) {
            throw(env, &e)?;
        }
        Ok(())
    });
}

// --- http JNI ----------------------------------------------------------------

/// # Safety
/// Called by the JVM; `env` is valid for the call.
#[no_mangle]
pub extern "system" fn Java_com_serverbox_engine_Core_nativeHttpGet<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    url: JString<'local>,
) -> jni::sys::jstring {
    let outcome = catch_unwind_jni(&mut env, |env| {
        let url: String = env.get_string(&url)?.into();
        Ok(http::get_text(&url))
    });
    match outcome {
        Some(Ok(body)) => match env.new_string(body) {
            Ok(string) => string.into_raw(),
            Err(_) => std::ptr::null_mut(),
        },
        // Throwing first and then calling JNI with a pending exception aborts the VM
        // (CheckJNI), so every failure path returns null instead.
        Some(Err(message)) => {
            let _ = throw(&mut env, &message);
            std::ptr::null_mut()
        }
        None => {
            fail_without_jni(&mut env);
            std::ptr::null_mut()
        }
    }
}

/// # Safety
/// Called by the JVM; `env` is valid for the call.
#[no_mangle]
pub extern "system" fn Java_com_serverbox_engine_Core_nativeHttpGetBytes<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    url: JString<'local>,
) -> jni::sys::jbyteArray {
    let outcome = catch_unwind_jni(&mut env, |env| {
        let url: String = env.get_string(&url)?.into();
        Ok(http::get_bytes(&url))
    });
    match outcome {
        Some(Ok(bytes)) => match env.byte_array_from_slice(&bytes) {
            Ok(array) => array.into_raw(),
            Err(_) => std::ptr::null_mut(),
        },
        Some(Err(message)) => {
            let _ = throw(&mut env, &message);
            std::ptr::null_mut()
        }
        None => {
            fail_without_jni(&mut env);
            std::ptr::null_mut()
        }
    }
}

/// # Safety
/// Called by the JVM; `env` is valid for the call.
#[no_mangle]
pub extern "system" fn Java_com_serverbox_engine_Core_nativeHttpDownload<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    url: JString<'local>,
    dest: JString<'local>,
    expected_hash: JString<'local>,
    algorithm: JString<'local>,
    expected_size: i64,
    listener: JObject<'local>,
) {
    catch_unwind_jni(&mut env, |env| {
        let url: String = env.get_string(&url)?.into();
        let dest: String = env.get_string(&dest)?.into();
        let expected_hash: String = env.get_string(&expected_hash)?.into();
        let algorithm: String = env.get_string(&algorithm)?.into();
        let result = http::download(
            &url,
            Path::new(&dest),
            &expected_hash,
            &algorithm,
            expected_size,
            &mut |fraction| {
                let _ = env.call_method(&listener, "onProgress", "(F)V", &[JValue::Float(fraction)]);
            },
        );
        if let Err(err) = result {
            throw(env, &err)?;
        }
        Ok(())
    });
}

// --- deb JNI ----------------------------------------------------------------

/// # Safety
/// Called by the JVM; `env` is valid for the call.
#[no_mangle]
pub extern "system" fn Java_com_serverbox_engine_Core_nativeDebExtract<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    deb_path: JString<'local>,
    prefix_path: JString<'local>,
) -> i64 {
    catch_unwind_jni(&mut env, |env| {
        let deb: String = env.get_string(&deb_path)?.into();
        let prefix: String = env.get_string(&prefix_path)?.into();
        match deb::extract(Path::new(&deb), Path::new(&prefix)) {
            Ok(written) => Ok(written as i64),
            Err(message) => {
                throw(env, &message)?;
                Ok(-1i64)
            }
        }
    })
    .unwrap_or(-1)
}

// --- playit JNI --------------------------------------------------------------

/// Returns the tunnel address or `null` (no exception) when there is none yet.
///
/// # Safety
/// Called by the JVM; `env` is valid for the call.
#[no_mangle]
pub extern "system" fn Java_com_serverbox_engine_Core_nativePlayitAddress<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    raw: JString<'local>,
) -> jni::sys::jstring {
    let outcome = catch_unwind_jni(&mut env, |env| {
        let raw: String = env.get_string(&raw)?.into();
        Ok(playit::address(&raw))
    });
    match outcome {
        Some(Some(found)) => match env.new_string(found) {
            Ok(found) => found.into_raw(),
            Err(_) => std::ptr::null_mut(),
        },
        Some(None) => std::ptr::null_mut(),
        None => {
            fail_without_jni(&mut env);
            std::ptr::null_mut()
        }
    }
}

// --- SAF import JNI ----------------------------------------------------------

/// Takes ownership of `fd` (Kotlin called `detachFd`) and returns the bytes copied.
///
/// # Safety
/// Called by the JVM; `env` is valid for the call.
#[no_mangle]
pub extern "system" fn Java_com_serverbox_engine_Core_nativeImportFd<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    fd: i32,
    dest_path: JString<'local>,
) -> i64 {
    catch_unwind_jni(&mut env, |env| {
        let dest: String = env.get_string(&dest_path)?.into();
        match import::import_fd(fd, Path::new(&dest)) {
            Ok(bytes) => Ok(bytes as i64),
            Err(message) => {
                throw(env, &message)?;
                Ok(-1i64)
            }
        }
    })
    .unwrap_or(-1)
}

// --- tests -------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::mpsc;
    use std::time::Instant;

    fn spec(script: &str) -> SpawnSpec {
        SpawnSpec {
            argv: vec!["sh".into(), "-c".into(), script.into()],
            work_dir: "/tmp".into(),
            env: vec![],
        }
    }

    #[test]
    fn pumps_stdout_stderr_and_reports_exit() {
        let (lines_tx, lines_rx) = mpsc::channel();
        let (exit_tx, exit_rx) = mpsc::channel();
        let pid = spawn_process(
            spec("printf 'uno\\ndos\\n'; printf 'boom\\n' >&2"),
            lines_tx,
            exit_tx,
        )
        .unwrap();
        assert!(pid > 0);

        let mut stdout = Vec::new();
        let mut stderr = Vec::new();
        let deadline = Instant::now() + Duration::from_secs(10);
        while (stdout.is_empty() || stderr.is_empty()) && Instant::now() < deadline {
            if let Ok((is_error, batch)) = lines_rx.recv_timeout(Duration::from_millis(200)) {
                if is_error {
                    stderr.extend(batch);
                } else {
                    stdout.extend(batch);
                }
            }
        }
        assert!(stdout.contains(&"uno".to_string()));
        assert!(stdout.contains(&"dos".to_string()));
        assert!(stderr.contains(&"boom".to_string()));
        assert_eq!(exit_rx.recv_timeout(Duration::from_secs(10)).unwrap().1, 0);
    }

    #[test]
    fn stdin_reaches_the_child() {
        let (lines_tx, lines_rx) = mpsc::channel();
        let (exit_tx, exit_rx) = mpsc::channel();
        let pid = spawn_process(spec("read line; printf 'eco:%s\\n' \"$line\""), lines_tx, exit_tx)
            .unwrap();
        assert!(write_stdin(pid, "hola mundo"));
        let deadline = Instant::now() + Duration::from_secs(10);
        let mut seen = false;
        while !seen && Instant::now() < deadline {
            if let Ok((_, batch)) = lines_rx.recv_timeout(Duration::from_millis(200)) {
                seen |= batch.iter().any(|line| line == "eco:hola mundo");
            }
        }
        assert!(seen, "el eco nunca llegó");
        assert_eq!(exit_rx.recv_timeout(Duration::from_secs(10)).unwrap().1, 0);
    }

    #[test]
    fn stop_kills_the_whole_group() {
        let (lines_tx, lines_rx) = mpsc::channel();
        let (exit_tx, exit_rx) = mpsc::channel();
        // The shell stays alive waiting for sleep, just like a run.sh wrapper.
        let pid = spawn_process(spec("sleep 30 & echo $!; wait"), lines_tx, exit_tx).unwrap();

        let mut child: i32 = 0;
        let deadline = Instant::now() + Duration::from_secs(10);
        while child == 0 && Instant::now() < deadline {
            if let Ok((_, batch)) = lines_rx.recv_timeout(Duration::from_millis(100)) {
                child = batch
                    .iter()
                    .find_map(|line| line.trim().parse::<i32>().ok())
                    .unwrap_or(0);
            }
        }
        assert!(child > 0, "el shell no imprimió el pid del hijo");
        assert!(std::path::Path::new(&format!("/proc/{child}")).exists());

        stop_process(pid);
        let (_, code) = exit_rx.recv_timeout(Duration::from_secs(12)).unwrap();
        assert_ne!(code, 0, "el shell no debería haber terminado limpio");
        // El hijo puede quedar un instante como zombie hasta que init lo cosecha.
        let deadline = Instant::now() + Duration::from_secs(5);
        while std::path::Path::new(&format!("/proc/{child}")).exists()
            && Instant::now() < deadline
        {
            thread::sleep(Duration::from_millis(50));
        }
        assert!(
            !std::path::Path::new(&format!("/proc/{child}")).exists(),
            "el hijo sobrevivió al killpg"
        );
    }
}
