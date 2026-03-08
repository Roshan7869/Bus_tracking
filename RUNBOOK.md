# CEBO Bus Tracking — Complete Runbook & Developer Guide

This guide will walk you through setting up the project in Android Studio, running the required local mock backend to see the features, and finally building an APK package for your physical device.

---

## 🛠️ 1. Prerequisites

Before opening Android Studio, ensure you have:

- **Android Studio** (Koala or Jellyfish recommended) downloaded and installed.
- **Java Development Kit (JDK) 17+** (bundled with modern Android Studio).
- **Node.js** installed (simply to run the lightweight local mock server).

---

## 📡 2. Start the Local Backend (Mock API)

The app's API is currently mocked using a local Node.js script. This custom server mimics the production backend precisely and automatically formats the data into the `ApiResponse` wrapper the Android app requires.

1. Open your terminal or command prompt.
2. Navigate to the project directory:

   ```bash
   cd d:\CEBO_BUS_tracking
   ```

3. Start the mock server (it runs on port 3000 and binds to `0.0.0.0` automatically):

   ```bash
   node scripts/mock_server.js
   ```

4. **Find your computer's local IP address** (e.g., `192.168.1.5`):
   - **Windows:** run `ipconfig` (look for "IPv4 Address").
   - **Mac/Linux:** run `ifconfig | grep inet`.

---

## 📳 3. Android Studio Setup

1. Launch Android Studio.
2. Click **Open** and select the top-level folder: `d:\CEBO_BUS_tracking`.
3. Wait for the initial Gradle sync to complete (you'll see a progress bar at the bottom).
   - *Note: If you encounter a `JAVA_HOME` error, go to **Settings > Build, Execution, Deployment > Build Tools > Gradle** and ensure the "Gradle JDK" is set to "Android Studio java home" (JDK 17).*

### Configure the Local API URL

We must tell the Android app to connect to your local computer's IP address instead of the production API (`dev.api.cebo.in`).

1. Open the `local.properties` file (in the project root directory).
2. Add these two lines at the bottom, replacing `192.168.X.X` with your actual local IP address:

   ```properties
   # Replace with your computer's local Wi-Fi IP address
   API_BASE_URL="http://192.168.X.X:3000/"
   SOCKET_BASE_URL="http://192.168.X.X:3000"
   ```

3. Click the **"Sync Project with Gradle Files"** icon (the elephant icon at the top right) to apply the variable changes.

---

## 🚀 4. Running the App (Seeing the Features)

Now that the backend is running and Android Studio is configured:

1. Connect a physical Android device via USB (ensure **USB Debugging** is enabled in Developer Options) OR start an **Android Virtual Device (Emulator)** via the Device Manager.
2. In the top toolbar, select the **`app`** configuration and your target device.
3. Click the **Green "Play" triangle (Shift + F10)**.
4. The app will build and launch on your device.

### Feature Walkthrough

- **Consumer Flow:**
  - Login as a passenger.
  - Search routes, view stops, and see simulated bus locations on the live `OsmdroidMap`.
- **Driver Flow:**
  - Login as a driver.
  - Enter a valid Bus Number (e.g., `KL-15-A-1234`) and Driver ID (`DID-8901`).
  - Press "Start Tracking" — the app spins up a Foreground Service, grabs GNSS data, and pushes packets to the console and offline Room buffer. Unplug your network to test the offline tracking!

---

## 📦 5. Building an APK Package

If you want to share the app with testers or install it without keeping the computer connected, you need an APK.

### Option A: Debug APK (Quickest, for internal testing)

This is an unsigned debug build meant for direct sharing with your QA team.

1. In Android Studio, go to the top menu menu: **Build > Build Bundle(s) / APK(s) > Build APK(s)**.
2. Wait a few moments. A pop-up will appear in the bottom right corner when it finishes.
3. Click **"locate"** on that pop-up.
4. It will open `app/build/outputs/apk/debug/` in your file explorer containing `app-debug.apk`.

### Option B: Release APK (Play Store Ready)

This creates a heavily optimized, minified (R8), and cryptographically signed APK.

1. From the top menu, go to **Build > Generate Signed Bundle / APK...**
2. Select **APK** and click Next.
3. Under Key store path, click **Create new...**
   - Provide a path: e.g., `d:\CEBO_BUS_tracking\cebokeystore.jks`
   - Enter a secure password for both the Keystore and the Key alias.
   - Fill in your Organization details (e.g., CEBO) and click OK.
4. Once the keystore is selected, click **Next**.
5. Select the **`release`** build variant.
6. Click **Create** (or Finish).
7. Android Studio will build the release APK and place it inside `app/build/outputs/apk/release/app-release.apk`.
