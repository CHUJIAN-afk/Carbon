uniform int carbonCopies;
uniform vec3 carbonOffsets[5];
uniform int carbonEntityMode;
uniform int carbonGui3d;
uniform vec3 carbonCamera;
uniform float carbonClock;
uniform float carbonScaleY;
uint carbon_base;
float carbon_float(uint at) { return uintBitsToFloat(carbon_data[carbon_base + at]); }
vec3 carbon_vector(uint at) { return vec3(carbon_float(at), carbon_float(at + 1u), carbon_float(at + 2u)); }
void main() {
    vec3 position;
    mat3 rotation;
    mat3 tangentRotation;
    uint light;
#if CARBON_MODE == 0
    carbon_base = uint(gl_InstanceID) * 32u;
    mat4 instance = mat4(vec4(carbon_vector(0u), carbon_float(3u)), vec4(carbon_vector(4u), carbon_float(7u)),
            vec4(carbon_vector(8u), carbon_float(11u)), vec4(carbon_vector(12u), carbon_float(15u)));
    position = (instance * vec4(iris_Position, 1.0)).xyz;
    rotation = mat3(carbon_vector(16u), carbon_vector(19u), carbon_vector(22u));
    tangentRotation = mat3(instance);
    light = carbon_data[carbon_base + 25u];
    uint overlay = carbon_data[carbon_base + 26u];
    carbon_iris_UV1 = CARBON_UV1_TYPE(overlay & 65535u, overlay >> 16u);
    carbon_iris_Entity = ivec3(carbon_data[carbon_base + 28u], carbon_data[carbon_base + 29u], carbon_data[carbon_base + 30u]);
#elif CARBON_MODE == 1
    carbon_base = uint(gl_InstanceID / carbonCopies) * 23u;
    mat4x3 instance = mat4x3(carbon_vector(0u), carbon_vector(3u), carbon_vector(6u), carbon_vector(9u));
    position = instance * vec4(iris_Position + carbonOffsets[gl_InstanceID % carbonCopies], 1.0);
    rotation = mat3(carbon_vector(12u), carbon_vector(15u), carbon_vector(18u));
    tangentRotation = mat3(instance);
    light = carbon_data[carbon_base + 21u];
    carbon_iris_UV1 = iris_UV1;
    carbon_iris_Entity = iris_Entity;
#else
    carbon_base = uint(gl_InstanceID / carbonCopies) * 9u;
    vec3 translation = carbon_vector(0u);
    vec4 params = vec4(carbon_float(3u), carbon_float(4u), carbon_float(5u), carbon_float(6u));
    vec3 p = iris_Position + carbonOffsets[gl_InstanceID % carbonCopies];
    if (carbonEntityMode == 0) {
        float age = carbonClock + params.x;
        float angle = age / 20.0 + params.y;
        float s = sin(angle);
        float c = cos(angle);
        rotation = mat3(c, 0.0, -s, 0.0, 1.0, 0.0, s, 0.0, c);
        position = rotation * p + translation - carbonCamera;
        position.y += 0.25 * carbonScaleY;
        if (params.z != 0.0) {
            position.y += sin(age / 10.0 + params.y) * 0.1 + 0.1;
        }
    } else if (carbonEntityMode == 1) {
        float sx = sin(params.x);
        float cx = cos(params.x);
        float sy = sin(params.y);
        float cy = cos(params.y);
        if (carbonGui3d != 0) p.y -= 0.2;
        p = vec3(p.x * cx + p.z * sx, p.y, -p.x * sx + p.z * cx);
        if (carbonGui3d != 0) p.y += 0.2;
        p.yz += params.zw;
        p = vec3(p.x * cy - p.y * sy, p.x * sy + p.y * cy, p.z);
        p = vec3(p.x, -p.z, p.y);
        position = p + translation - carbonCamera;
        mat3 ry = mat3(cx, 0.0, -sx, 0.0, 1.0, 0.0, sx, 0.0, cx);
        mat3 rz = mat3(cy, sy, 0.0, -sy, cy, 0.0, 0.0, 0.0, 1.0);
        mat3 rx = mat3(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, -1.0, 0.0);
        rotation = rx * rz * ry;
    } else {
        float rx = 1.57079632679 + params.x;
        float sx = sin(rx);
        float cx = cos(rx);
        float sy = sin(params.y);
        float cy = cos(params.y);
        mat3 rotX = mat3(1.0, 0.0, 0.0, 0.0, cx, sx, 0.0, -sx, cx);
        mat3 rotY = mat3(cy, 0.0, -sy, 0.0, 1.0, 0.0, sy, 0.0, cy);
        rotation = rotY * rotX;
        position = rotation * p + translation - carbonCamera;
    }
    tangentRotation = rotation;
    light = carbon_data[carbon_base + 7u];
    carbon_iris_UV1 = iris_UV1;
    carbon_iris_Entity = iris_Entity;
#endif
    carbon_iris_Position = position;
    carbon_iris_Normal = normalize(rotation * iris_Normal);
    carbon_at_tangent = vec4(normalize(tangentRotation * at_tangent.xyz), at_tangent.w * sign(determinant(tangentRotation)));
    carbon_iris_UV2 = CARBON_UV2_TYPE(max(vec2(iris_UV2), vec2(light & 65535u, light >> 16u)));
    carbon_original_main();
}
