@echo off
REM native build (notes/344 path): VS dev env + GraalVM native-image + mvn -Pnative
call "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat" >nul 2>&1
if errorlevel 1 (
  echo [FATAL] vcvars64 failed
  exit /b 1
)
where cl >nul 2>&1
if errorlevel 1 (
  echo [FATAL] cl.exe not in PATH
  exit /b 1
)
echo [OK] MSVC toolchain ready
set "JAVA_HOME=F:\environment\graalvm-jdk-21_windows-x64_bin\graalvm-jdk-21.0.12+7.1"
set "PATH=%JAVA_HOME%\bin;%PATH%"
echo [OK] native-image version:
call native-image --version
cd /d C:\Users\ASUS\Desktop\code\j-claude-code
echo [BUILD] mvn -Pnative -DskipTests package
call C:\Users\ASUS\.m2\wrapper\dists\apache-maven-3.9.11\5a3fd4df\bin\mvn -B -Pnative -DskipTests package
echo [EXIT] mvn exit code: %errorlevel%
