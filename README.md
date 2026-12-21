BootDroid

An open-source Android disk-image management and USB boot utility.

BootDroid is an Android application designed to create, inspect, manage, and write disk images, with additional root-dependent USB Gadget emulation capabilities.

---

IMPORTANT — PLEASE READ BEFORE USING

BOOTDROID HAS NOT BEEN TESTED IN REAL-WORLD ENVIRONMENTS. 

BootDroid has ONLY been tested in a limited laboratory environment using a VERY SMALL NUMBER OF disk images and test scenarios.

IT HAS NOT BEEN THOROUGHLY TESTED ON REAL-WORLD DEVICES, DIFFERENT ANDROID VERSIONS, USB DRIVES, OR HARDWARE CONFIGURATIONS.

THERE IS NO GUARANTEE THAT IT WILL WORK ON YOUR DEVICE. SOME FEATURES MAY WORK, FAIL, OR BE INCOMPATIBLE WITH YOUR HARDWARE OR ANDROID KERNEL.

This project is experimental software. Unexpected behavior, compatibility problems, and bugs are possible.

If you encounter ANY issue, unexpected behavior, or compatibility problem, PLEASE REPORT IT through the GitHub Issues section.

Your feedback and testing reports are valuable for improving BootDroid.

---

Features

- USB Gadget Emulation: Use a compatible rooted Android device as a USB storage device.
- Disk Image Creation: Create blank RAW, MBR, and GPT disk images.
- Partition Management: Create and customize disk partitions.
- Image Inspection: Examine disk-image structures and filesystem information.
- USB Image Writing: Write compatible disk images to external USB drives using OTG.
- Image Library: Import, organize, rename, and manage disk images.
- Integrity Verification: Support for SHA-256 verification.
- Modern Interface: Built with Kotlin and Jetpack Compose.

Requirements

Requirement| Details
Android| Android 5.0+
Minimum SDK| API 21
Target SDK| API 36
Root Access| Required for USB Gadget emulation only
USB OTG| Required for physical USB writing
Kernel Support| Compatible USB Mass Storage Gadget support

Note: Not every feature requires root access. Image creation, inspection, partition editing, and physical USB writing are designed to work without root.

Hardware and kernel compatibility may vary.

---

Screenshots

Screenshots will be added here.

---

Installation

1. Visit the "Releases" (https://github.com/Official-RootDeck/BootDroid/releases) page.
2. Download an available APK.
3. Install it on a compatible Android device.
4. Review the experimental-software warning before using the application.

---

Building from Source

Requirements

- JDK 17 or newer
- Android SDK 36.1
- Gradle wrapper included in the repository

Clone the repository

git clone https://github.com/Official-RootDeck/BootDroid.git
cd BootDroid

Configure your Android SDK location in "local.properties".

Build Debug APK

./gradlew :app:assembleDebug

Run Unit Tests

./gradlew :app:testDebugUnitTest

Build Release APK

Configure your signing environment variables:

export KEYSTORE_PATH=/path/to/upload-key.jks
export STORE_PASSWORD=your_store_password
export KEY_PASSWORD=your_key_password
export KEY_ALIAS=upload

Then run:

./gradlew :app:assembleRelease

---

Reporting Issues

Found a bug? Encountered an unsupported device? Having trouble with USB Gadget emulation?

Please report it!

"Report a Bug / Open an Issue →" (https://github.com/Official-RootDeck/BootDroid/issues/new)

When reporting an issue, include:

- Device model.
- Android version.
- Relevant feature being used.
- Steps to reproduce the problem.
- Error messages or screenshots, if available.

Please avoid sharing private information in diagnostic reports.

---

Disclaimer

BootDroid is provided as experimental, open-source software.

- Compatibility is not guaranteed.
- Features may behave differently across devices.
- USB image writing can erase existing data on the selected drive.
- Always verify the selected USB device and back up important data.
- Root-dependent functionality requires compatible device and kernel support.

Use the application at your own discretion.

---

License

BootDroid is distributed under the GNU General Public License v3.0 (GPL-3.0).

See "LICENSE" (app/src/main/assets/license.txt) for the license text.

---

Credits

Project: BootDroid
Developer / Publisher: Official-RootDeck
Maintainer: MD.Nirob

Repository: "Official-RootDeck/BootDroid" (https://github.com/Official-RootDeck/BootDroid)

Instagram: "@virus.exe.isback.again_" (https://www.instagram.com/virus.exe.isback.again_/)

---

© Official-RootDeck. All rights reserved, subject to the terms of the GPL-3.0 license.