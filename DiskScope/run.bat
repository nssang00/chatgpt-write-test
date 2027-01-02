@echo off
chcp 65001 >nul
setlocal enabledelayedexpansion

rem DiskScope 빌드/실행 스크립트
rem   run.bat         빌드 후 실행
rem   run.bat build   빌드만
rem   run.bat clean   core\build, bin, obj 정리
rem   run.bat demo    C++ 코어 없이 데모 데이터로 실행
rem   run.bat help    사용법

cd /d "%~dp0"

set "MODE=%~1"
if "%MODE%"=="" set "MODE=run"
if /i "%MODE%"=="run" goto :main_run
if /i "%MODE%"=="build" goto :main_build
if /i "%MODE%"=="demo" goto :main_run
if /i "%MODE%"=="clean" goto :main_clean
if /i "%MODE%"=="help" goto :main_help
if /i "%MODE%"=="-h" goto :main_help
if /i "%MODE%"=="/?" goto :main_help

echo [오류] 알 수 없는 인자: %MODE%
call :usage
pause
exit /b 2

:main_help
call :usage
exit /b 0

:usage
echo.
echo 사용법: run.bat [run / build / clean / demo]
echo   run    - .NET 빌드 후 실행, 기본값
echo   build  - .NET 빌드만 수행
echo   clean  - core\build, bin, obj 정리
echo   demo   - C++ 코어 없이 데모 데이터로 실행
exit /b 0

:main_clean
echo [DiskScope] 빌드 산출물을 정리합니다.
for %%d in ("core\build" "src\DiskScope.App\bin" "src\DiskScope.App\obj") do (
  if exist %%d (
    rmdir /s /q %%d
    echo   삭제: %%~d
  )
)
echo [DiskScope] 정리 완료.
exit /b 0

:main_run
set "RUN_AFTER=1"
goto :do_build

:main_build
set "RUN_AFTER=0"
goto :do_build

:do_build
call :check_dotnet
if errorlevel 1 exit /b 1

if /i "!MODE!"=="demo" (
  echo [DiskScope] demo 모드: C++ 코어 빌드를 건너뜁니다.
) else (
  call :build_core
)

echo.
echo [DiskScope] .NET 빌드: dotnet build DiskScope.sln -c Release -p:Platform=x64
dotnet build "DiskScope.sln" -c Release -p:Platform=x64
if errorlevel 1 (
  echo.
  echo [오류] .NET 빌드에 실패했습니다. 위의 오류 메시지를 확인해 주세요.
  pause
  exit /b 1
)

set "OUT_DIR=src\DiskScope.App\bin\x64\Release\net8.0-windows10.0.19041.0"
if not exist "!OUT_DIR!\DiskScope.exe" (
  if exist "src\DiskScope.App\bin\Release\net8.0-windows10.0.19041.0\DiskScope.exe" set "OUT_DIR=src\DiskScope.App\bin\Release\net8.0-windows10.0.19041.0"
)
set "EXE=!OUT_DIR!\DiskScope.exe"
if not exist "!EXE!" (
  echo [오류] 빌드는 끝났지만 DiskScope.exe를 찾을 수 없습니다: !EXE!
  pause
  exit /b 1
)

set "CORE_DLL="
if exist "core\build\bin\Release\ScannerCore.dll" set "CORE_DLL=core\build\bin\Release\ScannerCore.dll"
if not defined CORE_DLL if exist "core\build\bin\x64\Release\ScannerCore.dll" set "CORE_DLL=core\build\bin\x64\Release\ScannerCore.dll"
if not defined CORE_DLL if exist "core\build\Release\ScannerCore.dll" set "CORE_DLL=core\build\Release\ScannerCore.dll"
if defined CORE_DLL (
  if not exist "!OUT_DIR!\ScannerCore.dll" (
    copy /y "!CORE_DLL!" "!OUT_DIR!\ScannerCore.dll" >nul
    if not errorlevel 1 echo [DiskScope] ScannerCore.dll 복사: !CORE_DLL!
  )
)

