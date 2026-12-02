#!/usr/bin/env python3
"""Mock Yamaha SDL dash over USB (Android Open Accessory): this Mac is the USB host, the phone the accessory.

Sends the AOA control requests (protocol 51, identity strings 52, start 53) to the phone, waits for it
to re-enumerate as 18d1:2d00 (2d01 with adb), claims the accessory's bulk endpoints and runs mockdash's
Session over them: same SDL behaviour, same --out video.h264, same control port (press/storm/hmi/drop).

Run: .venv/bin/python usbdash.py [--serial SERIAL] [--out DIR] [--control-port 12356] [--full-after 3.0]
Needs pyusb + libusb (brew install libusb; .venv/bin/pip install pyusb). Exits when the session ends,
then resets the phone's USB so it leaves accessory mode (adb returns; see README note in the docstring
of reset_phone). Ctrl-C does the same.
"""
import argparse, os, sys, threading, time
import usb.core, usb.util
import mockdash

GOOGLE = 0x18D1
ACCESSORY_PIDS = (0x2D00, 0x2D01)  # accessory, accessory + adb
# Identity the phone's accessory filter matches (res/xml/dash_accessory_filter.xml).
IDENTITY = ["Yamaha-LinkBox", "Core", "SmartDeviceLink Core", "1.0", "http://www.smartdevicelink.com", "0000000001"]
TIMEOUT_MS = 500
READ_SIZE = 16384

log = mockdash.log


def find_phone(serial):
    for d in usb.core.find(find_all=True):
        try:
            s = usb.util.get_string(d, d.iSerialNumber) if d.iSerialNumber else None
        except (usb.core.USBError, ValueError):
            s = None
        if s == serial:
            return d
    return None


def start_accessory(dev):
    proto = dev.ctrl_transfer(0xC0, 51, 0, 0, 2)
    version = proto[0] | proto[1] << 8
    log("usb: phone speaks AOA protocol %d" % version)
    if version < 1:
        raise SystemExit("phone does not support AOA")
    for i, s in enumerate(IDENTITY):
        dev.ctrl_transfer(0x40, 52, 0, i, s.encode() + b"\0")
    dev.ctrl_transfer(0x40, 53, 0, 0, None)
    log("usb: start-accessory sent, phone re-enumerates")


def wait_accessory(serial, seconds=10):
    end = time.time() + seconds
    while time.time() < end:
        for pid in ACCESSORY_PIDS:
            d = usb.core.find(idVendor=GOOGLE, idProduct=pid)
            if d is not None:
                return d
        time.sleep(0.2)
    raise SystemExit("phone did not come back as an accessory (18d1:2d00/2d01)")


def bulk_interface(dev):
    """The accessory interface: two bulk endpoints, not the adb one (subclass 0x42)."""
    for cfg in dev:
        for intf in cfg:
            if intf.bInterfaceSubClass == 0x42:
                continue
            eps = list(intf)
            ein = [e for e in eps if usb.util.endpoint_direction(e.bEndpointAddress) == usb.util.ENDPOINT_IN]
            eout = [e for e in eps if usb.util.endpoint_direction(e.bEndpointAddress) == usb.util.ENDPOINT_OUT]
            if ein and eout:
                return intf.bInterfaceNumber, ein[0], eout[0]
    raise SystemExit("no accessory bulk interface found")


class UsbConn:
    """The socket subset Session uses (recv, sendall, shutdown, close) over two bulk endpoints."""

    def __init__(self, dev, number, ein, eout):
        self.dev, self.number, self.ein, self.eout = dev, number, ein, eout
        self.buf = b""
        self.closed = False

    def recv(self, n):
        while not self.buf:
            if self.closed:
                return b""
            try:
                self.buf = bytes(self.ein.read(READ_SIZE, TIMEOUT_MS))
            except usb.core.USBTimeoutError:
                continue
            except usb.core.USBError as e:
                log("usb: read failed: %s" % e)
                self.closed = True
                return b""
        out, self.buf = self.buf[:n], self.buf[n:]
        return out

    def sendall(self, data):
        view = memoryview(data)
        while view:
            if self.closed:
                raise OSError("usb closed")
            try:
                n = self.eout.write(bytes(view[:READ_SIZE * 4]), TIMEOUT_MS)
            except usb.core.USBTimeoutError:
                continue
            except usb.core.USBError as e:
                self.closed = True
                raise OSError(str(e))
            view = view[n:]

    def shutdown(self, how=None):
        self.closed = True

    def close(self):
        self.closed = True


def reset_phone(dev):
    """Leave accessory mode: a USB reset makes the phone re-enumerate normally, adb comes back in a few
    seconds. If it does not, unplug and replug the cable."""
    try:
        dev.reset()
        log("usb: reset sent, the phone leaves accessory mode")
    except usb.core.USBError as e:
        log("usb: reset failed (%s); unplug and replug the cable" % e)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--serial", required=True, help="the phone's USB serial (adb devices)")
    ap.add_argument("--full-after", type=float, default=3.0)
    ap.add_argument("--out", default=os.path.dirname(os.path.abspath(__file__)))
    ap.add_argument("--control-port", type=int, default=12356)
    ap.add_argument("--mtu", type=int, default=131072)
    args = ap.parse_args()
    mockdash.ARGS, mockdash.OUT = args, args.out
    threading.Thread(target=mockdash.control, args=(args.control_port,), daemon=True).start()

    dev = usb.core.find(idVendor=GOOGLE, idProduct=0x2D00) or usb.core.find(idVendor=GOOGLE, idProduct=0x2D01)
    if dev is None:
        phone = find_phone(args.serial)
        if phone is None:
            raise SystemExit("phone %s not found on USB" % args.serial)
        start_accessory(phone)
        dev = wait_accessory(args.serial)
    log("usb: accessory device %04x:%04x" % (dev.idVendor, dev.idProduct))
    number, ein, eout = bulk_interface(dev)
    try:
        dev.set_configuration()
    except usb.core.USBError:
        pass  # already configured
    usb.util.claim_interface(dev, number)
    log("usb: claimed interface %d (in 0x%02x, out 0x%02x)" % (number, ein.bEndpointAddress, eout.bEndpointAddress))
    try:
        mockdash.Session(UsbConn(dev, number, ein, eout), ("usb", 0)).run()
    except KeyboardInterrupt:
        pass
    finally:
        usb.util.release_interface(dev, number)
        reset_phone(dev)


if __name__ == "__main__":
    main()
