attribute vec2 position;
uniform vec4 center;
uniform float aspect;
uniform vec2 direction;
varying mediump vec2 coord;
varying mediump float opacity;
void main() {
    float height = center.y + .30 * center.z + 1.55;
    vec2 ground = center.xz + vec2(.34, .12) * height;
    ground += center.w * (.69 * direction * position.x +
        .32 * vec2(-direction.y, direction.x) * position.y);
    gl_Position = vec4(ground.x / aspect, -.30 * ground.y - 1.55, 0., ground.y);
    opacity = .37 / (1. + .44 * height * height);
    coord = position;
}
