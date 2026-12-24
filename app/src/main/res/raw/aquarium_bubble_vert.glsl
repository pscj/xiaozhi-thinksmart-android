attribute vec3 position;
uniform float time;
uniform float size;
varying mediump float opacity;
void main() {
    float age = fract(position.y + time * (.055 + .034 * position.z));
    float x = position.x + .016 * sin(age * 14. + time) + .008 * sin(time + position.y * 19.);
    gl_Position = vec4(x, -.68 + age * 1.65, .78, 1.);
    gl_PointSize = size * (.003 + .009 * position.z);
    opacity = .64 * smoothstep(0., .13, age) * (1. - smoothstep(.68, 1., age));
}
