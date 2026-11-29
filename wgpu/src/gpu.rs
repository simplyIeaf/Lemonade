use std::collections::HashMap;
use std::ptr::NonNull;
use std::sync::Mutex;

use ndk::native_window::NativeWindow;
use raw_window_handle::{AndroidDisplayHandle, AndroidNdkWindowHandle, RawDisplayHandle, RawWindowHandle};
use wgpu::{
    BindGroup, Buffer, BufferUsages, CompareFunction, Device, Queue, RenderPipeline, Surface,
    SurfaceConfiguration, TextureFormat, TextureView,
};

const SHADOW_SIZE: u32 = 2048;
const VERTEX_STRIDE: u64 = 28;
const INSTANCE_STRIDE: u64 = 160;
const INSTANCE_FLOATS: usize = 40;
const LINE_FLOATS: usize = 7;
pub const ENV_FLOATS: usize = 188;
const DEPTH: TextureFormat = TextureFormat::Depth32Float;
const SHADER: &str = include_str!("shader.wgsl");
const POST_SHADER: &str = include_str!("post.wgsl");

struct MeshBuf {
    buf: Buffer,
    count: u32,
}

struct TerrainChunk {
    solid: Option<MeshBuf>,
    water: Option<MeshBuf>,
}

struct Targets {
    msaa: Option<TextureView>,
    depth: TextureView,
}

struct PostPipes {
    bright: RenderPipeline,
    blur: RenderPipeline,
    comp: RenderPipeline,
}

struct PostTargets {
    scene: TextureView,
    small: [TextureView; 2],
    sw: u32,
    sh: u32,
}

struct Pipes {
    decal: RenderPipeline,
    decal_top: RenderPipeline,
    shadow: RenderPipeline,
    sky: RenderPipeline,
    opaque: RenderPipeline,
    opaque_double: RenderPipeline,
    blend: RenderPipeline,
    overlay: RenderPipeline,
    water: RenderPipeline,
    lines: RenderPipeline,
}

#[derive(Clone, Copy)]
struct Run {
    mesh: u32,
    tex: (u32, u32),
    first: u32,
    count: u32,
}

pub struct Gpu {
    _window: NativeWindow,
    surface: Surface<'static>,
    device: Device,
    queue: Queue,
    config: SurfaceConfiguration,
    samples: u32,
    targets: Targets,
    pipes: Pipes,
    env_buf: Buffer,
    bind: BindGroup,
    shadow_view: TextureView,
    bind_shadow: BindGroup,
    post_pipes: PostPipes,
    bgl_post: wgpu::BindGroupLayout,
    post_buffers: [Buffer; 3],
    post_targets: Option<PostTargets>,
    bgl_tex: wgpu::BindGroupLayout,
    tex_samp: wgpu::Sampler,
    textures: HashMap<u32, TextureView>,
    pairs: HashMap<(u32, u32), BindGroup>,
    ident: Buffer,
    inst_buf: Buffer,
    inst_cap: u64,
    line_buf: Buffer,
    line_cap: u64,
    meshes: HashMap<u32, MeshBuf>,
    terrain: HashMap<i64, TerrainChunk>,
}

static STATE: Mutex<Option<Gpu>> = Mutex::new(None);
static LAST_ERROR: Mutex<String> = Mutex::new(String::new());

fn state() -> std::sync::MutexGuard<'static, Option<Gpu>> {
    STATE.lock().unwrap_or_else(|e| e.into_inner())
}

pub fn install_hook() {
    std::panic::set_hook(Box::new(|info| {
        let text = info.to_string();
        let mut g = LAST_ERROR.lock().unwrap_or_else(|e| e.into_inner());
        if g.len() < 4000 {
            g.push_str(&text);
            g.push('\n');
        }
    }));
}

pub fn take_error() -> String {
    std::mem::take(&mut *LAST_ERROR.lock().unwrap_or_else(|e| e.into_inner()))
}

fn pack_vertex(out: &mut Vec<u8>, p: [f32; 3], uv: [f32; 2], n: [f32; 3], color: [u8; 4]) {
    for v in p {
        out.extend_from_slice(&v.to_le_bytes());
    }
    for v in uv {
        out.extend_from_slice(&v.to_le_bytes());
    }
    let len = (n[0] * n[0] + n[1] * n[1] + n[2] * n[2]).sqrt().max(1e-6);
    for v in n {
        out.push(((v / len) * 127.0).round().clamp(-127.0, 127.0) as i8 as u8);
    }
    out.push(0);
    out.extend_from_slice(&color);
}

fn make_buffer(device: &Device, queue: &Queue, bytes: &[u8], usage: BufferUsages) -> Buffer {
    let size = ((bytes.len() as u64 + 3) / 4 * 4).max(4);
    let buf = device.create_buffer(&wgpu::BufferDescriptor {
        label: None,
        size,
        usage: usage | BufferUsages::COPY_DST,
        mapped_at_creation: false,
    });
    if !bytes.is_empty() {
        let mut padded = bytes.to_vec();
        padded.resize(size as usize, 0);
        queue.write_buffer(&buf, 0, &padded);
    }
    buf
}

fn make_targets(device: &Device, config: &SurfaceConfiguration, samples: u32) -> Targets {
    let size = wgpu::Extent3d { width: config.width, height: config.height, depth_or_array_layers: 1 };
    let depth = device
        .create_texture(&wgpu::TextureDescriptor {
            label: Some("depth"),
            size,
            mip_level_count: 1,
            sample_count: samples,
            dimension: wgpu::TextureDimension::D2,
            format: DEPTH,
            usage: wgpu::TextureUsages::RENDER_ATTACHMENT,
            view_formats: &[],
        })
        .create_view(&Default::default());
    let msaa = (samples > 1).then(|| {
        device
            .create_texture(&wgpu::TextureDescriptor {
                label: Some("msaa"),
                size,
                mip_level_count: 1,
                sample_count: samples,
                dimension: wgpu::TextureDimension::D2,
                format: config.format,
                usage: wgpu::TextureUsages::RENDER_ATTACHMENT,
                view_formats: &[],
            })
            .create_view(&Default::default())
    });
    Targets { msaa, depth }
}

