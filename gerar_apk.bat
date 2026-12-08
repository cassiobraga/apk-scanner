@echo off
setlocal
title TennoMarket Scanner - Gerar APK Android
echo ================================================
echo   TennoMarket Scanner - Compilador Android APK
echo ================================================
echo.
where gradle >nul 2>nul
if %errorlevel% neq 0 (
  echo [ERRO] Gradle nao encontrado no PATH.
  echo Instale o Android Studio ou o Gradle 8.7 + JDK 17,
  echo OU suba esta pasta para o GitHub para gerar o .apk automaticamente via GitHub Actions.
  pause
  exit /b 1
)
echo [1/2] Compilando APK Android assinado (assembleRelease)...
call gradle assembleRelease --no-daemon
if %errorlevel% neq 0 (
  echo [ERRO] Falha ao compilar o APK.
  pause
  exit /b 1
)
copy /Y "app\build\outputs\apk\release\app-release.apk" "TennoMarketScanner.apk" >nul
echo.
echo [OK] APK assinado gerado com sucesso: TennoMarketScanner.apk
echo Transfira esse arquivo para o seu celular Android e instale!
pause
