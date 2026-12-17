$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$jdk = "$env:ProgramFiles\Android\Android Studio\jbr"
if (-not $env:JAVA_HOME -and (Test-Path "$jdk\bin\java.exe")) { $env:JAVA_HOME = $jdk }
if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk" }
if (-not (Test-Path "$env:ANDROID_HOME\platforms\android-34\android.jar")) { throw "Instala Android SDK Platform 34 desde Tools > SDK Manager en Android Studio." }
if ($env:JAVA_HOME -and (Test-Path "$env:JAVA_HOME\bin")) { $env:Path = "$env:JAVA_HOME\bin;$env:Path" }
if (-not (Get-Command java.exe -ErrorAction SilentlyContinue)) { throw "Instala Android Studio/JDK 17 y configura JAVA_HOME." }
$dest = "$env:LOCALAPPDATA\RiberaLive\Gradle"
$gradle = "$dest\gradle-8.7\bin\gradle.bat"
if (-not (Test-Path $gradle)) {
  New-Item -ItemType Directory -Force -Path $dest | Out-Null
  $url = 'https://services.gradle.org/distributions/gradle-8.7-bin.zip'
  $zip = "$dest\gradle-8.7-bin.zip"
  Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile $zip
  $checksum = (Invoke-WebRequest -UseBasicParsing -Uri "$url.sha256").Content.ToString().Trim().Split()[0]
  if ((Get-FileHash $zip -Algorithm SHA256).Hash.ToLowerInvariant() -ne $checksum.ToLowerInvariant()) { throw "La suma SHA256 no coincide." }
  Expand-Archive -Path $zip -DestinationPath $dest -Force
}
& $gradle --no-daemon :app:assembleDebug
if ($LASTEXITCODE -ne 0) { throw "Falló la compilación. Copia el error de Gradle." }
Write-Host "APK: $PSScriptRoot\app\build\outputs\apk\debug\app-debug.apk"
