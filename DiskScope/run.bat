@echo off
chcp 65001 >nul
setlocal enabledelayedexpansion
rem DiskScope 빌드/실행 스크립트
rem   run.bat         빌드 후 실행
rem   run.bat build   빌드만 (WebUI esbuild → C++ 코어 → .NET)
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
echo   run    - WebUI esbuild + 코어 + .NET 빌드 후 실행, 기본값
echo   build  - WebUI esbuild + C++ 코어 + .NET 빌드만 수행 (단계별 [TIMING] 출력)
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
rem ── 타이밍 기준점 (PowerShell 호출 오버헤드를 실측해 보정) ──
call :now_ms
set "T_CAL1=!NOW_MS!"
call :now_ms
set /a "T_OVERHEAD=!NOW_MS!-!T_CAL1!"
if !T_OVERHEAD! LSS 0 set "T_OVERHEAD=0"
set "T_ALL_START=!NOW_MS!"
call :check_dotnet
if errorlevel 1 exit /b 1
call :build_web
if errorlevel 1 exit /b 1
if /i "!MODE!"=="demo" (
  echo [DiskScope] demo 모드: C++ 코어 빌드를 건너뜁니다.
) else (
  call :build_core
)
echo.
echo [DiskScope] .NET 빌드: dotnet build DiskScope.sln -c Release -p:Platform=x64
call :time_start
dotnet build "DiskScope.sln" -c Release -p:Platform=x64
set "DOTNET_RC=!ERRORLEVEL!"
call :time_end "dotnet build"
if not "!DOTNET_RC!"=="0" (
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
call :print_total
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
:build_web
rem WebUI: Node/npm 이 있으면 esbuild 로 web-src → web 재빌드, 없으면 커밋된 web\ 산출물 사용
if not exist "web-src\build.mjs" (
  echo [DiskScope] web-src가 없어 esbuild 웹 빌드를 건너뜁니다.
  exit /b 0
)
where node >nul 2>nul
if errorlevel 1 (
  echo [DiskScope] Node.js가 없어 esbuild 웹 빌드를 건너뜁니다. 커밋된 web\ 산출물을 사용합니다.
  echo [TIMING] esbuild skipped 0 ms
  exit /b 0
)
if not exist "web-src\node_modules\esbuild\package.json" (
  where npm >nul 2>nul
  if errorlevel 1 (
    echo [안내] npm이 없어 esbuild 의존성을 설치하지 못했습니다. 커밋된 web\ 산출물을 사용합니다.
    echo [TIMING] esbuild skipped 0 ms
    exit /b 0
  )
  echo [DiskScope] 웹 의존성 설치: npm ci --no-audit --no-fund
  call :time_start
  pushd "web-src"
  call npm ci --no-audit --no-fund
  set "NPM_RC=!ERRORLEVEL!"
  popd
  call :time_end "npm ci"
  if not "!NPM_RC!"=="0" (
    echo [안내] npm ci에 실패해 커밋된 web\ 산출물을 사용합니다.
    echo [TIMING] esbuild skipped 0 ms
    exit /b 0
  )
)
echo [DiskScope] WebUI esbuild 번들: node web-src\build.mjs
call :time_start
node "web-src\build.mjs"
set "WEB_RC=!ERRORLEVEL!"
call :time_end "esbuild"
if not "!WEB_RC!"=="0" (
  echo [오류] esbuild 웹 빌드에 실패했습니다. web-src 빌드 로그를 확인해 주세요.
  exit /b 1
)
exit /b 0
:build_core
where cmake >nul 2>nul
if errorlevel 1 goto :core_skip
echo [DiskScope] C++ 스캔 코어 빌드: cmake -S core -B core\build -G "Visual Studio 17 2022" -A x64
call :time_start
cmake -S core -B core\build -G "Visual Studio 17 2022" -A x64
set "CMAKE_RC=!ERRORLEVEL!"
call :time_end "cmake configure"
if "!CMAKE_RC!"=="0" goto :core_build_it
echo [안내] Visual Studio 2022 제너레이터 구성에 실패했습니다. 기본 제너레이터로 다시 시도합니다.
if exist "core\build" rmdir /s /q "core\build"
call :time_start
cmake -S core -B core\build -A x64
set "CMAKE_RC=!ERRORLEVEL!"
call :time_end "cmake configure (fallback)"
if not "!CMAKE_RC!"=="0" goto :core_skip
:core_build_it
call :time_start
cmake --build core\build --config Release
set "CMAKE_RC=!ERRORLEVEL!"
call :time_end "cmake build"
if not "!CMAKE_RC!"=="0" goto :core_skip
echo [DiskScope] C++ 코어 빌드 완료.
exit /b 0
:core_skip
echo [안내] C++ 코어 빌드를 건너뜁니다. 데모 모드로 실행되거나 기존 ScannerCore.dll을 사용합니다.
exit /b 0
:now_ms
set "NOW_MS="
for /f "usebackq delims=" %%t in (`powershell -NoProfile -Command "[int][Math]::Round((Get-Date).TimeOfDay.TotalMilliseconds)" 2^>nul`) do set "NOW_MS=%%t"
if not defined NOW_MS set "NOW_MS=0"
exit /b 0
:time_start
call :now_ms
set "T_START=!NOW_MS!"
exit /b 0
:time_end
call :now_ms
set /a "ELAPSED=!NOW_MS!-!T_START!"
set /a "ELAPSED=ELAPSED-T_OVERHEAD"
if !ELAPSED! LSS 0 set "ELAPSED=0"
echo [TIMING] %~1 !ELAPSED! ms
exit /b 0
:print_total
call :now_ms
set /a "TOTAL_MS=!NOW_MS!-!T_ALL_START!"
set /a "TOTAL_MS=TOTAL_MS-T_OVERHEAD"
if !TOTAL_MS! LSS 0 set "TOTAL_MS=0"
echo [TIMING] run.bat build total !TOTAL_MS! ms
exit /b 0
