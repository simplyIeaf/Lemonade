use std::cell::{Cell, RefCell};
use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::rc::Rc;
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use jni::objects::{GlobalRef, JByteArray, JClass, JLongArray, JObject, JObjectArray, JString, JValue};
use jni::sys::{jboolean, jlong, jobject};
use jni::{JNIEnv, JavaVM};
use mlua::{
    Error, Function, Lua, MultiValue, Table, Thread, UserData, UserDataMethods, Value, VmState,
};
use mlua::chunk::{ChunkMode, Compiler};
use mlua::thread::ThreadStatus;

type R<T> = Result<T, String>;

const K_TABLE: i32 = 1;
const K_FUNC: i32 = 2;
const K_THREAD: i32 = 3;
const K_UDATA: i32 = 4;
const K_NATIVE: i32 = 5;
const K_YIELD: i32 = 6;
const K_ERROR: i32 = 7;
const K_CALL: i32 = 8;

const PRELUDE: &str = include_str!("prelude.luau");

fn je<T>(r: jni::errors::Result<T>) -> R<T> {
    r.map_err(|e| e.to_string())
}

fn me<T>(r: mlua::Result<T>) -> R<T> {
    r.map_err(|e| errmsg(&e))
}

fn strip_internal_frames(s: &str) -> String {
    if !s.contains("stack traceback:") {
        return s.to_string();
    }
    s.lines()
        .filter(|l| {
            let t = l.trim_start().trim_start_matches('=');
            !(t.starts_with("prelude:") || t.starts_with("require:"))
        })
        .collect::<Vec<_>>()
        .join("\n")
}

fn errmsg(e: &Error) -> String {
    match e {
        Error::RuntimeError(s) => strip_internal_frames(s),
        Error::SyntaxError { message, .. } => message.clone(),
        Error::CallbackError { cause, .. } => errmsg(cause),
        other => strip_internal_frames(&other.to_string()),
    }
}

fn now_ms() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

struct Shared {
    released: RefCell<Vec<i64>>,
    live: RefCell<HashMap<i64, u32>>,
}

impl Shared {
    fn acquire(&self, id: i64) {
        *self.live.borrow_mut().entry(id).or_insert(0) += 1;
    }

    fn drop_ref(&self, id: i64) {
        let mut live = self.live.borrow_mut();
        if let Some(n) = live.get_mut(&id) {
            *n -= 1;
            if *n == 0 {
                live.remove(&id);
                self.released.borrow_mut().push(id);
            }
        }
    }
}

struct Guard {
    id: i64,
    shared: Rc<Shared>,
}

impl Guard {
    fn new(shared: &Rc<Shared>, id: i64) -> Guard {
        shared.acquire(id);
        Guard { id, shared: shared.clone() }
    }
}

impl Drop for Guard {
    fn drop(&mut self) {
        self.shared.drop_ref(self.id);
    }
}

struct KUd {
    _guard: Guard,
    id: i64,
}

struct VmPtr(*const Vm);

const OPS: [(&str, i32); 18] = [
    ("__index", 0),
    ("__newindex", 1),
    ("__call", 2),
    ("__tostring", 3),
    ("__eq", 4),
    ("__add", 5),
    ("__sub", 6),
    ("__mul", 7),
    ("__div", 8),
    ("__mod", 9),
    ("__pow", 10),
    ("__unm", 11),
    ("__lt", 12),
    ("__le", 13),
    ("__len", 14),
    ("__concat", 15),
    ("__idiv", 16),
    ("__iter", 17),
];

impl UserData for KUd {
    fn add_methods<M: UserDataMethods<Self>>(methods: &mut M) {
        for (name, op) in OPS {
            methods.add_meta_function(name, move |lua: &Lua, args: MultiValue| meta_dispatch(lua, op, args));
        }
    }
}

fn where_prefix(lua: &Lua) -> String {
    for level in 1..40 {
        let found = lua.inspect_stack(level, |d| {
            let src = d.source();
            let name = src.short_src.map(|s| s.to_string()).unwrap_or_default();
            let internal = name.is_empty() || name == "prelude" || name == "require" || name.starts_with('[');
            match d.current_line() {
                Some(l) if !internal => Some(format!("{}:{}: ", name, l)),
                _ => None,
            }
        });
        match found {
            Some(Some(prefix)) => return prefix,
            Some(None) => continue,
            None => break,
        }
    }
    String::new()
}

