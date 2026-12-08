@echo off
setlocal EnableExtensions

REM ============================================================================
REM Nexus Support - Unified Setup & Launch Script (Windows)
REM Supports: Local Dev Stack, Docker Compose Stack, Android APK, & Test Suite
REM ============================================================================

pushd "%~dp0" >nul 2>&1
if errorlevel 1 (
    echo [ERROR] Failed to switch to repository root: "%~dp0"
    exit /b 1
)

set "ROOT_DIR=%CD%"
set "MODE=%~1"

if /I "%MODE%"=="help" goto :show_help
if /I "%MODE%"=="-h" goto :show_help
if /I "%MODE%"=="--help" goto :show_help
if /I "%MODE%"=="local" goto :run_local
if /I "%MODE%"=="docker" goto :run_docker
if /I "%MODE%"=="android" goto :run_android
if /I "%MODE%"=="all" goto :run_all
if /I "%MODE%"=="test" goto :run_tests
if /I "%MODE%"=="seed" goto :run_seed
if /I "%MODE%"=="clean-demo" goto :run_clean_demo
if /I "%MODE%"=="stop" goto :stop_all
if not "%MODE%"=="" (
    echo [ERROR] Unknown option: %MODE%
    echo.
    goto :show_help
)

:menu
cls
echo ============================================================================
echo   NEXUS SUPPORT - LAUNCHER ^& SETUP
echo   Repo: "%ROOT_DIR%"
echo ============================================================================
echo.
echo   [1] Start Complete Local Setup (Live Clean DB + Backend + Frontend)
echo   [2] Start Complete Docker Stack (PostGIS + Redis + Backend + Web)
echo   [3] Build ^& Install Android Debug APK (:app:assembleDebug / installDebug)
echo   [4] Run Everything (Live Cloud + Android Debug Build/Install)
echo   [5] Run All Automated Tests (Pytest + Vitest + Android Unit Tests/Lint)
echo   [6] Stop Running Docker / Local Cloud Windows
echo   [7] Exit
echo   [S] Seed Optional Sample Demo Data (inc-demo-001/002 in org-nexus-demo)
echo   [C] Clear Sample Demo Data (keep real connected devices ^& SOS)
echo.
set /p "CHOICE=Select an option [1-7, S, C]: "

if "%CHOICE%"=="1" goto :run_local
if "%CHOICE%"=="2" goto :run_docker
if "%CHOICE%"=="3" goto :run_android
if "%CHOICE%"=="4" goto :run_all
if "%CHOICE%"=="5" goto :run_tests
if "%CHOICE%"=="6" goto :stop_all
if "%CHOICE%"=="7" goto :done
if /I "%CHOICE%"=="S" goto :run_seed
if /I "%CHOICE%"=="C" goto :run_clean_demo
echo.
echo Invalid choice. Please enter 1-7.
timeout /t 2 >nul
goto :menu

REM ----------------------------------------------------------------------------
:run_local
echo.
call :cleanup_ports
echo [*] Checking Python and Node.js prerequisites...
where python >nul 2>&1 || (
    echo [ERROR] Python not found on PATH. Install Python 3.12+ first.
    goto :fail
)
where npm >nul 2>&1 || (
    echo [ERROR] npm not found on PATH. Install Node.js 22+ first.
    goto :fail
)

call :ensure_local_backend_ready
if errorlevel 1 goto :fail

call :ensure_frontend_deps
if errorlevel 1 goto :fail

