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
uniform float ScaleY;
layout(std140) uniform Lighting { vec3 Light0; vec3 Light1; };
uniform sampler2D Sampler2;

out float vertexDistance;
out float horizontalDistance;
out vec4 vertexColor;
out vec4 lightMapColor;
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
        relativePosition.y += ScaleY;
        if (Params.z != 0.0) {
            relativePosition.y += sin(age / 10.0 + Params.y) * 0.1 + 0.1;
        }
        n = rot * n;
    } else if (Mode == 1) {
        float sx = sin(Params.x);
        float cx = cos(Params.x);
        float sy = sin(Params.y);
        float cy = cos(Params.y);
        if (Gui3d != 0) p.y -= ScaleY;
        p = vec3(p.x * cx + p.z * sx, p.y, -p.x * sx + p.z * cx);
        if (Gui3d != 0) p.y += ScaleY;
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
    gl_Position = Projection * View * vec4(relativePosition, 1.0);
    vertexDistance = length(relativePosition);
    horizontalDistance = max(length(relativePosition.xz), abs(relativePosition.y));
    float light = UV1.x == 0 ? 1.0 : min(1.0, (max(0.0, dot(Light0, normal)) + max(0.0, dot(Light1, normal))) * 0.6 + 0.4);
    vertexColor = Pass == 2 ? vec4(vec3((TeamColor >> 16u) & 255u, (TeamColor >> 8u) & 255u, TeamColor & 255u) / 255.0, 1.0)
            : vec4(Color.rgb * light, Color.a);
    lightMapColor = UV1.y == 0 ? vec4(1.0) : texture(Sampler2, clamp(vec2(max(UV2, Light)) / 256.0 + 0.5 / 16.0, vec2(0.5 / 16.0), vec2(15.5 / 16.0)));
    texCoord = Pass != 1 ? UV0 : (TextureMat * vec4(UV0, 0.0, 1.0)).xy;
}
