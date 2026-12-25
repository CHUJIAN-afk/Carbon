#version 330 core

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;
layout(location = 3) in ivec2 UV1;
layout(location = 4) in ivec2 UV2;
layout(location = 5) in vec3 Normal;
layout(location = 6) in vec3 Translation;
layout(location = 7) in vec4 Params;
layout(location = 8) in ivec2 Light;
layout(location = 9) in uint TeamColor;

uniform mat4 View;
uniform mat4 Projection;
uniform mat4 TextureMat;
uniform int Pass;
uniform int Mode;
uniform int Copies;
uniform int Gui3d;
uniform vec3 Offsets[5];
uniform vec3 Camera;
uniform float Clock;
uniform float GroundScaleY;
uniform int FogShape;
uniform vec3 Light0;
uniform vec3 Light1;
uniform sampler2D Sampler1;
uniform sampler2D Sampler2;

out float vertexDistance;
out vec4 vertexColor;
out vec4 lightMapColor;
out vec4 overlayColor;
out vec2 texCoord;

void main() {
    vec3 p = Position + Offsets[gl_InstanceID % Copies];
    vec3 n = Normal;
    vec3 relativePosition;
    if (Mode == 0) {
        float age = Clock + Params.x;
        float angle = age / 20.0 + Params.y;
        float s = sin(angle);
        float c = cos(angle);
        mat3 rot = mat3(c, 0.0, -s, 0.0, 1.0, 0.0, s, 0.0, c);
        relativePosition = rot * p + Translation - Camera;
        relativePosition.y += 0.25 * GroundScaleY;
        if (Params.z != 0.0) {
            relativePosition.y += sin(age / 10.0 + Params.y) * 0.1 + 0.1;
        }
        n = rot * n;
    } else if (Mode == 1) {
        float sx = sin(Params.x);
        float cx = cos(Params.x);
        float sy = sin(Params.y);
        float cy = cos(Params.y);
        if (Gui3d != 0) p.y -= 0.2;
        p = vec3(p.x * cx + p.z * sx, p.y, -p.x * sx + p.z * cx);
        if (Gui3d != 0) p.y += 0.2;
        p.yz += Params.zw;
        p = vec3(p.x * cy - p.y * sy, p.x * sy + p.y * cy, p.z);
        p = vec3(p.x, -p.z, p.y);
        relativePosition = p + Translation - Camera;
        n = vec3(n.x * cx + n.z * sx, n.y, -n.x * sx + n.z * cx);
        n = vec3(n.x * cy - n.y * sy, n.x * sy + n.y * cy, n.z);
        n = vec3(n.x, -n.z, n.y);
    } else {
        float rx = 1.57079632679 + Params.x;
        float sx = sin(rx);
        float cx = cos(rx);
        float sy = sin(Params.y);
        float cy = cos(Params.y);
        p = vec3(p.x, p.y * cx - p.z * sx, p.y * sx + p.z * cx);
        p = vec3(p.x * cy + p.z * sy, p.y, -p.x * sy + p.z * cy);
        relativePosition = p + Translation - Camera;
        n = vec3(n.x, n.y * cx - n.z * sx, n.y * sx + n.z * cx);
        n = vec3(n.x * cy + n.z * sy, n.y, -n.x * sy + n.z * cy);
    }
    vec3 normal = normalize(n);
    normal = trunc(clamp(normal, -1.0, 1.0) * 127.0) / 127.0;
    gl_Position = Projection * View * vec4(relativePosition, 1.0);
    vertexDistance = FogShape == 0 ? length(relativePosition)
            : max(length(relativePosition.xz), abs(relativePosition.y));
    float light = min(1.0, (max(0.0, dot(Light0, normal)) + max(0.0, dot(Light1, normal))) * 0.6 + 0.4);
    vertexColor = Pass == 2 ? vec4(vec3((TeamColor >> 16u) & 255u, (TeamColor >> 8u) & 255u, TeamColor & 255u) / 255.0, 1.0)
            : vec4(Color.rgb * light, Color.a);
    lightMapColor = texelFetch(Sampler2, clamp(max(UV2, Light) / 16, ivec2(0), ivec2(15)), 0);
    overlayColor = texelFetch(Sampler1, UV1, 0);
    texCoord = Pass != 1 ? UV0 : (TextureMat * vec4(UV0, 0.0, 1.0)).xy;
}
