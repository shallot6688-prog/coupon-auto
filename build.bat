@echo off
chcp 65001 >nul
setlocal

echo ============================================
echo  领券助手 APK 构建
echo  前置：JDK 17 + Android SDK（含 platform 33）
echo ============================================
echo.

where gradle >nul 2>nul
if errorlevel 1 (
    echo [X] 没有找到 gradle。
    echo     装好 Android Studio 后，用它自带的 gradle，或把 gradle 加入 PATH。
    pause
    exit /b 1
)

if "%ANDROID_HOME%"=="" (
    if "%ANDROID_SDK_ROOT%"=="" (
        echo [!] ANDROID_HOME 未设置，请指向 Android SDK 目录后再运行
        pause
        exit /b 1
    )
)

call gradle assembleDebug --no-daemon
if errorlevel 1 (
    echo.
    echo [X] 构建失败，看上面报错
    pause
    exit /b 1
)

echo.
echo [OK] APK 已生成： app\build\outputs\apk\debug\app-debug.apk
pause
