@echo off
echo ==================================================
echo CEBO Bus Tracking - Network Diagnostics
echo ==================================================

echo.
echo [1] Checking Mock Server Process (Port 3000)...
netstat -ano | findstr :3000

echo.
echo [2] Checking Local Wi-Fi IPv4 Address...
for /f "tokens=2 delims=:" %%a in ('ipconfig ^| findstr /c:"IPv4 Address"') do (
    set "IP=%%a"
)
set IP=%IP: =%
echo Local IP is: %IP%

echo.
echo [3] Checking local.properties configuration...
findstr /i "BASE_URL" local.properties

echo.
echo [4] Verifying Windows Firewall for Port 3000...
netsh advfirewall firewall show rule name=all | findstr 3000

echo.
echo ==================================================
echo TROUBLESHOOTING GUIDE:
echo 1. Ensure the IP address in local.properties matches your Local IP exactly.
echo 2. Ensure your Android Device/Emulator is connected to the EXACT same Wi-Fi network.
echo 3. If using an Emulator, change local.properties to "http://10.0.2.2:3000/"
echo 4. If using a physical device, completely disable Windows Defender Firewall for "Private Networks" temporarily to test.
echo ==================================================
pause