fn build_pipes(
    device: &Device,
    layout: &wgpu::PipelineLayout,
    format: TextureFormat,
    samples: u32,
) -> Pipes {
    let module = device.create_shader_module(wgpu::ShaderModuleDescriptor {
        label: Some("lemonade"),
        source: wgpu::ShaderSource::Wgsl(SHADER.into()),
    });
    let vattrs = [
        wgpu::VertexAttribute { format: wgpu::VertexFormat::Float32x3, offset: 0, shader_location: 0 },
        wgpu::VertexAttribute { format: wgpu::VertexFormat::Snorm8x4, offset: 20, shader_location: 1 },
        wgpu::VertexAttribute { format: wgpu::VertexFormat::Unorm8x4, offset: 24, shader_location: 2 },
        wgpu::VertexAttribute { format: wgpu::VertexFormat::Float32x2, offset: 12, shader_location: 9 },
    ];
    let iattrs = [
        wgpu::VertexAttribute { format: wgpu::VertexFormat::Float32x4, offset: 0, shader_location: 3 },
        wgpu::VertexAttribute { format: wgpu::VertexFormat::Float32x4, offset: 16, shader_location: 4 },
        wgpu::VertexAttribute { format: wgpu::VertexFormat::Float32x4, offset: 32, shader_location: 5 },
        wgpu::VertexAttribute { format: wgpu::VertexFormat::Float32x4, offset: 48, shader_location: 6 },
        wgpu::VertexAttribute { format: wgpu::VertexFormat::Float32x4, offset: 64, shader_location: 7 },
        wgpu::VertexAttribute { format: wgpu::VertexFormat::Float32x4, offset: 80, shader_location: 8 },
        wgpu::VertexAttribute { format: wgpu::VertexFormat::Float32x4, offset: 96, shader_location: 10 },
        wgpu::VertexAttribute { format: wgpu::VertexFormat::Float32x4, offset: 112, shader_location: 11 },
        wgpu::VertexAttribute { format: wgpu::VertexFormat::Float32x4, offset: 128, shader_location: 12 },
        wgpu::VertexAttribute { format: wgpu::VertexFormat::Float32x4, offset: 144, shader_location: 13 },
    ];
    let water_attrs = [vattrs[0], vattrs[1]];
    let line_attrs = [
        wgpu::VertexAttribute { format: wgpu::VertexFormat::Float32x3, offset: 0, shader_location: 0 },
        wgpu::VertexAttribute { format: wgpu::VertexFormat::Float32x4, offset: 12, shader_location: 1 },
    ];
    let part_buffers = [
        Some(wgpu::VertexBufferLayout { array_stride: VERTEX_STRIDE, step_mode: wgpu::VertexStepMode::Vertex, attributes: &vattrs }),
        Some(wgpu::VertexBufferLayout { array_stride: INSTANCE_STRIDE, step_mode: wgpu::VertexStepMode::Instance, attributes: &iattrs }),
    ];
    let water_buffers = [Some(wgpu::VertexBufferLayout {
        array_stride: VERTEX_STRIDE,
        step_mode: wgpu::VertexStepMode::Vertex,
        attributes: &water_attrs,
    })];
    let line_buffers = [Some(wgpu::VertexBufferLayout {
        array_stride: (LINE_FLOATS * 4) as u64,
        step_mode: wgpu::VertexStepMode::Vertex,
        attributes: &line_attrs,
    })];
    let depth_state = |write: bool, compare: CompareFunction, bias: wgpu::DepthBiasState| wgpu::DepthStencilState {
        format: DEPTH,
        depth_write_enabled: Some(write),
        depth_compare: Some(compare),
        stencil: Default::default(),
        bias,
    };
    let mk = |label: &str,
              vs: &str,
              fs: Option<&str>,
              buffers: &[Option<wgpu::VertexBufferLayout>],
              topology: wgpu::PrimitiveTopology,
              cull: Option<wgpu::Face>,
              depth: wgpu::DepthStencilState,
              blend: Option<wgpu::BlendState>,
              count: u32| {
        let targets = [Some(wgpu::ColorTargetState { format, blend, write_mask: wgpu::ColorWrites::ALL })];
        device.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
            label: Some(label),
            layout: Some(layout),
            vertex: wgpu::VertexState {
                module: &module,
                entry_point: Some(vs),
                compilation_options: Default::default(),
                buffers,
            },
            primitive: wgpu::PrimitiveState { topology, cull_mode: cull, ..Default::default() },
            depth_stencil: Some(depth),
            multisample: wgpu::MultisampleState { count, mask: !0, alpha_to_coverage_enabled: false },
            fragment: fs.map(|f| wgpu::FragmentState {
                module: &module,
                entry_point: Some(f),
                compilation_options: Default::default(),
                targets: &targets,
            }),
            multiview_mask: None,
            cache: None,
        })
    };
    let no_bias = wgpu::DepthBiasState::default();
    let tri = wgpu::PrimitiveTopology::TriangleList;
    let shadow = device.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
        label: Some("shadow"),
        layout: Some(layout),
        vertex: wgpu::VertexState {
            module: &module,
            entry_point: Some("vs_shadow"),
            compilation_options: Default::default(),
            buffers: &part_buffers,
        },
        primitive: wgpu::PrimitiveState { topology: tri, cull_mode: None, ..Default::default() },
        depth_stencil: Some(depth_state(
            true,
            CompareFunction::Less,
            wgpu::DepthBiasState { constant: 2, slope_scale: 2.0, clamp: 0.0 },
        )),
        multisample: wgpu::MultisampleState::default(),
        fragment: None,
        multiview_mask: None,
        cache: None,
    });
    let premul = wgpu::BlendState {
        color: wgpu::BlendComponent {
            src_factor: wgpu::BlendFactor::One,
            dst_factor: wgpu::BlendFactor::OneMinusSrcAlpha,
            operation: wgpu::BlendOperation::Add,
        },
        alpha: wgpu::BlendComponent {
            src_factor: wgpu::BlendFactor::One,
            dst_factor: wgpu::BlendFactor::OneMinusSrcAlpha,
            operation: wgpu::BlendOperation::Add,
        },
    };
    let decal_bias = wgpu::DepthBiasState { constant: -16, slope_scale: -2.0, clamp: 0.0 };
    Pipes {
        decal: mk("decal", "vs_decal", Some("fs_decal"), &part_buffers, tri, None, depth_state(false, CompareFunction::LessEqual, decal_bias), Some(premul), samples),
        decal_top: mk("decal top", "vs_decal", Some("fs_decal"), &part_buffers, tri, None, depth_state(false, CompareFunction::Always, no_bias), Some(premul), samples),
        shadow,
        sky: mk("sky", "vs_sky", Some("fs_sky"), &[], tri, None, depth_state(false, CompareFunction::Always, no_bias), None, samples),
        opaque: mk("opaque", "vs_main", Some("fs_opaque"), &part_buffers, tri, Some(wgpu::Face::Back), depth_state(true, CompareFunction::Less, no_bias), None, samples),
        opaque_double: mk("opaque double", "vs_main", Some("fs_opaque"), &part_buffers, tri, None, depth_state(true, CompareFunction::Less, no_bias), None, samples),
        blend: mk("blend", "vs_main", Some("fs_blend"), &part_buffers, tri, None, depth_state(false, CompareFunction::Less, no_bias), Some(wgpu::BlendState::ALPHA_BLENDING), samples),
        overlay: mk("overlay", "vs_main", Some("fs_overlay"), &part_buffers, tri, Some(wgpu::Face::Back), depth_state(false, CompareFunction::Always, no_bias), None, samples),
        water: mk("water", "vs_water", Some("fs_water"), &water_buffers, tri, None, depth_state(false, CompareFunction::Less, no_bias), Some(wgpu::BlendState::ALPHA_BLENDING), samples),
        lines: mk("lines", "vs_line", Some("fs_line"), &line_buffers, wgpu::PrimitiveTopology::LineList, None, depth_state(false, CompareFunction::LessEqual, no_bias), Some(wgpu::BlendState::ALPHA_BLENDING), samples),
    }
}

