#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform sampler2D reef;
uniform float time;
uniform float aspect;
varying mediump vec2 uv;

void main() {
    // Preserve the height of the planted banks, narrowing the central channel on tall screens.
    vec2 p = uv;
    float crop = clamp(aspect / 1.6, .60, 1.);
    p.x = .5 + (uv.x - .5) * crop;
    vec3 color = texture2D(reef, p).rgb;
    float t = time;
    if (p.y < .24) {
        // Two wave trains modulate the reflected sky at the surface.
        vec2 w = vec2(p.x * 36., p.y * 165.);
        vec2 wave = sin(w + vec2(2., -1.) * t + sin(w.yx * .63 - t));
        vec3 reflection = texture2D(reef, p + wave * vec2(.006, .003)).rgb;
        float weight = 1. - smoothstep(.03, .24, p.y);
        color += weight * ((reflection - color) * .62 + .06 * wave.x * wave.y);
    }
    // Shafts radiate from the same off-centre patch of sunlight as the environment.
    float ray = (p.x - .12) / (p.y + .32);
    float light = sin(27. * ray + t * .8) + sin(47. * ray - t * .40);
    float fade = max(0., 1. - p.y * 1.6) / (1. + 6. * ray * ray);
    color += vec3(.068, .086, .078) * fade * light;

    if (p.y > .65) {
        // Intersect the view ray with the sand. Ripples get finer towards the horizon.
        float d = 1.55 / max(.08, 2. * p.y - 1.30);
        vec2 sand = vec2((p.x - .5) * 3.2, 1.) * d;
        vec2 q = sand * 3.6;
        vec2 flow = sin(q.yx * .73 + vec2(.85, -.65) * t);
        vec2 wave = sin(q + 1.24 * flow + vec2(.50, -.60) * t);
        float caustic = abs(wave.x + .92 * wave.y);
        float glint = 1. - smoothstep(.0, .21, caustic);
        float strength = smoothstep(.67, .8, p.y);
        color += strength * vec3(1., .95, .72) * (.13 * glint + .042 * flow.x * flow.y - .018);
    }
    gl_FragColor = vec4(color, 1.);
}
