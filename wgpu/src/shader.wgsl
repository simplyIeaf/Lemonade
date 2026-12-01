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
  cloud: vec4<f32>,
  cloud_col: vec4<f32>,
};

@group(0) @binding(0) var<uniform> env: Env;
@group(0) @binding(1) var shadow_tex: texture_depth_2d;
@group(0) @binding(2) var shadow_samp: sampler_comparison;
@group(1) @binding(0) var tex_c: texture_2d<f32>;
@group(1) @binding(1) var tex_n: texture_2d<f32>;
@group(1) @binding(2) var tex_s: sampler;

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
  @location(9) uv: vec2<f32>,
  @location(10) e0: vec4<f32>,
  @location(11) e1: vec4<f32>,
  @location(12) e2: vec4<f32>,
  @location(13) e3: vec4<f32>,
};

struct VOut {
  @builtin(position) clip: vec4<f32>,
  @location(0) world: vec3<f32>,
  @location(1) normal: vec3<f32>,
  @location(2) color: vec4<f32>,
  @location(3) params: vec4<f32>,
  @location(4) ls: vec4<f32>,
  @location(5) uv: vec2<f32>,
  @location(6) tan: vec3<f32>,
  @location(7) bit: vec3<f32>,
  @location(8) @interpolate(flat) surf: f32,
  @location(9) sp: vec2<f32>,
  @location(10) fsz: vec2<f32>,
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
  o.uv = in.uv;
  o.tan = vec3<f32>(1.0, 0.0, 0.0);
  o.bit = vec3<f32>(0.0, 0.0, 1.0);
  {
    let slen = vec3<f32>(length(in.m0.xyz), length(in.m1.xyz), length(in.m2.xyz));
    let san = abs(in.nrm.xyz);
    let syf = san.y > san.x && san.y > san.z;
    let sxf = !syf && san.x > san.z;
    let spos = in.pos * slen + slen * 0.5;
    if (syf) {
      o.sp = spos.xz;
      o.fsz = slen.xz;
      o.surf = select(in.e1.y, in.e0.y, in.nrm.y > 0.0);
    } else if (sxf) {
      o.sp = spos.zy;
      o.fsz = slen.zy;
      o.surf = select(in.e1.x, in.e0.x, in.nrm.x > 0.0);
    } else {
      o.sp = spos.xy;
      o.fsz = slen.xy;
      o.surf = select(in.e1.z, in.e0.z, in.nrm.z > 0.0);
    }
  }
  if (in.iparams.z > 1.5 && in.iparams.z < 3.5) {
    let len = vec3<f32>(length(in.m0.xyz), length(in.m1.xyz), length(in.m2.xyz));
    let an = abs(in.nrm.xyz);
    let yf = an.y > an.x && an.y > an.z;
    let xf = !yf && an.x > an.z;
    let p = in.pos * len + len * 0.5;
    var lt = vec3<f32>(1.0, 0.0, 0.0);
    var lb = vec3<f32>(0.0, 1.0, 0.0);
    if (yf) {
      o.uv = p.xz;
      lb = vec3<f32>(0.0, 0.0, 1.0);
    } else if (xf) {
      o.uv = p.zy;
      lt = vec3<f32>(0.0, 0.0, 1.0);
    } else {
      o.uv = p.xy;
    }
    o.uv = vec2<f32>(o.uv.x, -o.uv.y) * in.iparams.w;
    o.tan = in.m0.xyz * lt.x + in.m1.xyz * lt.y + in.m2.xyz * lt.z;
    o.bit = in.m0.xyz * lb.x + in.m1.xyz * lb.y + in.m2.xyz * lb.z;
  }
  return o;
}