pub fn init(window: NativeWindow, width: u32, height: u32, want: u32) -> Result<String, String> {
    install_hook();
    let instance = wgpu::Instance::new(wgpu::InstanceDescriptor::new_without_display_handle());
    let handle = AndroidNdkWindowHandle::new(NonNull::new(window.ptr().as_ptr().cast()).ok_or("null window")?);
    let surface = unsafe {
        instance.create_surface_unsafe(wgpu::SurfaceTargetUnsafe::RawHandle {
            raw_display_handle: Some(RawDisplayHandle::Android(AndroidDisplayHandle::new())),
            raw_window_handle: RawWindowHandle::AndroidNdk(handle),
        })
    }
    .map_err(|e| e.to_string())?;
    let adapter = pollster::block_on(instance.request_adapter(&wgpu::RequestAdapterOptions {
        compatible_surface: Some(&surface),
        power_preference: wgpu::PowerPreference::HighPerformance,
        ..Default::default()
    }))
    .map_err(|e| e.to_string())?;
    let info = adapter.get_info();
    let (device, queue) = pollster::block_on(adapter.request_device(&wgpu::DeviceDescriptor {
        required_limits: wgpu::Limits::downlevel_defaults().using_resolution(adapter.limits()),
        ..Default::default()
    }))
    .map_err(|e| e.to_string())?;
    let caps = surface.get_capabilities(&adapter);
    let format = caps.formats.iter().copied().find(|f| !f.is_srgb()).unwrap_or(caps.formats[0]);
    let supports = |f: TextureFormat, n: u32| adapter.get_texture_format_features(f).flags.sample_count_supported(n);
    let samples = [8u32, 4, 2]
        .into_iter()
        .filter(|&n| n <= want)
        .find(|&n| supports(format, n) && supports(DEPTH, n))
        .unwrap_or(1);
    let config = SurfaceConfiguration {
        usage: wgpu::TextureUsages::RENDER_ATTACHMENT,
        format,
        width: width.max(1),
        height: height.max(1),
        present_mode: wgpu::PresentMode::Fifo,
        desired_maximum_frame_latency: 2,
        alpha_mode: caps.alpha_modes[0],
        view_formats: vec![],
        color_space: Default::default(),
    };
    surface.configure(&device, &config);

    let bgl = device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
        label: Some("env"),
        entries: &[
            wgpu::BindGroupLayoutEntry {
                binding: 0,
                visibility: wgpu::ShaderStages::VERTEX | wgpu::ShaderStages::FRAGMENT,
                ty: wgpu::BindingType::Buffer {
                    ty: wgpu::BufferBindingType::Uniform,
                    has_dynamic_offset: false,
                    min_binding_size: wgpu::BufferSize::new((ENV_FLOATS * 4) as u64),
                },
                count: None,
            },
            wgpu::BindGroupLayoutEntry {
                binding: 1,
                visibility: wgpu::ShaderStages::FRAGMENT,
                ty: wgpu::BindingType::Texture {
                    sample_type: wgpu::TextureSampleType::Depth,
                    view_dimension: wgpu::TextureViewDimension::D2,
                    multisampled: false,
                },
                count: None,
            },
            wgpu::BindGroupLayoutEntry {
                binding: 2,
                visibility: wgpu::ShaderStages::FRAGMENT,
                ty: wgpu::BindingType::Sampler(wgpu::SamplerBindingType::Comparison),
                count: None,
            },
        ],
    });
    let tex_entry = |binding: u32| wgpu::BindGroupLayoutEntry {
        binding,
        visibility: wgpu::ShaderStages::FRAGMENT,
        ty: wgpu::BindingType::Texture {
            sample_type: wgpu::TextureSampleType::Float { filterable: true },
            view_dimension: wgpu::TextureViewDimension::D2,
            multisampled: false,
        },
        count: None,
    };
    let bgl_tex = device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
        label: Some("textures"),
        entries: &[
            tex_entry(0),
            tex_entry(1),
            wgpu::BindGroupLayoutEntry {
                binding: 2,
                visibility: wgpu::ShaderStages::FRAGMENT,
                ty: wgpu::BindingType::Sampler(wgpu::SamplerBindingType::Filtering),
                count: None,
            },
        ],
    });
    let tex_samp = device.create_sampler(&wgpu::SamplerDescriptor {
        label: Some("texture"),
        mag_filter: wgpu::FilterMode::Linear,
        min_filter: wgpu::FilterMode::Linear,
        mipmap_filter: wgpu::MipmapFilterMode::Linear,
        address_mode_u: wgpu::AddressMode::Repeat,
        address_mode_v: wgpu::AddressMode::Repeat,
        anisotropy_clamp: 4,
        ..Default::default()
    });
    let layout = device.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor {
        label: Some("lemonade"),
        bind_group_layouts: &[Some(&bgl), Some(&bgl_tex)],
        immediate_size: 0,
    });
    let env_buf = device.create_buffer(&wgpu::BufferDescriptor {
        label: Some("env"),
        size: (ENV_FLOATS * 4) as u64,
        usage: BufferUsages::UNIFORM | BufferUsages::COPY_DST,
        mapped_at_creation: false,
    });
    let shadow_view = device
        .create_texture(&wgpu::TextureDescriptor {
            label: Some("shadow"),
            size: wgpu::Extent3d { width: SHADOW_SIZE, height: SHADOW_SIZE, depth_or_array_layers: 1 },
            mip_level_count: 1,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format: DEPTH,
            usage: wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::TEXTURE_BINDING,
            view_formats: &[],
        })
        .create_view(&Default::default());
    let sampler = device.create_sampler(&wgpu::SamplerDescriptor {
        label: Some("shadow"),
        mag_filter: wgpu::FilterMode::Linear,
        min_filter: wgpu::FilterMode::Linear,
        compare: Some(CompareFunction::LessEqual),
        address_mode_u: wgpu::AddressMode::ClampToEdge,
        address_mode_v: wgpu::AddressMode::ClampToEdge,
        ..Default::default()
    });
    let bind = device.create_bind_group(&wgpu::BindGroupDescriptor {
        label: Some("env"),
        layout: &bgl,
        entries: &[
            wgpu::BindGroupEntry { binding: 0, resource: env_buf.as_entire_binding() },
            wgpu::BindGroupEntry { binding: 1, resource: wgpu::BindingResource::TextureView(&shadow_view) },
            wgpu::BindGroupEntry { binding: 2, resource: wgpu::BindingResource::Sampler(&sampler) },
        ],
    });
    let dummy_view = device
        .create_texture(&wgpu::TextureDescriptor {
            label: Some("dummy depth"),
            size: wgpu::Extent3d { width: 1, height: 1, depth_or_array_layers: 1 },
            mip_level_count: 1,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format: DEPTH,
            usage: wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::TEXTURE_BINDING,
            view_formats: &[],
        })
        .create_view(&Default::default());
    let bind_shadow = device.create_bind_group(&wgpu::BindGroupDescriptor {
        label: Some("env shadow pass"),
        layout: &bgl,
        entries: &[
            wgpu::BindGroupEntry { binding: 0, resource: env_buf.as_entire_binding() },
            wgpu::BindGroupEntry { binding: 1, resource: wgpu::BindingResource::TextureView(&dummy_view) },
            wgpu::BindGroupEntry { binding: 2, resource: wgpu::BindingResource::Sampler(&sampler) },
        ],
    });
    let pipes = build_pipes(&device, &layout, format, samples);
    let post_entry = |binding: u32| wgpu::BindGroupLayoutEntry {
        binding,
        visibility: wgpu::ShaderStages::FRAGMENT,
        ty: wgpu::BindingType::Texture {
            sample_type: wgpu::TextureSampleType::Float { filterable: true },
            view_dimension: wgpu::TextureViewDimension::D2,
            multisampled: false,
        },
        count: None,
    };
    let bgl_post = device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
        label: Some("post"),
        entries: &[
            wgpu::BindGroupLayoutEntry {
                binding: 0,
                visibility: wgpu::ShaderStages::FRAGMENT,
                ty: wgpu::BindingType::Buffer {
                    ty: wgpu::BufferBindingType::Uniform,
                    has_dynamic_offset: false,
                    min_binding_size: wgpu::BufferSize::new(80),
                },
                count: None,
            },
            post_entry(1),
            post_entry(2),
            wgpu::BindGroupLayoutEntry {
                binding: 3,
                visibility: wgpu::ShaderStages::FRAGMENT,
                ty: wgpu::BindingType::Sampler(wgpu::SamplerBindingType::Filtering),
                count: None,
            },
        ],
    });
    let post_layout = device.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor {
        label: Some("post"),
        bind_group_layouts: &[Some(&bgl_post)],
        immediate_size: 0,
    });
    let post_module = device.create_shader_module(wgpu::ShaderModuleDescriptor {
        label: Some("post"),
        source: wgpu::ShaderSource::Wgsl(POST_SHADER.into()),
    });
    let make_post = |entry: &str| {
        device.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
            label: Some(entry),
            layout: Some(&post_layout),
            vertex: wgpu::VertexState {
                module: &post_module,
                entry_point: Some("vs"),
                compilation_options: Default::default(),
                buffers: &[],
            },
            primitive: wgpu::PrimitiveState::default(),
            depth_stencil: None,
            multisample: wgpu::MultisampleState::default(),
            fragment: Some(wgpu::FragmentState {
                module: &post_module,
                entry_point: Some(entry),
                compilation_options: Default::default(),
                targets: &[Some(wgpu::ColorTargetState { format, blend: None, write_mask: wgpu::ColorWrites::ALL })],
            }),
            multiview_mask: None,
            cache: None,
        })
    };
    let post_pipes = PostPipes { bright: make_post("fs_bright"), blur: make_post("fs_blur"), comp: make_post("fs_comp") };
    let post_buffers = [
        device.create_buffer(&wgpu::BufferDescriptor { label: Some("post main"), size: 80, usage: BufferUsages::UNIFORM | BufferUsages::COPY_DST, mapped_at_creation: false }),
        device.create_buffer(&wgpu::BufferDescriptor { label: Some("post h"), size: 80, usage: BufferUsages::UNIFORM | BufferUsages::COPY_DST, mapped_at_creation: false }),
        device.create_buffer(&wgpu::BufferDescriptor { label: Some("post v"), size: 80, usage: BufferUsages::UNIFORM | BufferUsages::COPY_DST, mapped_at_creation: false }),
    ];
    let targets = make_targets(&device, &config, samples);
    let mut identity = [0.0f32; INSTANCE_FLOATS];
    identity[0] = 1.0;
    identity[5] = 1.0;
    identity[10] = 1.0;
    identity[15] = 1.0;
    identity[16] = 1.0;
    identity[17] = 1.0;
    identity[18] = 1.0;
    identity[19] = 1.0;
    let ident = make_buffer(&device, &queue, &floats_to_bytes(&identity), BufferUsages::VERTEX);
    let inst_buf = make_buffer(&device, &queue, &[], BufferUsages::VERTEX);
    let line_buf = make_buffer(&device, &queue, &[], BufferUsages::VERTEX);
    let name = format!("{} ({:?}, {}x MSAA)", info.name, info.backend, samples);
    *state() = Some(Gpu {
        _window: window,
        surface,
        device,
        queue,
        config,
        samples,
        targets,
        pipes,
        env_buf,
        bind,
        shadow_view,
        bind_shadow,
        post_pipes,
        bgl_post,
        post_buffers,
        post_targets: None,
        bgl_tex,
        tex_samp,
        textures: HashMap::new(),
        pairs: HashMap::new(),
        ident,
        inst_buf,
        inst_cap: 4,
        line_buf,
        line_cap: 4,
        meshes: HashMap::new(),
        terrain: HashMap::new(),
    });
    Ok(name)
}

