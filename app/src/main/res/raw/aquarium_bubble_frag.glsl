precision mediump float;
varying float opacity;
void main() {
    vec2 p = gl_PointCoord * 2. - 1.;
    float r = length(p);
    float rim = smoothstep(.49, .86, r) * (1. - smoothstep(.83, 1., r));
    float highlight = 1. - smoothstep(.05, .36, length(p + vec2(.39, .5)));
    gl_FragColor = vec4(.83, .98, 1., opacity * (.52 * rim + highlight));
}
