mod gpu;

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_render_WgpuNative_init<'l>(
    mut env: jni::JNIEnv<'l>,
    _c: jni::objects::JClass<'l>,
    surface: jni::objects::JObject<'l>,
    width: jni::sys::jint,
    height: jni::sys::jint,
    samples: jni::sys::jint,
) -> jni::sys::jstring {
    let raw = env.get_raw();
    let surf = surface.as_raw();
    let out = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let window = unsafe { ndk::native_window::NativeWindow::from_surface(raw.cast(), surf.cast()) };
        match window {
            Some(w) => gpu::init(w, width.max(1) as u32, height.max(1) as u32, samples.max(0) as u32),
            None => Err("no native window".to_string()),
        }
    }))
    .unwrap_or_else(|_| Err("panic".to_string()));
    let text = match out {
        Ok(n) => format!("ok:{n}"),
        Err(e) => format!("error:{e}"),
    };
    env.new_string(text).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_render_WgpuNative_resize<'l>(
    _e: jni::JNIEnv<'l>,
    _c: jni::objects::JClass<'l>,
    width: jni::sys::jint,
    height: jni::sys::jint,
) {
    let _ = std::panic::catch_unwind(|| gpu::resize(width.max(1) as u32, height.max(1) as u32));
}

fn floats(env: &jni::JNIEnv, arr: &jni::objects::JFloatArray) -> Vec<f32> {
    let n = env.get_array_length(arr).unwrap_or(0).max(0) as usize;
    let mut v = vec![0f32; n];
    let _ = env.get_float_array_region(arr, 0, &mut v);
    v
}

fn ints(env: &jni::JNIEnv, arr: &jni::objects::JIntArray) -> Vec<i32> {
    let n = env.get_array_length(arr).unwrap_or(0).max(0) as usize;
    let mut v = vec![0i32; n];
    let _ = env.get_int_array_region(arr, 0, &mut v);
    v
}

fn longs(env: &jni::JNIEnv, arr: &jni::objects::JLongArray) -> Vec<i64> {
    let n = env.get_array_length(arr).unwrap_or(0).max(0) as usize;
    let mut v = vec![0i64; n];
    let _ = env.get_long_array_region(arr, 0, &mut v);
    v
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_render_WgpuNative_uploadMesh<'l>(
    env: jni::JNIEnv<'l>,
    _c: jni::objects::JClass<'l>,
    id: jni::sys::jint,
    data: jni::objects::JFloatArray<'l>,
    stride: jni::sys::jint,
) {
    let v = floats(&env, &data);
    let _ = std::panic::catch_unwind(|| gpu::upload_mesh(id as u32, &v, stride.max(0) as usize));
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_render_WgpuNative_clearMeshes<'l>(
    _e: jni::JNIEnv<'l>,
    _c: jni::objects::JClass<'l>,
) {
    let _ = std::panic::catch_unwind(gpu::clear_meshes);
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_render_WgpuNative_uploadTerrain<'l>(
    env: jni::JNIEnv<'l>,
    _c: jni::objects::JClass<'l>,
    key: jni::sys::jlong,
    solid: jni::objects::JIntArray<'l>,
    solid_verts: jni::sys::jint,
    water: jni::objects::JFloatArray<'l>,
    water_verts: jni::sys::jint,
) {
    let s = ints(&env, &solid);
    let w = floats(&env, &water);
    let _ = std::panic::catch_unwind(|| {
        gpu::upload_terrain(key, &s, solid_verts.max(0) as usize, &w, water_verts.max(0) as usize)
    });
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_render_WgpuNative_dropTerrain<'l>(
    _e: jni::JNIEnv<'l>,
    _c: jni::objects::JClass<'l>,
    key: jni::sys::jlong,
) {
    let _ = std::panic::catch_unwind(|| gpu::drop_terrain(key));
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_render_WgpuNative_frame<'l>(
    env: jni::JNIEnv<'l>,
    _c: jni::objects::JClass<'l>,
    scene: jni::objects::JFloatArray<'l>,
    inst: jni::objects::JFloatArray<'l>,
    mesh: jni::objects::JIntArray<'l>,
    tex: jni::objects::JIntArray<'l>,
    counts: jni::objects::JIntArray<'l>,
    terrain: jni::objects::JLongArray<'l>,
    lines: jni::objects::JFloatArray<'l>,
    post: jni::objects::JFloatArray<'l>,
    shadow: jni::sys::jboolean,
) -> jni::sys::jboolean {
    let e = floats(&env, &scene);
    let i = floats(&env, &inst);
    let m = ints(&env, &mesh);
    let x = ints(&env, &tex);
    let c = ints(&env, &counts);
    let t = longs(&env, &terrain);
    let l = floats(&env, &lines);
    let q = floats(&env, &post);
    let ok = std::panic::catch_unwind(|| {
        if c.len() < 6 {
            return false;
        }
        gpu::frame(&gpu::FrameIn {
            env: &e,
            inst: &i,
            mesh: &m,
            tex: &x,
            counts: [c[0].max(0) as usize, c[1].max(0) as usize, c[2].max(0) as usize, c[3].max(0) as usize, c[4].max(0) as usize, c[5].max(0) as usize],
            terrain: &t,
            lines: &l,
            post: &q,
            shadow: shadow != 0,
        })
    })
    .unwrap_or(false);
    ok as jni::sys::jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_render_WgpuNative_destroy<'l>(
    _e: jni::JNIEnv<'l>,
    _c: jni::objects::JClass<'l>,
) {
    let _ = std::panic::catch_unwind(gpu::destroy);
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_render_WgpuNative_lastError<'l>(
    mut env: jni::JNIEnv<'l>,
    _c: jni::objects::JClass<'l>,
) -> jni::sys::jstring {
    let text = gpu::take_error();
    env.new_string(text).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_render_WgpuNative_uploadTexture<'l>(
    env: jni::JNIEnv<'l>,
    _c: jni::objects::JClass<'l>,
    id: jni::sys::jint,
    width: jni::sys::jint,
    height: jni::sys::jint,
    rgba: jni::objects::JByteArray<'l>,
) {
    let data = env.convert_byte_array(&rgba).unwrap_or_default();
    let _ = std::panic::catch_unwind(|| gpu::upload_texture(id as u32, width.max(1) as u32, height.max(1) as u32, &data));
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_render_WgpuNative_clearTextures<'l>(
    _e: jni::JNIEnv<'l>,
    _c: jni::objects::JClass<'l>,
) {
    let _ = std::panic::catch_unwind(gpu::clear_textures);
}

#[no_mangle]
pub extern "system" fn Java_com_leaf_lemonade_render_WgpuNative_dropTexture<'l>(
    _e: jni::JNIEnv<'l>,
    _c: jni::objects::JClass<'l>,
    id: jni::sys::jint,
) {
    let _ = std::panic::catch_unwind(|| gpu::drop_texture(id as u32));
}