fn floats_to_bytes(v: &[f32]) -> Vec<u8> {
    let mut out = Vec::with_capacity(v.len() * 4);
    for f in v {
        out.extend_from_slice(&f.to_le_bytes());
    }
    out
}

pub fn resize(width: u32, height: u32) {
    if let Some(g) = state().as_mut() {
            g.config.width = width.max(1);
            g.config.height = height.max(1);
            g.surface.configure(&g.device, &g.config);
            g.targets = make_targets(&g.device, &g.config, g.samples);
            g.post_targets = None;
    }
}

pub fn upload_mesh(id: u32, data: &[f32], stride: usize) {
    if stride < 6 {
        return;
    }
    let mut guard = state();
    let Some(g) = guard.as_mut() else { return };
    let n = data.len() / stride;
    let mut bytes = Vec::with_capacity(n * VERTEX_STRIDE as usize);
    for i in 0..n {
        let v = &data[i * stride..(i + 1) * stride];
        let uv = if stride >= 8 { [v[6], v[7]] } else { [0.0, 0.0] };
        let col = if stride >= 12 {
            [0, 1, 2, 3].map(|k| (v[8 + k].clamp(0.0, 1.0) * 255.0 + 0.5) as u8)
        } else {
            [255, 255, 255, 255]
        };
        pack_vertex(&mut bytes, [v[0], v[1], v[2]], uv, [v[3], v[4], v[5]], col);
    }
    let buf = make_buffer(&g.device, &g.queue, &bytes, BufferUsages::VERTEX);
    g.meshes.insert(id, MeshBuf { buf, count: n as u32 });
}

