uniform int carbonCopies;
uniform vec3 carbonOffsets[5];
uint carbon_base;
float carbon_float(uint at) { return uintBitsToFloat(carbon_data[carbon_base + at]); }
vec3 carbon_vector(uint at) { return vec3(carbon_float(at), carbon_float(at + 1u), carbon_float(at + 2u)); }
void main() {
    vec3 position;
    mat3 rotation;
    mat3 tangentRotation;
    uint light;
#if CARBON_MODE == 0
    carbon_base = uint(gl_InstanceID) * 36u;
    mat4 instance = mat4(vec4(carbon_vector(0u), carbon_float(3u)), vec4(carbon_vector(4u), carbon_float(7u)),
            vec4(carbon_vector(8u), carbon_float(11u)), vec4(carbon_vector(12u), carbon_float(15u)));
    position = (instance * vec4(iris_Position, 1.0)).xyz;
    rotation = mat3(carbon_vector(22u), carbon_vector(25u), carbon_vector(28u));
    tangentRotation = mat3(instance);
    light = uint(carbon_float(20u)) | (uint(carbon_float(21u)) << 16u);
    carbon_iris_UV1 = iris_UV1;
    carbon_iris_Entity = iris_Entity;
#else
    carbon_base = uint(gl_InstanceID / carbonCopies) * 23u;
    mat4x3 instance = mat4x3(carbon_vector(0u), carbon_vector(3u), carbon_vector(6u), carbon_vector(9u));
    position = instance * vec4(iris_Position + carbonOffsets[gl_InstanceID % carbonCopies], 1.0);
    rotation = mat3(carbon_vector(12u), carbon_vector(15u), carbon_vector(18u));
    tangentRotation = mat3(instance);
    light = carbon_data[carbon_base + 21u];
    carbon_iris_UV1 = iris_UV1;
    carbon_iris_Entity = iris_Entity;
#endif
    carbon_iris_Position = position;
    carbon_iris_Normal = normalize(rotation * iris_Normal);
    carbon_at_tangent = vec4(normalize(tangentRotation * at_tangent.xyz), at_tangent.w * sign(determinant(tangentRotation)));
    carbon_iris_UV2 = CARBON_UV2_TYPE(max(vec2(iris_UV2), vec2(light & 65535u, light >> 16u)));
    carbon_original_main();
}
