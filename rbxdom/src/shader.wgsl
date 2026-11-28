struct Env {
  vp: mat4x4<f32>,
  light_vp: mat4x4<f32>,
  inv_vp: mat4x4<f32>,
  cam: vec4<f32>,
  sun_dir: vec4<f32>,
  sun_col: vec4<f32>,
  zenith: vec4<f32>,
  horizon: vec4<f32>,
  fog_col: vec4<f32>,
  fog: vec4<f32>,
  water: vec4<f32>,
  water_col: vec4<f32>,
  lpos: array<vec4<f32>, 8>,
  lcol: array<vec4<f32>, 8>,
  ldir: array<vec4<f32>, 8>,
};

@group(0) @binding(0) var<uniform> env: Env;
@group(0) @binding(1) var shadow_tex: texture_depth_2d;
@group(0) @binding(2) var shadow_samp: sampler_comparison;

struct VIn {
  @location(0) pos: vec3<f32>,
  @location(1) nrm: vec4<f32>,
  @location(2) col: vec4<f32>,
  @location(3) m0: vec4<f32>,
  @location(4) m1: vec4<f32>,
  @location(5) m2: vec4<f32>,
  @location(6) m3: vec4<f32>,
  @location(7) icol: vec4<f32>,
  @location(8) iparams: vec4<f32>,
};

struct VOut {
  @builtin(position) clip: vec4<f32>,
  @location(0) world: vec3<f32>,
  @location(1) normal: vec3<f32>,
  @location(2) color: vec4<f32>,
  @location(3) params: vec4<f32>,
  @location(4) ls: vec4<f32>,
};

fn to_wgpu(c: vec4<f32>) -> vec4<f32> {
  return vec4<f32>(c.x, c.y, (c.z + c.w) * 0.5, c.w);
}

fn world_of(in: VIn) -> vec3<f32> {
  let model = mat4x4<f32>(in.m0, in.m1, in.m2, in.m3);
  return (model * vec4<f32>(in.pos, 1.0)).xyz;
}

fn normal_of(in: VIn) -> vec3<f32> {
  let c0 = in.m0.xyz;
  let c1 = in.m1.xyz;
  let c2 = in.m2.xyz;
  let n = in.nrm.xyz;
  return n.x * cross(c1, c2) + n.y * cross(c2, c0) + n.z * cross(c0, c1);
}

@vertex
fn vs_main(in: VIn) -> VOut {
  var o: VOut;
  let w = world_of(in);
  o.world = w;
  o.clip = to_wgpu(env.vp * vec4<f32>(w, 1.0));
  o.normal = normal_of(in);
  o.color = in.icol * in.col;
  o.params = in.iparams;
  o.ls = to_wgpu(env.light_vp * vec4<f32>(w, 1.0));
  return o;
}

@vertex
fn vs_shadow(in: VIn) -> @builtin(position) vec4<f32> {
  return to_wgpu(env.light_vp * vec4<f32>(world_of(in), 1.0));
}

fn shadow_at(ls: vec4<f32>, ndl: f32) -> f32 {
  if (env.sun_dir.w < 0.5 || ndl <= 0.0) {
    return 1.0;
  }
  let p = ls.xyz / ls.w;
  let uv = vec2<f32>(p.x * 0.5 + 0.5, 0.5 - p.y * 0.5);
  if (uv.x <= 0.001 || uv.x >= 0.999 || uv.y <= 0.001 || uv.y >= 0.999 || p.z >= 1.0) {
    return 1.0;
  }
  let z = p.z - (0.0015 + 0.004 * (1.0 - ndl));
  let t = env.fog_col.w;
  var s = textureSampleCompare(shadow_tex, shadow_samp, uv, z) * 2.0;
  s += textureSampleCompare(shadow_tex, shadow_samp, uv + vec2<f32>(t, t), z);
  s += textureSampleCompare(shadow_tex, shadow_samp, uv - vec2<f32>(t, t), z);
  s += textureSampleCompare(shadow_tex, shadow_samp, uv + vec2<f32>(t, -t), z);
  s += textureSampleCompare(shadow_tex, shadow_samp, uv + vec2<f32>(-t, t), z);
  return s / 6.0;
}

