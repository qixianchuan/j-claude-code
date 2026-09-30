@echo off
REM native build: MSVC toolchain + GraalVM native-image + mvn -Pnative
REM
REM NOTE: this file is intentionally ASCII-only. cmd.exe parses .bat files in the
REM system OEM codepage (936 on zh-CN), so non-ASCII bytes here can break its
REM parser. Keep messages English; put detailed notes in docs instead.
REM
REM Prerequisites (both required):
REM   1) MSVC toolchain. Easiest: launch this script from an
REM      "x64 Native Tools Command Prompt" (it already puts cl.exe on PATH).
REM      Otherwise set VCVARS64 to the full path of vcvars64.bat
REM      (needs Visual Studio Build Tools + "Desktop development with C++").
REM   2) GraalVM JDK 21 -- NOT a standard JDK; only GraalVM ships native-image:
REM      set JAVA_HOME=<graalvm-jdk-21> && set PATH=%JAVA_HOME%\bin;%PATH%
REM
REM No machine-specific path is hardcoded: the repo dir comes from %~dp0 and
REM every tool is located via PATH.

REM Kept as a plain `set` (not inside an `if` condition): cmd mis-parses the
REM parentheses in "(x86)" when they appear in the value of an `if ... set`.
set "DEFAULT_VCVARS=C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat"
if not defined VCVARS64 set "VCVARS64=%DEFAULT_VCVARS%"
if not exist "%VCVARS64%" (
  echo [FATAL] vcvars64.bat not found: "%VCVARS64%"
  echo         Install VS Build Tools with "Desktop development with C++",
  echo         or set VCVARS64 to the full path of vcvars64.bat.
  exit /b 1
)
call "%VCVARS64%" >nul 2>&1
if errorlevel 1 (
  echo [FATAL] vcvars64 failed
  exit /b 1
)
where cl >nul 2>&1
if errorlevel 1 (
  echo [FATAL] cl.exe not on PATH - MSVC toolchain is not ready.
  exit /b 1
)
echo [OK] MSVC toolchain ready

where native-image >nul 2>&1
if errorlevel 1 (
  echo [FATAL] native-image not on PATH.
  echo         JAVA_HOME must point at GraalVM JDK 21; a standard JDK has no native-image.
  echo         current JAVA_HOME="%JAVA_HOME%"
  exit /b 1
)
call native-image --version

where mvn >nul 2>&1
if errorlevel 1 (
  echo [FATAL] mvn not on PATH.
  echo         Add Maven's bin to PATH, or run this script from a shell that has it.
  exit /b 1
)

cd /d "%~dp0"
if errorlevel 1 (
  echo [FATAL] cannot enter repo dir "%~dp0"
  exit /b 1
)

echo [BUILD] mvn -B -Pnative -DskipTests package
mvn -B -Pnative -DskipTests package
set "RC=%errorlevel%"
echo [EXIT] mvn exit code: %RC%
exit /b %RC%
