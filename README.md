# Robot BLE remote

Android app (Kotlin) that connects to the robot's BLE module and drives it.

## Get the APK
1. Create a new GitHub repository and upload everything in this folder (keep the `.github` folder).
2. Open the **Actions** tab: the "Build APK" workflow runs by itself (or press "Run workflow").
3. When it is green, open the run and download **RobotBLE-apk** at the bottom. Unzip it: `app-debug.apk`.
4. Copy it to the phone and install it (allow "install unknown apps").

## Robot code
`robot_ble/robot_ble.ino` — upload it to the Nano.