fn meta_dispatch(lua: &Lua, op: i32, args: MultiValue) -> mlua::Result<MultiValue> {
    let ptr = match lua.app_data_ref::<VmPtr>() {
        Some(p) => p.0,
        None => return Err(Error::runtime("vm missing")),
    };
    let vm = unsafe { &*ptr };
    let vals = args.into_vec();
    match vm.host_call(1, op as i64, &vals) {
        Ok(Hr::Vals(v)) => Ok(MultiValue::from_vec(v)),
        Ok(Hr::Yield(_)) | Ok(Hr::Call(..)) => Err(Error::runtime("attempt to yield across a metamethod boundary")),
        Ok(Hr::Err(m)) | Err(m) => Err(Error::runtime(format!("{}{}", where_prefix(lua), m))),
    }
}

enum Hr {
    Vals(Vec<Value>),
    Yield(i64),
    Call(i64, Vec<Value>),
    Err(String),
}

struct Vm {
    lua: Lua,
    jvm: JavaVM,
    host: GlobalRef,
    cls_ref: GlobalRef,
    cls_double: GlobalRef,
    cls_bool: GlobalRef,
    cls_bytes: GlobalRef,
    cls_object: GlobalRef,
    cls_buffer: GlobalRef,
    cls_floats: GlobalRef,
    refs: RefCell<HashMap<i64, Value>>,
    next_id: Cell<i64>,
    uds: Table,
    wrap: Function,
    sent: Value,
    errs: Value,
    calls: Value,
    shared: Rc<Shared>,
    tostring: Function,
    running: Function,
    deadline: Arc<AtomicI64>,
    stopped: Arc<AtomicBool>,
}

fn jc(g: &GlobalRef) -> JClass<'static> {
    unsafe { JClass::from_raw(g.as_obj().as_raw()) }
}

impl Vm {
    fn keep(&self, v: Value) -> i64 {
        let id = self.next_id.get() + 1;
        self.next_id.set(id);
        self.refs.borrow_mut().insert(id, v);
        id
    }

    fn table(&self, id: i64) -> R<Table> {
        match self.refs.borrow().get(&id) {
            Some(Value::Table(t)) => Ok(t.clone()),
            _ => Err("invalid table reference".into()),
        }
    }

    fn func(&self, id: i64) -> R<Function> {
        match self.refs.borrow().get(&id) {
            Some(Value::Function(f)) => Ok(f.clone()),
            _ => Err("invalid function reference".into()),
        }
    }

    fn thread(&self, id: i64) -> R<Thread> {
        match self.refs.borrow().get(&id) {
            Some(Value::Thread(t)) => Ok(t.clone()),
            _ => Err("invalid thread reference".into()),
        }
    }

