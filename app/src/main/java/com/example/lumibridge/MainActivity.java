package com.example.lumibridge;

import android.app.Activity;
import android.content.Context;
import android.media.midi.MidiDevice;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiManager;
import android.media.midi.MidiOutputPort;
import android.media.midi.MidiReceiver;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.TextView;
import java.io.IOException;

public class MainActivity extends Activity {
    private TextView statusText;
    private MidiManager midiManager;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        statusText = new TextView(this);
        statusText.setPadding(40, 40, 40, 40);
        statusText.setTextSize(18);
        statusText.setText("Searching for ROLI LUMI MIDI device...");
        setContentView(statusText);

        midiManager = (MidiManager) getSystemService(Context.MIDI_SERVICE);
        if (midiManager == null) {
            statusText.setText("MIDI is not supported on this Android device.");
            return;
        }

        MidiDeviceInfo[] infos = midiManager.getDevices();
        if (infos.length == 0) {
            statusText.setText("No MIDI devices found. Connect LUMI via USB-C and reopen.");
            return;
        }

        for (MidiDeviceInfo info : infos) {
            if (info.getOutputPortCount() > 0) {
                midiManager.openDevice(info, device -> {
                    if (device == null) {
                        statusText.setText("Failed to open MIDI device.");
                        return;
                    }
                    MidiOutputPort outputPort = device.openOutputPort(0);
                    outputPort.connect(new MidiReceiver() {
                        @Override
                        public void onSend(byte[] msg, int offset, int count, long timestamp) throws IOException {
                            // Flatten MPE note/control channels down to Channel 1 (nibble 0x0)
                            if (count > 0) {
                                int status = msg[offset] & 0xF0;
                                if (status >= 0x80 && status <= 0xE0) {
                                    msg[offset] = (byte) status; // Sets channel to 0 (MIDI Ch 1)
                                }
                            }
                            runOnUiThread(() -> statusText.setText("MIDI active: received " + count + " bytes (flattened to Ch 1)"));
                        }
                    });
                    statusText.setText("Connected! Press a key on your LUMI.");
                }, new Handler(Looper.getMainLooper()));
                break;
            }
        }
    }
}
