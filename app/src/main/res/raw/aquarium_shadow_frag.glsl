precision mediump float;
varying vec2 coord;
varying float opacity;
void main() {
    gl_FragColor = vec4(.01, .17, .29, opacity * (1. - smoothstep(.02, 1., dot(coord, coord))));
}
