# AuraBridge

Android USB input diagnostic for the GAMMAC AURA KMP4-111 racing wheel.

## Target setup
- Samsung Galaxy S25 (Android)
- USB-C OTG adapter
- GAMMAC AURA KMP4-111
- Python Android environment with Kivy and usb4a support

## Phase 1: USB discovery and raw input reports

This prototype attempts to:
1. Enumerate connected USB devices.
2. Display VID/PID and USB interface/endpoint information.
3. Request Android USB permission.
4. Read interrupt-IN endpoint reports and print them as hexadecimal bytes.

### Run
1. Install Pydroid 3 and its Kivy support.
2. Install the `usb4a` package in Pydroid's Pip interface.
3. Connect the wheel to the phone through the OTG adapter.
4. Open and run `aurabridge.py`.
5. Approve Android's USB permission dialog.
6. Turn the wheel, press pedals, and press buttons.
7. Save the console output and share the interface details and HEX reports.

Package availability and USB API behavior can vary by Android/Pydroid version. If `usb4a` cannot import or the USB request fails, capture the exact error message.

## Current limitations

- The exact KMP4-111 HID report layout has not yet been confirmed. Raw reports must be captured before steering, accelerator, brake, and button fields can be mapped correctly.
- This phase reads input only. It does not create a virtual gamepad.
- Android USB Host input and presenting a separate USB gamepad to a PS5 are different capabilities. A phone connected as USB host cannot automatically act as a second USB device to the console.
- PS5 compatibility/authentication is not bypassed. A supported, properly compatible output adapter may be required.

## Safety / scope

No root access is required for the intended USB Host diagnostic workflow. Disconnect the wheel before changing USB hardware or adapters.
