// shader pack / 自定义 GLSL 编译器（shaderc 版）
//
// 上游 Astatine 用 glslang 源码（CMake FetchContent 从 github 拉）编 SPIR-V。
// 本机访问不了 github，而 Vulkan SDK 自带一套预编译的 shaderc（内含 glslang + SPIRV-Tools），
// 所以这里改用它的 C API：同样的 GLSL→SPIR-V，只是不需要在构建期联网。
//
// 代价：shaderc_combined.lib 是用 /MD（动态 CRT）编的，astatine.dll 也得跟着用 /MD。
// JVM 本身是 MSVC /MD 编译的，进程里本来就有 vcruntime140/msvcp140，所以运行时没有额外依赖。
//
// 想要回 glslang 源码版：把 D:\vk-build\compiler.cpp.glslang.bak 拷回来，CMakeLists 用
// D:\vk-build\CMakeLists.txt.mt.bak（那份是 FetchContent + /MT）。

#include "shaderpack/compiler.h"

#include "core/threads.h"
#include "core/vk.h"

#include <shaderc/shaderc.h>

#include <algorithm>
#include <atomic>
#include <exception>
#include <thread>

namespace at::shaderpack {
    namespace {
        shaderc_shader_kind kind(ShaderStage stage) {
            switch (stage) {
                case ShaderStage::VERTEX: return shaderc_vertex_shader;
                case ShaderStage::GEOMETRY: return shaderc_geometry_shader;
                case ShaderStage::TESS_CONTROL: return shaderc_tess_control_shader;
                case ShaderStage::TESS_EVAL: return shaderc_tess_evaluation_shader;
                case ShaderStage::FRAGMENT: return shaderc_fragment_shader;
                case ShaderStage::COMPUTE: return shaderc_compute_shader;
            }
            return shaderc_vertex_shader;
        }

        shaderc_env_version env(u32 vulkanVersion) {
            u32 minor = VK_API_VERSION_MAJOR(vulkanVersion) > 1 ? 3 : VK_API_VERSION_MINOR(vulkanVersion);
            switch (minor) {
                case 0: return shaderc_env_version_vulkan_1_0;
                case 1: return shaderc_env_version_vulkan_1_1;
                case 2: return shaderc_env_version_vulkan_1_2;
                default: return shaderc_env_version_vulkan_1_3;
            }
        }

        void appendLog(std::string &log, const char *text) {
            if (!text || !*text) return;
            if (!log.empty() && log.back() != '\n') log += '\n';
            log += text;
        }
    } // namespace

    ShaderCompiler::ShaderCompiler(u32 vulkanVersion) : vulkanVersion(vulkanVersion) {
    }

    ShaderCompiler::~ShaderCompiler() = default;

    CompiledShader ShaderCompiler::compile(ShaderStage stage, const std::string &name,
                                           const std::string &source) const {
        CompiledShader result;

        shaderc_compiler_t compiler = shaderc_compiler_initialize();
        if (!compiler) {
            result.log = "shaderc: cannot create a compiler";
            return result;
        }

        shaderc_compile_options_t options = shaderc_compile_options_initialize();
        shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, env(vulkanVersion));
        shaderc_compile_options_set_optimization_level(options, shaderc_optimization_level_zero);

        shaderc_compilation_result_t compiled = shaderc_compile_into_spv(
            compiler, source.data(), source.size(), kind(stage), name.c_str(), "main", options);

        if (compiled && shaderc_result_get_compilation_status(compiled) == shaderc_compilation_status_success) {
            const auto *words = reinterpret_cast<const u32 *>(shaderc_result_get_bytes(compiled));
            std::size_t count = shaderc_result_get_length(compiled) / sizeof(u32);
            if (words && count > 0) result.code.assign(words, words + count);
        } else if (compiled) {
            appendLog(result.log, shaderc_result_get_error_message(compiled));
        } else {
            result.log = "shaderc: out of memory while compiling " + name;
        }

        if (compiled) shaderc_result_release(compiled);
        shaderc_compile_options_release(options);
        shaderc_compiler_release(compiler);
        return result;
    }

    std::vector<CompiledShader> ShaderCompiler::compileAll(const std::vector<ShaderSource> &sources) const {
        std::vector<CompiledShader> results(sources.size());
        if (sources.empty()) return results;
        std::atomic<std::size_t> next{0};
        auto work = [&] {
            for (std::size_t index; (index = next.fetch_add(1, std::memory_order_relaxed)) < sources.size();) {
                const ShaderSource &source = sources[index];
                try {
                    results[index] = compile(source.stage, source.name, source.source);
                } catch (const std::exception &error) {
                    results[index].log = error.what();
                }
            }
        };
        u32 hardware = std::max(std::thread::hardware_concurrency(), 1u);
        auto count = static_cast<u32>(std::min<std::size_t>(sources.size(), std::clamp(hardware / 2, 1u, 8u)));
        std::vector<std::thread> threads;
        threads.reserve(count);
        for (u32 i = 0; i < count; i++) {
            threads.emplace_back(work);
            lowerPriority(threads.back());
        }
        for (std::thread &thread: threads) thread.join();
        return results;
    }
} // namespace at::shaderpack
