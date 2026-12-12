"""AuraBridge: experimental USB HID input diagnostic for KMP4-111.

This phase discovers a USB wheel and attempts to capture interrupt-IN reports.
It does NOT emulate a controller or claim PS5 compatibility.
"""

import time

try:
    from usb4a import usb
except Exception as exc:
    raise RuntimeError(
        "usb4a import failed. Install usb4a in Pydroid 3 and enable Kivy support."
    ) from exc

USB_DIR_IN = 0x80
USB_ENDPOINT_XFER_INT = 0x03


def describe_device(device, index):
    try:
        product = device.getProductName() or "(unknown product)"
    except Exception:
        product = "(product name unavailable)"
    try:
        manufacturer = device.getManufacturerName() or "(unknown manufacturer)"
    except Exception:
        manufacturer = "(manufacturer unavailable)"
    print(
        f"[{index}] {manufacturer} / {product} | "
        f"VID:PID={device.getVendorId():04X}:{device.getProductId():04X} | "
        f"path={device.getDeviceName()}"
    )


def choose_device(devices):
    print("\nConnected USB devices:")
    for i, device in enumerate(devices):
        describe_device(device, i)
    if not devices:
        print("No USB devices found. Check the OTG adapter and wheel connection.")
        return None
    if len(devices) == 1:
        return devices[0]
    try:
        return devices[int(input("Enter the wheel device number: ").strip())]
    except (ValueError, IndexError):
        print("Invalid device number.")
        return None


def ensure_permission(device, timeout=20):
    if usb.has_usb_permission(device):
        return True
    print("Requesting Android USB permission. Tap Allow if prompted.")
    usb.request_usb_permission(device)
    deadline = time.time() + timeout
    while time.time() < deadline:
        if usb.has_usb_permission(device):
            return True
        time.sleep(0.25)
    return usb.has_usb_permission(device)


def find_interrupt_in(device):
    candidates = []
    print("\nUSB interfaces and endpoints:")
    for i in range(device.getInterfaceCount()):
        interface = device.getInterface(i)
        print(
            f" Interface {i}: class=0x{interface.getInterfaceClass():02X}, "
            f"subclass=0x{interface.getInterfaceSubclass():02X}, "
            f"protocol=0x{interface.getInterfaceProtocol():02X}"
        )
        for j in range(interface.getEndpointCount()):
            endpoint = interface.getEndpoint(j)
            direction = "IN" if endpoint.getDirection() == USB_DIR_IN else "OUT"
            transfer_type = endpoint.getType()
            type_name = {0: "CONTROL", 1: "ISO", 2: "BULK", 3: "INTERRUPT"}.get(
                transfer_type, str(transfer_type)
            )
            print(
                f"   Endpoint {j}: {direction}, {type_name}, "
                f"address=0x{endpoint.getAddress():02X}, "
                f"maxPacket={endpoint.getMaxPacketSize()}"
            )
            if direction == "IN" and transfer_type == USB_ENDPOINT_XFER_INT:
                candidates.append((interface, endpoint, i, j))
    return candidates


def capture(device, candidates):
    manager = usb.get_usb_manager()
    connection = manager.openDevice(device)
    if connection is None:
        print("Could not open USB device.")
        return

    claimed = []
    requests = []
    try:
        active_interfaces = set()
        for interface, endpoint, interface_index, endpoint_index in candidates:
            if interface_index not in active_interfaces:
                if not connection.claimInterface(interface, True):
                    print(f"Could not claim interface {interface_index}.")
                    continue
                claimed.append(interface)
                active_interfaces.add(interface_index)

            packet_size = max(8, int(endpoint.getMaxPacketSize()))
            request = usb.UsbRequest()
            buffer = usb.ByteBuffer.allocate(packet_size)
            if request.initialize(connection, endpoint) and request.queue(buffer, packet_size):
                requests.append(
                    (request, endpoint, interface_index, endpoint_index, buffer, packet_size)
                )
            else:
                print(f"Could not queue endpoint {endpoint_index} on interface {interface_index}.")

        if not requests:
            print("No readable interrupt-IN endpoint was initialized.")
            return

        print("\nCapture started. Slowly turn the wheel and press each pedal/button.")
        print("Stop the script with Pydroid's Stop control.\n")

        while True:
            completed = connection.requestWait()
            if completed is None:
                continue
            for item in requests:
                request, endpoint, intf_i, ep_i, buffer, packet_size = item
                if request is not completed:
                    continue
                length = int(buffer.position())
                if length > 0:
                    buffer.position(0)
                    report = bytes((int(buffer.get()) & 0xFF) for _ in range(length))
                    print(
                        f"[{time.strftime('%H:%M:%S')}] IF{intf_i}/EP{ep_i} "
                        f"len={len(report)} HEX={report.hex(' ').upper()}"
                    )
                buffer.clear()
                if not request.queue(buffer, packet_size):
                    print("Could not re-queue USB input request.")
                break

    except KeyboardInterrupt:
        print("\nCapture stopped.")
    except Exception as exc:
        print(f"USB capture error: {exc!r}")
        print("Copy the full error and USB interface listing for troubleshooting.")
    finally:
        for item in requests:
            try:
                item[0].cancel()
                item[0].close()
            except Exception:
                pass
        for interface in claimed:
            try:
                connection.releaseInterface(interface)
            except Exception:
                pass
        connection.close()
        print("USB connection closed.")


def main():
    print("=" * 58)
    print("AuraBridge | GAMMAC AURA KMP4-111")
    print("Android USB input diagnostic - Phase 1")
    print("=" * 58)
    devices = list(usb.get_usb_device_list())
    device = choose_device(devices)
    if device is None:
        return
    if not ensure_permission(device):
        print("USB permission was not granted. Re-run and approve the dialog.")
        return
    describe_device(device, 0)
    candidates = find_interrupt_in(device)
    if not candidates:
        print("No interrupt-IN endpoint found. Share the interface listing.")
        return
    capture(device, candidates)


if __name__ == "__main__":
    main()
