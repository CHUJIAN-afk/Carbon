#version 330 core

uniform sampler2D Sampler0;
uniform int Pass;
uniform float GlintAlpha;
uniform vec4 ColorModulator;
uniform float FogStart;
uniform float FogEnd;
uniform vec4 FogColor;

in float vertexDistance;
in vec4 vertexColor;
in vec4 lightMapColor;
in vec4 overlayColor;
in vec2 texCoord;
out vec4 fragColor;

void main() {
    vec4 color = texture(Sampler0, texCoord);
    if (Pass == 2) {
        if (color.a == 0.0) discard;
        fragColor = vec4(ColorModulator.rgb * vertexColor.rgb, ColorModulator.a);
    } else if (color.a < 0.1) {
        discard;
    } else if (Pass == 1) {
        color *= ColorModulator;
        float fade = FogStart == FogEnd ? float(vertexDistance <= FogStart)
                : 1.0 - smoothstep(FogStart, FogEnd, vertexDistance);
        fragColor = vec4(color.rgb * fade * GlintAlpha, color.a);
    } else {
        color *= vertexColor * ColorModulator;
        color.rgb = mix(overlayColor.rgb, color.rgb, overlayColor.a);
        color *= lightMapColor;
        if (vertexDistance > FogStart) {
            float fog = vertexDistance < FogEnd ? smoothstep(FogStart, FogEnd, vertexDistance) : 1.0;
            color.rgb = mix(color.rgb, FogColor.rgb, fog * FogColor.a);
        }
        fragColor = color;
    }
}
