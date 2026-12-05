# 构建 Vulkan native 渲染器（来自 luka-vulkan 的 astatine native）
# 用法：
#   Set-ExecutionPolicy -Scope Process Bypass -Force; .\tools\build-native.ps1
#   Set-ExecutionPolicy -Scope Process Bypass -Force; .\tools\build-native.ps1 -ConfigureOnly
param(
    [switch]$ConfigureOnly,
    [string]$BuildType = "Release"
)

$ErrorActionPreference = 'Stop'

$Root      = Split-Path -Parent $PSScriptRoot
$Src       = Join-Path $Root 'vulkan\native'
$Out       = Join-Path $Root 'vulkan\natives'
# 短 build 路径：MSVC 在 glslang 的深层 _deps 路径上会报 C1083
$Build     = 'D:\vk-build'
$VulkanSdk = if ($env:VULKAN_SDK) { $env:VULKAN_SDK } else { 'C:\VulkanSDK\1.4.363.0' }
$JdkHome   = if ($env:JDK21) { $env:JDK21 } else { 'C:\Program Files\Java\jdk-21' }
$VcVars    = 'C:\Program Files (x86)\Microsoft Visual Studio\18\BuildTools\VC\Auxiliary\Build\vcvars64.bat'
if (-not (Test-Path $VcVars)) {
    $inst = & 'C:\Program Files (x86)\Microsoft Visual Studio\Installer\vswhere.exe' -latest -products * -property installationPath
    $VcVars = Join-Path $inst 'VC\Auxiliary\Build\vcvars64.bat'
}
$Ninja = (Get-ChildItem "$env:LOCALAPPDATA\Microsoft\WinGet\Packages" -Recurse -Filter ninja.exe -ErrorAction SilentlyContinue |
          Select-Object -First 1 -ExpandProperty FullName)

foreach ($p in @($Src, $VcVars, "$VulkanSdk\Bin\glslc.exe", "$JdkHome\include\jni.h")) {
    if (-not (Test-Path $p)) { throw "missing: $p" }
}
if (-not $Ninja) { throw 'ninja.exe not found (winget install Ninja-build.Ninja)' }

New-Item -ItemType Directory -Force -Path $Out, $Build | Out-Null

$env:VULKAN_SDK = $VulkanSdk
$env:PATH = "$(Split-Path $Ninja);$VulkanSdk\Bin;$env:PATH"

"== native build =="
"  src    : $Src"
"  build  : $Build"
"  out    : $Out"
"  vulkan : $VulkanSdk"
"  jdk    : $JdkHome"
"  ninja  : $(Split-Path $Ninja)"

function Invoke-Cmake([string]$name, [string]$cmakeArgs) {
    $bat = Join-Path $Build "$name.bat"
    $out = Join-Path $Build "$name.out.log"
    $err = Join-Path $Build "$name.err.log"
    $lines = @(
        '@echo off',
        "call `"$VcVars`" >nul || exit /b 1",
        "cmake $cmakeArgs || exit /b 2"
    )
    Set-Content -Path $bat -Value $lines -Encoding ASCII
    # Start-Process 直接重定向到文件：cmd 的进度输出走 stderr，用管道会被 PowerShell 当成异常截断
    $p = Start-Process -FilePath 'cmd.exe' -ArgumentList '/c', $bat -NoNewWindow -Wait -PassThru `
        -RedirectStandardOutput $out -RedirectStandardError $err
    Write-Host '--- stdout tail ---'
    if (Test-Path $out) { Get-Content $out -Tail 25 | Write-Host }
    Write-Host '--- stderr tail ---'
    if (Test-Path $err) { Get-Content $err -Tail 25 | Write-Host }
    return $p.ExitCode
}

$configureArgs = "-G Ninja -S `"$Src`" -B `"$Build`" -DCMAKE_BUILD_TYPE=$BuildType " +
                 "-DCMAKE_C_COMPILER=cl -DCMAKE_CXX_COMPILER=cl " +
                 "-DASTATINE_JAVA_HOME=`"$JdkHome`" -DASTATINE_OUTPUT_DIR=`"$Out`""
$code = Invoke-Cmake 'configure' $configureArgs
if ($code -ne 0) { throw "configure failed: $code" }

if ($ConfigureOnly) { '== configure only, done =='; return }

'== build =='
$code = Invoke-Cmake 'build' "--build `"$Build`" --config $BuildType --parallel"
if ($code -ne 0) { throw "build failed: $code" }

'== artifacts =='
Get-ChildItem $Out -Recurse -File | Select-Object FullName, @{n='MB';e={[math]::Round($_.Length/1MB,2)}} | Format-Table -AutoSize
