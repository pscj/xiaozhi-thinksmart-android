attribute vec2 position;
varying mediump vec2 uv;
void main() {
    uv = position * vec2(.5, -.5) + .5;
    gl_Position = vec4(position, .99, 1.);
}