pub fn upload_texture(id: u32, w: u32, h: u32, rgba: &[u8]) {
    if id == 0 || rgba.len() < (w * h * 4) as usize {
        return;
    }
    let mut guard = state();
    let Some(g) = guard.as_mut() else { return };
    let levels = 32 - w.max(h).leading_zeros();
    let texture = g.device.create_texture(&wgpu::TextureDescriptor {
        label: Some("image"),
        size: wgpu::Extent3d { width: w, height: h, depth_or_array_layers: 1 },
        mip_level_count: levels,
        sample_count: 1,
        dimension: wgpu::TextureDimension::D2,
        format: TextureFormat::Rgba8Unorm,
        usage: wgpu::TextureUsages::TEXTURE_BINDING | wgpu::TextureUsages::COPY_DST,
        view_formats: &[],
    });
    let mut level: Vec<u8> = rgba[..(w * h * 4) as usize].to_vec();
    let (mut lw, mut lh) = (w, h);
    for mip in 0..levels {
        g.queue.write_texture(
            wgpu::TexelCopyTextureInfo {
                texture: &texture,
                mip_level: mip,
                origin: wgpu::Origin3d::ZERO,
                aspect: wgpu::TextureAspect::All,
            },
            &level,
            wgpu::TexelCopyBufferLayout { offset: 0, bytes_per_row: Some(lw * 4), rows_per_image: Some(lh) },
            wgpu::Extent3d { width: lw, height: lh, depth_or_array_layers: 1 },
        );
        if mip + 1 == levels {
            break;
        }
        let nw = (lw / 2).max(1);
        let nh = (lh / 2).max(1);
        let mut next = vec![0u8; (nw * nh * 4) as usize];
        for y in 0..nh {
            for x in 0..nw {
                let x0 = (x * 2).min(lw - 1);
                let x1 = (x * 2 + 1).min(lw - 1);
                let y0 = (y * 2).min(lh - 1);
                let y1 = (y * 2 + 1).min(lh - 1);
                for c in 0..4 {
                    let sum = level[((y0 * lw + x0) * 4 + c) as usize] as u32
                        + level[((y0 * lw + x1) * 4 + c) as usize] as u32
                        + level[((y1 * lw + x0) * 4 + c) as usize] as u32
                        + level[((y1 * lw + x1) * 4 + c) as usize] as u32;
                    next[((y * nw + x) * 4 + c) as usize] = ((sum + 2) / 4) as u8;
                }
            }
        }
        level = next;
        lw = nw;
        lh = nh;
    }
    g.textures.insert(id, texture.create_view(&Default::default()));
    g.pairs.retain(|k, _| k.0 != id && k.1 != id);
}

