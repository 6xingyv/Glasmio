# SPDX-License-Identifier: Apache-2.0
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$BuildRoot,
    [ValidateSet('auto','true','false')][string]$Mode='auto',
    [string]$NuGetPackages,
    [string]$MSBuild
)

$ErrorActionPreference = 'Stop'
$build = [IO.Path]::GetFullPath($BuildRoot)
$work = Join-Path $build 'work'
$output = Join-Path $build 'resources'
$names = @('BellCaption.dll','Microsoft.WindowsAppRuntime.Bootstrap.dll','WindowsAppSDK-LICENSE.txt')
$null = New-Item -ItemType Directory -Path $output -Force
$canonicalOutput = (Resolve-Path -LiteralPath $output).ProviderPath
$building = Get-Item -LiteralPath $canonicalOutput -Force
while ($building) {
    if ($building.Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw "Refusing to produce native files through a reparse point: $($building.FullName)"
    }
    $building = $building.Parent
}

function Unavailable([string]$why) {
    if ($Mode -eq 'true') { throw $why }
    # This is the Gradle task's generated output, never the source or a vendor directory.
    # Ensure stageWindowsDesktopChrome cannot see a stale pair after a stock fallback.
    foreach ($name in $names) {
        $item = Join-Path $canonicalOutput $name
        if (Test-Path -LiteralPath $item -PathType Leaf) {
            $file = Get-Item -LiteralPath $item -Force
            if ($file.Directory.FullName -ne $canonicalOutput -or
                ($file.Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw "Unexpected generated item: $item" }
            Remove-Item -LiteralPath $file.FullName
        }
    }
    Write-Host "Glasmio Windows AppWindow omitted: $why"
    exit 0
}

if ($Mode -eq 'false') { Unavailable 'disabled' }
if ([Environment]::OSVersion.Platform -ne 'Win32NT' -or
    [Runtime.InteropServices.RuntimeInformation]::OSArchitecture.ToString() -ne 'X64') {
    Unavailable 'a Windows x64 host is required'
}
$pf86 = [Environment]::GetEnvironmentVariable('ProgramFiles(x86)')
$vswhere = Join-Path $pf86 'Microsoft Visual Studio/Installer/vswhere.exe'
if (!$MSBuild -and (Test-Path -LiteralPath $vswhere -PathType Leaf)) {
    $MSBuild = & $vswhere -latest -products '*' -requires Microsoft.Component.MSBuild Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -find 'MSBuild\Current\Bin\MSBuild.exe' | Select-Object -First 1
}
if (!$MSBuild -or !(Test-Path -LiteralPath $MSBuild -PathType Leaf)) { Unavailable 'MSBuild and the Visual Studio C++ v143 tools are required' }
$sdk = if ($env:WindowsSdkDir) { $env:WindowsSdkDir } else { Join-Path $pf86 'Windows Kits/10' }
if (!(Test-Path -LiteralPath (Join-Path $sdk 'Include/10.0.26100.0/um/Windows.h') -PathType Leaf)) {
    Unavailable 'Windows SDK 10.0.26100.0 is required'
}

# Build in Gradle-owned scratch so generated C++/WinRT/MSBuild files never modify this source tree.
$null = New-Item -ItemType Directory -Path $work -Force
if ((Get-Item -LiteralPath $work -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "Unexpected native work directory: $work" }
foreach ($name in 'BellCaption.vcxproj','BellCaption.cpp','BellCaption.h','BellPointerInput.h','BellMicaController.cpp','BellWallpaper.cpp','BellMediaSession.cpp','OwnerDispatch.cpp') {
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot $name) -Destination $work
}
if (!$NuGetPackages) { $NuGetPackages = Join-Path $work 'nuget' }
$NuGetPackages = [IO.Path]::GetFullPath($NuGetPackages)
$project = Join-Path $work 'BellCaption.vcxproj'
$arguments = @($project,'/nologo','/p:Configuration=Release','/p:Platform=x64',("/p:RestorePackagesPath="+$NuGetPackages))
& $MSBuild @arguments '/t:Restore'
if ($LASTEXITCODE -ne 0) { throw "BellCaption restore failed ($LASTEXITCODE)" }
$cpp = Join-Path $NuGetPackages 'microsoft.windows.cppwinrt/2.0.250303.1/bin'
if (!(Test-Path -LiteralPath (Join-Path $cpp 'cppwinrt.exe') -PathType Leaf)) { throw 'The pinned C++/WinRT executable was not restored.' }
& $MSBuild @arguments '/t:Build' ("/p:CppWinRTPath="+$cpp+[IO.Path]::DirectorySeparatorChar)
if ($LASTEXITCODE -ne 0) { throw "BellCaption build failed ($LASTEXITCODE)" }

$foundation = Join-Path $NuGetPackages 'microsoft.windowsappsdk.foundation/1.8.260803002'
$produced = @(
    (Join-Path $work 'x64/Release/BellCaption.dll'),
    (Join-Path $foundation 'runtimes/win-x64/native/Microsoft.WindowsAppRuntime.Bootstrap.dll'),
    (Join-Path $foundation 'license.txt')
)
foreach ($file in $produced) {
    if (!(Test-Path -LiteralPath $file -PathType Leaf) -or (Get-Item -LiteralPath $file).Length -eq 0) {
        throw "Missing native output or matching Windows App SDK resource: $file"
    }
}
for ($i=0; $i -lt $names.Count; ++$i) {
    Copy-Item -LiteralPath $produced[$i] -Destination (Join-Path $canonicalOutput $names[$i])
}
Write-Host "Built BellCaption and staged its matching Windows App SDK resources in Gradle output."