fn local_lights(n: vec3<f32>, w: vec3<f32>) -> vec3<f32> {
  var acc = vec3<f32>(0.0);
  let count = i32(env.fog.w);
  for (var i = 0; i < 8; i++) {
    if (i >= count) {
      break;
    }
    let d = env.lpos[i].xyz - w;
    let dist = length(d);
    let r = env.lpos[i].w;
    if (dist >= r) {
      continue;
    }
    let l = d / max(dist, 0.001);
    var att = 1.0 - dist / r;
    att = att * att;
    if (env.lcol[i].w > 0.5) {
      att = att * smoothstep(env.ldir[i].w, mix(env.ldir[i].w, 1.0, 0.25), dot(-l, env.ldir[i].xyz));
    }
    acc += env.lcol[i].rgb * (max(dot(n, l), 0.0) * 0.85 + 0.15) * att;
  }
  return acc;
}

fn fog_amount(dist: f32) -> f32 {
  if (env.fog.z > 1.5) {
    return (1.0 - exp(-dist * env.fog.x)) * env.fog.y;
  }
  if (env.fog.z > 0.5) {
    return clamp((dist - env.fog.x) / max(env.fog.y - env.fog.x, 1.0), 0.0, 1.0);
  }
  return smoothstep(900.0, 5000.0, dist) * 0.7;
}

fn lit_color(in: VOut, front: bool) -> vec3<f32> {
  var n = normalize(in.normal);
  if (!front) {
    n = -n;
  }
  let c = in.color.rgb;
  var col: vec3<f32>;
  let spec_k = in.params.x;
  if (in.params.y > 0.5) {
    col = c * 1.15 + vec3<f32>(0.06);
  } else {
    let sun = env.sun_dir.xyz;
    let ndl = dot(n, sun);
    let diff = max(ndl, 0.0);
    let sh = shadow_at(in.ls, ndl);
    let sky = mix(env.horizon.rgb, env.zenith.rgb, 0.5);
    let amb = env.zenith.w * mix(vec3<f32>(0.82), mix(vec3<f32>(1.0), sky * 1.2, 0.35), 0.5 + 0.5 * n.y);
    col = c * (amb + env.sun_col.rgb * diff * sh + local_lights(n, in.world));
    let v = normalize(env.cam.xyz - in.world);
    let h = normalize(sun + v);
    let spec = pow(max(dot(n, h), 0.0), 16.0 + spec_k * 80.0) * spec_k * sh;
    col += env.sun_col.rgb * spec * 0.6;
    let fres = pow(1.0 - max(dot(n, v), 0.0), 4.0) * spec_k * 0.25;
    col = mix(col, env.zenith.rgb, fres);
  }
  col *= env.horizon.w;
  let dist = length(env.cam.xyz - in.world);
  return mix(col, env.fog_col.rgb, fog_amount(dist));
}

@fragment
fn fs_opaque(in: VOut, @builtin(front_facing) front: bool) -> @location(0) vec4<f32> {
  return vec4<f32>(lit_color(in, front), 1.0);
}

@fragment
fn fs_blend(in: VOut, @builtin(front_facing) front: bool) -> @location(0) vec4<f32> {
  return vec4<f32>(lit_color(in, front), in.color.a);
}

@fragment
fn fs_overlay(in: VOut) -> @location(0) vec4<f32> {
  return vec4<f32>(in.color.rgb * 1.15 + vec3<f32>(0.06), 1.0);
}

struct SkyOut {
  @builtin(position) clip: vec4<f32>,
  @location(0) ndc: vec2<f32>,
};

@vertex
fn vs_sky(@builtin(vertex_index) i: u32) -> SkyOut {
  var p = array<vec2<f32>, 3>(vec2<f32>(-1.0, -1.0), vec2<f32>(3.0, -1.0), vec2<f32>(-1.0, 3.0));
  var o: SkyOut;
  o.clip = vec4<f32>(p[i], 0.9999, 1.0);
  o.ndc = p[i];
  return o;
}

fn hash2(p: vec2<f32>) -> f32 {
  var q = fract(vec3<f32>(p.x, p.y, p.x) * 0.1031);
  q += dot(q, q.yzx + vec3<f32>(33.33));
  return fract((q.x + q.y) * q.z);
}