pub fn drop_texture(id: u32) {
    if let Some(g) = state().as_mut() {
        g.textures.remove(&id);
        g.pairs.retain(|k, _| k.0 != id && k.1 != id);
    }
}

pub fn clear_textures() {
    if let Some(g) = state().as_mut() {
        g.textures.clear();
        g.pairs.clear();
    }
}

pub fn clear_meshes() {
    if let Some(g) = state().as_mut() {
            g.meshes.clear();
    }
}

pub fn upload_terrain(key: i64, solid: &[i32], solid_verts: usize, water: &[f32], water_verts: usize) {
    let mut guard = state();
    let Some(g) = guard.as_mut() else { return };
    let solid_buf = (solid_verts > 0 && solid.len() >= solid_verts * 7).then(|| {
        let mut bytes = Vec::with_capacity(solid_verts * 28);
        for v in &solid[..solid_verts * 7] {
            bytes.extend_from_slice(&v.to_le_bytes());
        }
        MeshBuf { buf: make_buffer(&g.device, &g.queue, &bytes, BufferUsages::VERTEX), count: solid_verts as u32 }
    });
    let water_buf = (water_verts > 0 && water.len() >= water_verts * 6).then(|| {
        let mut bytes = Vec::with_capacity(water_verts * 28);
        for i in 0..water_verts {
            let v = &water[i * 6..i * 6 + 6];
            pack_vertex(&mut bytes, [v[0], v[1], v[2]], [0.0, 0.0], [v[3], v[4], v[5]], [255, 255, 255, 255]);
        }
        MeshBuf { buf: make_buffer(&g.device, &g.queue, &bytes, BufferUsages::VERTEX), count: water_verts as u32 }
    });
    g.terrain.insert(key, TerrainChunk { solid: solid_buf, water: water_buf });
}

pub fn drop_terrain(key: i64) {
    if let Some(g) = state().as_mut() {
            g.terrain.remove(&key);
    }
}

pub struct FrameIn<'a> {
    pub env: &'a [f32],
    pub inst: &'a [f32],
    pub mesh: &'a [i32],
    pub tex: &'a [i32],
    pub counts: [usize; 6],
    pub terrain: &'a [i64],
    pub lines: &'a [f32],
    pub post: &'a [f32],
    pub shadow: bool,
}

fn grouped(mesh: &[i32], tex: &[i32], inst: &[f32], range: std::ops::Range<usize>, out: &mut Vec<f32>, runs: &mut Vec<Run>, sort: bool) {
    let mut order: Vec<usize> = range.collect();
    if sort {
        order.sort_unstable_by_key(|&i| (mesh[i], tex[i * 2], tex[i * 2 + 1]));
    }
    for i in order {
        let at = (out.len() / INSTANCE_FLOATS) as u32;
        out.extend_from_slice(&inst[i * INSTANCE_FLOATS..(i + 1) * INSTANCE_FLOATS]);
        let m = mesh[i] as u32;
        let t = (tex[i * 2].max(0) as u32, tex[i * 2 + 1].max(0) as u32);
        match runs.last_mut() {
            Some(r) if r.mesh == m && r.tex == t && r.first + r.count == at => r.count += 1,
            _ => runs.push(Run { mesh: m, tex: t, first: at, count: 1 }),
        }
    }
}