    fn make_ref<'a>(&self, env: &mut JNIEnv<'a>, kind: i32, id: i64) -> R<JObject<'a>> {
        je(env.new_object(&jc(&self.cls_ref), "(IJ)V", &[JValue::Int(kind), JValue::Long(id)]))
    }

    fn to_obj<'a>(&self, env: &mut JNIEnv<'a>, v: &Value) -> R<JObject<'a>> {
        match v {
            Value::Nil => Ok(JObject::null()),
            Value::Boolean(b) => je(env.new_object(&jc(&self.cls_bool), "(Z)V", &[JValue::Bool(*b as jboolean)])),
            Value::Integer(i) => je(env.new_object(&jc(&self.cls_double), "(D)V", &[JValue::Double(*i as f64)])),
            Value::Number(n) => je(env.new_object(&jc(&self.cls_double), "(D)V", &[JValue::Double(*n)])),
            Value::String(s) => {
                let arr = je(env.byte_array_from_slice(&s.as_bytes()))?;
                Ok(JObject::from(arr))
            }
            Value::Table(_) => {
                let id = self.keep(v.clone());
                self.make_ref(env, K_TABLE, id)
            }
            Value::Function(_) => {
                let id = self.keep(v.clone());
                self.make_ref(env, K_FUNC, id)
            }
            Value::Thread(_) => {
                let id = self.keep(v.clone());
                self.make_ref(env, K_THREAD, id)
            }
            Value::UserData(u) => match u.borrow::<KUd>() {
                Ok(k) => self.make_ref(env, K_UDATA, k.id),
                Err(_) => Ok(JObject::null()),
            },
            Value::Buffer(b) => {
                let arr = je(env.byte_array_from_slice(&b.to_vec()))?;
                let o = je(env.new_object(&jc(&self.cls_buffer), "([B)V", &[JValue::Object(&arr)]))?;
                je(env.delete_local_ref(arr))?;
                Ok(o)
            }
            Value::Vector(v) => {
                let arr = je(env.new_float_array(3))?;
                je(env.set_float_array_region(&arr, 0, &[v.x(), v.y(), v.z()]))?;
                Ok(JObject::from(arr))
            }
            _ => Ok(JObject::null()),
        }
    }

    fn from_obj(&self, env: &mut JNIEnv, o: &JObject) -> R<Value> {
        if o.is_null() {
            return Ok(Value::Nil);
        }
        if je(env.is_instance_of(o, &jc(&self.cls_bool)))? {
            let b = je(je(env.call_method(o, "booleanValue", "()Z", &[]))?.z())?;
            return Ok(Value::Boolean(b));
        }
        if je(env.is_instance_of(o, &jc(&self.cls_double)))? {
            let d = je(je(env.call_method(o, "doubleValue", "()D", &[]))?.d())?;
            return Ok(Value::Number(d));
        }
        if je(env.is_instance_of(o, &jc(&self.cls_bytes)))? {
            let arr = unsafe { JByteArray::from_raw(o.as_raw()) };
            let bytes = je(env.convert_byte_array(&arr))?;
            return Ok(Value::String(me(self.lua.create_string(bytes))?));
        }
        if je(env.is_instance_of(o, &jc(&self.cls_buffer)))? {
            let d = je(je(env.get_field(o, "data", "[B"))?.l())?;
            let arr = unsafe { JByteArray::from_raw(d.as_raw()) };
            let bytes = je(env.convert_byte_array(&arr))?;
            je(env.delete_local_ref(d))?;
            return Ok(Value::Buffer(me(self.lua.create_buffer(bytes))?));
        }
        if je(env.is_instance_of(o, &jc(&self.cls_floats)))? {
            let arr = unsafe { jni::objects::JFloatArray::from_raw(o.as_raw()) };
            let mut f = [0f32; 3];
            je(env.get_float_array_region(&arr, 0, &mut f))?;
            return Ok(Value::Vector(mlua::Vector::new(f[0], f[1], f[2])));
        }
        if je(env.is_instance_of(o, &jc(&self.cls_ref)))? {
            let kind = je(je(env.get_field(o, "kind", "I"))?.i())?;
            let id = je(je(env.get_field(o, "id", "J"))?.j())?;
            return match kind {
                K_TABLE | K_FUNC | K_THREAD => {
                    self.refs.borrow().get(&id).cloned().ok_or_else(|| "stale reference".to_string())
                }
                K_UDATA => self.ud_value(id),
                K_NATIVE => Ok(Value::Function(self.kfunction(id)?)),
                _ => Ok(Value::Nil),
            };
        }
        Ok(Value::Nil)
    }

    fn to_array<'a>(&self, env: &mut JNIEnv<'a>, vals: &[Value]) -> R<JObjectArray<'a>> {
        let arr = je(env.new_object_array(vals.len() as i32, &jc(&self.cls_object), JObject::null()))?;
        for (i, v) in vals.iter().enumerate() {
            let o = self.to_obj(env, v)?;
            je(env.set_object_array_element(&arr, i as i32, &o))?;
            je(env.delete_local_ref(o))?;
        }
        Ok(arr)
    }

    fn from_array(&self, env: &mut JNIEnv, arr: &JObjectArray) -> R<Vec<Value>> {
        let n = je(env.get_array_length(arr))?;
        let mut out = Vec::with_capacity(n as usize);
        for i in 0..n {
            let o = je(env.get_object_array_element(arr, i))?;
            let v = self.from_obj(env, &o)?;
            je(env.delete_local_ref(o))?;
            out.push(v);
        }
        Ok(out)
    }

    fn ud_value(&self, id: i64) -> R<Value> {
        if let Ok(Value::UserData(u)) = self.uds.raw_get::<Value>(id) {
            return Ok(Value::UserData(u));
        }
        let ud = me(self.lua.create_userdata(KUd { _guard: Guard::new(&self.shared, id), id }))?;
        me(self.uds.raw_set(id, ud.clone()))?;
        Ok(Value::UserData(ud))
    }

    fn kfunction(&self, id: i64) -> R<Function> {
        let ptr = VmPtr(self as *const Vm);
        let guard = Guard::new(&self.shared, id);
        let raw = me(self.lua.create_function(move |_, args: MultiValue| {
            let _keep = &guard;
            let vm = unsafe { &*ptr.0 };
            let vals = args.into_vec();
            let out = match vm.host_call(0, id, &vals) {
                Ok(Hr::Vals(v)) => v,
                Ok(Hr::Yield(t)) => {
                    vec![vm.sent.clone(), if t == 0 { Value::Nil } else { Value::Number(t as f64) }]
                }
                Ok(Hr::Call(t, rest)) => {
                    let mut v = vec![vm.calls.clone(), Value::Number(t as f64)];
                    v.extend(rest);
                    v
                }
                Ok(Hr::Err(m)) | Err(m) => {
                    let s = vm.lua.create_string(m.as_bytes())?;
                    vec![vm.errs.clone(), Value::String(s)]
                }
            };
            Ok(MultiValue::from_vec(out))
        }))?;
        me(self.wrap.call::<Function>(raw))
    }

    fn host_call(&self, which: u8, a: i64, args: &[Value]) -> R<Hr> {
        let mut env = je(self.jvm.attach_current_thread())?;
        let res: Result<R<Hr>, jni::errors::Error> = env.with_local_frame(32, |env| {
            let arr = match self.to_array(env, args) {
                Ok(a) => a,
                Err(e) => return Ok(Err(e)),
            };
            let out = if which == 0 {
                env.call_method(
                    &self.host,
                    "callFn",
                    "(J[Ljava/lang/Object;)[Ljava/lang/Object;",
                    &[JValue::Long(a), JValue::Object(&arr)],
                )
            } else {
                env.call_method(
                    &self.host,
                    "meta",
                    "(I[Ljava/lang/Object;)[Ljava/lang/Object;",
                    &[JValue::Int(a as i32), JValue::Object(&arr)],
                )
            };
            if env.exception_check()? {
                env.exception_clear()?;
                return Ok(Err("host exception".to_string()));
            }
            let o = out?.l()?;
            if o.is_null() {
                return Ok(Ok(Hr::Vals(Vec::new())));
            }
            let oarr = unsafe { JObjectArray::from_raw(o.as_raw()) };
            let n = env.get_array_length(&oarr)?;
            if n > 0 {
                let first = env.get_object_array_element(&oarr, 0)?;
                if !first.is_null() && env.is_instance_of(&first, &jc(&self.cls_ref))? {
                    let kind = env.get_field(&first, "kind", "I")?.i()?;
                    let id = env.get_field(&first, "id", "J")?.j()?;
                    if kind == K_YIELD {
                        return Ok(Ok(Hr::Yield(id)));
                    }
                    if kind == K_CALL {
                        let all = self.from_array(env, &oarr);
                        return Ok(all.map(|mut v| {
                            v.remove(0);
                            Hr::Call(id, v)
                        }));
                    }
                    if kind == K_ERROR {
                        let m = env.get_object_array_element(&oarr, 1)?;
                        let msg = if m.is_null() {
                            String::new()
                        } else {
                            let b = unsafe { JByteArray::from_raw(m.as_raw()) };
                            String::from_utf8_lossy(&env.convert_byte_array(&b)?).to_string()
                        };
                        return Ok(Ok(Hr::Err(msg)));
                    }
                }
            }
            Ok(self.from_array(env, &oarr).map(Hr::Vals))
        });
        match res {
            Ok(r) => r,
            Err(e) => Err(e.to_string()),
        }
    }
}