@vertex
fn vs_decal(in: VIn) -> VOut {
  var o: VOut;
  let w = world_of(in);
  o.world = w;
  o.clip = to_wgpu(env.vp * vec4<f32>(w, 1.0));
  o.normal = normal_of(in);
  o.color = in.icol;
  o.params = in.iparams;
  o.ls = vec4<f32>(0.0);
  let u = dot(in.e0.xyz, w) + in.e0.w;
  let v = dot(in.e1.xyz, w) + in.e1.w;
  o.uv = vec2<f32>(u, v);
  o.tan = in.e2.xyz;
  o.bit = vec3<f32>(u * in.e3.x + in.e3.z, v * in.e3.y + in.e3.w, 0.0);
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

fn stud_shade(f: vec2<f32>, rad: f32) -> f32 {
  let l = vec2<f32>(-0.62, 0.78);
  let r = length(f);
  let inside = 1.0 - smoothstep(rad - 0.012, rad + 0.012, r);
  let rim = smoothstep(rad - 0.09, rad, r) * inside;
  let side = dot(f / max(r, 0.001), l);
  let shadow = (1.0 - smoothstep(rad, rad + 0.1, length(f + l * 0.05))) * (1.0 - inside);
  return 1.0 + inside * 0.05 + rim * side * 0.22 - shadow * 0.2;
}

fn surface_color(c0: vec3<f32>, s: f32, sp: vec2<f32>, fsz: vec2<f32>) -> vec3<f32> {
  var c = c0;
  if (s < 0.5 || s > 9.5) {
    return c;
  }
  let f = fract(sp) - vec2<f32>(0.5);
  let r = length(f);
  let l = vec2<f32>(-0.62, 0.78);
  if (s > 2.5 && s < 3.5) {
    c = c * stud_shade(f, 0.29);
  } else if (s > 3.5 && s < 4.5) {
    let inside = 1.0 - smoothstep(0.278, 0.302, r);
    let rim = smoothstep(0.2, 0.29, r) * inside;
    c = c * (1.0 - inside * 0.16 - rim * dot(f / max(r, 0.001), l) * 0.2 + (1.0 - smoothstep(0.3, 0.36, r)) * (1.0 - inside) * 0.05);
  } else if (s > 4.5 && s < 5.5) {
    c = c * (stud_shade(f, 0.29) * (1.0 - (1.0 - smoothstep(0.12, 0.14, r)) * 0.18));
  } else if (s > 1.5 && s < 2.5) {
    let t = fract((sp.x + sp.y) * 1.25);
    c = c * mix(1.0, 0.84, smoothstep(0.82, 0.88, t) * (1.0 - smoothstep(0.94, 1.0, t)));
  } else if (s > 0.5 && s < 1.5) {
    let g = abs(fract(sp * 2.0) - vec2<f32>(0.5));
    let cr = max(step(g.x, 0.05) * step(g.y, 0.22), step(g.y, 0.05) * step(g.x, 0.22));
    c = c * (1.0 - 0.14 * cr);
  } else {
    let d = sp - fsz * 0.5;
    let rr = length(d);
    let yellow = vec3<f32>(0.96, 0.8, 0.16);
    if (s > 6.5) {
      if (rr < 0.75) {
        c = mix(c, vec3<f32>(0.45, 0.45, 0.47), 1.0 - smoothstep(0.7, 0.75, rr));
      }
      if (s > 7.5 && rr < 0.75 && rr > 0.5) {
        let a = atan2(d.y, d.x);
        c = c * (0.75 + 0.25 * step(0.5, fract(a * 1.273)));
      }
    }
    if (rr < 0.45) {
      c = mix(c, yellow, 1.0 - smoothstep(0.4, 0.45, rr));
    }
  }
  return c;
}

fn lit_color(in: VOut, front: bool) -> vec3<f32> {
  var n = normalize(in.normal);
  if (!front) {
    n = -n;
  }
  let tc = textureSample(tex_c, tex_s, in.uv);
  let tn = textureSample(tex_n, tex_s, in.uv).xyz * 2.0 - vec3<f32>(1.0);
  var c = in.color.rgb;
  if (in.params.z > 0.5 && in.params.z < 1.5) {
    c = mix(c, tc.rgb, tc.a);
  } else if (in.params.z > 3.5) {
    c = tc.rgb;
  } else if (in.params.z > 1.5) {
    c = c * tc.rgb * 1.08;
    if (in.params.z > 2.5) {
      n = normalize(normalize(in.tan) * tn.x + normalize(in.bit) * tn.y + n * max(tn.z, 0.25));
    }
  }
  c = surface_color(c, in.surf, in.sp, in.fsz);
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
fn fs_decal(in: VOut) -> @location(0) vec4<f32> {
  let t = textureSample(tex_c, tex_s, in.bit.xy);
  if (in.uv.x < 0.0 || in.uv.x > 1.0 || in.uv.y < 0.0 || in.uv.y > 1.0) {
    discard;
  }
  let facing = dot(normalize(in.normal), in.tan);
  if (facing < 0.08) {
    discard;
  }
  let infl = in.params.x;
  let bright = in.params.y;
  let diff = max(dot(normalize(in.tan), env.sun_dir.xyz), 0.0);
  let light = vec3<f32>((env.zenith.w * infl + (1.0 - infl)) * bright) + env.sun_col.rgb * (infl * bright * diff);
  let k = in.color.a * smoothstep(0.08, 0.3, facing);
  return vec4<f32>(t.rgb * t.a * in.color.rgb * light, t.a) * k;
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

fn vnoise(p: vec2<f32>) -> f32 {
  let i = floor(p);
  var f = fract(p);
  f = f * f * (3.0 - 2.0 * f);
  return mix(mix(hash2(i), hash2(i + vec2<f32>(1.0, 0.0)), f.x), mix(hash2(i + vec2<f32>(0.0, 1.0)), hash2(i + vec2<f32>(1.0, 1.0)), f.x), f.y);
}

fn cloud_fbm(p0: vec2<f32>) -> f32 {
  var p = p0;
  var v = 0.0;
  var a = 0.5;
  for (var i = 0; i < 3; i++) {
    v += vnoise(p) * a;
    p = p * 2.02 + vec2<f32>(3.7);
    a *= 0.5;
  }
  return v / 0.875;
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
  if (env.cloud.z > 0.5 && y > 0.02) {
    let t = env.cam.w;
    let cuv = dir.xz / (y + 0.12) * 1.6 * 32.0 * 0.03125 + vec2<f32>(t * 0.004, t * 0.002);
    let e0 = 0.78 - env.cloud.x * 0.5;
    let cl = smoothstep(e0, e0 + 0.26, cloud_fbm(cuv * 4.0)) * clamp(env.cloud.y / 0.7, 0.0, 1.4);
    let fade = smoothstep(0.0, 0.25, y);
    let ccol = mix(vec3<f32>(0.55, 0.6, 0.7), vec3<f32>(1.0), 0.35 + 0.65 * day) * env.cloud_col.rgb;
    col = mix(col, ccol * (0.85 + 0.15 * sd), clamp(cl, 0.0, 1.0) * fade * 0.85 * (0.3 + 0.7 * day));
  }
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
