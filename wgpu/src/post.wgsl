struct P {
  a: vec4<f32>,
  cc: vec4<f32>,
  tint: vec4<f32>,
  rays: vec4<f32>,
  dir: vec4<f32>,
};

@group(0) @binding(0) var<uniform> p: P;
@group(0) @binding(1) var ta: texture_2d<f32>;
@group(0) @binding(2) var tb: texture_2d<f32>;
@group(0) @binding(3) var ts: sampler;

struct V {
  @builtin(position) clip: vec4<f32>,
  @location(0) uv: vec2<f32>,
};

@vertex
fn vs(@builtin(vertex_index) i: u32) -> V {
  var q = array<vec2<f32>, 3>(vec2<f32>(-1.0, -1.0), vec2<f32>(3.0, -1.0), vec2<f32>(-1.0, 3.0));
  var o: V;
  o.clip = vec4<f32>(q[i], 0.0, 1.0);
  o.uv = vec2<f32>(q[i].x * 0.5 + 0.5, 0.5 - q[i].y * 0.5);
  return o;
}

fn smp(t: texture_2d<f32>, uv: vec2<f32>) -> vec3<f32> {
  return textureSampleLevel(t, ts, uv, 0.0).rgb;
}

@fragment
fn fs_bright(in: V) -> @location(0) vec4<f32> {
  let c = smp(ta, in.uv);
  if (p.a.x < 0.0) {
    return vec4<f32>(c, 1.0);
  }
  let l = mix(dot(c, vec3<f32>(0.299, 0.587, 0.114)), max(c.r, max(c.g, c.b)), 0.5);
  let k = smoothstep(p.a.x, p.a.x + 0.25, l);
  return vec4<f32>(c * k, 1.0);
}

@fragment
fn fs_blur(in: V) -> @location(0) vec4<f32> {
  let d = p.dir.xy;
  var c = smp(ta, in.uv) * 0.227;
  c += smp(ta, in.uv + d * 1.385) * 0.316;
  c += smp(ta, in.uv - d * 1.385) * 0.316;
  c += smp(ta, in.uv + d * 3.231) * 0.070;
  c += smp(ta, in.uv - d * 3.231) * 0.070;
  return vec4<f32>(c, 1.0);
}

@fragment
fn fs_comp(in: V) -> @location(0) vec4<f32> {
  var c = smp(ta, in.uv);
  let soft = smp(tb, in.uv);
  if (p.a.z > 0.0) {
    c = mix(c, soft, p.a.z);
  } else {
    c = vec3<f32>(1.0) - (vec3<f32>(1.0) - c) * (vec3<f32>(1.0) - clamp(soft * p.a.y * 0.6, vec3<f32>(0.0), vec3<f32>(1.0)));
  }
  if (p.rays.z > 0.001) {
    let d = (p.rays.xy - in.uv) * (p.rays.w / 16.0);
    var q = in.uv;
    var decay = 1.0;
    var acc = vec3<f32>(0.0);
    for (var i = 0; i < 16; i++) {
      q += d;
      acc += smp(tb, q) * decay;
      decay *= 0.9;
    }
    c += acc * (p.rays.z / 16.0);
  }
  c += vec3<f32>(p.cc.x);
  c = (c - vec3<f32>(0.5)) * (1.0 + p.cc.y) + vec3<f32>(0.5);
  let l = dot(c, vec3<f32>(0.299, 0.587, 0.114));
  c = mix(vec3<f32>(l), c, 1.0 + p.cc.z);
  c = c * p.tint.rgb;
  return vec4<f32>(clamp(c, vec3<f32>(0.0), vec3<f32>(1.0)), 1.0);
}
