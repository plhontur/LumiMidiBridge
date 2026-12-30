package com.example.lumibridge;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiManager;
import android.media.midi.MidiOutputPort;
import android.media.midi.MidiReceiver;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

public class MainActivity extends Activity {
    private TextView logView;
    private Handler mainHandler;
    private MidiManager midiManager;
    private UsbManager usbManager;
    private MidiManager.DeviceCallback midiCallback;
    private BroadcastReceiver usbReceiver;
    private MidiOutputPort activeOutputPort;
    private int boundDeviceId = -1;
    private long lastMsgCount = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scrollView = new ScrollView(this);
        logView = new TextView(this);
        logView.setPadding(36, 36, 36, 36);
        logView.setTextSize(15);
        logView.setText("Initializing USB & MIDI scanner...\n");
        scrollView.addView(logView);
        setContentView(scrollView);

        mainHandler = new Handler(Looper.getMainLooper());
        midiManager = (MidiManager) getSystemService(Context.MIDI_SERVICE);
        usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);

        midiCallback = new MidiManager.DeviceCallback() {
            @Override
            public void onDeviceAdded(MidiDeviceInfo device) {
                appendLog("MIDI + added: " + describeMidiDevice(device));
                refreshAndConnect();
            }

            @Override
            public void onDeviceRemoved(MidiDeviceInfo device) {
                appendLog("MIDI - removed: id=" + device.getId());
                if (device.getId() == boundDeviceId) {
                    closeActivePort();
                }
                refreshAndConnect();
            }
        };

        usbReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent.getAction();
                UsbDevice dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                String name = dev != null ? dev.getProductName() + " (vid=" + dev.getVendorId() + ", pid=" + dev.getProductId() + ")" : "unknown";
                if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                    appendLog("USB + attached: " + name);
                } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                    appendLog("USB - detached: " + name);
                }
                mainHandler.postDelayed(() -> refreshAndConnect(), 300);
            }
        };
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

        refreshAndConnect();
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(usbReceiver);
        } catch (IllegalArgumentException ignored) {
        }
        if (midiManager != null && midiCallback != null) {
            midiManager.unregisterDeviceCallback(midiCallback);
        }
        closeActivePort();
    }

    private void refreshAndConnect() {
        StringBuilder sb = new StringBuilder();
        sb.append("=== USB Host Devices ===\n");
        if (usbManager == null) {
            sb.append("UsbManager unavailable\n");
        } else {
            HashMap<String, UsbDevice> usbMap = usbManager.getDeviceList();
            if (usbMap.isEmpty()) {
                sb.append("(none - check OTG / data cable)\n");
            } else {
                for (Map.Entry<String, UsbDevice> entry : usbMap.entrySet()) {
                    UsbDevice d = entry.getValue();
                    sb.append(String.format("- %s | vid=0x%04X pid=0x%04X | cls=%d ifaces=%d\n",
                            d.getProductName() != null ? d.getProductName() : entry.getKey(),
                            d.getVendorId(),
                            d.getProductId(),
                            d.getDeviceClass(),
                            d.getInterfaceCount()));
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
            sb.append("(none)\n");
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
                sb.append("\nOpening MIDI output port on id=").append(toOpen.getId()).append("...\n");
                midiManager.openDevice(toOpen, device -> {
                    if (device == null) {
                        boundDeviceId = -1;
                        appendLog("Failed to open MIDI device id=" + toOpen.getId());
                        return;
                    }
                    closeActivePort();
                    MidiOutputPort port = device.openOutputPort(0);
                    if (port == null) {
                        boundDeviceId = -1;
                        appendLog("Output port 0 unavailable on id=" + toOpen.getId());
                        return;
                    }
                    activeOutputPort = port;
                    port.connect(new MidiReceiver() {
                        @Override
                        public void onSend(byte[] msg, int offset, int count, long timestamp) throws IOException {
                            if (count > 0) {
                                int status = msg[offset] & 0xF0;
                                if (status >= 0x80 && status <= 0xE0) {
                                    msg[offset] = (byte) status;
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
                    appendLog("CONNECTED to " + describeMidiDevice(toOpen));
                }, mainHandler);
            }
        }

        sb.append("\nTip: Plug/unplug LUMI to test live events.\n");
        logView.setText(sb.toString());
    }

    private void closeActivePort() {
        if (activeOutputPort != null) {
            try {
                activeOutputPort.close();
            } catch (IOException ignored) {
            }
            activeOutputPort = null;
        }
        boundDeviceId = -1;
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