pub fn frame(f: &FrameIn) -> bool {
    let mut guard = state();
    let Some(g) = guard.as_mut() else { return false };
    if f.env.len() < ENV_FLOATS {
        return false;
    }
    let total: usize = f.counts.iter().sum();
    if f.inst.len() < total * INSTANCE_FLOATS || f.mesh.len() < total || f.tex.len() < total * 2 {
        return false;
    }
    let mut packed: Vec<f32> = Vec::with_capacity(total * INSTANCE_FLOATS);
    let mut single: Vec<Run> = Vec::new();
    let mut double: Vec<Run> = Vec::new();
    let mut blend: Vec<Run> = Vec::new();
    let mut overlay: Vec<Run> = Vec::new();
    let mut decal: Vec<Run> = Vec::new();
    let mut decal_top: Vec<Run> = Vec::new();
    let a = f.counts[0];
    let b = a + f.counts[1];
    let c = b + f.counts[2];
    let d = c + f.counts[3];
    let e = d + f.counts[4];
    let h = e + f.counts[5];
    grouped(f.mesh, f.tex, f.inst, 0..a, &mut packed, &mut single, true);
    grouped(f.mesh, f.tex, f.inst, a..b, &mut packed, &mut double, true);
    grouped(f.mesh, f.tex, f.inst, b..c, &mut packed, &mut blend, false);
    grouped(f.mesh, f.tex, f.inst, c..d, &mut packed, &mut overlay, false);
    grouped(f.mesh, f.tex, f.inst, d..e, &mut packed, &mut decal, false);
    grouped(f.mesh, f.tex, f.inst, e..h, &mut packed, &mut decal_top, false);

    let inst_bytes = floats_to_bytes(&packed);
    let need = (inst_bytes.len() as u64).max(4);
    if need > g.inst_cap {
        g.inst_cap = need.next_power_of_two();
        g.inst_buf = g.device.create_buffer(&wgpu::BufferDescriptor {
            label: Some("instances"),
            size: g.inst_cap,
            usage: BufferUsages::VERTEX | BufferUsages::COPY_DST,
            mapped_at_creation: false,
        });
    }
    if !inst_bytes.is_empty() {
        let mut padded = inst_bytes;
        padded.resize(((padded.len() + 3) / 4) * 4, 0);
        g.queue.write_buffer(&g.inst_buf, 0, &padded);
    }
    let line_bytes = floats_to_bytes(&f.lines[..f.lines.len() / LINE_FLOATS * LINE_FLOATS]);
    let line_count = (line_bytes.len() / (LINE_FLOATS * 4)) as u32;
    let line_need = (line_bytes.len() as u64).max(4);
    if line_need > g.line_cap {
        g.line_cap = line_need.next_power_of_two();
        g.line_buf = g.device.create_buffer(&wgpu::BufferDescriptor {
            label: Some("lines"),
            size: g.line_cap,
            usage: BufferUsages::VERTEX | BufferUsages::COPY_DST,
            mapped_at_creation: false,
        });
    }
    if !line_bytes.is_empty() {
        g.queue.write_buffer(&g.line_buf, 0, &line_bytes);
    }
    g.queue.write_buffer(&g.env_buf, 0, &floats_to_bytes(&f.env[..ENV_FLOATS]));

    let mut wanted: Vec<(u32, u32)> = vec![(0, 0)];
    for i in 0..total {
        wanted.push((f.tex[i * 2].max(0) as u32, f.tex[i * 2 + 1].max(0) as u32));
    }
    wanted.sort_unstable();
    wanted.dedup();
    if !g.textures.contains_key(&0) {
        let white = g.device.create_texture(&wgpu::TextureDescriptor {
            label: Some("white"),
            size: wgpu::Extent3d { width: 1, height: 1, depth_or_array_layers: 1 },
            mip_level_count: 1,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format: TextureFormat::Rgba8Unorm,
            usage: wgpu::TextureUsages::TEXTURE_BINDING | wgpu::TextureUsages::COPY_DST,
            view_formats: &[],
        });
        g.queue.write_texture(
            wgpu::TexelCopyTextureInfo { texture: &white, mip_level: 0, origin: wgpu::Origin3d::ZERO, aspect: wgpu::TextureAspect::All },
            &[255u8; 4],
            wgpu::TexelCopyBufferLayout { offset: 0, bytes_per_row: Some(4), rows_per_image: Some(1) },
            wgpu::Extent3d { width: 1, height: 1, depth_or_array_layers: 1 },
        );
        g.textures.insert(0, white.create_view(&Default::default()));
    }
    for key in wanted {
        if g.pairs.contains_key(&key) {
            continue;
        }
        let color = g.textures.get(&key.0).unwrap_or(&g.textures[&0]);
        let normal = g.textures.get(&key.1).unwrap_or(&g.textures[&0]);
        let group = g.device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("textures"),
            layout: &g.bgl_tex,
            entries: &[
                wgpu::BindGroupEntry { binding: 0, resource: wgpu::BindingResource::TextureView(color) },
                wgpu::BindGroupEntry { binding: 1, resource: wgpu::BindingResource::TextureView(normal) },
                wgpu::BindGroupEntry { binding: 2, resource: wgpu::BindingResource::Sampler(&g.tex_samp) },
            ],
        });
        g.pairs.insert(key, group);
    }

    let post_on = f.post.len() >= 24 && f.post[0] > 0.5;
    if post_on && g.post_targets.is_none() {
        let mk = |w: u32, h: u32| {
            g.device
                .create_texture(&wgpu::TextureDescriptor {
                    label: Some("post"),
                    size: wgpu::Extent3d { width: w.max(1), height: h.max(1), depth_or_array_layers: 1 },
                    mip_level_count: 1,
                    sample_count: 1,
                    dimension: wgpu::TextureDimension::D2,
                    format: g.config.format,
                    usage: wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::TEXTURE_BINDING,
                    view_formats: &[],
                })
                .create_view(&Default::default())
        };
        let sw = (g.config.width / 4).max(16);
        let sh = (g.config.height / 4).max(16);
        let targets = PostTargets { scene: mk(g.config.width, g.config.height), small: [mk(sw, sh), mk(sw, sh)], sw, sh };
        g.post_targets = Some(targets);
    }
    let mut post_groups: Vec<BindGroup> = Vec::new();
    if post_on {
        let pt = g.post_targets.as_ref().unwrap();
        let mut main = [0.0f32; 20];
        main.copy_from_slice(&f.post[1..21]);
        let radius = f.post[21];
        let mut hd = main;
        hd[16] = radius / pt.sw as f32;
        hd[17] = 0.0;
        let mut vd = main;
        vd[16] = 0.0;
        vd[17] = radius / pt.sh as f32;
        g.queue.write_buffer(&g.post_buffers[0], 0, &floats_to_bytes(&main));
        g.queue.write_buffer(&g.post_buffers[1], 0, &floats_to_bytes(&hd));
        g.queue.write_buffer(&g.post_buffers[2], 0, &floats_to_bytes(&vd));
        let group = |buf: &Buffer, a: &TextureView, b: &TextureView| {
            g.device.create_bind_group(&wgpu::BindGroupDescriptor {
                label: Some("post"),
                layout: &g.bgl_post,
                entries: &[
                    wgpu::BindGroupEntry { binding: 0, resource: buf.as_entire_binding() },
                    wgpu::BindGroupEntry { binding: 1, resource: wgpu::BindingResource::TextureView(a) },
                    wgpu::BindGroupEntry { binding: 2, resource: wgpu::BindingResource::TextureView(b) },
                    wgpu::BindGroupEntry { binding: 3, resource: wgpu::BindingResource::Sampler(&g.tex_samp) },
                ],
            })
        };
        post_groups.push(group(&g.post_buffers[0], &pt.scene, &pt.scene));
        post_groups.push(group(&g.post_buffers[1], &pt.small[0], &pt.small[0]));
        post_groups.push(group(&g.post_buffers[2], &pt.small[1], &pt.small[1]));
        post_groups.push(group(&g.post_buffers[0], &pt.scene, &pt.small[0]));
    }

    let tex = match g.surface.get_current_texture() {
        wgpu::CurrentSurfaceTexture::Success(t) | wgpu::CurrentSurfaceTexture::Suboptimal(t) => t,
        _ => {
            g.surface.configure(&g.device, &g.config);
            return false;
        }
    };
    let surface_view = tex.texture.create_view(&Default::default());
    let mut enc = g.device.create_command_encoder(&wgpu::CommandEncoderDescriptor::default());

    let draw_runs = |pass: &mut wgpu::RenderPass, runs: &[Run]| {
        for r in runs {
            let Some(m) = g.meshes.get(&r.mesh) else { continue };
            pass.set_bind_group(1, g.pairs.get(&r.tex).unwrap_or(&g.pairs[&(0, 0)]), &[]);
            pass.set_vertex_buffer(0, m.buf.slice(..));
            pass.draw(0..m.count, r.first..r.first + r.count);
        }
    };
    let draw_terrain = |pass: &mut wgpu::RenderPass| {
        pass.set_vertex_buffer(1, g.ident.slice(..));
        for k in f.terrain {
            let Some(t) = g.terrain.get(k) else { continue };
            if let Some(s) = &t.solid {
                pass.set_vertex_buffer(0, s.buf.slice(..));
                pass.draw(0..s.count, 0..1);
            }
        }
    };

    if f.shadow && f.env[52 + 3] > 0.5 {
        let mut pass = enc
            .begin_render_pass(&wgpu::RenderPassDescriptor {
                label: Some("shadow"),
                color_attachments: &[],
                depth_stencil_attachment: Some(wgpu::RenderPassDepthStencilAttachment {
                    view: &g.shadow_view,
                    depth_ops: Some(wgpu::Operations { load: wgpu::LoadOp::Clear(1.0), store: wgpu::StoreOp::Store }),
                    stencil_ops: None,
                }),
                timestamp_writes: None,
                occlusion_query_set: None,
                multiview_mask: None,
            })
            .forget_lifetime();
        pass.set_pipeline(&g.pipes.shadow);
        pass.set_bind_group(0, &g.bind_shadow, &[]);
        pass.set_bind_group(1, &g.pairs[&(0, 0)], &[]);
        pass.set_vertex_buffer(1, g.inst_buf.slice(..));
        draw_runs(&mut pass, &single);
        draw_runs(&mut pass, &double);
        draw_terrain(&mut pass);
    }

    {
        let target_view = match (&g.post_targets, post_on) {
            (Some(pt), true) => &pt.scene,
            _ => &surface_view,
        };
        let (view, resolve) = match &g.targets.msaa {
            Some(m) => (m, Some(target_view)),
            None => (target_view, None),
        };
        let mut pass = enc
            .begin_render_pass(&wgpu::RenderPassDescriptor {
                label: Some("scene"),
                color_attachments: &[Some(wgpu::RenderPassColorAttachment {
                    view,
                    depth_slice: None,
                    resolve_target: resolve,
                    ops: wgpu::Operations {
                        load: wgpu::LoadOp::Clear(wgpu::Color {
                            r: f.env[64] as f64,
                            g: f.env[65] as f64,
                            b: f.env[66] as f64,
                            a: 1.0,
                        }),
                        store: if resolve.is_some() { wgpu::StoreOp::Discard } else { wgpu::StoreOp::Store },
                    },
                })],
                depth_stencil_attachment: Some(wgpu::RenderPassDepthStencilAttachment {
                    view: &g.targets.depth,
                    depth_ops: Some(wgpu::Operations { load: wgpu::LoadOp::Clear(1.0), store: wgpu::StoreOp::Discard }),
                    stencil_ops: None,
                }),
                timestamp_writes: None,
                occlusion_query_set: None,
                multiview_mask: None,
            })
            .forget_lifetime();
        pass.set_bind_group(0, &g.bind, &[]);
        pass.set_bind_group(1, &g.pairs[&(0, 0)], &[]);
        pass.set_pipeline(&g.pipes.sky);
        pass.draw(0..3, 0..1);

        pass.set_vertex_buffer(1, g.inst_buf.slice(..));
        pass.set_pipeline(&g.pipes.opaque);
        draw_runs(&mut pass, &single);
        draw_terrain(&mut pass);
        pass.set_vertex_buffer(1, g.inst_buf.slice(..));
        pass.set_pipeline(&g.pipes.opaque_double);
        draw_runs(&mut pass, &double);

        pass.set_pipeline(&g.pipes.decal);
        draw_runs(&mut pass, &decal);

        pass.set_pipeline(&g.pipes.blend);
        draw_runs(&mut pass, &blend);

        pass.set_pipeline(&g.pipes.water);
        for k in f.terrain {
            let Some(t) = g.terrain.get(k) else { continue };
            if let Some(w) = &t.water {
                pass.set_vertex_buffer(0, w.buf.slice(..));
                pass.draw(0..w.count, 0..1);
            }
        }

        if line_count > 0 {
            pass.set_pipeline(&g.pipes.lines);
            pass.set_vertex_buffer(0, g.line_buf.slice(..));
            pass.draw(0..line_count, 0..1);
        }

        pass.set_vertex_buffer(1, g.inst_buf.slice(..));
        pass.set_pipeline(&g.pipes.decal_top);
        draw_runs(&mut pass, &decal_top);

        pass.set_vertex_buffer(1, g.inst_buf.slice(..));
        pass.set_pipeline(&g.pipes.overlay);
        draw_runs(&mut pass, &overlay);
    }
    if post_on {
        let pt = g.post_targets.as_ref().unwrap();
        let mut run = |enc: &mut wgpu::CommandEncoder, target: &TextureView, pipe: &RenderPipeline, group: &BindGroup| {
            let mut pass = enc.begin_render_pass(&wgpu::RenderPassDescriptor {
                label: Some("post"),
                color_attachments: &[Some(wgpu::RenderPassColorAttachment {
                    view: target,
                    depth_slice: None,
                    resolve_target: None,
                    ops: wgpu::Operations { load: wgpu::LoadOp::Clear(wgpu::Color::BLACK), store: wgpu::StoreOp::Store },
                })],
                depth_stencil_attachment: None,
                timestamp_writes: None,
                occlusion_query_set: None,
                multiview_mask: None,
            });
            pass.set_pipeline(pipe);
            pass.set_bind_group(0, group, &[]);
            pass.draw(0..3, 0..1);
        };
        if f.post[22] > 0.5 {
            run(&mut enc, &pt.small[0], &g.post_pipes.bright, &post_groups[0]);
            for _ in 0..2 {
                run(&mut enc, &pt.small[1], &g.post_pipes.blur, &post_groups[1]);
                run(&mut enc, &pt.small[0], &g.post_pipes.blur, &post_groups[2]);
            }
        }
        run(&mut enc, &surface_view, &g.post_pipes.comp, &post_groups[3]);
    }
    g.queue.submit(Some(enc.finish()));
    g.queue.present(tex);
    true
}

pub fn destroy() {
    *state() = None;
}
