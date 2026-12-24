attribute vec3 position;
attribute vec2 texcoord;
attribute vec3 shape;
uniform vec4 center; // world position, body length
uniform vec4 heading; // unit heading in XZ, pitch, tail phase
uniform float aspect;
uniform float time;
varying mediump vec2 uv;
varying mediump vec3 lighting;

void main() {
    vec3 local = position;
    float u = shape.x;
    // A travelling muscle wave grows from the gill cover to the tail.
    float amplitude = .12 * u * u;
    float phase = heading.w - 5.4 * u;
    local.z += amplitude * sin(phase);
    local.x -= .045 * u * u * cos(phase) * cos(phase);
    vec3 forward = vec3(heading.x, heading.z, heading.y);
    vec3 side = vec3(-heading.y, 0., heading.x);
    vec3 up = vec3(-heading.x * heading.z, 1., -heading.y * heading.z);
    vec3 world = center.xyz + center.w * (up * local.y + side * local.z - forward * local.x);
    gl_Position = vec4(world.x / aspect, world.y, world.z - 1., world.z);
    uv = texcoord;

    vec3 normal = up * shape.y + side * shape.z + forward * (.38 - u + amplitude * cos(phase));
    vec3 sun = vec3(-.45, .84, -.3);
    float diffuse = max(dot(normal, sun), 0.);
    float ripple = sin(7. * world.x + 3. * world.z + time + sin(8. * world.y - time));
    float sheen = pow(max(0., dot(normal, vec3(-.26, .52, -.65))), 8.);
    lighting = vec3(.87 + diffuse * .38 + .09 * ripple,
                    clamp((world.z - 3.) * .041, 0., .56), min(.28, sheen * .17));
}