fn vm_of<'a>(h: jlong) -> &'a Vm {
    unsafe { &*(h as *const Vm) }
}

fn throw(env: &mut JNIEnv, msg: &str) {
    if !env.exception_check().unwrap_or(false) {
        let _ = env.throw_new("com/leaf/lemonade/luau/LuaError", msg);
    }
}

fn run<T>(env: &mut JNIEnv, def: T, f: impl FnOnce(&mut JNIEnv) -> R<T>) -> T {
    let r = catch_unwind(AssertUnwindSafe(|| f(env)));
    match r {
        Ok(Ok(v)) => v,
        Ok(Err(e)) => {
            throw(env, &e);
            def
        }
        Err(_) => {
            throw(env, "native panic in luau");
            def
        }
    }
}

fn find(env: &mut JNIEnv, name: &str) -> R<GlobalRef> {
    let c = je(env.find_class(name))?;
    je(env.new_global_ref(c))
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_create<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    host: JObject<'l>,
) -> jlong {
    run(&mut env, 0, |env| {
        let lua = Lua::new();
        lua.set_compiler(Compiler::new().set_optimization_level(1).set_debug_level(1));
        let jvm = je(env.get_java_vm())?;
        let host = je(env.new_global_ref(host))?;
        let cls_ref = find(env, "com/leaf/lemonade/luau/LuaRef")?;
        let cls_double = find(env, "java/lang/Double")?;
        let cls_bool = find(env, "java/lang/Boolean")?;
        let cls_bytes = find(env, "[B")?;
        let cls_object = find(env, "java/lang/Object")?;
        let cls_buffer = find(env, "com/leaf/lemonade/luau/LuaBufferBox")?;
        let cls_floats = find(env, "[F")?;

        let deadline = Arc::new(AtomicI64::new(0));
        let stopped = Arc::new(AtomicBool::new(false));
        {
            let d = deadline.clone();
            let s = stopped.clone();
            let counter = Cell::new(0u32);
            lua.set_interrupt(move |_| {
                if s.load(Ordering::Relaxed) {
                    return Err(Error::runtime("Script stopped"));
                }
                let n = counter.get().wrapping_add(1);
                counter.set(n);
                if n & 255 == 0 {
                    let dl = d.load(Ordering::Relaxed);
                    if dl != 0 && now_ms() > dl {
                        return Err(Error::runtime("Script timeout: exhausted allowed execution time"));
                    }
                }
                Ok(VmState::Continue)
            });
        }

        let globals = lua.globals();
        let coroutine: Table = me(globals.get("coroutine"))?;
        let yield_fn: Function = me(coroutine.get("yield"))?;
        let running: Function = me(coroutine.get("running"))?;
        let error_fn: Function = me(globals.get("error"))?;
        let tostring: Function = me(globals.get("tostring"))?;
        let sent = Value::Table(me(lua.create_table())?);
        let errs = Value::Table(me(lua.create_table())?);
        let calls = Value::Table(me(lua.create_table())?);
        let iskud = me(lua.create_function(|_, v: Value| {
            Ok(match v {
                Value::UserData(u) => u.is::<KUd>(),
                _ => false,
            })
        }))?;
        let (wrap, setcont): (Function, Function) =
            me(lua.load(PRELUDE).set_name("=prelude").call((sent.clone(), errs.clone(), calls.clone(), yield_fn, error_fn, iskud)))?;

        let uds = me(lua.create_table())?;
        let mt = me(lua.create_table())?;
        me(mt.set("__mode", "v"))?;
        me(uds.set_metatable(Some(mt)))?;

        let vm = Box::new(Vm {
            lua,
            jvm,
            host,
            cls_ref,
            cls_double,
            cls_bool,
            cls_bytes,
            cls_object,
            cls_buffer,
            cls_floats,
            refs: RefCell::new(HashMap::new()),
            next_id: Cell::new(0),
            uds,
            wrap,
            sent,
            errs,
            calls,
            shared: Rc::new(Shared { released: RefCell::new(Vec::new()), live: RefCell::new(HashMap::new()) }),
            tostring,
            running,
            deadline,
            stopped,
        });
        let ptr = Box::into_raw(vm);
        let vmr = unsafe { &*ptr };
        vmr.lua.set_app_data(VmPtr(ptr as *const Vm));
        let cont = vmr.kfunction(0)?;
        me(setcont.call::<()>(cont))?;
        Ok(ptr as jlong)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_destroy<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, h: jlong) {
    run(&mut env, (), |_| {
        if h != 0 {
            let b = unsafe { Box::from_raw(h as *mut Vm) };
            b.stopped.store(true, Ordering::Relaxed);
            drop(b);
        }
        Ok(())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_setDeadline<'l>(
    _env: JNIEnv<'l>,
    _c: JClass<'l>,
    h: jlong,
    ms: jlong,
) {
    vm_of(h).deadline.store(ms, Ordering::Relaxed);
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_setStopped<'l>(
    _env: JNIEnv<'l>,
    _c: JClass<'l>,
    h: jlong,
    s: jboolean,
) {
    vm_of(h).stopped.store(s != 0, Ordering::Relaxed);
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_now<'l>(_env: JNIEnv<'l>, _c: JClass<'l>) -> jlong {
    now_ms()
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_globals<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, h: jlong) -> jlong {
    run(&mut env, 0, |_| {
        let vm = vm_of(h);
        Ok(vm.keep(Value::Table(vm.lua.globals())))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_newTable<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, h: jlong) -> jlong {
    run(&mut env, 0, |_| {
        let vm = vm_of(h);
        let t = me(vm.lua.create_table())?;
        Ok(vm.keep(Value::Table(t)))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_tget<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    h: jlong,
    id: jlong,
    key: JObject<'l>,
    raw: jboolean,
) -> jobject {
    run(&mut env, std::ptr::null_mut(), |env| {
        let vm = vm_of(h);
        let t = vm.table(id)?;
        let k = vm.from_obj(env, &key)?;
        let v: Value = if raw != 0 { me(t.raw_get(k))? } else { me(t.get(k))? };
        Ok(vm.to_obj(env, &v)?.into_raw())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_tset<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    h: jlong,
    id: jlong,
    key: JObject<'l>,
    val: JObject<'l>,
    raw: jboolean,
) {
    run(&mut env, (), |env| {
        let vm = vm_of(h);
        let t = vm.table(id)?;
        let k = vm.from_obj(env, &key)?;
        let v = vm.from_obj(env, &val)?;
        if raw != 0 {
            me(t.raw_set(k, v))
        } else {
            me(t.set(k, v))
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_tlen<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, h: jlong, id: jlong) -> jlong {
    run(&mut env, 0, |_| Ok(vm_of(h).table(id)?.raw_len() as jlong))
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_tpairs<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    h: jlong,
    id: jlong,
) -> jobject {
    run(&mut env, std::ptr::null_mut(), |env| {
        let vm = vm_of(h);
        let t = vm.table(id)?;
        let mut flat: Vec<Value> = Vec::new();
        me(t.for_each::<Value, Value>(|k, v| {
            flat.push(k);
            flat.push(v);
            Ok(())
        }))?;
        Ok(vm.to_array(env, &flat)?.into_raw())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_tsetmeta<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    h: jlong,
    id: jlong,
    mid: jlong,
) {
    run(&mut env, (), |_| {
        let vm = vm_of(h);
        let t = vm.table(id)?;
        let m = if mid == 0 { None } else { Some(vm.table(mid)?) };
        me(t.set_metatable(m))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_tgetmeta<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    h: jlong,
    id: jlong,
) -> jobject {
    run(&mut env, std::ptr::null_mut(), |env| {
        let vm = vm_of(h);
        let t = vm.table(id)?;
        let v = match t.metatable() {
            Some(m) => Value::Table(m),
            None => Value::Nil,
        };
        Ok(vm.to_obj(env, &v)?.into_raw())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_call<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    h: jlong,
    id: jlong,
    args: JObjectArray<'l>,
) -> jobject {
    run(&mut env, std::ptr::null_mut(), |env| {
        let vm = vm_of(h);
        let f = vm.func(id)?;
        let a = vm.from_array(env, &args)?;
        let out: MultiValue = me(f.call(MultiValue::from_vec(a)))?;
        Ok(vm.to_array(env, &out.into_vec())?.into_raw())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_newThread<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    h: jlong,
    fo: JObject<'l>,
) -> jlong {
    run(&mut env, 0, |env| {
        let vm = vm_of(h);
        let f = match vm.from_obj(env, &fo)? {
            Value::Function(f) => f,
            _ => return Err("function expected".to_string()),
        };
        let t = me(vm.lua.create_thread(f))?;
        Ok(vm.keep(Value::Thread(t)))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_resume<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    h: jlong,
    id: jlong,
    args: JObjectArray<'l>,
) -> jobject {
    run(&mut env, std::ptr::null_mut(), |env| {
        let vm = vm_of(h);
        let th = vm.thread(id)?;
        let a = vm.from_array(env, &args)?;
        let mut out: Vec<Value> = Vec::new();
        if th.status() != ThreadStatus::Resumable {
            out.push(Value::Boolean(false));
            out.push(Value::String(me(vm.lua.create_string("cannot resume non-suspended coroutine"))?));
        } else {
            match th.resume::<MultiValue>(MultiValue::from_vec(a)) {
                Ok(v) => {
                    out.push(Value::Boolean(true));
                    out.extend(v.into_vec());
                }
                Err(e) => {
                    out.push(Value::Boolean(false));
                    out.push(Value::String(me(vm.lua.create_string(errmsg(&e)))?));
                }
            }
        }
        Ok(vm.to_array(env, &out)?.into_raw())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_pointer<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    h: jlong,
    id: jlong,
) -> jlong {
    run(&mut env, 0, |_| {
        let vm = vm_of(h);
        Ok(vm.refs.borrow().get(&id).map(|v| v.to_pointer() as usize as jlong).unwrap_or(0))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_status<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    h: jlong,
    id: jlong,
) -> jlong {
    run(&mut env, 3, |_| {
        let th = vm_of(h).thread(id)?;
        Ok(match th.status() {
            ThreadStatus::Resumable => 0,
            ThreadStatus::Running => 1,
            ThreadStatus::Normal => 2,
            _ => 3,
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_closeThread<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    h: jlong,
    id: jlong,
) {
    run(&mut env, (), |_| {
        let vm = vm_of(h);
        let th = vm.thread(id)?;
        let g = vm.lua.globals();
        let co: Table = me(g.get("coroutine"))?;
        let close: Function = me(co.get("close"))?;
        let _ = close.call::<MultiValue>(th);
        Ok(())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_running<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, h: jlong) -> jobject {
    run(&mut env, std::ptr::null_mut(), |env| {
        let vm = vm_of(h);
        let r: MultiValue = me(vm.running.call(()))?;
        let v = r.into_vec();
        let is_main = matches!(v.get(1), Some(Value::Boolean(true)));
        if is_main {
            return Ok(std::ptr::null_mut());
        }
        match v.first() {
            Some(t @ Value::Thread(_)) => Ok(vm.to_obj(env, t)?.into_raw()),
            _ => Ok(std::ptr::null_mut()),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_load<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    h: jlong,
    src: JByteArray<'l>,
    name: JString<'l>,
    envid: jlong,
) -> jobject {
    run(&mut env, std::ptr::null_mut(), |env| {
        let vm = vm_of(h);
        let bytes = je(env.convert_byte_array(&src))?;
        let nm: String = je(env.get_string(&name))?.into();
        let mut chunk = vm.lua.load(bytes).set_name(format!("={}", nm)).set_mode(ChunkMode::Text);
        if envid != 0 {
            chunk = chunk.set_environment(vm.table(envid)?);
        }
        let f = me(chunk.into_function())?;
        Ok(vm.to_obj(env, &Value::Function(f))?.into_raw())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_release<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    h: jlong,
    ids: JLongArray<'l>,
) {
    run(&mut env, (), |env| {
        let vm = vm_of(h);
        let n = je(env.get_array_length(&ids))? as usize;
        let mut buf = vec![0i64; n];
        je(env.get_long_array_region(&ids, 0, &mut buf))?;
        let mut refs = vm.refs.borrow_mut();
        for id in buf {
            refs.remove(&id);
        }
        Ok(())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_drain<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, h: jlong) -> jobject {
    run(&mut env, std::ptr::null_mut(), |env| {
        let vm = vm_of(h);
        let ids: Vec<i64> = vm.shared.released.borrow_mut().drain(..).filter(|i| *i >= 0).collect();
        let arr = je(env.new_long_array(ids.len() as i32))?;
        je(env.set_long_array_region(&arr, 0, &ids))?;
        Ok(arr.into_raw())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_tostr<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    h: jlong,
    v: JObject<'l>,
) -> jobject {
    run(&mut env, std::ptr::null_mut(), |env| {
        let vm = vm_of(h);
        let val = vm.from_obj(env, &v)?;
        let s: mlua::String = me(vm.tostring.call(val))?;
        let arr = je(env.byte_array_from_slice(&s.as_bytes()))?;
        Ok(arr.into_raw())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_rawEq<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    h: jlong,
    a: JObject<'l>,
    b: JObject<'l>,
) -> jboolean {
    run(&mut env, 0, |env| {
        let vm = vm_of(h);
        let x = vm.from_obj(env, &a)?;
        let y = vm.from_obj(env, &b)?;
        Ok((x == y) as jboolean)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_memory<'l>(_env: JNIEnv<'l>, _c: JClass<'l>, h: jlong) -> jlong {
    vm_of(h).lua.used_memory() as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_gc<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, h: jlong) {
    run(&mut env, (), |_| {
        let _ = vm_of(h).lua.gc_collect();
        Ok(())
    })
}

thread_local! {
    static SCRATCH: Lua = {
        let l = Lua::new();
        l.set_compiler(Compiler::new().set_optimization_level(0).set_debug_level(0));
        l
    };
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_check<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    src: JByteArray<'l>,
    name: JString<'l>,
) -> jobject {
    run(&mut env, std::ptr::null_mut(), |env| {
        let bytes = je(env.convert_byte_array(&src))?;
        let nm: String = je(env.get_string(&name))?.into();
        let res = SCRATCH.with(|l| {
            l.load(bytes).set_name(format!("={}", nm)).set_mode(ChunkMode::Text).into_function().map(|_| ())
        });
        match res {
            Ok(()) => Ok(std::ptr::null_mut()),
            Err(e) => {
                let s = je(env.new_string(errmsg(&e)))?;
                Ok(s.into_raw())
            }
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_hash<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    alg: jni::sys::jint,
    data: JByteArray<'l>,
) -> jobject {
    run(&mut env, std::ptr::null_mut(), |env| {
        use blake2::digest::consts::U32;
        use blake2::Digest;
        let d = je(env.convert_byte_array(&data))?;
        let out: Vec<u8> = match alg {
            0 => blake2::Blake2b::<U32>::digest(&d).to_vec(),
            1 => blake3::hash(&d).as_bytes().to_vec(),
            2 => md5::Md5::digest(&d).to_vec(),
            3 => sha1::Sha1::digest(&d).to_vec(),
            4 => sha2::Sha256::digest(&d).to_vec(),
            _ => return Err("unsupported hash algorithm".to_string()),
        };
        Ok(je(env.byte_array_from_slice(&out))?.into_raw())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_zstdCompress<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    data: JByteArray<'l>,
    level: jni::sys::jint,
) -> jobject {
    run(&mut env, std::ptr::null_mut(), |env| {
        if !(-7..=22).contains(&level) {
            return Err("CompressBuffer: unsupported compression level for Zstd".to_string());
        }
        let d = je(env.convert_byte_array(&data))?;
        let out = zstd::bulk::compress(&d, level).map_err(|e| format!("CompressBuffer: {e}"))?;
        Ok(je(env.byte_array_from_slice(&out))?.into_raw())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_zstdDecompress<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    data: JByteArray<'l>,
) -> jobject {
    run(&mut env, std::ptr::null_mut(), |env| {
        let fail = || "DecompressBuffer: decompression failed - Unspecified error code".to_string();
        let d = je(env.convert_byte_array(&data))?;
        let size = zstd::zstd_safe::get_frame_content_size(&d).ok().flatten().ok_or_else(fail)?;
        if size > 1 << 30 {
            return Err(fail());
        }
        let out = zstd::bulk::decompress(&d, size as usize).map_err(|_| fail())?;
        Ok(je(env.byte_array_from_slice(&out))?.into_raw())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_luau_LuauNative_zstdSize<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    data: JByteArray<'l>,
) -> jlong {
    run(&mut env, -1, |env| {
        let d = je(env.convert_byte_array(&data))?;
        Ok(match zstd::zstd_safe::get_frame_content_size(&d).ok().flatten() {
            Some(n) => n as jlong,
            None => -1,
        })
    })
}
