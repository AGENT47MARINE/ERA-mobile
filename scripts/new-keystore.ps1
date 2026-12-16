<#
  Creates ERA's release signing key once (SYSTEM-DESIGN.md §7.2), outside the repo in %USERPROFILE%\.era\.
  keytool asks for the passwords; this script then writes signing.properties next to the keystore.
  BACK UP era-release.jks and the passwords. Losing them means the next install needs an uninstall,
  which deletes all ERA data on the phone.
#>
$ErrorActionPreference = 'Stop'
$dir = Join-Path $env:USERPROFILE '.era'
$jks = Join-Path $dir 'era-release.jks'
if (Test-Path $jks) { throw "$jks already exists. Never replace it: installed copies of ERA are signed with it." }
New-Item -ItemType Directory -Force $dir | Out-Null
$keytool = 'C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe'
& $keytool -genkeypair -v -keystore $jks -alias era -keyalg RSA -keysize 4096 -validity 36500 -dname 'CN=ERA personal build'
if ($LASTEXITCODE) { throw 'keytool failed' }
$pw = Read-Host 'Type the keystore password again (it is saved in signing.properties, outside the repo)' -AsSecureString
$plain = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($pw))
@"
storeFile=$($jks -replace '\\', '/')
storePassword=$plain
keyAlias=era
keyPassword=$plain
"@ | Set-Content (Join-Path $dir 'signing.properties') -Encoding ascii
Write-Host "Created $jks and signing.properties. Back up the .era folder now (encrypted), and keep the password in a password manager."
