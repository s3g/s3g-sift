struct View {
    // FFT column at left edge, column span, log-frequency bottom and span.
    range: vec4f,
    // Output width and height, shape low and high.
    screen: vec4f,
    // Similarity cutoff, sRGB attachment flag, spare.
    options: vec4f,
}
@group(0) @binding(0) var spectrum: texture_2d<f32>;
@group(0) @binding(1) var hits: texture_2d<f32>;
@group(0) @binding(2) var shape: texture_2d<f32>;
@group(0) @binding(3) var<uniform> view: View;
@vertex fn vertex(@builtin(vertex_index) i: u32) -> @builtin(position) vec4f {
    let p = array(vec2f(-1,-1), vec2f(3,-1), vec2f(-1,3));
    return vec4f(p[i], 0, 1);
}
fn value(bin: i32, time: i32) -> vec2f {
    let hi = vec2i(textureDimensions(spectrum)) - 1;
    return textureLoad(spectrum, clamp(vec2i(bin,time), vec2i(0), hi), 0).rg;
}
fn binAt(height: f32) -> f32 {
    // SIFT's axis is log(1 + Hz / 120) at 48 kHz.
    return (exp(clamp(height, 0., 1.) * log(201.)) - 1.) *
        (f32(textureDimensions(spectrum).x - 1u) / 200.);
}
fn magnitude(t: i32, lo: f32, hi: f32) -> vec2f {
    let center = .5 * (lo + hi);
    if (hi - lo <= 1.) {
        return mix(value(i32(center),t), value(i32(center)+1,t), fract(center));
    }
    var peak = vec2f(0.);
    for (var k = i32(ceil(lo)); k <= i32(floor(hi)); k++) {
        let cell = value(k,t);
        if (cell.x > peak.x) { peak = cell; }
    }
    return peak;
}
@fragment fn fragment(@builtin(position) p: vec4f) -> @location(0) vec4f {
    let uv = p.xy / view.screen.xy;
    let col = max(0., view.range.x + uv.x * view.range.y);
    let band = view.range.z + (1. - uv.y) * view.range.w;
    let halfRow = .5 * view.range.w / view.screen.y;
    let lo = binAt(band - halfRow);
    let hi = binAt(band + halfRow);
    let cell = mix(magnitude(i32(col),lo,hi), magnitude(i32(col)+1,lo,hi), fract(col));
    let v = cell.x;
    var rgb = vec3f(24.+210.*v, 31.+205.*sqrt(v)*(.6+.4*v), 22.+125.*v*v) / 255.;
    let mode = i32(view.options.z);
    let bounds = i32(view.options.w);
    let cue = i32(round(cell.y * 100.));
    let inside = mode == 0 || (cue >= bounds / 128 && cue <= bounds % 128);
    if (mode != 0) {
        var hue = mix(vec3f(.30,.88,1.),vec3f(1.,.50,.83),cell.y);
        if (mode == 2) { hue = mix(vec3f(.45,.53,.7),vec3f(.73,1.,.38),cell.y); }
        rgb = vec3f(.055) + v * hue * select(.26, 1., inside);
    }
    let h = textureLoad(hits, vec2i(min(i32(uv.x*f32(textureDimensions(hits).x)),i32(textureDimensions(hits).x)-1),0),0);
    if (inside && h.r > 0. && h.r * 255. + .01 >= view.options.x && band >= view.screen.z && band <= view.screen.w) {
        let dims = vec2i(textureDimensions(shape));
        let xy = vec2f(h.g,(band-view.screen.z)/max(.000001,view.screen.w-view.screen.z));
        if (textureLoad(shape, clamp(vec2i(xy*vec2f(dims)), vec2i(0),dims-1),0).r > .5) {
            rgb = mix(rgb,select(vec3f(1.,.55,.16),vec3f(.94,.98,.86),h.r > .8),.43);
        }
    }
    if (view.options.y > .5) {
        rgb = select(rgb / 12.92, pow((rgb + .055) / 1.055, vec3f(2.4)), rgb > vec3f(.04045));
    }
    return vec4f(rgb,1);
}
