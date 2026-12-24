attribute vec3 position;
attribute vec2 blade; // height along blade, phase
attribute vec3 tint;  // colour variation, ridge brightness, length
uniform float time;
uniform float aspect;
varying mediump vec4 color;

void main() {
    vec3 world = position;
    float sway = sin(time * 1.08 + world.x * 1.9) + .44 * sin(time * 1.7 + blade.y);
    world.x += .13 * sway * blade.x * blade.x * tint.z;
    world.y -= .022 * abs(sway) * blade.x;
    gl_Position = vec4(world.x / aspect, world.y, world.z - 1., world.z);
    vec3 leaf = mix(vec3(.035, .51, .38), vec3(.51, .72, .11), tint.x);
    float light = (.35 + .80 * blade.x) * tint.y + .09 * sway;
    color = vec4(leaf * light + vec3(.008, .06, .075), smoothstep(0., .36, blade.x));
}
