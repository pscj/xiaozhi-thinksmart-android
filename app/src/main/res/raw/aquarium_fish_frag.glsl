precision mediump float;
uniform sampler2D atlas;
varying vec2 uv;
varying vec3 lighting;
void main() {
    vec4 skin = texture2D(atlas, uv);
    if (skin.a < .54) discard;
    vec3 color = skin.rgb / skin.a * lighting.x + lighting.z * vec3(.76, .94, 1.);
    gl_FragColor = vec4(mix(color, vec3(.015, .48, .73), lighting.y), 1.);
}