@fragment
fn fs_sky(in: SkyOut) -> @location(0) vec4<f32> {
  let far = env.inv_vp * vec4<f32>(in.ndc, 1.0, 1.0);
  let dir = normalize(far.xyz / far.w - env.cam.xyz);
  let y = dir.y;
  let day = env.sun_col.w;
  var col = mix(env.horizon.rgb, env.zenith.rgb, pow(clamp(y, 0.0, 1.0), 0.55));
  if (y < 0.0) {
    col = mix(env.horizon.rgb, env.horizon.rgb * 0.8, clamp(-y * 3.0, 0.0, 1.0));
  }
  let sd = max(dot(dir, env.sun_dir.xyz), 0.0);
  col += env.sun_col.rgb * (pow(sd, 900.0) * 3.0 + pow(sd, 60.0) * 0.18 + pow(sd, 6.0) * 0.08) * day;
  if (day < 0.5 && y > 0.0) {
    let st = step(0.997, hash2(floor(dir.xz / (y + 0.3) * 300.0)));
    col += vec3<f32>(st) * (1.0 - day * 2.0) * smoothstep(0.0, 0.3, y);
  }
  return vec4<f32>(col, 1.0);
}

struct WOut {
  @builtin(position) clip: vec4<f32>,
  @location(0) world: vec3<f32>,
  @location(1) normal: vec3<f32>,
};

@vertex
fn vs_water(@location(0) pos: vec3<f32>, @location(1) nrm: vec4<f32>) -> WOut {
  var p = pos;
  if (nrm.y > 0.5) {
    let cw = (env.vp * vec4<f32>(pos, 1.0)).w;
    let fade = clamp(1.0 - cw / 800.0, 0.0, 1.0);
    p.y += (sin((pos.z - pos.x) * 0.2 - env.water.y) + sin((pos.z + pos.x) * 0.2 + env.water.y)) * env.water.x * fade;
  }
  var o: WOut;
  o.world = p;
  o.normal = nrm.xyz;
  o.clip = to_wgpu(env.vp * vec4<f32>(p, 1.0));
  return o;
}

@fragment
fn fs_water(in: WOut) -> @location(0) vec4<f32> {
  var n = normalize(in.normal);
  let up = max(n.y, 0.0);
  let t = env.water.y;
  let a1 = in.world.x * 0.31 + in.world.z * 0.12 + t * 1.7;
  let a2 = in.world.z * 0.27 - in.world.x * 0.09 - t * 1.3;
  let r = vec3<f32>(cos(a1) * 0.31 - sin(a2) * 0.09, 0.0, cos(a1) * 0.12 + cos(a2) * 0.27) * (0.35 + env.water.x * 2.0) * up;
  n = normalize(n + r * 0.35);
  let v = normalize(env.cam.xyz - in.world);
  let facing = abs(dot(n, v));
  let fres = pow(1.0 - facing, 4.0);
  let sun = env.sun_dir.xyz;
  let diff = max(dot(n, sun), 0.0);
  let h = normalize(sun + v);
  let spec = pow(max(dot(n, h), 0.0), 96.0);
  let c = env.water_col.rgb * (env.zenith.w * 1.2 + env.sun_col.rgb * diff * 0.55) + env.zenith.rgb * fres * 0.6 + env.sun_col.rgb * spec * 0.9;
  let a = clamp(env.water.z + fres * 0.35 + spec * 0.5, 0.0, 1.0);
  let d = length(env.cam.xyz - in.world);
  return vec4<f32>(mix(c * env.horizon.w, env.fog_col.rgb, fog_amount(d)), a);
}

struct LOut {
  @builtin(position) clip: vec4<f32>,
  @location(0) color: vec4<f32>,
};

@vertex
fn vs_line(@location(0) pos: vec3<f32>, @location(1) col: vec4<f32>) -> LOut {
  var o: LOut;
  o.clip = to_wgpu(env.vp * vec4<f32>(pos, 1.0));
  o.color = col;
  return o;
}

@fragment
fn fs_line(in: LOut) -> @location(0) vec4<f32> {
  return in.color;
}
