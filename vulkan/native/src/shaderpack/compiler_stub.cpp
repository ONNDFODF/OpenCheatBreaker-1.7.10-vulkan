// OpenCheatBreaker 移植版：shader pack 编译器 stub
//
// 上游 Astatine 用 glslang 在运行时把 GLSL 编成 SPIR-V（Iris shader pack 用）。
// 本分支不接 shader pack（见 src/vulkan/java/yt/ren/astatine/shaderpack/Shaderpacks.java），
// 而 glslang 的 FetchContent 需要访问 github，Vulkan SDK 里也不带 GlslangToSpv.h，
// 所以这里提供同签名的实现：编译一律失败，调用方按“pack 不可用”处理，程序照常跑。
//
// 要真正接 shader pack 时：把 upstream 的 src/shaderpack/compiler.cpp 换回来，
// 并让 CMakeLists 链接 SDK 的 glslang.lib（或联网 FetchContent glslang）。

#include "shaderpack/compiler.h"

namespace at::shaderpack {
    ShaderCompiler::ShaderCompiler(u32 vulkanVersion) : vulkanVersion(vulkanVersion) {
    }

    ShaderCompiler::~ShaderCompiler() = default;

    CompiledShader ShaderCompiler::compile(ShaderStage stage, const std::string &name,
                                           const std::string &source) const {
        (void) stage;
        (void) source;
        CompiledShader result;
        result.log = "shader pack compiler is disabled in the OpenCheatBreaker build: " + name;
        return result;
    }

    std::vector<CompiledShader> ShaderCompiler::compileAll(const std::vector<ShaderSource> &sources) const {
        std::vector<CompiledShader> results;
        results.reserve(sources.size());
        for (const ShaderSource &entry : sources) {
            results.push_back(compile(entry.stage, entry.name, entry.source));
        }
        return results;
    }
} // namespace at::shaderpack