echo [*] Launching FastAPI Backend in new window (http://localhost:8000)...
start "Nexus Backend (8000)" cmd /k "cd /d "%ROOT_DIR%\cloud\backend" && python main.py"

call :wait_for_local_backend

echo [*] Launching React Command Console in new window (http://localhost:5173)...
start "Nexus Frontend (5173)" cmd /k "cd /d "%ROOT_DIR%\cloud\frontend" && npm run dev -- --bypass-lock"

timeout /t 3 /nobreak >nul
start "" "http://localhost:5173"

echo.
echo [OK] Local setup launched (live data mode - no dummy SOS seeded automatically):
echo      - Command Console : http://localhost:5173
echo      - Backend Swagger : http://localhost:8000/docs
echo      - Backend Health  : http://localhost:8000/health
echo      - Default Login   : username: admin     ^| password: op_token_valid_1
echo      - Token Login     : username: operator  ^| token: meshlink_op_dev_secret
echo.
if "%MODE%"=="" pause
goto :done

REM ----------------------------------------------------------------------------
:run_docker
echo.
echo [*] Checking Docker Compose ^& Engine...
docker compose version >nul 2>&1 || (
    echo [ERROR] Docker Compose not available. Start Docker Desktop or use option [1]/[4] Local Setup.
    goto :fail
)

docker info >nul 2>&1
if errorlevel 1 (
    set "DOCKER_DESKTOP_EXE="
    if exist "%LOCALAPPDATA%\Programs\DockerDesktop\Docker Desktop.exe" set "DOCKER_DESKTOP_EXE=%LOCALAPPDATA%\Programs\DockerDesktop\Docker Desktop.exe"
    if not defined DOCKER_DESKTOP_EXE if exist "%ProgramFiles%\Docker\Docker\Docker Desktop.exe" set "DOCKER_DESKTOP_EXE=%ProgramFiles%\Docker\Docker\Docker Desktop.exe"
    if defined DOCKER_DESKTOP_EXE (
        echo [*] Docker Desktop daemon is not running. Starting Docker Desktop...
        start "" "%DOCKER_DESKTOP_EXE%"
        echo [*] Waiting up to 45s for Docker Linux Engine...
        for /L %%i in (1,1,15) do (
            timeout /t 3 /nobreak >nul
            docker info >nul 2>&1 && goto :docker_engine_ready
        )
    )
    echo [ERROR] Docker daemon is not running.
    echo         Open Docker Desktop and wait until "Engine running", then retry [2],
    echo         or use option [1] / [4] Local Setup ^(no Docker required^).
    goto :fail
)

:docker_engine_ready
call :cleanup_local_processes
echo [*] Building and starting full Docker Compose stack...
docker compose up --build -d
if errorlevel 1 (
    echo [ERROR] docker compose up failed.
    goto :fail
)

start "" "http://localhost:5173"
echo.
echo [OK] Docker Compose stack started (live data mode):
echo      - Command Console : http://localhost:5173
echo      - Backend Health  : http://localhost:8000/health
echo      - Swagger Docs    : http://localhost:8000/docs
echo      - Default Login   : username: admin     ^| password: op_token_valid_1
echo      - Token Login     : username: operator  ^| token: meshlink_op_dev_secret
echo      - Per-Cell Maps   : docker compose exec map-generator python3 /app/seed_extract.py (optional ~1.5GB OSM seed)
echo.
if "%MODE%"=="" pause
goto :done

REM ----------------------------------------------------------------------------
:run_android
call :build_android_internal
if errorlevel 1 goto :fail
if "%MODE%"=="" pause
goto :done

REM ----------------------------------------------------------------------------
:run_all
echo.
call :cleanup_ports
echo [*] Starting Complete Local Cloud + Android Setup...
call :run_local_no_pause
if errorlevel 1 goto :fail
call :build_android_internal
if errorlevel 1 goto :fail
echo.
echo [OK] Complete setup running!
echo      - Command Console : http://localhost:5173
echo      - Backend Swagger : http://localhost:8000/docs
echo      - Default Login   : username: admin     ^| password: op_token_valid_1
echo      - Token Login     : username: operator  ^| token: meshlink_op_dev_secret
if "%MODE%"=="" pause
goto :done

:run_local_no_pause
where python >nul 2>&1 || (
    echo [ERROR] Python not found on PATH.
    exit /b 1
)
where npm >nul 2>&1 || (
    echo [ERROR] npm not found on PATH.
    exit /b 1
)
call :ensure_local_backend_ready || exit /b 1
call :ensure_frontend_deps || exit /b 1
start "Nexus Backend (8000)" cmd /k "cd /d "%ROOT_DIR%\cloud\backend" && python main.py"
call :wait_for_local_backend
start "Nexus Frontend (5173)" cmd /k "cd /d "%ROOT_DIR%\cloud\frontend" && npm run dev -- --bypass-lock"
timeout /t 3 /nobreak >nul
start "" "http://localhost:5173"
exit /b 0

:run_seed
echo.
echo [*] Seeding optional sample demo records (org-nexus-demo)...
python "%ROOT_DIR%\scripts\seed_demo.py"
if errorlevel 1 goto :fail
echo [OK] Demo Login: demo_admin / DemoPass123!  or  demo_dispatcher / DemoPass123!
if "%MODE%"=="" pause
goto :done

:run_clean_demo
echo.
echo [*] Removing sample demo incidents/nodes while preserving real devices ^& SOS...
pushd "%ROOT_DIR%\cloud\backend"
python -c "from app.core.database import SessionLocal; from app.models.incident import IncidentModel; from app.models.sos import SosPacketModel; from app.models.node import NodeStatusModel; from app.models.device import DeviceModel; from app.models.responder import ResponderModel; s=SessionLocal(); s.query(IncidentModel).filter(IncidentModel.id.in_(['inc-demo-001','inc-demo-002'])).delete(synchronize_session=False); s.query(SosPacketModel).filter(SosPacketModel.uuid.in_(['inc-demo-001','inc-demo-002'])).delete(synchronize_session=False); s.query(NodeStatusModel).filter(NodeStatusModel.deviceId.in_(['node-alpha-phone','node-bravo-phone'])).delete(synchronize_session=False); s.query(DeviceModel).filter(DeviceModel.device_id.in_(['node-alpha-phone','node-bravo-phone','gateway-demo-001'])).delete(synchronize_session=False); s.query(ResponderModel).filter(ResponderModel.id.in_(['resp-demo-001','resp-demo-002'])).delete(synchronize_session=False); s.commit(); s.close(); print('[OK] Sample demo rows cleared.')"
set "CLN_EC=%errorlevel%"
popd
if not "%CLN_EC%"=="0" goto :fail
if "%MODE%"=="" pause
goto :done

REM ----------------------------------------------------------------------------
:run_tests
echo.
echo ============================================================================
echo   RUNNING ALL VERIFICATION SUITES
echo ============================================================================
echo.
echo [1/3] Running Backend Pytest...
pushd "%ROOT_DIR%\cloud\backend"
python -m pytest -q
set "PY_EC=%errorlevel%"
popd
if not "%PY_EC%"=="0" (
    echo [ERROR] Backend tests failed with exit code %PY_EC%.
    goto :fail
)

echo.
echo [2/3] Running Frontend Vitest...
call :ensure_frontend_deps
if errorlevel 1 goto :fail
pushd "%ROOT_DIR%\cloud\frontend"
call npm test -- --run
set "FE_EC=%errorlevel%"
popd
if not "%FE_EC%"=="0" (
    echo [ERROR] Frontend tests failed with exit code %FE_EC%.
    goto :fail
)

echo.
echo [3/3] Running Android Unit Tests ^& Lint...
call "%ROOT_DIR%\gradlew.bat" testDebugUnitTest lintDebug --no-daemon --console=plain
set "AN_EC=%errorlevel%"
if not "%AN_EC%"=="0" (
    echo [ERROR] Android tests/lint failed with exit code %AN_EC%.
    goto :fail
)

echo.
echo [PASS] Backend Pytest, Frontend Vitest, and Android Tests/Lint all passed!
echo.
if "%MODE%"=="" pause
goto :done

REM ----------------------------------------------------------------------------
:stop_all
echo.
echo [*] Stopping local Nexus Support windows, ports (8000/5173), and Docker containers (if running)...
call :cleanup_ports
docker compose version >nul 2>&1
if not errorlevel 1 (
    docker compose down >nul 2>&1
)
echo [OK] Stop command completed.
echo.
if "%MODE%"=="" pause
goto :done

:cleanup_local_processes
taskkill /FI "WINDOWTITLE eq Nexus Backend (8000)*" /T /F >nul 2>&1
taskkill /FI "WINDOWTITLE eq Nexus Frontend (5173)*" /T /F >nul 2>&1
powershell -NoProfile -Command "Get-NetTCPConnection -LocalPort 8000,5173 -State Listen -ErrorAction SilentlyContinue | Select-Object -ExpandProperty OwningProcess -Unique | ForEach-Object { $p = Get-Process -Id $_ -ErrorAction SilentlyContinue; if ($p -and $p.ProcessName -match '^(node|python|uvicorn)') { & taskkill /PID $_ /T /F 2>$null | Out-Null } }; Get-CimInstance Win32_Process -ErrorAction SilentlyContinue | Where-Object { ($_.Name -eq 'python.exe' -and ($_.CommandLine -match 'main\.py' -or $_.CommandLine -match 'multiprocessing\.spawn')) -or ($_.Name -eq 'node.exe' -and $_.CommandLine -match 'vite') } | ForEach-Object { & taskkill /PID $_.ProcessId /T /F 2>$null | Out-Null }; Start-Sleep -Milliseconds 300" >nul 2>&1
exit /b 0

:cleanup_ports
call :cleanup_local_processes
docker info >nul 2>&1
if not errorlevel 1 (
    docker compose down >nul 2>&1
)
exit /b 0

REM ----------------------------------------------------------------------------
:ensure_local_backend_ready
pushd "%ROOT_DIR%\cloud\backend"
python -c "import fastapi, sqlalchemy, alembic" >nul 2>&1
if errorlevel 1 (
    echo [*] Installing backend Python dependencies...
    python -m pip install -r requirements.txt
    if errorlevel 1 (
        popd
        exit /b 1
    )
)
echo [*] Ensuring local backend database schema and Alembic revision are ready...
python "%ROOT_DIR%\scripts\prepare_local_db.py"
if errorlevel 1 (
    popd
    exit /b 1
)
popd
exit /b 0

:wait_for_local_backend
echo [*] Waiting for backend health check at http://127.0.0.1:8000/health...
for /L %%I in (1,1,15) do (
    python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/health', timeout=2).read()" >nul 2>&1
    if not errorlevel 1 (
        echo [OK] Backend is responding.
        exit /b 0
    )
    timeout /t 1 /nobreak >nul
)
echo [WARN] Backend did not answer /health within 15s; continuing...
exit /b 0

:ensure_frontend_deps
if not exist "%ROOT_DIR%\cloud\frontend\node_modules\" (
    echo [*] Installing frontend npm packages...
    pushd "%ROOT_DIR%\cloud\frontend"
    call npm install
    set "NPM_EC=%errorlevel%"
    popd
    exit /b %NPM_EC%
)
exit /b 0

:build_android_internal
echo.
echo [*] Building Android Debug APK...
call "%ROOT_DIR%\gradlew.bat" :app:assembleDebug --no-daemon --console=plain
if errorlevel 1 (
    echo [ERROR] Android Debug build failed. Check JDK 21 / Android SDK setup.
    exit /b 1
)
echo [OK] Debug APK built at: "%ROOT_DIR%\app\build\outputs\apk\debug\app-debug.apk"
set "ADB_EXE="
for /f "delims=" %%P in ('where adb 2^>nul') do if not defined ADB_EXE set "ADB_EXE=%%P"
if not defined ADB_EXE if defined ANDROID_HOME if exist "%ANDROID_HOME%\platform-tools\adb.exe" set "ADB_EXE=%ANDROID_HOME%\platform-tools\adb.exe"
if not defined ADB_EXE if defined ANDROID_SDK_ROOT if exist "%ANDROID_SDK_ROOT%\platform-tools\adb.exe" set "ADB_EXE=%ANDROID_SDK_ROOT%\platform-tools\adb.exe"
if not defined ADB_EXE if exist "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" set "ADB_EXE=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
if defined ADB_EXE (
    for /f "tokens=1,2" %%A in ('"%ADB_EXE%" devices ^| findstr /R /C:"device$"') do (
        echo [*] Detected ADB device %%A - installing APK...
        call "%ROOT_DIR%\gradlew.bat" :app:installDebug --no-daemon --console=plain
        goto :android_install_done
    )
    echo [INFO] No connected ADB device/emulator found; skipping installDebug.
) else (
    echo [INFO] adb not found on PATH or Android SDK; skipping automatic device install.
)
:android_install_done
exit /b 0

REM ----------------------------------------------------------------------------
:show_help
echo Usage: run_nexus_support.bat [local^|docker^|android^|all^|test^|seed^|clean-demo^|stop^|help]
echo.
echo   local       Start local FastAPI backend (8000), Vite frontend (5173), open browser (live data)
echo   docker      Start Docker Compose stack (PostGIS + Redis + Backend + Map Generator + Frontend)
echo   android     Build :app:assembleDebug and run :app:installDebug if an ADB device is connected
echo   all         Launch live local cloud stack and build/install Android Debug APK
echo   test        Run backend pytest, frontend Vitest, and Android testDebugUnitTest + lintDebug
echo   seed        Optional: seed sample demo data (inc-demo-001/002)
echo   clean-demo  Remove sample demo records while keeping real connected devices and SOS
echo   stop        Close local Nexus backend/frontend windows and run docker compose down
echo   help        Show this usage message
echo.
goto :done

:fail
echo.
echo [FAILED] Setup encountered an error. Review messages above.
if "%MODE%"=="" pause
popd >nul 2>&1
exit /b 1

:done
popd >nul 2>&1
exit /b 0
