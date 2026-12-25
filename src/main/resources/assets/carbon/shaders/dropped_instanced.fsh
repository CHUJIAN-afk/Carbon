#version 330 core

uniform sampler2D Sampler0;
uniform int Pass;
uniform float GlintAlpha;
uniform vec4 ColorModulator;
uniform float FogStart;
uniform float FogEnd;
uniform float RenderFogStart;
uniform float RenderFogEnd;
uniform vec4 FogColor;

in float vertexDistance;
in float horizontalDistance;
in vec4 vertexColor;
in vec4 lightMapColor;
in vec2 texCoord;
out vec4 fragColor;

float fogValue(float distance, float start, float end) {
    return distance <= start ? 0.0 : distance >= end ? 1.0 : (distance - start) / (end - start);
}

void main() {
    vec4 color = texture(Sampler0, texCoord);
    if (Pass == 2) {
        if (color.a == 0.0) discard;
        fragColor = vec4(ColorModulator.rgb * vertexColor.rgb, ColorModulator.a);
    } else if (color.a < 0.1) {
        discard;
    } else if (Pass == 1) {
        float fade = 1.0 - max(fogValue(vertexDistance, FogStart, FogEnd), fogValue(horizontalDistance, RenderFogStart, RenderFogEnd));
        fragColor = vec4(color.rgb * fade * GlintAlpha, color.a);
    } else {
        color *= vertexColor * ColorModulator;
        color *= lightMapColor;
        float fog = max(fogValue(vertexDistance, FogStart, FogEnd), fogValue(horizontalDistance, RenderFogStart, RenderFogEnd));
        color.rgb = mix(color.rgb, FogColor.rgb, fog * FogColor.a);
        fragColor = color;
    }
}