rem 이전 demo 실행이 비정상 종료되어 남은 .bak 복구
if exist "!OUT_DIR!\ScannerCore.dll.bak" (
  if not exist "!OUT_DIR!\ScannerCore.dll" move /y "!OUT_DIR!\ScannerCore.dll.bak" "!OUT_DIR!\ScannerCore.dll" >nul
)

if "!RUN_AFTER!"=="0" (
  echo.
  echo [완료] 빌드 성공: !EXE!
  exit /b 0
)

set "HIDE_DLL=0"
if /i "!MODE!"=="demo" (
  if exist "!OUT_DIR!\ScannerCore.dll" (
    ren "!OUT_DIR!\ScannerCore.dll" "ScannerCore.dll.bak"
    if not errorlevel 1 set "HIDE_DLL=1"
  )
)

if /i "!MODE!"=="demo" (
  if "!HIDE_DLL!"=="1" echo [DiskScope] demo 모드: ScannerCore.dll을 잠시 숨기고 데모 데이터로 실행합니다.
  if "!HIDE_DLL!"=="0" (
    if exist "!OUT_DIR!\ScannerCore.dll" echo [안내] ScannerCore.dll을 숨기지 못했습니다. 기존 네이티브 코어로 실행됩니다.
    if not exist "!OUT_DIR!\ScannerCore.dll" echo [DiskScope] ScannerCore.dll이 없어 앱이 자동으로 데모 모드로 동작합니다.
  )
)

echo [DiskScope] 실행: !EXE!
"!EXE!"
set "APP_EXIT=!ERRORLEVEL!"

if "!HIDE_DLL!"=="1" (
  if exist "!OUT_DIR!\ScannerCore.dll.bak" (
    move /y "!OUT_DIR!\ScannerCore.dll.bak" "!OUT_DIR!\ScannerCore.dll" >nul
    if errorlevel 1 echo [안내] ScannerCore.dll.bak 을 원래 이름으로 되돌리지 못했습니다. 직접 확인해 주세요: !OUT_DIR!
  )
)

if not "!APP_EXIT!"=="0" (
  echo.
  echo [안내] DiskScope가 코드 !APP_EXIT! 로 종료되었습니다.
  pause
)
exit /b !APP_EXIT!

rem ─────────────────────────────────────────────────────────────
rem 서브루틴
rem ─────────────────────────────────────────────────────────────

:check_dotnet
where dotnet >nul 2>nul
if errorlevel 1 (
  echo [오류] dotnet 명령을 찾을 수 없습니다. .NET 8 SDK를 설치한 뒤 다시 실행해 주세요.
  echo        https://dotnet.microsoft.com/download/dotnet/8.0
  pause
  exit /b 1
)
set "DOTNET_VER="
for /f "delims=" %%v in ('dotnet --version 2^>nul') do set "DOTNET_VER=%%v"
if not defined DOTNET_VER (
  echo [오류] dotnet --version 실행에 실패했습니다. .NET 8 SDK 설치 상태를 확인해 주세요.
  pause
  exit /b 1
)
echo [DiskScope] .NET SDK !DOTNET_VER! 확인됨
exit /b 0

:build_core
where cmake >nul 2>nul
if errorlevel 1 goto :core_skip

echo [DiskScope] C++ 스캔 코어 빌드: cmake -S core -B core\build -G "Visual Studio 17 2022" -A x64
cmake -S core -B core\build -G "Visual Studio 17 2022" -A x64
if not errorlevel 1 goto :core_build_it

echo [안내] Visual Studio 2022 제너레이터 구성에 실패했습니다. 기본 제너레이터로 다시 시도합니다.
if exist "core\build" rmdir /s /q "core\build"
cmake -S core -B core\build -A x64
if errorlevel 1 goto :core_skip

:core_build_it
cmake --build core\build --config Release
if errorlevel 1 goto :core_skip
echo [DiskScope] C++ 코어 빌드 완료.
exit /b 0

:core_skip
echo [안내] C++ 코어 빌드를 건너뜁니다. 데모 모드로 실행되거나 기존 ScannerCore.dll을 사용합니다.
exit /b 0
