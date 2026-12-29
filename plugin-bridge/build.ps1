param([Parameter(Mandatory=$true)][string] $Forge, [ValidateSet('fixtures','test','build')][string] $Target='build')
$ErrorActionPreference = 'Stop'
$serverPath=(Resolve-Path -LiteralPath $Forge).Path
Push-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
try {
    New-Item -ItemType Directory -Force -Path plugin-bridge/build/driver | Out-Null
    javac -encoding UTF-8 -proc:none --release 17 -d plugin-bridge/build/driver tools/Build.java plugin-bridge/BridgeLibraries.java plugin-bridge/Install.java plugin-bridge/BridgeBuild.java
    if ($LASTEXITCODE) { throw 'Bridge build driver failed' }
    java '-Duser.language=en' '-Dfile.encoding=UTF-8' -XX:ActiveProcessorCount=3 -cp plugin-bridge/build/driver BridgeBuild $serverPath $Target
    if ($LASTEXITCODE) { throw 'Bridge build failed' }
} finally {
    Pop-Location
}
