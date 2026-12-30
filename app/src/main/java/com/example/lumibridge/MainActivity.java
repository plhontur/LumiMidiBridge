package com.example.lumibridge;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.media.midi.MidiDevice;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiManager;
import android.media.midi.MidiOutputPort;
import android.media.midi.MidiReceiver;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public class MainActivity extends Activity {
    private static final int REQ_BLE_PERMS = 1001;
    // Standard Bluetooth LE MIDI service UUID
    private static final ParcelUuid BLE_MIDI_UUID =
            ParcelUuid.fromString("03B80E5A-EDE8-4B33-A751-6CE34EC4C700");

    private TextView logView;
    private Button scanBleButton;
    private Handler mainHandler;
    private MidiManager midiManager;
    private UsbManager usbManager;
    private BluetoothAdapter bluetoothAdapter;
    private BluetoothLeScanner bleScanner;
    private ScanCallback bleScanCallback;
    private boolean isScanning = false;

    private MidiManager.DeviceCallback midiCallback;
    private BroadcastReceiver usbReceiver;

    private MidiDevice activeBleMidiDevice;
    private MidiOutputPort activeOutputPort;
    private int boundDeviceId = -1;
    private String boundBleAddress = null;
    private final Set<String> seenBleAddresses = new HashSet<>();
    private long lastMsgCount = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(28, 28, 28, 28);

        scanBleButton = new Button(this);
        scanBleButton.setText("Scan BLE MIDI (ROLI LUMI)");
        scanBleButton.setOnClickListener(v -> startBleScanWithPermissions());
        root.addView(scanBleButton);

        ScrollView scrollView = new ScrollView(this);
        logView = new TextView(this);
        logView.setPadding(8, 20, 8, 20);
        logView.setTextSize(14);
        logView.setText("Initializing USB, MIDI & BLE-MIDI scanner...\n");
        scrollView.addView(logView);
        root.addView(scrollView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);

        mainHandler = new Handler(Looper.getMainLooper());
        midiManager = (MidiManager) getSystemService(Context.MIDI_SERVICE);
        usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);

        BluetoothManager btManager = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        bluetoothAdapter = btManager != null ? btManager.getAdapter() : null;

        midiCallback = new MidiManager.DeviceCallback() {
            @Override
            public void onDeviceAdded(MidiDeviceInfo device) {
                appendLog("MIDI + added: " + describeMidiDevice(device));
                refreshAndConnectUsbOrRegistered();
            }

            @Override
            public void onDeviceRemoved(MidiDeviceInfo device) {
                appendLog("MIDI - removed: id=" + device.getId());
                if (device.getId() == boundDeviceId) {
                    closeActivePort();
                }
                refreshAndConnectUsbOrRegistered();
            }
        };

        usbReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent.getAction();
                UsbDevice dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                String name = dev != null
                        ? dev.getProductName() + " (vid=" + dev.getVendorId() + ", pid=" + dev.getProductId() + ")"
                        : "unknown";
                if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                    appendLog("USB + attached: " + name);
                } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                    appendLog("USB - detached: " + name);
                }
                mainHandler.postDelayed(() -> refreshAndConnectUsbOrRegistered(), 300);
            }
        };

        bleScanCallback = new ScanCallback() {
            @Override
            public void onScanResult(int callbackType, ScanResult result) {
                BluetoothDevice device = result.getDevice();
                if (device == null) return;
                String addr = device.getAddress();
                if (seenBleAddresses.contains(addr)) return;
                seenBleAddresses.add(addr);

                String name = "(unnamed)";
                if (Build.VERSION.SDK_INT < 31
                        || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                    if (device.getName() != null) name = device.getName();
                }
                appendLog("BLE MIDI found: " + name + " [" + addr + "]");

                if (boundBleAddress == null && midiManager != null) {
                    stopBleScan();
                    openBleMidiDevice(device, name);
                }
            }

            @Override
            public void onScanFailed(int errorCode) {
                isScanning = false;
                scanBleButton.setEnabled(true);
                appendLog("BLE scan failed (code " + errorCode + ")");
            }
        };
    }

    private void startBleScanWithPermissions() {
        if (bluetoothAdapter == null || !bluetoothAdapter.isEnabled()) {
            appendLog("Turn on Bluetooth first, then tap Scan BLE MIDI.");
            return;
        }
        if (Build.VERSION.SDK_INT >= 31) {
            boolean hasScan = checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED;
            boolean hasConnect = checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
            if (!hasScan || !hasConnect) {
                requestPermissions(new String[]{
                        Manifest.permission.BLUETOOTH_SCAN,
                        Manifest.permission.BLUETOOTH_CONNECT
                }, REQ_BLE_PERMS);
                return;
            }
        } else {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_BLE_PERMS);
                return;
            }
        }
        startBleScan();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_BLE_PERMS) {
            for (int res : grantResults) {
                if (res != PackageManager.PERMISSION_GRANTED) {
                    appendLog("Bluetooth permission denied; cannot scan BLE MIDI.");
                    return;
                }
            }
            startBleScan();
        }
    }

    private void startBleScan() {
        bleScanner = bluetoothAdapter.getBluetoothLeScanner();
        if (bleScanner == null) {
            appendLog("BluetoothLeScanner unavailable.");
            return;
        }
        seenBleAddresses.clear();
        ScanFilter filter = new ScanFilter.Builder()
                .setServiceUuid(BLE_MIDI_UUID)
                .build();
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build();

        isScanning = true;
        scanBleButton.setEnabled(false);
        scanBleButton.setText("Scanning BLE MIDI (10s)...");
        appendLog("Scanning for BLE MIDI peripherals...");

        bleScanner.startScan(Collections.singletonList(filter), settings, bleScanCallback);
        mainHandler.postDelayed(this::stopBleScan, 10000);
    }

    private void stopBleScan() {
        if (isScanning && bleScanner != null) {
            try {
                if (Build.VERSION.SDK_INT < 31
                        || checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED) {
                    bleScanner.stopScan(bleScanCallback);
                }
            } catch (Exception ignored) {
            }
        }
        isScanning = false;
        scanBleButton.setEnabled(true);
        scanBleButton.setText("Scan BLE MIDI (ROLI LUMI)");
    }

    private void openBleMidiDevice(BluetoothDevice btDevice, String displayName) {
        boundBleAddress = btDevice.getAddress();
        appendLog("Opening BLE MIDI via openBluetoothDevice(): " + displayName);
        midiManager.openBluetoothDevice(btDevice, device -> {
            if (device == null) {
                boundBleAddress = null;
                appendLog("openBluetoothDevice() returned null.");
                return;
            }
            closeActivePort();
            activeBleMidiDevice = device;
            MidiDeviceInfo info = device.getInfo();
            boundDeviceId = info.getId();

            if (info.getOutputPortCount() <= 0) {
                appendLog("BLE MIDI device has no output ports.");
                return;
            }
            MidiOutputPort port = device.openOutputPort(0);
            if (port == null) {
                appendLog("Failed to open BLE MIDI output port 0.");
                return;
            }
            activeOutputPort = port;
            attachChannel1Receiver(port);
            appendLog("BLE CONNECTED: " + describeMidiDevice(info));
        }, mainHandler);
    }

    @Override
    protected void onResume() {
        super.onResume();

        IntentFilter filter = new IntentFilter();
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(usbReceiver, filter);
        }

        if (midiManager != null) {
            midiManager.registerDeviceCallback(midiCallback, mainHandler);
        }
        refreshAndConnectUsbOrRegistered();
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopBleScan();
        try {
            unregisterReceiver(usbReceiver);
        } catch (IllegalArgumentException ignored) {
        }
        if (midiManager != null && midiCallback != null) {
            midiManager.unregisterDeviceCallback(midiCallback);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        closeActivePort();
    }

    private void refreshAndConnectUsbOrRegistered() {
        StringBuilder sb = new StringBuilder();
        sb.append("=== USB Host Devices ===\n");
        if (usbManager == null) {
            sb.append("UsbManager unavailable\n");
        } else {
            HashMap<String, UsbDevice> usbMap = usbManager.getDeviceList();
            if (usbMap.isEmpty()) {
                sb.append("(none)\n");
            } else {
                for (Map.Entry<String, UsbDevice> entry : usbMap.entrySet()) {
                    UsbDevice d = entry.getValue();
                    sb.append(String.format("- %s | vid=0x%04X pid=0x%04X\n",
                            d.getProductName() != null ? d.getProductName() : entry.getKey(),
                            d.getVendorId(), d.getProductId()));
                }
            }
        }

        sb.append("\n=== Android MIDI Devices ===\n");
        if (midiManager == null) {
            sb.append("MidiManager unavailable\n");
            logView.setText(sb.toString());
            return;
        }

        MidiDeviceInfo[] infos = midiManager.getDevices();
        if (infos.length == 0) {
            sb.append("(none - tap Scan BLE MIDI or plug USB)\n");
        } else {
            MidiDeviceInfo target = null;
            for (MidiDeviceInfo info : infos) {
                sb.append("- ").append(describeMidiDevice(info)).append("\n");
                if (target == null && info.getOutputPortCount() > 0) {
                    target = info;
                }
            }
            if (target != null && target.getId() != boundDeviceId) {
                final MidiDeviceInfo toOpen = target;
                boundDeviceId = toOpen.getId();
                midiManager.openDevice(toOpen, device -> {
                    if (device == null) {
                        boundDeviceId = -1;
                        return;
                    }
                    closeActivePort();
                    MidiOutputPort port = device.openOutputPort(0);
                    if (port == null) {
                        boundDeviceId = -1;
                        return;
                    }
                    activeOutputPort = port;
                    attachChannel1Receiver(port);
                    appendLog("CONNECTED: " + describeMidiDevice(toOpen));
                }, mainHandler);
            }
        }
        logView.setText(sb.toString());
    }

    private void attachChannel1Receiver(MidiOutputPort port) {
        port.connect(new MidiReceiver() {
            @Override
            public void onSend(byte[] msg, int offset, int count, long timestamp) throws IOException {
                if (count > 0) {
                    int status = msg[offset] & 0xF0;
                    if (status >= 0x80 && status <= 0xE0) {
                        msg[offset] = (byte) status; // Flatten to MIDI Channel 1
                    }
                }
                lastMsgCount++;
                if (lastMsgCount % 5 == 1) {
                    final long total = lastMsgCount;
                    final int len = count;
                    mainHandler.post(() -> appendLog("RX #" + total + " (" + len + "B -> Ch 1)"));
                }
            }
        });
    }

    private void closeActivePort() {
        if (activeOutputPort != null) {
            try {
                activeOutputPort.close();
            } catch (IOException ignored) {
            }
            activeOutputPort = null;
        }
        if (activeBleMidiDevice != null) {
            try {
                activeBleMidiDevice.close();
            } catch (IOException ignored) {
            }
            activeBleMidiDevice = null;
        }
        boundDeviceId = -1;
        boundBleAddress = null;
    }

    private void appendLog(String line) {
        logView.append("\n[" + line + "]");
    }

    private String describeMidiDevice(MidiDeviceInfo info) {
        Bundle props = info.getProperties();
        String name = props != null ? props.getString(MidiDeviceInfo.PROPERTY_NAME) : null;
        return String.format("id=%d name=%s type=%d in=%d out=%d",
                info.getId(),
                name != null ? name : "(unnamed)",
                info.getType(),
                info.getInputPortCount(),
                info.getOutputPortCount());
    }
}
