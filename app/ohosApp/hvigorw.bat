@echo off
rem 鸿蒙命令行构建包装（无需 DevEco Studio）
rem 用法: hvigorw.bat --mode module -p product=opensource -p buildMode=debug assembleHap
setlocal
set DIR=%~dp0
if "%NODE_PATH%"=="" (
  set NODE_PATH=%DIR%hvigor\node_modules
) else (
  set NODE_PATH=%DIR%hvigor\node_modules;%NODE_PATH%
)
if "%DEVECO_SDK_HOME%"=="" (
  if "%OHOS_SDK_HOME%"=="" (
    set DEVECO_SDK_HOME=C:/ohsdk/sdk
  ) else (
    set DEVECO_SDK_HOME=%OHOS_SDK_HOME%
  )
)
node "%DIR%hvigor\node_modules\@ohos\hvigor\bin\hvigor.js" %*
