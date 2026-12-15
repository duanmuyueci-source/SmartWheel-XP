param([switch]$Offline)
$ErrorActionPreference = 'Stop'
$originalJava = $env:JAVA_HOME
Push-Location (Split-Path -Parent $PSScriptRoot)
try {
    $jbr = Join-Path $env:ProgramFiles 'Android/Android Studio/jbr'
    if (Test-Path "$jbr/bin/javac.exe") { $env:JAVA_HOME = $jbr }
    $flags = @('--console=plain')
    if ($Offline) { $flags += '--offline' }
    & .\gradlew.bat @flags assembleRelease lintRelease
    if ($LASTEXITCODE -ne 0) { throw 'Build or lint failed' }
    # A non-ASCII Windows test classpath can break the forked Gradle test JVM.
    $hash = [Security.Cryptography.SHA256]::Create()
    $id = [BitConverter]::ToString($hash.ComputeHash([Text.Encoding]::UTF8.GetBytes($PWD.Path))).Substring(0,14)
    $hash.Dispose()
    $testDir = Join-Path $env:TEMP "smartwheel-tests-$id"
    & .\gradlew.bat @flags "-PwheelBuildDir=$testDir" testReleaseUnitTest
    if ($LASTEXITCODE -ne 0) { throw 'Unit tests failed' }
    $result = [xml](Get-Content "$testDir/test-results/testReleaseUnitTest/TEST-dev.smartwheel.WheelModelTest.xml" -Raw)
    $result.testsuite | Select-Object tests, failures, errors, skipped | Format-Table
    Write-Output "Test report in $testDir/reports/tests/testReleaseUnitTest/index.html"
    Get-ChildItem app/build/outputs/apk/release -Filter "*.apk" | Get-FileHash -Algorithm SHA256
} finally {
    $env:JAVA_HOME = $originalJava
    Pop-Location
}